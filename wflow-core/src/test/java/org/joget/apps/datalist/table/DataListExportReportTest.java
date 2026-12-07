package org.joget.apps.datalist.table;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.joget.apps.datalist.model.DataList;
import org.joget.apps.datalist.model.DataListColumn;
import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.parser.Parser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The table a Report Builder report gets, and how it is added to the report.
 */
public class DataListExportReportTest {

    /** A hash variable or message key Report Builder's processing would act on. */
    private static final Pattern PROCESSED = Pattern.compile("#[A-Za-z][^#\"\\s]*\\.[^#\"]*#|@@[^@]+@@");

    private static DataListTableModel model(String... names) {
        DataListColumn id = new DataListColumn("id", "ID", false);
        DataListColumn name = new DataListColumn("name", "Name <b>&</b>", false);
        DataList dataList = new DataList();
        dataList.setId("people");
        dataList.setProperty("id", "people");
        dataList.setColumns(new DataListColumn[]{id, name});
        DataListTableModel model = new DataListTableModel(dataList, null, DataListMediaType.PDF, null);
        DataListTableColumn idColumn = new DataListTableColumn("id", "ID", false, null, null, null, false);
        idColumn.setDataListColumn(id);
        DataListTableColumn nameColumn = new DataListTableColumn("name", "Name <b>&</b>", false, null, null, null, false);
        nameColumn.setDataListColumn(name);
        model.addColumn(idColumn);
        model.addColumn(nameColumn);
        List<Object> rows = new ArrayList<Object>();
        for (int i = 0; i < names.length; i++) {
            Map<String, String> row = new HashMap<String, String>();
            row.put("id", "r" + i);
            row.put("name", names[i]);
            rows.add(row);
        }
        model.setRowListFull(rows);
        model.setRowListPage(rows);
        return model;
    }

    @Test
    public void theDataIsPrintedAsTypedAndCannotBeProcessed() throws Exception {
        String typed = "#currentUser.username# @@app.label@@ <script>x</script> & \"q\" 'a' 1.5 é中\nline2";
        String html = DataListExportReport.tableHtml(model(typed, "plain"), true, true, false);
        assertFalse(PROCESSED.matcher(html).find(), html);
        assertFalse(html.contains("<script"), html);
        assertFalse(html.contains("#currentUser"), html);
        // well-formed XHTML (Report Builder's HTML element parses it as XML) that reads back as typed
        Document doc = Jsoup.parse(html, "", Parser.xmlParser());
        assertEquals(2, doc.select("tbody > tr").size());
        assertEquals("ID", doc.select("thead th").get(0).text());
        assertEquals("Name &", doc.select("thead th").get(1).text(), "the column title as text");
        String cell = doc.select("tbody > tr").get(0).select("td").get(1).html();
        assertTrue(Jsoup.parse(cell).text().startsWith("#currentUser.username# @@app.label@@ <script>x</script> & \"q\" 'a' 1.5 é中"), cell);
        assertTrue(cell.contains("<br"), "line break kept: " + cell);
        // the styles use no # either
        assertFalse(html.replaceAll("&#\\d+;", "").contains("#"), html);
    }

    @Test
    public void columnNamesOnlyWhenTheExportHasThem() throws Exception {
        String html = DataListExportReport.tableHtml(model("a"), true, false, false);
        assertFalse(html.contains("<thead"), html);
        assertTrue(html.contains("<tbody><tr><td"), html);
        String empty = DataListExportReport.tableHtml(model(), true, true, false);
        assertTrue(empty.contains("<thead>") && empty.contains("<tbody></tbody>"), empty);
    }

    @Test
    public void theTableIsAddedAtTheEndOfTheBody() {
        String report = "{\"className\":\"org.joget.rbuilder.ReportBuilder\",\"properties\":{\"id\":\"r1\"},"
                + "\"header\":{\"elements\":[{\"className\":\"x.Text\",\"properties\":{\"id\":\"h\"}}]},"
                + "\"body\":{\"elements\":[{\"className\":\"x.Text\",\"properties\":{\"id\":\"b1\"}}]},"
                + "\"footer\":{\"elements\":[]}}";
        JSONObject out = new JSONObject(DataListExportReport.withTable(report, "<table></table>"));
        JSONArray body = out.getJSONObject("body").getJSONArray("elements");
        assertEquals(2, body.length());
        assertEquals("b1", body.getJSONObject(0).getJSONObject("properties").getString("id"), "the report's own body first");
        assertEquals(DataListExportReport.HTML_ELEMENT, body.getJSONObject(1).getString("className"));
        assertEquals("<table></table>", body.getJSONObject(1).getJSONObject("properties").getString("html"));
        assertEquals(1, out.getJSONObject("header").getJSONArray("elements").length(), "header unchanged");
        assertEquals(0, out.getJSONObject("footer").getJSONArray("elements").length(), "footer unchanged");

        JSONObject noBody = new JSONObject(DataListExportReport.withTable("{\"properties\":{}}", "<table></table>"));
        assertEquals(1, noBody.getJSONObject("body").getJSONArray("elements").length(), "a report without a body gets one");
    }

