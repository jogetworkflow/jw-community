package org.joget.apps.datalist.table;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.commons.lang.StringUtils;
import org.joget.apps.app.service.AppUtil;
import jakarta.servlet.http.HttpServletRequest;
import org.joget.apps.app.model.BuilderDefinition;
import org.joget.apps.datalist.model.DataList;
import org.joget.apps.datalist.service.JsonUtil;
import org.joget.apps.userview.model.Permission;
import org.joget.commons.util.LogUtil;
import org.joget.directory.model.User;
import org.joget.plugin.base.PluginManager;
import org.joget.plugin.property.service.PropertyUtil;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.joget.workflow.util.WorkflowUtil;

/**
 * The export settings of one datalist (List Builder, Properties, Export). A list without these
 * settings exports as before: every format enabled in the table properties, for everyone who
 * can see the list.
 *
 * Datalist properties read:
 * <ul>
 * <li>{@code exportDisabled} "true": no export links and export requests are refused</li>
 * <li>{@code exportFormats} formats offered, separated by ";" (csv, excel, xml, pdf); empty for all</li>
 * <li>{@code exportPermission} permission plugin ({className, properties}) a user must pass to export</li>
 * <li>{@code exportAuditTrail} "true": every export, and every refused export, is recorded in the audit trail</li>
 * <li>{@code exportFileName} file name without extension; empty for "export"</li>
 * <li>{@code exportNoHeader} "true": no header row</li>
 * <li>{@code exportCsvBom} "true": the CSV file starts with a UTF-8 byte order mark, so Excel reads it as UTF-8</li>
 * <li>{@code exportCsvDelimiter} CSV cell delimiter: empty for ",", ";" or "tab"</li>
 * <li>{@code exportVisibleColumnsOnly} "true" (with {@code showhidecolumns}): columns the user hid are not exported</li>
 * <li>{@code exportMaxRows} the most rows one export may have; empty for no limit</li>
 * <li>{@code exportSelectedRows} "true": when rows are ticked, only those rows are exported</li>
 * <li>{@code exportDeniedMessage} message shown when an export is refused; empty for the default</li>
 * <li>{@code exportHeaderText} / {@code exportFooterText} HTML (or plain text) written before /
 * after the table, hash variables allowed; empty for none</li>
 * <li>{@code exportRepeatHeader} "true": a PDF repeats the header on every page</li>
 * <li>{@code exportFooterAtEnd} "true": a PDF has the footer once after the table, not on every page</li>
 * <li>{@code exportHeaderFooterFormats} formats that get the header and footer text, separated by ";";
 * empty for all</li>
 * <li>{@code exportConfirm} "true": the user confirms each export in a dialog first</li>
 * <li>{@code exportConfirmMessage} text shown in that dialog, hash variables allowed</li>
 * <li>{@code exportUserFileName} "true": the dialog lets the user change the file name</li>
 * <li>{@code exportUserOptions} "true": the dialog lets the user leave out the column names and the
 * header and footer text</li>
 * </ul>
 * The file name also takes hash variables. What the user chooses in the dialog can only leave things
 * out of the export, and is used only when the list asks for the dialog.
 */
public class DataListExportSettings {

    public static final String PROPERTY_DISABLED = "exportDisabled";
    public static final String PROPERTY_FORMATS = "exportFormats";
    public static final String PROPERTY_PERMISSION = "exportPermission";
    public static final String PROPERTY_AUDIT_TRAIL = "exportAuditTrail";
    public static final String PROPERTY_FILE_NAME = "exportFileName";
    public static final String PROPERTY_NO_HEADER = "exportNoHeader";
    public static final String PROPERTY_CSV_BOM = "exportCsvBom";
    public static final String PROPERTY_CSV_DELIMITER = "exportCsvDelimiter";
    public static final String PROPERTY_VISIBLE_COLUMNS_ONLY = "exportVisibleColumnsOnly";
    public static final String PROPERTY_MAX_ROWS = "exportMaxRows";
    public static final String PROPERTY_SELECTED_ROWS = "exportSelectedRows";
    public static final String PROPERTY_DENIED_MESSAGE = "exportDeniedMessage";
    public static final String PROPERTY_HEADER_TEXT = "exportHeaderText";
    public static final String PROPERTY_FOOTER_TEXT = "exportFooterText";
    /** PDF only, with the footer on every page: another footer for page 1. */
    public static final String PROPERTY_FIRST_PAGE_FOOTER_TEXT = "exportFirstPageFooterText";
    public static final String PROPERTY_HEADER_FOOTER_FORMATS = "exportHeaderFooterFormats";
    public static final String PROPERTY_REPEAT_HEADER = "exportRepeatHeader";
    public static final String PROPERTY_FOOTER_AT_END = "exportFooterAtEnd";
    public static final String PROPERTY_PDF_LAYOUT = "exportPdfLayout";
    public static final String PROPERTY_PDF_CSS = "exportPdfCss";
    /** With the PDF layout "report": the id of a Report Builder report of the app. */
    public static final String PROPERTY_PDF_REPORT = "exportPdfReport";
    public static final String PROPERTY_CONFIRM = "exportConfirm";
    public static final String PROPERTY_CONFIRM_MESSAGE = "exportConfirmMessage";
    public static final String PROPERTY_USER_FILE_NAME = "exportUserFileName";
    public static final String PROPERTY_USER_OPTIONS = "exportUserOptions";

