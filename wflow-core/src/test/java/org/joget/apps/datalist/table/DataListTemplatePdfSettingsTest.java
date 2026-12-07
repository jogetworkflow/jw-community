package org.joget.apps.datalist.table;

import java.util.HashMap;
import org.joget.apps.datalist.model.DataList;
import org.joget.apps.datalist.model.DataListTemplate;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * When a PDF follows the list template, and how many rows it may have.
 */
public class DataListTemplatePdfSettingsTest {

    /** A list template, without the plugin manager. */
    static class CardTemplate extends DataListTemplate {
        @Override public String getTemplate() { return "<div class='cards'>{{rows}}<div class='card'>{{column_name}}{{body}}{{column_name}}</div>{{rows}}</div>"; }
        @Override public String getName() { return "card"; }
        @Override public String getVersion() { return "1"; }
        @Override public String getDescription() { return ""; }
        @Override public String getLabel() { return "Card"; }
        @Override public String getClassName() { return getClass().getName(); }
        @Override public String getPropertyOptions() { return ""; }
    }

    /** A list with a size and, optionally, a template. */
    static class SizedList extends DataList {
        private final int size;
        private final DataListTemplate template;

        SizedList(int size, boolean withTemplate) {
            this.size = size;
            this.template = withTemplate ? new CardTemplate() : null;
            setId("people");
            setProperty("id", "people");
            setRequestParamMap(new HashMap<String, String[]>());
        }

        @Override public int getSize() { return size; }
        @Override public DataListTemplate getTemplate() { return template; }
        @Override public DataListMediaType getExportMediaType() { return DataListMediaType.PDF; }
    }

    @Test
    public void onlyAPdfOfAListWithATemplateFollowsIt() {
        SizedList withTemplate = new SizedList(10, true);
        withTemplate.setProperty(DataListExportSettings.PROPERTY_PDF_LAYOUT, "template");
        DataListExportSettings settings = new DataListExportSettings(withTemplate);
        assertTrue(settings.isTemplatePdf(DataListMediaType.PDF));
        assertFalse(settings.isTemplatePdf(DataListMediaType.EXCEL), "CSV, Excel and XML stay tables");
        assertFalse(settings.isTemplatePdf(DataListMediaType.CSV));

        SizedList noTemplate = new SizedList(10, false);
        noTemplate.setProperty(DataListExportSettings.PROPERTY_PDF_LAYOUT, "template");
        assertFalse(new DataListExportSettings(noTemplate).isTemplatePdf(DataListMediaType.PDF), "a list without a template exports the table");

        SizedList tableLayout = new SizedList(10, true);
        assertFalse(new DataListExportSettings(tableLayout).isTemplatePdf(DataListMediaType.PDF), "the table is the default");
    }

    @Test
    public void theTemplatePdfHasItsOwnRowLimit() {
        SizedList big = new SizedList(1001, true);
        big.setProperty(DataListExportSettings.PROPERTY_PDF_LAYOUT, "template");
        assertEquals(1000, big.getExportSettings().getTemplatePdfMaxRows());
        assertFalse(big.isExportRequestAllowed(), "over 1,000 rows: refused before the rows are read");

        SizedList fits = new SizedList(1000, true);
        fits.setProperty(DataListExportSettings.PROPERTY_PDF_LAYOUT, "template");
        assertTrue(fits.isExportRequestAllowed());

        SizedList lower = new SizedList(30, true);
        lower.setProperty(DataListExportSettings.PROPERTY_PDF_LAYOUT, "template");
        lower.setProperty(DataListExportSettings.PROPERTY_MAX_ROWS, "20");
        assertEquals(20, lower.getExportSettings().getTemplatePdfMaxRows(), "the list's own limit when lower");
        assertFalse(lower.isExportRequestAllowed());

        SizedList table = new SizedList(5000, true);
        assertTrue(table.isExportRequestAllowed(), "the table PDF streams: no template limit");
    }

    @Test
    public void pdfCssLoadsNothing() {
        SizedList list = new SizedList(1, true);
        list.setProperty(DataListExportSettings.PROPERTY_PDF_CSS, ".card{border:1px solid #ccc;background:url(http://evil.example/x.png)} @import 'http://evil.example/a.css';");
        String css = list.getExportSettings().getPdfCss();
        assertFalse(java.util.regex.Pattern.compile("(?i)url\\s*\\(|@import|@font-face").matcher(css).find(), css);
        assertTrue(css.contains("border:1px solid #ccc"), css);
    }