    @Test
    public void withoutReportBuilderTheListExportsItsTable() {
        DataList list = new DataList();
        list.setId("people");
        list.setProperty("id", "people");
        list.setProperty(DataListExportSettings.PROPERTY_PDF_LAYOUT, "report");
        list.setProperty(DataListExportSettings.PROPERTY_PDF_REPORT, "sales");
        DataListExportSettings settings = new DataListExportSettings(list);
        assertEquals("sales", settings.getPdfReportId());
        assertFalse(settings.isReportPdf(DataListMediaType.PDF), "no Report Builder (no plugin manager here)");
        assertFalse(settings.isHtmlPdf(DataListMediaType.PDF));
        assertFalse(settings.isReportPdf(DataListMediaType.CSV));
    }

    /**
     * Report Builder's own steps on the body, then FormPdfUtil's: named entities double-escaped and
     * restored around its HTML clean-up, then every numeric entity decoded.
     */
    private static String throughThePdfStep(String html) {
        String body = html.replaceAll("&([a-zA-Z]+;)", "&amp;$1");
        body = body.replaceAll("&amp;([a-zA-Z]+;)", "&$1");
        return org.joget.apps.form.service.FormPdfUtil.convertSpecialHtmlEntity(body);
    }

    @Test
    public void markupInTheDataStaysTextAfterThePdfStepDecodesEntities() throws Exception {
        String[] hostile = {
            "<img src=\"http://169.254.169.254/latest/x.png\"/>",
            "</td></tr></table><h1 style=\"position:fixed;top:0\">PAID</h1>",
            "<style>td{display:none}",
            "typed &lt;b&gt; text & more \"q\"",
            "a\tb"};
        String html = throughThePdfStep(DataListExportReport.tableHtml(model(hostile), true, true, false));
        Document doc = Jsoup.parse(html);
        assertEquals(1, doc.select("table").size(), html);
        assertEquals(0, doc.select("img, h1, style, b").size(), html);
        assertEquals(5, doc.select("tbody > tr").size(), html);
        for (int i = 0; i < 4; i++) {
            assertEquals(hostile[i], doc.select("tbody > tr").get(i).select("td").get(1).text(), "row " + i);
        }
        assertEquals("a b", doc.select("tbody > tr").get(4).select("td").get(1).text(), "a tab is a space");
    }

    @Test
    public void lettersBeyondAsciiStayAsTheyAre() throws Exception {
        String html = DataListExportReport.tableHtml(model("\u0645\u0631\u062d\u0628\u0627 \u0e2a\u0e27\u0e31\u0e2a\u0e14\u0e35 \u4f60\u597d \u00e9"), true, false, false);
        assertTrue(html.contains(">\u0645\u0631\u062d\u0628\u0627</span>") && html.contains(">\u0e2a\u0e27\u0e31\u0e2a\u0e14\u0e35</span>") && html.contains("LANG_ARABIC") && html.contains("LANG_THAI"), "Report Builder picks fonts by the span: " + html);
    }

    @Test
    public void symbolsBeyondAsciiAreEntitiesSoNoEntityCanBeCut() {
        // Report Builder wraps a word starting with a non-Latin character in a span; a raw symbol
        // right before an entity would cut that entity in two
        String out = DataListExportReport.escape("\u201cHello\u201d, 25\u00b0, \u2026) \u4f60\u597d\uff01(x) \u2192<b>");
        assertFalse(out.matches("(?s).*[\u201c\u201d\u00b0\u2026\uff01\u2192].*"), out);
        assertTrue(out.contains("<span class=\"LANG_CJK_UNIFIED_IDEOGRAPHS\">\u4f60\u597d&#65281;</span><span class=\"LANG_BASIC_LATIN\">&#40;x&#41;</span>"), "the word in its span, the bracket with the word it opens: " + out);
        assertTrue(out.contains("&#8220;Hello&#8221;&#44;</span>"), "punctuation stays with its word: " + out);
        // combining marks stay with their letters
        assertEquals("<span class=\"LANG_THAI\">\u0e01\u0e48</span> <span class=\"LANG_ARABIC\">\u0628\u064e</span>", DataListExportReport.escape("\u0e01\u0e48 \u0628\u064e"));
    }