    /** Request parameter (encoded per list): the file name the user typed in the export dialog. */
    public static final String PARAMETER_USER_FILE_NAME = "efn";
    /** Request parameter (encoded per list): "1" when the user left out the column names. */
    public static final String PARAMETER_USER_NO_HEADER = "enh";
    /** Request parameter (encoded per list): "1" when the user left out the header and footer text. */
    public static final String PARAMETER_USER_NO_HEADER_FOOTER = "enhf";

    /**
     * @param paramName a datalist parameter name (not encoded)
     * @return true for the export dialog's parameters, which belong to one export and are never kept
     * in the session
     */
    public static boolean isExportDialogParameter(String paramName) {
        return isDialogParameter(paramName);
    }

    /**
     * Request attribute (Integer) set by the List Builder's export preview: the export reads only
     * this many rows, and the list's export rules (formats, permission, row limit, audit) are not
     * applied, since only the app's designers reach the preview. Set on the server only.
     */
    public static final String PREVIEW_ROWS_ATTRIBUTE = DataListExportSettings.class.getName() + ".previewRows";

    /** The rows of a List Builder export preview. */
    public static final int PREVIEW_ROWS = 20;

    /**
     * @param request the request, may be null (then the current request)
     * @return the rows of the List Builder export preview, 0 when this is not a preview
     */
    public static int getPreviewRows(HttpServletRequest request) {
        if (request == null) {
            request = WorkflowUtil.getHttpServletRequest();
        }
        Object rows = request != null ? request.getAttribute(PREVIEW_ROWS_ATTRIBUTE) : null;
        return rows instanceof Integer && (Integer) rows > 0 ? (Integer) rows : 0;
    }

    private static boolean isDialogParameter(String paramName) {
        return PARAMETER_USER_FILE_NAME.equals(paramName) || PARAMETER_USER_NO_HEADER.equals(paramName) || PARAMETER_USER_NO_HEADER_FOOTER.equals(paramName);
    }

    private final DataList dataList;
    private Boolean permitted;

    public DataListExportSettings(DataList dataList) {
        this.dataList = dataList;
    }

    /**
     * @return true when the list allows any export at all for the current user
     */
    public boolean isExportAllowed() {
        return !isDisabled() && isPermitted();
    }

    /**
     * @param media export type
     * @param properties table properties (they enable each format)
     * @return true when this format is offered and allowed for the current user
     */
    public boolean isFormatAllowed(DataListMediaType media, DataListTableProperties properties) {
        if (media == null || media == DataListMediaType.HTML || !isExportAllowed()) {
            return false;
        }
        if (properties != null && !properties.getAddExport(media)) {
            return false;
        }
        Set<String> formats = getFormats();
        return formats.isEmpty() || formats.contains(media.getName());
    }

    /**
     * @return true when export is turned off for the list
     */
    public boolean isDisabled() {
        return "true".equalsIgnoreCase(prop(PROPERTY_DISABLED));
    }

    /**
     * @return the formats chosen for the list (csv, excel, xml, pdf), empty when not restricted
     */
    public Set<String> getFormats() {
        return formatSet(prop(PROPERTY_FORMATS));
    }

    /** The formats in a "csv;excel" property value, lower case. */
    private static Set<String> formatSet(String value) {
        Set<String> formats = new HashSet<String>();
        for (String format : StringUtils.split(value, ";,")) {
            if (!format.trim().isEmpty()) {
                formats.add(format.trim().toLowerCase(Locale.ENGLISH));
            }
        }
        return formats;
    }

