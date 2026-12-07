package org.joget.apps.datalist.lib;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

import org.joget.apps.app.service.AppUtil;
import org.joget.apps.datalist.model.DataListPdfWriter;
import org.joget.apps.datalist.model.DataListTemplate;
import org.joget.apps.datalist.model.DataListTemplatePdfCss;

import static org.joget.apps.datalist.model.DataListPdfWriter.css;

public class SimpleCardTemplate extends DataListTemplate implements DataListTemplatePdfCss {

    @Override
    public String getName() {
        return "SimpleCardTemplate";
    }

    @Override
    public String getVersion() {
        return "8.0.0";
    }

    @Override
    public String getDescription() {
        return "";
    }
    
    @Override
    public String getLabel() {
        return "Card - Simple";
    }

    @Override
    public String getClassName() {
        return getClass().getName();
    }

    @Override
    public String getPropertyOptions() {
        return AppUtil.readPluginResource(getClass().getName(), "/properties/datalist/simpleCardTemplate.json", null, true, null);
    }
    
    @Override
    public String getTemplate() {
        return getTemplate(null, "/templates/simpleCardTemplate.ftl", null);
    }
    
    public Map<String, String> getStyles() {
        Map<String, String> styles = super.getStyles();
        styles.put("STYLE", styles.get("STYLE") + " .dataList#dataList_"+getDatalist().getId()+" .table-wrapper{overflow-x: initial;} .ph_selector.stretched-link{cursor:pointer;}" + " .dataList#dataList_"+getDatalist().getId() + " input:checked + .data-row{box-shadow: 2px 4px 11px 0px #00000066 !important; outline: 2px solid #1877FF  !important}");
        
        return styles;
    }

    /**
     * The cards on paper: the desktop column setting gives the cards per row, each card keeps its
     * border, title, labels and footer, and no card is split across pages.
     */
    @Override
    public String getPdfCss() {
        return PDF_CSS;
    }

    /**
     * A row of cells laid out with inline blocks (CSS 2.1): the width of a cell follows its desktop
     * column class (col-lg-N), a full row without one. The white space between cells in the HTML
     * becomes a gap; the container's 1px font size makes that gap tiny, and each width is 0.1% short
     * of its share so a full row never wraps (the PDF renderer refuses a zero font size).
     */
    protected static String gridPdfCss() {
        return GRID_PDF_CSS;
    }

    private static final String GRID_PDF_CSS = buildGridPdfCss();

    private static final String PDF_CSS = GRID_PDF_CSS
            + ".card{border:1px solid " + css(DataListPdfWriter.ROW_LINE) + ";border-radius:8px;background:#fff;}"
            + ".card-img-top{display:block;width:100%;border-top-left-radius:8px;border-top-right-radius:8px;}"
            + ".card-body{padding:10px 12px;}"
            + ".card-title{font-size:12pt;font-weight:bold;color:" + css(DataListPdfWriter.HEADER_TEXT) + ";margin:0 0 8px 0;}"
            + ".card-text{margin:0 0 5px 0;}"
            + ".card-text .label{font-size:8pt;font-weight:bold;color:" + css(DataListPdfWriter.MUTED_TEXT) + ";}"
            + ".has-inline-label{display:table;width:100%;}"
            + ".has-inline-label .label{display:table-cell;width:38%;padding-right:6px;vertical-align:top;}"
            + ".has-inline-label .column-value{display:table-cell;vertical-align:top;}"
            + ".card-footer{border-top:1px solid " + css(DataListPdfWriter.ROW_LINE) + ";background:" + css(DataListPdfWriter.STRIPE)
            + ";padding:6px 12px;color:" + css(DataListPdfWriter.MUTED_TEXT) + ";font-size:8pt;"
            + "border-bottom-left-radius:8px;border-bottom-right-radius:8px;}";

    private static String buildGridPdfCss() {
        StringBuilder sb = new StringBuilder();
        sb.append(".cards{font-size:1px;width:100%;}");
        sb.append(".cards > div{display:inline-block;vertical-align:top;width:99.9%;font-size:10pt;page-break-inside:avoid;}");
        // CSS 2.1 has no box-sizing: the gap goes on the cell's content, not on the cell
        sb.append(".cards > div > div{margin:5px;}");
        for (int n = 1; n <= 12; n++) {
            sb.append(".cards > div.col-lg-").append(n).append("{width:")
                    .append(BigDecimal.valueOf(n * 100.0 / 12 - 0.1).setScale(4, RoundingMode.DOWN).stripTrailingZeros().toPlainString())
                    .append("%;}");
        }
        // other children of the grid, such as the group headings of a list split by a column
        sb.append(".cards > h1,.cards > h2,.cards > h3,.cards > h4,.cards > h5,.cards > h6{display:block;font-size:12pt;margin:10px 5px 4px 5px;}");
        sb.append(".cards input,.cards label.stretched-link,.card-actions{display:none;}");
        return sb.toString();
    }
}