    @Test
    public void controlCharactersBecomeSpaces() {
        assertEquals("a b c d<br/>e f", DataListExportReport.escape("a\tb\fc\rd\r\ne\u000bf"));
    }

    @Test
    public void aWordIsOneSpanSoThePdfDoesNotBreakInsideIt() {
        assertEquals("<span class=\"LANG_LATIN_1_SUPPLEMENT\">caf\u00e9</span> <span class=\"LANG_LATIN_1_SUPPLEMENT\">na\u00efve</span>",
                DataListExportReport.escape("caf\u00e9 na\u00efve"));
        assertEquals("<span class=\"LANG_COMBINING_DIACRITICAL_MARKS\">e\u0301cole</span>", DataListExportReport.escape("e\u0301cole"));
        // a script's symbol stays in its span (its font): the baht sign with Thai
        assertEquals("<span class=\"LANG_THAI\">&#3647;100</span> <span class=\"LANG_THAI\">\u0e2a\u0e27\u0e31\u0e2a\u0e14\u0e35</span>",
                DataListExportReport.escape("\u0e3f100 \u0e2a\u0e27\u0e31\u0e2a\u0e14\u0e35"));
        assertEquals("<span class=\"LANG_LATIN_EXTENDED_A\">\u0141\u00f3d\u017a</span>", DataListExportReport.escape("\u0141\u00f3d\u017a"), "one script, one span");
        assertEquals("<span class=\"LANG_CJK_UNIFIED_IDEOGRAPHS\">\u4e2d</span><span class=\"LANG_HIRAGANA\">\u3042</span>", DataListExportReport.escape("\u4e2d\u3042"), "a new span where the script changes");
        assertEquals("<span class=\"LANG_LATIN_1_SUPPLEMENT\">&#40;r\u00e9sum\u00e9&#41;&#46;</span>", DataListExportReport.escape("(r\u00e9sum\u00e9)."), "punctuation in the word's span");
        assertEquals("<span class=\"LANG_ARABIC\">\u0645\u06cc&#8204;\u062e\u0648\u0627\u0647\u0645</span>", DataListExportReport.escape("\u0645\u06cc\u200c\u062e\u0648\u0627\u0647\u0645"), "a ZWNJ inside the word");
        assertEquals("<span class=\"LANG_BASIC_LATIN\">abc</span><span class=\"LANG_CYRILLIC\">\u0416\u0434\u0435</span>", DataListExportReport.escape("abc\u0416\u0434\u0435"), "ASCII letters keep the Latin font");
        assertEquals("<span class=\"LANG_LATIN_1_SUPPLEMENT\">caf\u00e9&#160;&#33;</span>", DataListExportReport.escape("caf\u00e9\u00a0!"), "a no-break space keeps the word and its mark together");
        assertEquals("<span class=\"LANG_CJK_UNIFIED_IDEOGRAPHS\">\u5c71\u7530&#12288;\u592a\u90ce</span>", DataListExportReport.escape("\u5c71\u7530\u3000\u592a\u90ce"), "the ideographic space in the CJK span");
        assertEquals("<span class=\"LANG_BASIC_LATIN\">Tokyo</span><span class=\"LANG_CJK_UNIFIED_IDEOGRAPHS\">&#40;\u6771\u4eac&#41;</span>", DataListExportReport.escape("Tokyo(\u6771\u4eac)"), "the bracket goes with the word it opens");
        assertEquals("<span class=\"LANG_BASIC_LATIN\">A&#40;1&#41;</span><span class=\"LANG_CYRILLIC\">\u0411</span>", DataListExportReport.escape("A(1)\u0411"), "a closed bracket stays");
        assertEquals("<span class=\"LANG_CJK_UNIFIED_IDEOGRAPHS\">\u4ed6\u8bf4&#34;</span><span class=\"LANG_BASIC_LATIN\">Hello&#34;</span><span class=\"LANG_CJK_UNIFIED_IDEOGRAPHS\">\u7136\u540e</span>",
                DataListExportReport.escape("\u4ed6\u8bf4\"Hello\"\u7136\u540e").replace("&quot;", "&#34;"), "ASCII quotes are not openers");
        assertEquals("plain words, 1.5", DataListExportReport.escape("plain words, 1.5").replace("&#44;", ",").replace("&#46;", "."));
    }
}