    /**
     * @return true when no permission is set, or the current user passes it. Evaluated once.
     */
    public boolean isPermitted() {
        if (permitted == null) {
            permitted = evaluatePermission();
        }
        return permitted;
    }

    protected boolean evaluatePermission() {
        Object value = dataList != null ? dataList.getProperty(PROPERTY_PERMISSION) : null;
        if (!(value instanceof Map)) {
            return true;
        }
        Map permissionMap = (Map) value;
        Object className = permissionMap.get("className");
        if (className == null || className.toString().trim().isEmpty()) {
            return true;
        }
        try {
            PluginManager pluginManager = (PluginManager) AppUtil.getApplicationContext().getBean("pluginManager");
            Permission permission = (Permission) pluginManager.getPlugin(className.toString());
            if (permission == null) {
                // a permission that cannot be loaded refuses, as it does for userview menus
                return false;
            }
            Object properties = permissionMap.get("properties");
            if (properties instanceof Map) {
                permission.setProperties((Map) properties);
            } else if (properties != null) {
                permission.setProperties(PropertyUtil.getPropertiesValueFromJson(properties.toString()));
            }
            WorkflowUserManager workflowUserManager = (WorkflowUserManager) AppUtil.getApplicationContext().getBean("workflowUserManager");
            User currentUser = workflowUserManager.getCurrentUser();
            permission.setCurrentUser(currentUser);
            // the request parameters, as the list's own permission gets them (see JsonUtil)
            Map<String, Object> requestParameters = new HashMap<String, Object>();
            HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
            if (request != null) {
                requestParameters.putAll(JsonUtil.convertRequestParamMap(request.getParameterMap()));
            }
            permission.setRequestParameters(requestParameters);
            return permission.isAuthorize();
        } catch (Exception e) {
            LogUtil.error(DataListExportSettings.class.getName(), e, "Unable to check the export permission of datalist " + dataList.getId());
            return false;
        }
    }

    /**
     * @return true when exports of the list are recorded in the audit trail
     */
    public boolean isAuditTrail() {
        return "true".equalsIgnoreCase(prop(PROPERTY_AUDIT_TRAIL));
    }

    /**
     * @param media export type
     * @param properties table properties, for the default file name
     * @return the file name of the export, with the format's extension
     */
    public String getFileName(DataListMediaType media, DataListTableProperties properties) {
        String defaultName = properties != null ? properties.getExportFileName(media) : null;
        String name = getUserFileName();
        if (name.isEmpty()) {
            name = getDesignerFileName();
        }
        if (name.isEmpty()) {
            return defaultName;
        }
        String extension = defaultName != null && defaultName.lastIndexOf('.') > 0 ? defaultName.substring(defaultName.lastIndexOf('.')) : defaultExtension(media);
        if (!extension.isEmpty() && name.toLowerCase(Locale.ENGLISH).endsWith(extension.toLowerCase(Locale.ENGLISH))) {
            return name;
        }
        return name + extension;
    }

    /**
     * @return the file name set on the list, hash variables replaced and cleaned, without the
     * extension; empty when none is set
     */
    public String getDesignerFileName() {
        return cleanFileName(prop(PROPERTY_FILE_NAME));
    }

    /**
     * @return the file name the user typed in the export dialog, cleaned (never hash-processed);
     * empty when the list does not let users name the file or none was typed
     */
    public String getUserFileName() {
        if (!isConfirm() || !isUserFileName() || dataList == null) {
            return "";
        }
        return cleanFileName(dataList.getDataListParamString(PARAMETER_USER_FILE_NAME));
    }

    /**
     * @return true when the user confirms each export in a dialog first
     */
    public boolean isConfirm() {
        return "true".equalsIgnoreCase(prop(PROPERTY_CONFIRM));
    }

    /**
     * @return the dialog's message, hash variables replaced; empty for none
     */
    public String getConfirmMessage() {
        return cleanText(prop(PROPERTY_CONFIRM_MESSAGE));
    }

    /**
     * @return true when the dialog lets the user change the file name
     */
    public boolean isUserFileName() {
        return "true".equalsIgnoreCase(prop(PROPERTY_USER_FILE_NAME));
    }