    @Test
    public void theTemplatePdfHasTheTableExportsColumns() {
        SizedList list = new SizedList(1, true);
        org.joget.apps.datalist.model.DataListColumn shown = new org.joget.apps.datalist.model.DataListColumn("a", "A", false);
        org.joget.apps.datalist.model.DataListColumn excluded = new org.joget.apps.datalist.model.DataListColumn("b", "B", false);
        excluded.setProperty("exclude_export", "true");
        org.joget.apps.datalist.model.DataListColumn hidden = new org.joget.apps.datalist.model.DataListColumn("c", "C", false);
        hidden.setHidden(true);
        org.joget.apps.datalist.model.DataListColumn hiddenIncluded = new org.joget.apps.datalist.model.DataListColumn("d", "D", false);
        hiddenIncluded.setHidden(true);
        hiddenIncluded.setProperty("include_export", "true");
        assertTrue(DataListTableTemplate.isExportedColumn(list, shown));
        assertFalse(DataListTableTemplate.isExportedColumn(list, excluded), "excluded from export");
        assertFalse(DataListTableTemplate.isExportedColumn(list, hidden), "hidden and not included");
        assertTrue(DataListTableTemplate.isExportedColumn(list, hiddenIncluded), "hidden but included in export");
    }

    /** A template that styles its PDF, and one whose style sheet fails. */
    static class StyledTemplate extends CardTemplate implements org.joget.apps.datalist.model.DataListTemplatePdfCss {
        @Override public String getPdfCss() { return ".card{border:1px solid #333;}"; }
    }
    static class FailingTemplate extends CardTemplate implements org.joget.apps.datalist.model.DataListTemplatePdfCss {
        @Override public String getPdfCss() { throw new IllegalStateException("broken"); }
    }

    @Test
    public void aTemplateCanStyleItsPdf() {
        assertEquals("", DataListTableTemplate.templatePdfCss(new CardTemplate()), "a template without the interface adds nothing");
        assertTrue(DataListTableTemplate.templatePdfCss(new StyledTemplate()).contains(".card{border:1px solid #333;}"));
        assertEquals("", DataListTableTemplate.templatePdfCss(new FailingTemplate()), "a failing template leaves the base styles");
    }

    @Test
    public void theBuiltInTemplatesLayOutTheirCardsOnPaper() {
        String card = new org.joget.apps.datalist.lib.SimpleCardTemplate().getPdfCss();
        assertTrue(card.contains(".cards > div.col-lg-4{width:33.2333%;}"), card);
        assertTrue(card.contains(".cards > div.col-lg-6{width:49.9%;}"), card);
        assertFalse(card.matches("(?s).*font-size:0[;}a-z].*"), "the PDF renderer refuses a zero font size: " + card);
        assertTrue(card.contains(".cards > div.col-lg-12{width:99.9%;}"), card);
        assertTrue(card.contains("page-break-inside:avoid"), card);
        assertFalse(java.util.regex.Pattern.compile("(?i)display\\s*:\\s*(flex|grid)|box-sizing").matcher(card).find(), "CSS 2.1 only: " + card);
        assertEquals(card, DataListExportHtml.sanitizeCss(card), "nothing in it is filtered out");

        String icons = new org.joget.apps.datalist.lib.AppIconTemplate().getPdfCss();
        assertTrue(icons.contains(".appIcon{margin:5px !important;text-align:center;"), icons);
        assertTrue(icons.contains(".cards > div.col-lg-3{width:24.9%;}"), icons);
        assertFalse(icons.contains(".card{border"), "the icons have their own box, not the card one");
        assertEquals(icons, DataListExportHtml.sanitizeCss(icons));
    }

    @Test
    public void theDesignerCanTurnTemplateSortingOff() {
        SizedList list = new SizedList(5, true) {
            @Override public org.joget.apps.datalist.model.DataListColumn[] getColumns() {
                return new org.joget.apps.datalist.model.DataListColumn[] {new org.joget.apps.datalist.model.DataListColumn("a", "A", true)};
            }
        };
        list.setProperty("template", new HashMap<String, Object>());
        assertTrue(list.isTemplateSortable(), "on when not set: lists saved before the option keep their sorting");
        list.setProperty(DataList.PROPERTY_TEMPLATE_SORT_DISABLED, "");
        assertTrue(list.isTemplateSortable(), "on when unticked");
        list.setProperty(DataList.PROPERTY_TEMPLATE_SORT_DISABLED, "true");
        assertFalse(list.isTemplateSortable(), "off when ticked");
    }
}
