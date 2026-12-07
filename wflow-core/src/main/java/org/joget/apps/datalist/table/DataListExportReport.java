package org.joget.apps.datalist.table;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import org.joget.apps.app.dao.BuilderDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.BuilderDefinition;
import org.joget.apps.app.model.CustomBuilder;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.app.service.CustomBuilderUtil;
import org.joget.apps.datalist.model.DataListPdfWriter;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.StringUtil;
import org.joget.directory.model.User;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.joget.workflow.util.WorkflowUtil;
import org.json.JSONArray;
import org.json.JSONObject;

import static org.joget.apps.datalist.model.DataListPdfWriter.css;

/**
 * The PDF export of a list made from a Report Builder report: the report's header, body and footer,
 * page size and margins, with the list's table added at the end of the body. Report Builder is a
 * separate plugin; it is reached through the {@link CustomBuilder} API only, so nothing here needs it
 * at build time, and without it (or the report) the list exports its usual table PDF.
 *
 * <p>The report's JSON goes through Report Builder's own hash variable and message processing, and
 * then its PDF steps; the table's text is written so that all of them leave it as text (see
 * {@link #escape(String)}) and its styles use rgb() colours, so a value such as
 * {@code #currentUser.username#}, {@code @@app.label@@} or {@code <b>} is printed as typed.</p>
 */
public final class DataListExportReport {

    /** The object name of the Report Builder custom builder. */
    public static final String BUILDER = "report";
    /** Report Builder's HTML element, used to hold the table. */
    static final String HTML_ELEMENT = "org.joget.rbuilder.lib.HtmlReportElement";
    /** Report Builder's configuration keys (see its ReportBuilder class). */
    static final String CONFIG_PARAMS = "REPORT_PARAMS";
    static final String CONFIG_PREVIEW = "IS_PREVIEW";

    // the table PDF's look; colours as rgb() since a # could start a hash variable
    private static final String TABLE_STYLE = "width:100%;border-collapse:collapse;font-size:9pt;color:" + css(DataListPdfWriter.TEXT) + ";";
    private static final String TH_STYLE = "background-color:" + css(DataListPdfWriter.HEADER_BACKGROUND) + ";color:" + css(DataListPdfWriter.HEADER_TEXT)
            + ";font-weight:bold;text-align:left;padding:6px;border-bottom:1px solid " + css(DataListPdfWriter.HEADER_LINE) + ";vertical-align:bottom;";
    private static final String TD_STYLE = "padding:5px 6px;border-bottom:1px solid " + css(DataListPdfWriter.ROW_LINE) + ";vertical-align:top;";
    private static final String STRIPE_STYLE = "background-color:" + css(DataListPdfWriter.STRIPE) + ";";

    private DataListExportReport() {
    }