    /**
     * @return true when the dialog lets the user leave out the column names and the header and footer text
     */
    public boolean isUserOptions() {
        return "true".equalsIgnoreCase(prop(PROPERTY_USER_OPTIONS));
    }

    /**
     * @return true when the list has header or footer text for at least one format
     */
    public boolean isHeaderFooterTextSet() {
        return !prop(PROPERTY_HEADER_TEXT).trim().isEmpty() || !prop(PROPERTY_FOOTER_TEXT).trim().isEmpty()
                || !prop(PROPERTY_FIRST_PAGE_FOOTER_TEXT).trim().isEmpty();
    }

    /**
     * @param media export type
     * @return the header as plain text (for CSV and XML), hash variables replaced; null for none
     */
    public String getHeaderText(DataListMediaType media) {
        return plainText(getHeaderHtml(media));
    }

    /**
     * @param media export type
     * @return the footer as plain text (for CSV and XML), hash variables replaced; null for none
     */
    public String getFooterText(DataListMediaType media) {
        return plainText(getFooterHtml(media));
    }

    /**
     * @param media export type
     * @return the header HTML, sanitised
     * (see {@link DataListExportHtml#sanitize(String)}); null for none
     */
    public String getHeaderHtml(DataListMediaType media) {
        return headerFooterHtml(PROPERTY_HEADER_TEXT, media);
    }

    /**
     * @param media export type
     * @return the footer HTML, like {@link #getHeaderHtml(DataListMediaType)}; null for none
     */
    public String getFooterHtml(DataListMediaType media) {
        return headerFooterHtml(PROPERTY_FOOTER_TEXT, media);
    }

    /**
     * @param media export type
     * @return the footer of page 1 of a PDF whose footer is on every page (the footer is on the
     * other pages), like {@link #getFooterHtml(DataListMediaType)}; null for none, for other
     * formats, and when the footer is once after the table
     */
    public String getFirstPageFooterHtml(DataListMediaType media) {
        return media == DataListMediaType.PDF && isRepeatFooter() ? headerFooterHtml(PROPERTY_FIRST_PAGE_FOOTER_TEXT, media) : null;
    }

    /** The most rows of a PDF that follows the list template (unless the list's limit is lower). */
    public static final int TEMPLATE_PDF_MAX_ROWS = 1000;

    /**
     * @param media export type
     * @return true when this export is a PDF that follows the list template: the list has a template
     * and its PDF layout is set to follow it
     */
    public boolean isTemplatePdf(DataListMediaType media) {
        return media == DataListMediaType.PDF && "template".equals(prop(PROPERTY_PDF_LAYOUT)) && dataList != null && dataList.getTemplate() != null;
    }

    /**
     * @param media export type
     * @return true when this export is a PDF made from a Report Builder report: the PDF layout is set
     * to a report, Report Builder is installed and the app has the report (otherwise the table PDF)
     */
    public boolean isReportPdf(DataListMediaType media) {
        return getPdfReport(media) != null;
    }

    /**
     * @param media export type
     * @return the report the PDF is made from, null when it is not a report PDF
     */
    public BuilderDefinition getPdfReport(DataListMediaType media) {
        if (media != DataListMediaType.PDF || !"report".equals(prop(PROPERTY_PDF_LAYOUT)) || getPdfReportId().isEmpty()) {
            return null;
        }
        if (pdfReport == null) {
            BuilderDefinition report = DataListExportReport.getReport(getPdfReportId());
            pdfReport = report != null ? report : NO_REPORT;
        }
        return pdfReport != NO_REPORT ? pdfReport : null;
    }

    /** The report of the report PDF layout, looked up once per export. */
    private BuilderDefinition pdfReport;
    private static final BuilderDefinition NO_REPORT = new BuilderDefinition();

    /**
     * @return the report of the "report" PDF layout, empty for none
     */
    public String getPdfReportId() {
        return prop(PROPERTY_PDF_REPORT).trim();
    }

    /**
     * @param media export type
     * @return true when the PDF is made in memory from HTML (template or report layout), so the
     * row limit of {@link #getTemplatePdfMaxRows()} applies
     */
    public boolean isHtmlPdf(DataListMediaType media) {
        return isTemplatePdf(media) || isReportPdf(media);
    }