    /**
     * @return true when the Report Builder plugin is installed
     */
    public static boolean isAvailable() {
        try {
            return CustomBuilderUtil.hasBuilder(BUILDER);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * @param text any text
     * @return the text as XHTML character data that every later step leaves as text. ASCII
     * punctuation is a numeric entity, so Report Builder's hash variable and {@code @@} message
     * processing of the report JSON sees no {@code #}, {@code .} or {@code @}; but {@code <},
     * {@code >}, {@code &} and {@code "} are named entities, because the PDF step
     * ({@code FormPdfUtil.formatHtml}) turns numeric entities back into characters and leaves these
     * four named ones alone. A token (text between spaces) with anything beyond ASCII is written
     * whole, punctuation included, inside Report Builder's {@code <span class="LANG_<block>">}
     * (its font rules follow it, and its word wrapping, which would cut entities, skips a cell that
     * has one): letters, digits and marks as they are, everything else as entities. A tab, form
     * feed or lone carriage return is a space, a line break {@code <br/>}; characters XML does not
     * allow are dropped.
     */
    static String escape(String text) {
        if (text == null) {
            return "";
        }
        // characters XML does not allow are dropped first (line breaks, tabs and the like stay)
        StringBuilder clean = new StringBuilder(text.length());
        text.codePoints().forEach(c -> {
            if (!isIllegal(c) || c == '\n' || c == '\r' || c == '\t' || c == '\f' || c == 0x0b) {
                clean.appendCodePoint(c);
            }
        });
        text = clean.toString();
        StringBuilder sb = new StringBuilder(text.length() + 16);
        int i = 0;
        while (i < text.length()) {
            int c = text.codePointAt(i);
            if (!isSeparator(c)) {
                // a token: everything up to the next space or line break, written whole
                int end = i;
                while (end < text.length() && !isSeparator(text.codePointAt(end))) {
                    end += Character.charCount(text.codePointAt(end));
                }
                writeToken(sb, text.substring(i, end));
                i = end;
                continue;
            }
            i += Character.charCount(c);
            if (c == '\n') {
                sb.append("<br/>");
            } else if (c == '\r') {
                if (i >= text.length() || text.charAt(i) != '\n') {
                    sb.append(' ');
                }
            } else if (c == ' ' || c == '\t' || c == '\f' || c == 0x0b) {
                sb.append(' ');
            } else {
                // another space (thin, line separator and the like): kept as an entity
                writeSymbol(sb, c);
            }
        }
        return sb.toString();
    }

    /**
     * Writes a token (text between spaces). Only ASCII: letters and digits as they are, the rest as
     * entities. Otherwise the whole token, its punctuation included, goes in Report Builder's
     * {@code <span class="LANG_<block>">} so the PDF breaks no line inside it; a new span starts
     * where the letters change script (ASCII letters count as Latin). A span's class is the block of
     * its first letter beyond ASCII, else of its first other character beyond ASCII, else
     * BASIC_LATIN.
     */
    private static void writeToken(StringBuilder sb, String token) {
        boolean ascii = true;
        for (int k = 0; k < token.length() && ascii; k++) {
            ascii = token.charAt(k) < 128;
        }
        if (ascii) {
            for (int k = 0; k < token.length(); k++) {
                char c = token.charAt(k);
                if (Character.isLetterOrDigit(c)) {
                    sb.append(c);
                } else {
                    writeSymbol(sb, c);
                }
            }
            return;
        }
        int start = 0;
        Character.UnicodeScript script = null;
        // where an opening bracket or quote starts the run of non-letters before the next letter:
        // a new script's span starts there, so the bracket stays with its word
        int opening = -1;
        for (int k = 0; k < token.length(); ) {
            int c = token.codePointAt(k);
            Character.UnicodeScript sc = letterScript(c);
            if (sc != null && script != null && sc != script) {
                int split = opening > start ? opening : k;
                writeSegment(sb, token.substring(start, split));
                start = split;
            }
            if (sc != null) {
                script = sc;
                opening = -1;
            } else {
                // ASCII quotes are left out: they do not say whether they open or close
                int type = Character.getType(c);
                if (type == Character.START_PUNCTUATION || type == Character.INITIAL_QUOTE_PUNCTUATION) {
                    if (opening < 0) {
                        opening = k;
                    }
                } else if (type == Character.END_PUNCTUATION || type == Character.FINAL_QUOTE_PUNCTUATION) {
                    // a bracket closed before the next letter stays where it is
                    opening = -1;
                }
            }
            k += Character.charCount(c);
        }
        writeSegment(sb, token.substring(start));
    }

    private static void writeSegment(StringBuilder sb, String segment) {
        Character.UnicodeBlock block = null;
        Character.UnicodeBlock other = null;
        for (int k = 0; k < segment.length() && block == null; ) {
            int c = segment.codePointAt(k);
            k += Character.charCount(c);
            if (c >= 128) {
                Character.UnicodeBlock b = Character.UnicodeBlock.of(c);
                if (Character.isLetter(c)) {
                    block = b;
                } else if (other == null) {
                    other = b;
                }
            }
        }
        if (block == null) {
            block = other != null ? other : Character.UnicodeBlock.BASIC_LATIN;
        }
        sb.append("<span class=\"LANG_").append(block.toString()).append("\">");
        for (int k = 0; k < segment.length(); ) {
            int c = segment.codePointAt(k);
            k += Character.charCount(c);
            if (Character.isLetterOrDigit(c) || isMark(c)) {
                sb.appendCodePoint(c);
            } else {
                writeSymbol(sb, c);
            }
        }
        sb.append("</span>");
    }

    /** The script of a letter (ASCII letters are Latin), null for anything else. */
    private static Character.UnicodeScript letterScript(int c) {
        if (!Character.isLetter(c)) {
            return null;
        }
        Character.UnicodeScript sc = Character.UnicodeScript.of(c);
        return sc == Character.UnicodeScript.COMMON || sc == Character.UnicodeScript.INHERITED ? null : sc;
    }

    /** Punctuation and symbols: {@code < > & "} as named entities, the rest as numeric ones. */
    private static void writeSymbol(StringBuilder sb, int c) {
        if (c == '<') {
            sb.append("&lt;");
        } else if (c == '>') {
            sb.append("&gt;");
        } else if (c == '&') {
            sb.append("&amp;");
        } else if (c == '"') {
            sb.append("&quot;");
        } else {
            sb.append("&#").append(c).append(';');
        }
    }

    /**
     * Ends a token: a space, a line break or another control character. No-break spaces and the
     * ideographic space stay in the token (written as entities inside its span), so the PDF does not
     * break there and draws the ideographic space in the span's font.
     */
    private static boolean isSeparator(int c) {
        if (c == 0xa0 || c == 0x2007 || c == 0x202f || c == 0x3000) {
            return false;
        }
        return c == ' ' || c < 0x20 || c == 0x7f || Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    /** Not allowed in XML (control characters other than line breaks and tabs are left out too). */
    private static boolean isIllegal(int c) {
        return c < 0x20 || (c >= 0x7f && c < 0xa0) || c == 0xfffe || c == 0xffff || (c >= 0xd800 && c <= 0xdfff);
    }

    private static boolean isMark(int c) {
        int type = Character.getType(c);
        return type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK || type == Character.ENCLOSING_MARK;
    }

    /**
     * The table of the export (the same rows and columns as the table PDF) as XHTML, styled like the
     * table PDF, with its column names in a {@code thead} so they repeat on every page.
     * @param model the export model, rows read
     * @param full every row (true) or the current page
     * @param header include the column names
     * @param decorated read the values through the list's formatters
     */
    public static String tableHtml(DataListTableModel model, boolean full, boolean header, boolean decorated) throws DataListLookupException {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("<table class=\"datalist-export-table\" style=\"").append(TABLE_STYLE).append("\">");
        List<DataListTableColumn> columns = model.getHeaderCellList();
        if (header) {
            sb.append("<thead><tr>");
            for (DataListTableColumn column : columns) {
                sb.append("<th style=\"").append(TH_STYLE).append("\">").append(escape(column.getExportTitle())).append("</th>");
            }
            sb.append("</tr></thead>");
        }
        sb.append("<tbody>");
        List<?> rows = model.getRows(full);
        if (rows != null) {
            for (int r = 0; r < rows.size(); r++) {
                Object row = rows.get(r);
                model.initRow(row, r);
                sb.append("<tr").append(r % 2 == 1 ? " style=\"" + STRIPE_STYLE + "\"" : "").append(">");
                for (DataListTableColumn column : columns) {
                    Object value = model.getValue(row, column, decorated);
                    sb.append("<td style=\"").append(TD_STYLE).append("\">").append(escape(value != null ? value.toString() : "")).append("</td>");
                }
                sb.append("</tr>");
            }
        }
        sb.append("</tbody></table>");
        return sb.toString();
    }

    /**
     * @param reportJson the report's definition
     * @param tableHtml the table, from {@link #tableHtml}
     * @return the definition with an HTML element holding the table added at the end of its body
     */
    static String withTable(String reportJson, String tableHtml) {
        JSONObject report = new JSONObject(reportJson);
        JSONObject body = report.optJSONObject("body");
        if (body == null) {
            body = new JSONObject();
            report.put("body", body);
        }
        JSONArray elements = body.optJSONArray("elements");
        if (elements == null) {
            elements = new JSONArray();
            body.put("elements", elements);
        }
        JSONObject properties = new JSONObject();
        properties.put("id", "datalist_export_table");
        properties.put("selectorClass", "datalist-export-table-wrapper");
        properties.put("html", tableHtml);
        JSONObject element = new JSONObject();
        element.put("className", HTML_ELEMENT);
        element.put("properties", properties);
        elements.put(element);
        return report.toString();
    }

    /**
     * @param reportId a report of the current app
     * @return its definition, or null when Report Builder is not installed or the app has no such report
     */
    public static BuilderDefinition getReport(String reportId) {
        if (reportId == null || reportId.isEmpty() || !isAvailable()) {
            return null;
        }
        AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        if (appDef == null) {
            return null;
        }
        BuilderDefinitionDao dao = (BuilderDefinitionDao) AppUtil.getApplicationContext().getBean("builderDefinitionDao");
        BuilderDefinition def = dao.loadById(reportId, appDef);
        if (def == null || !BUILDER.equals(def.getType()) || def.getJson() == null) {
            return null;
        }
        return def;
    }

    /**
     * @param report from {@link #getReport(String)}
     * @return true when the current user passes the report's permission, as Report Builder checks it
     * (the first permission rule passed, else the report's permission, none = everyone)
     */
    public static boolean isPermitted(BuilderDefinition report) {
        try {
            // as Report Builder reads it: hash variables and app messages replaced first
            String json = AppUtil.processHashVariable(report.getJson(), null, StringUtil.TYPE_JSON, null);
            json = AppUtil.replaceAppMessages(json, StringUtil.TYPE_JSON);
            JSONObject prop = new JSONObject(json).optJSONObject("properties");
            if (prop == null) {
                return true;
            }
            HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
            Map params = request != null ? request.getParameterMap() : new HashMap();
            WorkflowUserManager wum = (WorkflowUserManager) AppUtil.getApplicationContext().getBean("workflowUserManager");
            User user = wum.getCurrentUser();
            JSONArray rules = prop.optJSONArray("permission_rules");
            if (rules != null) {
                for (int i = 0; i < rules.length(); i++) {
                    JSONObject rule = rules.optJSONObject(i);
                    JSONObject permission = rule != null ? rule.optJSONObject("permission") : null;
                    if (permission != null && CustomBuilderUtil.getPermisionResult(permission.toString(), params, user)) {
                        return true;
                    }
                }
            }
            JSONObject permission = prop.optJSONObject("permission");
            return permission == null || CustomBuilderUtil.getPermisionResult(permission.toString(), params, user);
        } catch (Exception e) {
            LogUtil.error(DataListExportReport.class.getName(), e, "Permission of report " + report.getId() + " could not be checked");
            return false;
        }
    }

    /**
     * Makes the PDF of a report with the table added at the end of its body. The report's own
     * permission rules apply to the current user, as when the report is opened directly.
     * @param report from {@link #getReport(String)}
     * @param tableHtml from {@link #tableHtml}
     * @param preview the List Builder's preview (the report is shown as in Report Builder's preview)
     * @return the PDF, or null when Report Builder could not make it
     */
    public static byte[] render(BuilderDefinition report, String tableHtml, boolean preview) {
        CustomBuilder builder = CustomBuilderUtil.getBuilder(BUILDER);
        if (builder == null || report == null) {
            return null;
        }
        Map<String, Object> config = new HashMap<String, Object>();
        config.put(CONFIG_PARAMS, new HashMap<String, String>());
        if (preview) {
            config.put(CONFIG_PREVIEW, true);
        }
        try {
            Object result = builder.getBuilderResult(withTable(report.getJson(), tableHtml), config);
            return result instanceof byte[] && ((byte[]) result).length > 0 ? (byte[]) result : null;
        } catch (Exception e) {
            LogUtil.error(DataListExportReport.class.getName(), e, "Report " + report.getId() + " could not be made into a PDF");
            return null;
        }
    }
}