    /**
     * @return the most rows a template PDF may have: the list's Maximum Rows per Export when lower,
     * otherwise {@link #TEMPLATE_PDF_MAX_ROWS}
     */
    public int getTemplatePdfMaxRows() {
        int max = getMaxRows();
        return max > 0 && max < TEMPLATE_PDF_MAX_ROWS ? max : TEMPLATE_PDF_MAX_ROWS;
    }

    /**
     * @return the list's style sheet for the template PDF, cleaned so it loads nothing
     * (see {@link DataListExportHtml#sanitizeCss(String)})
     */
    public String getPdfCss() {
        return DataListExportHtml.sanitizeCss(prop(PROPERTY_PDF_CSS));
    }

    /**
     * @return true when a PDF repeats the header at the top of every page (otherwise it is above the
     * table on the first page)
     */
    public boolean isRepeatHeader() {
        return "true".equalsIgnoreCase(prop(PROPERTY_REPEAT_HEADER));
    }

    /**
     * @return true when a PDF has the footer on every page, above the page number (the default);
     * otherwise it is after the table on the last page
     */
    public boolean isRepeatFooter() {
        return !"true".equalsIgnoreCase(prop(PROPERTY_FOOTER_AT_END));
    }

    /**
     * @param html header or footer HTML from {@link #getHeaderHtml(DataListMediaType)}, may be null
     * @return its text, cleaned and bounded like the plain-text header and footer; null for none
     */
    public static String plainText(String html) {
        if (html == null) {
            return null;
        }
        // no blank lines after the text
        String text = StringUtils.stripEnd(cleanText(DataListExportHtml.toPlainText(html)), "\n\t ");
        return text.trim().isEmpty() ? null : limitText(text);
    }

    private String headerFooterHtml(String property, DataListMediaType media) {
        String raw = prop(property);
        if (raw.trim().isEmpty() || media == null || media == DataListMediaType.HTML) {
            return null;
        }
        Set<String> formats = formatSet(prop(PROPERTY_HEADER_FOOTER_FORMATS));
        if (!formats.isEmpty() && !formats.contains(media.getName())) {
            return null;
        }
        if (userLeftOut(PARAMETER_USER_NO_HEADER_FOOTER)) {
            return null;
        }
        // the list's properties come with their hash variables already replaced, once, by the
        // properties map (each value cleaned of unsafe HTML by the hash variable processing), so
        // they are not replaced again here; sanitize keeps the result to formatting only
        String html = DataListExportHtml.sanitize(DataListExportHtml.toHtml(cleanText(raw)));
        return DataListExportHtml.toBlocks(html).isEmpty() ? null : html;
    }

    /** @return true when the user unticked this option in the export dialog (and the list allows it) */
    private boolean userLeftOut(String dialogParameter) {
        return isUserOptions() && isConfirm() && dataList != null && "1".equals(dataList.getDataListParamString(dialogParameter));
    }

    /** The most lines, and characters per line, of the header or footer text. */
    public static final int MAX_TEXT_LINES = 20;
    public static final int MAX_TEXT_LINE_LENGTH = 1000;

    /**
     * Keeps header or footer text to {@link #MAX_TEXT_LINES} lines of at most
     * {@link #MAX_TEXT_LINE_LENGTH} characters, so a long value (e.g. from a hash variable) cannot
     * fill a PDF page footer or overflow a spreadsheet cell.
     */
    static String limitText(String text) {
        String[] lines = text.split("\n", -1);
        StringBuilder limited = new StringBuilder(Math.min(text.length(), MAX_TEXT_LINES * 80));
        for (int i = 0; i < lines.length && i < MAX_TEXT_LINES; i++) {
            String line = lines[i];
            if (line.codePointCount(0, line.length()) > MAX_TEXT_LINE_LENGTH) {
                line = line.substring(0, line.offsetByCodePoints(0, MAX_TEXT_LINE_LENGTH));
            }
            if (i > 0) {
                limited.append('\n');
            }
            limited.append(line);
        }
        return limited.toString();
    }

    /**
     * Keeps text to printable characters, tabs and line breaks ("\n" only).
     * @param text the text, may be null
     * @return the cleaned text, never null
     */
    public static String cleanText(String text) {
        if (text == null) {
            return "";
        }
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder clean = new StringBuilder(normalized.length());
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            if ((c == '\n' || c == '\t' || !Character.isISOControl(c)) && c != '\uFFFE' && c != '\uFFFF') {
                clean.append(c);
            }
        }
        return clean.toString();
    }

    /**
     * @return the extension of the files the built-in export views write for this format
     */
    static String defaultExtension(DataListMediaType media) {
        if (DataListMediaType.CSV == media) {
            return ".csv";
        } else if (DataListMediaType.EXCEL == media) {
            return ".xlsx";
        } else if (DataListMediaType.XML == media) {
            return ".xml";
        } else if (DataListMediaType.PDF == media) {
            return ".pdf";
        }
        return "";
    }

    /**
     * Keeps a file name to one safe path segment: no path separators, quotes, control characters or
     * leading dots.
     * @param name file name
     * @return the cleaned name, empty when nothing is left
     */
    public static String cleanFileName(String name) {
        if (name == null) {
            return "";
        }
        StringBuilder clean = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT || c == '\uFFFE' || c == '\uFFFF' || "\\/:*?\"<>|;%".indexOf(c) >= 0) {
                clean.append('_');
            } else {
                clean.append(c);
            }
        }
        String result = clean.toString().trim();
        while (result.startsWith(".")) {
            result = result.substring(1);
        }
        if (result.codePointCount(0, result.length()) > 150) {
            // by characters, so a character outside the BMP (e.g. an emoji) is never cut in half
            result = result.substring(0, result.offsetByCodePoints(0, 150)).trim();
        }
        return result;
    }

    /**
     * @param media export type
     * @param properties table properties, for the default
     * @return true when the export has a header row
     */
    public boolean isIncludeHeader(DataListMediaType media, DataListTableProperties properties) {
        if ("true".equalsIgnoreCase(prop(PROPERTY_NO_HEADER))) {
            return false;
        }
        if (userLeftOut(PARAMETER_USER_NO_HEADER)) {
            return false;
        }
        return properties == null || properties.getExportHeader(media);
    }

    /**
     * @return true when the CSV file starts with a UTF-8 byte order mark
     */
    public boolean isCsvBom() {
        return "true".equalsIgnoreCase(prop(PROPERTY_CSV_BOM));
    }

    /**
     * @return the CSV cell delimiter: ",", ";" or a tab
     */
    public String getCsvDelimiter() {
        String delimiter = prop(PROPERTY_CSV_DELIMITER);
        if ("tab".equalsIgnoreCase(delimiter) || "\t".equals(delimiter)) {
            return "\t";
        } else if (";".equals(delimiter)) {
            return ";";
        }
        return ",";
    }

    /**
     * @return true when columns the user hid with Show/Hide Columns are left out of exports
     */
    public boolean isVisibleColumnsOnly() {
        return dataList != null && dataList.isExportVisibleColumnsOnly();
    }

    /**
     * @return the most rows one export may have, or 0 for no limit
     */
    public int getMaxRows() {
        try {
            int max = Integer.parseInt(prop(PROPERTY_MAX_ROWS).trim());
            return max > 0 ? max : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * @return true when ticking rows limits the export to those rows
     */
    public boolean isSelectedRowsOnly() {
        return "true".equalsIgnoreCase(prop(PROPERTY_SELECTED_ROWS));
    }

    /**
     * @return the request parameter holding the ticked rows (the selection checkbox of the list),
     * or null when the list has no binder
     */
    public String getSelectionParameterName() {
        if (dataList == null || dataList.getBinder() == null) {
            return null;
        }
        return dataList.getDataListEncodedParamName(DataList.CHECKBOX_PREFIX + dataList.getBinder().getPrimaryKeyColumnName());
    }

    /**
     * @return the ids of the ticked rows sent with the export, empty when the list does not export
     * ticked rows only or none are ticked
     */
    public Set<String> getSelectedRowIds() {
        Set<String> ids = new LinkedHashSet<String>();
        if (isSelectedRowsOnly() && dataList != null && dataList.getBinder() != null) {
            // read like the list's own actions read the ticked rows
            String[] values = dataList.getSelectedKeys();
            if (values != null) {
                for (String value : values) {
                    if (value != null && !value.isEmpty()) {
                        ids.add(value);
                    }
                }
            }
        }
        return ids;
    }

    /**
     * @return the message shown when an export is refused, or null for the default one
     */
    public String getDeniedMessage() {
        String message = prop(PROPERTY_DENIED_MESSAGE).trim();
        return message.isEmpty() ? null : message;
    }

    private String prop(String name) {
        if (dataList == null) {
            return "";
        }
        String value = dataList.getPropertyString(name);
        return value != null ? value : "";
    }
}
