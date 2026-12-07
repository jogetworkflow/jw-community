package org.joget.apps.datalist.table;

import org.apache.commons.lang.StringEscapeUtils;

import java.io.OutputStream;
import java.io.Writer;
import java.lang.reflect.Array;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.beanutils.BeanUtils;
import org.apache.commons.lang.StringUtils;
import org.apache.commons.lang.math.NumberUtils;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.app.service.AuditTrailManager;
import org.joget.apps.app.model.BuilderDefinition;
import org.joget.apps.datalist.model.DataList;
import org.joget.apps.datalist.model.DataListAction;
import org.joget.apps.datalist.model.DataListCollection;
import org.joget.apps.datalist.model.DataListColumn;
import org.joget.apps.datalist.model.DataListTemplate;
import org.joget.apps.datalist.model.DataListTemplatePdfCss;
import org.joget.apps.datalist.model.DataListPdfWriter;
import org.joget.apps.datalist.service.DataListDecorator;
import org.joget.apps.datalist.service.DataListService;
import org.joget.apps.form.service.FormPdfUtil;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.ResourceBundleUtil;
import org.joget.commons.util.StringUtil;
import org.joget.workflow.util.WorkflowUtil;

import static org.joget.apps.datalist.model.DataListPdfWriter.css;

/**
 * The built-in table layout of a datalist, used when the datalist has no template selected.
 *
 * It writes the table, the paging banner, the page links and the export links with the same markup
 * and css classes datalists have always had, and handles the export of the table. The export
 * content is handed to {@link DataListExportFilter}, which writes it instead of the page.
 *
 * This class has no no-argument constructor on purpose, so the plugin manager's class path scan
 * does not list it as a template users can pick.
 */
public class DataListTableTemplate extends DataListTemplate {

    /** Html of the header of the select-all checkbox column; {0} is the "select all" label. */
    public static final String SELECT_ALL_TITLE = "<label><input class='form-check-input' type='checkbox' title='{0}' onclick='toggleAll(this)' style='float:left;'/><i></i></label>";

    /** The file name of the export being written, for the audit trail. */

    private String exportFileName;

    private boolean exportWrittenToResponse = false;
    private boolean export = false;
    private Throwable rowsError;
    private boolean applyUserHiddenColumns = true;
    private boolean exportingSelectedRows = false;

    public DataListTableTemplate(DataList dataList) {
        setDatalist(dataList);
    }

    @Override
    public String getName() {
        return "DataListTableTemplate";
    }

    @Override
    public String getVersion() {
        return "9.2.0";
    }

    @Override
    public String getDescription() {
        return "";
    }

    @Override
    public String getLabel() {
        return "Table";
    }

    @Override
    public String getClassName() {
        return getClass().getName();
    }

    @Override
    public String getPropertyOptions() {
        return "";
    }

    @Override
    public String getTemplate() {
        return "";
    }

    /**
     * Renders the table of the datalist for the current request.
     * @return the table html, or an empty string when the request is an export of this datalist or there is no current request and response
     */
    @Override
    public String render() {
        DataList dataList = getDatalist();
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        HttpServletResponse response = WorkflowUtil.getHttpServletResponse();
        if (request == null || response == null) {
            return "";
        }
        Collection rows = dataList.getRows();
        String selectAll = ResourceBundleUtil.getMessage("dbuilder.selectAll");
        try {
            return renderTable(request, response, rows, dataList.getSize(), dataList.getPageSize(), dataList.getPrimaryKeyDecorator(), "xrounded_shadowed responsivetable", selectAll);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Error rendering datalist " + dataList.getId(), e);
        }
    }

    /**
     * @return true when {@link #renderTable} wrote an export straight to the response (no export
     * filter on the request); the page must then discard what it has buffered and stop writing
     */
    public boolean isExportWrittenToResponse() {
        return exportWrittenToResponse;
    }

    /**
     * @return true when {@link #renderTable} produced an export of this datalist; the rest of the
     * page must not be rendered (the export replaces it)
     */
    public boolean isExport() {
        return export;
    }

    /**
     * Renders the table of the datalist, or produces its export when the request asks for one.
     * @param request current request
     * @param response current response, used for the export when there is no export filter
     * @param rows the rows of the current page (or every row when exporting), may be null
     * @param size total number of rows
     * @param pageSize rows per page
     * @param decorator formats the cells and writes the checkbox, radio and row action cells
     * @param tableClass css classes of the table
     * @param selectAllLabel title of the select-all checkbox
     * @return the table html; empty when this request is an export of this datalist
     * @throws Exception when the rows cannot be read or the export fails
     */
    public String renderTable(HttpServletRequest request, HttpServletResponse response, Object rows, int size, int pageSize,
            DataListDecorator decorator, String tableClass, String selectAllLabel) throws Exception {
        DataList dataList = getDatalist();
        String uid = dataList.getId();
        DataListParamEncoder encoder = new DataListParamEncoder(uid);
        DataListTableProperties properties = DataListTableProperties.getInstance(request);

        // the link every sort, page and export link starts from: the current page and its parameters
        String encoding = response != null ? response.getCharacterEncoding() : null;
        DataListHref baseHref = DataListHref.fromRequest(request, encoding, request.getRequestURI());
        // the export dialog's choices belong to one export: a page link carrying them must not pass them on
        baseHref.removeParameter(encoder.encodeParameterName(DataListExportSettings.PARAMETER_USER_FILE_NAME));
        baseHref.removeParameter(encoder.encodeParameterName(DataListExportSettings.PARAMETER_USER_NO_HEADER));
        baseHref.removeParameter(encoder.encodeParameterName(DataListExportSettings.PARAMETER_USER_NO_HEADER_FOOTER));
        if (dataList.getBinder() != null) {
            String[] excludedParams = StringUtils.split(dataList.getBinder().getPrimaryKeyColumnName());
            if (excludedParams != null) {
                if (excludedParams.length == 1 && "*".equals(excludedParams[0])) {
                    for (String key : baseHref.getParameterMap().keySet()) {
                        if (!encoder.isParameterEncoded(key)) {
                            baseHref.removeParameter(key);
                        }
                    }
                } else {
                    for (String param : excludedParams) {
                        baseHref.removeParameter(param);
                    }
                }
            }
        }
        baseHref.setFullUrl(response != null ? response.encodeURL("?") : "?");

        Integer pageNumberParameter = getIntParameter(request, encoder.encodeParameterName(DataListTableParameters.PARAMETER_PAGE));
        int pageNumber = (pageNumberParameter == null) ? 1 : pageNumberParameter;

        int sortedColumn = -1;
        String sortColumnName = request.getParameter(encoder.encodeParameterName(DataListTableParameters.PARAMETER_SORT));
        String useName = request.getParameter(encoder.encodeParameterName(DataListTableParameters.PARAMETER_SORTUSINGNAME));
        if (sortColumnName != null && useName == null && NumberUtils.isNumber(sortColumnName)) {
            sortedColumn = Integer.parseInt(sortColumnName);
        }

        DataListSortOrder order = DataListSortOrder.fromCode(getIntParameter(request, encoder.encodeParameterName(DataListTableParameters.PARAMETER_ORDER)));
        boolean ascending = DataListSortOrder.DESCENDING != order;

        DataListMediaType media = DataListMediaType.fromCode(getIntParameter(request, encoder.encodeParameterName(DataListTableParameters.PARAMETER_EXPORTTYPE)));
        if (media == null) {
            media = DataListMediaType.HTML;
        }

        // the rows: the current page as given by the datalist
        List<Object> rowListFull = new ArrayList<Object>();
        Iterator iterator;
        if (rows instanceof List) {
            List list = (List) rows;
            int start = (pageNumber - 1) * pageSize;
            if (start >= list.size()) {
                start = 0;
            }
            int end = pageNumber * pageSize;
            if (end > list.size()) {
                end = list.size();
                if ((end - start) > pageSize) {
                    end = pageSize;
                }
            }
            iterator = list.subList(start, end).iterator();
        } else {
            iterator = toIterator(rows);
        }
        while (iterator.hasNext()) {
            rowListFull.add(iterator.next());
        }
        if (DataListMediaType.HTML != media) {
            Set<String> selectedIds = dataList.getExportSettings().getSelectedRowIds();
            if (!selectedIds.isEmpty() && dataList.getBinder() != null) {
                // the list exports the ticked rows only
                rowListFull = selectRows(rowListFull, dataList.getBinder().getPrimaryKeyColumnName(), selectedIds);
                exportingSelectedRows = true;
            }
        }

        DataListTableModel model = new DataListTableModel(dataList, decorator, media, properties);
        model.setSortedColumnNumber(sortedColumn);
        model.setSortOrderAscending(ascending);
        for (DataListTableColumn column : createColumns(dataList, rows, selectAllLabel)) {
            model.addColumn(column);
        }
        if (model.isEmpty() && !dataList.getUserHiddenColumnIds().isEmpty()) {
            // the user hid every exported column: export the list's columns, never the raw row fields below
            model = new DataListTableModel(dataList, decorator, media, properties);
            model.setSortedColumnNumber(sortedColumn);
            model.setSortOrderAscending(ascending);
            applyUserHiddenColumns = false;
            for (DataListTableColumn column : createColumns(dataList, rows, selectAllLabel)) {
                model.addColumn(column);
            }
        }
        if (model.isEmpty()) {
            addColumnsFromRow(model, rows);
        }

        model.setRowListFull(rowListFull);
        DataListPagination pagination = null;
        List<?> pageList = rowListFull;
        int pageOffset = 0;
        if (pageSize > 0) {
            pagination = new DataListPagination(rowListFull, size, pageSize, properties, true);
            pagination.setCurrentPage(pageNumber);
            pageOffset = pagination.getFirstIndexForCurrentPage();
            pageList = pagination.getListForCurrentPage();
        }
        model.setRowListPage(pageList);
        model.setPageOffset(pageOffset);
        if (decorator != null) {
            decorator.init(dataList, request, media, rows, pageList.size());
        }

        try {
            if (DataListMediaType.HTML != media) {
                export = true;
                if (getExportOutput(request, response).isUsed()) {
                    // the same list is rendered again on this page: its export has already been answered
                    exportWrittenToResponse = true;
                    return "";
                }
                if (rowsError != null) {
                    // the rows could not be read: say so instead of sending an empty file
                    LogUtil.error(DataListTableTemplate.class.getName(), rowsError, "Unable to export datalist " + uid);
                    DataListExportOutput output = getExportOutput(request, response);
                    output.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, ResourceBundleUtil.getMessage("dbuilder.errorGenerating"));
                    exportWrittenToResponse = output.isUsed();
                    return "";
                }
                if (!checkExportAllowed(request, response, properties, media, model.getRows(properties.getExportFullList()).size())) {
                    return "";
                }
                doExport(request, response, model, properties, media);
                auditExport(media, "exported " + model.getRows(properties.getExportFullList()).size() + " rows as " + exportFileName);
                return "";
            }

            return writeTable(model, properties, baseHref, encoder, pagination, pageSize, tableClass, uid);
        } finally {
            // the decorator may outlive the request (it is kept by the datalist), so drop its rows
            if (decorator != null) {
                decorator.finish();
            }
        }
    }

    /**
     * @param rowsError the error raised while reading the rows of the datalist, or null. An export
     * of the datalist then answers with an error instead of an empty file.
     */
    public void setRowsError(Throwable rowsError) {
        this.rowsError = rowsError;
    }

    /**
     * The columns of the default table, in order: selection column (left), datalist columns, row
     * actions, selection column (right).
     */
    protected List<DataListTableColumn> createColumns(DataList dataList, Object rows, String selectAllLabel) {
        List<DataListTableColumn> columns = new ArrayList<DataListTableColumn>();
        String checkboxPosition = dataList.getCheckboxPosition();
        boolean single = "single".equals(dataList.getSelectionType());
        String selectAllTitle = SELECT_ALL_TITLE.replace("{0}", selectAllLabel != null ? selectAllLabel : "");

        if ("left".equals(checkboxPosition) || "both".equals(checkboxPosition)) {
            columns.add(createSelectionColumn(single, selectAllTitle));
        }

        DataListColumn[] dataListColumns = dataList.getColumns();
        if (dataListColumns != null) {
            for (DataListColumn column : dataListColumns) {
                String columnLabel = StringUtil.stripHtmlRelaxed(column.getLabel() != null ? column.getLabel() : "");
                columnLabel = columnLabel != null ? columnLabel.trim() : "";
                String columnHiddenCss = "";
                boolean htmlOnly = false;
                if (column.isHidden()) {
                    columnHiddenCss = " column-hidden";
                    if (!"true".equals(prop(column.getProperties(), "include_export"))) {
                        htmlOnly = true;
                    }
                } else if ("true".equals(prop(column.getProperties(), "exclude_export"))) {
                    htmlOnly = true;
                }
                if (applyUserHiddenColumns && dataList.getUserHiddenColumnIds().contains(prop(column.getProperties(), "id"))) {
                    // hidden by the user with Show/Hide Columns, and the list exports visible columns only
                    htmlOnly = true;
                }
                Map props = column.getProperties();
                String headerClass = "column_header column_" + StringUtils.defaultString(column.getName()) + " " + columnHiddenCss + " " + StringUtils.defaultString(column.getHeaderAlignment())
                        + " header_" + prop(props, "id") + " " + prop(props, "BUILDER_GENERATED_HEADER_CSS") + " " + prop(props, "extraClassIdentifier");
                String cssClass = "column_body  column_" + StringUtils.defaultString(column.getName()) + " " + columnHiddenCss + " " + StringUtils.defaultString(column.getAlignment())
                        + " body_" + prop(props, "id") + " " + prop(props, "BUILDER_GENERATED_CSS") + " " + prop(props, "extraClassIdentifier");
                DataListTableColumn tableColumn = new DataListTableColumn("column(" + StringUtils.defaultString(column.getName()) + ")", columnLabel, column.isSortable(),
                        headerClass, cssClass, StringUtils.defaultString(column.getStyle()), htmlOnly);
                tableColumn.setDataListColumn(column);
                columns.add(tableColumn);
            }
        }

        DataListAction[] rowActions = dataList.getRowActions();
        Object firstRow = null;
        if (rows instanceof List && !((List) rows).isEmpty()) {
            firstRow = ((List) rows).get(0);
        } else if (rows instanceof Collection && !((Collection) rows).isEmpty()) {
            firstRow = ((Collection) rows).iterator().next();
        }
        if (!isEmpty(firstRow) && rowActions != null && rowActions.length > 0 && rowActions[0] != null) {
            String actionTitle = "";
            String firstHeaderCssClass = "";
            String firstBodyCssClass = "";
            for (int i = 0; i < rowActions.length; i++) {
                DataListAction rowAction = rowActions[i];
                Map props = rowAction != null ? rowAction.getProperties() : null;
                String headerTitle = "";
                if (!prop(props, "header_label").isEmpty()) {
                    headerTitle = prop(props, "header_label");
                }
                if (i == 0) {
                    actionTitle = headerTitle;
                    firstHeaderCssClass = "rowaction_header footable-visible header_" + prop(props, "id") + " " + prop(props, "BUILDER_GENERATED_HEADER_CSS");
                    firstBodyCssClass = "rowaction_body row_action_inner body_" + prop(props, "id") + " " + prop(props, "BUILDER_GENERATED_CSS") + " " + prop(props, "extraClassIdentifier");
                } else if (i == rowActions.length - 1) {
                    actionTitle = actionTitle + "</th><th class=\"row_action rowaction_header footable-last-column row_action_last footable-visible header_" + prop(props, "id") + " " + prop(props, "BUILDER_GENERATED_HEADER_CSS") + "\">" + headerTitle;
                } else {
                    actionTitle = actionTitle + "</th><th class=\"row_action rowaction_header footable-visible header_" + prop(props, "id") + " " + prop(props, "BUILDER_GENERATED_HEADER_CSS") + "\">" + headerTitle;
                }
            }
            String rowActionsMode = prop(dataList.getProperties(), "rowActionsMode");
            if ("true".equals(rowActionsMode) || "dropdown".equals(rowActionsMode)) {
                actionTitle = "";
                firstHeaderCssClass = "rowaction_header";
                firstBodyCssClass = "rowaction_body ";
            }
            columns.add(new DataListTableColumn("actions", actionTitle, false, "row_action " + firstHeaderCssClass, "row_action " + firstBodyCssClass, null, true));
        }

        if ("right".equals(checkboxPosition) || "both".equals(checkboxPosition)) {
            columns.add(createSelectionColumn(single, selectAllTitle));
        }
        return columns;
    }

    /**
     * @param rows the rows read for the export
     * @param primaryKey the row property holding the row id
     * @param ids ids of the ticked rows
     * @return the ticked rows, in list order
     */
    protected static List<Object> selectRows(List<Object> rows, String primaryKey, Set<String> ids) {
        List<Object> selected = new ArrayList<Object>();
        for (Object row : rows) {
            Object id = DataListService.evaluateColumnValueFromRow(row, primaryKey);
            if (id != null && ids.contains(id.toString())) {
                selected.add(row);
            }
        }
        return selected;
    }

    /**
     * When no column is written for this output (e.g. every column is excluded from exports), the
     * table shows one column per field of the first row instead, titled by the field name.
     */
    protected void addColumnsFromRow(DataListTableModel model, Object rows) {
        Object first = null;
        if (rows instanceof Collection) {
            Iterator it = ((Collection) rows).iterator();
            if (it.hasNext()) {
                first = it.next();
            }
        } else if (rows != null && rows.getClass().isArray() && Array.getLength(rows) > 0) {
            first = Array.get(rows, 0);
        }
        if (first == null || first instanceof String) {
            return;
        }
        Map rowProperties;
        if (first instanceof Map) {
            rowProperties = (Map) first;
        } else {
            try {
                rowProperties = BeanUtils.describe(first);
            } catch (Exception e) {
                LogUtil.warn(DataListTableTemplate.class.getName(), "Unable to automatically add columns: " + e.getMessage());
                rowProperties = Collections.emptyMap();
            }
        }
        for (Object key : rowProperties.keySet()) {
            String propertyName = (String) key;
            if (!"class".equals(propertyName)) {
                model.addColumn(new DataListTableColumn(propertyName, ResourceBundleUtil.getMessage(null, propertyName), false, null, null, null, false));
            }
        }
    }

    protected DataListTableColumn createSelectionColumn(boolean single, String selectAllTitle) {
        if (single) {
            return new DataListTableColumn("radio", "", false, "select_radio", "select_radio", null, true);
        }
        return new DataListTableColumn("checkbox", selectAllTitle, false, "select_checkbox", "select_checkbox", null, true);
    }

    /**
     * Writes the table, then the paging banner and links, then the export links.
     */
    protected String writeTable(DataListTableModel model, DataListTableProperties properties, DataListHref baseHref, DataListParamEncoder encoder,
            DataListPagination pagination, int pageSize, String tableClass, String uid) throws DataListLookupException {
        StringBuilder out = new StringBuilder();
        List<?> pageRows = model.getRowListPage();

        if (pageRows.isEmpty() && !properties.getEmptyListShowTable()) {
            out.append(StringUtils.defaultString(properties.getEmptyListMessage()));
            return out.toString();
        }

        if (properties.getAddPagingBannerTop()) {
            writeSearchResultAndNavigation(out, baseHref, encoder, pagination, pageSize);
        }

        // table opener
        Set<String> tableClasses = DataListTableColumn.splitClasses(tableClass);
        String cssTable = properties.getCssTable();
        if (StringUtils.isNotBlank(cssTable)) {
            tableClasses.add(cssTable);
        }
        HashMap<String, Object> tableTagAttributes = new HashMap<String, Object>();
        tableTagAttributes.put("class", DataListTableColumn.joinClasses(tableClasses));
        HashMap<String, Object> tableAttributes = (HashMap<String, Object>) tableTagAttributes.clone();
        tableAttributes.put("id", uid);
        out.append("\n<table").append(attributes(tableAttributes)).append(">");

        // header
        if (properties.getShowHeader()) {
            out.append("\n<thead>").append("\n<tr>");
            if (model.isEmpty()) {
                out.append("\n<th>").append("</th>");
            }
            for (DataListTableColumn column : model.getHeaderCellList()) {
                HashMap<String, Object> headerAttributes = new HashMap<String, Object>();
                if (column.getHeaderClass() != null || column.isSortable() || column.isAlreadySorted()) {
                    headerAttributes = (HashMap<String, Object>) headerAttributes.clone();
                    Set<String> classes = DataListTableColumn.splitClasses(column.getHeaderClass());
                    if (column.isSortable()) {
                        addClass(classes, properties.getCssSortable());
                    }
                    if (column.isAlreadySorted()) {
                        addClass(classes, properties.getCssSorted());
                        addClass(classes, properties.getCssOrder(model.isSortOrderAscending()));
                    }
                    if (column.getHeaderClass() != null || !classes.isEmpty()) {
                        headerAttributes.put("class", DataListTableColumn.joinClasses(classes));
                    }
                }
                out.append("\n<th").append(attributes(headerAttributes)).append(">");
                String header = column.getTitle();
                if (column.isSortable()) {
                    header = DataListHref.anchor(getSortingHref(model, column, baseHref, encoder), header);
                }
                out.append(header);
                out.append("</th>");
            }
            out.append("</tr>").append("</thead>");
        }

        // body
        out.append("\n<tbody>");
        DataListDecorator decorator = model.getDecorator();
        // a cell's attributes depend on its column only
        String[] cellAttributes = new String[model.getHeaderCellList().size()];
        for (int c = 0; c < cellAttributes.length; c++) {
            cellAttributes[c] = attributes(cellAttributes(model.getHeaderCellList().get(c)));
        }
        for (int i = 0; i < pageRows.size(); i++) {
            Object row = pageRows.get(i);
            model.initRow(row, i);
            List<String> values = new ArrayList<String>();
            for (DataListTableColumn column : model.getHeaderCellList()) {
                Object value = model.getValue(row, column, true);
                values.add(value != null ? value.toString() : "");
            }
            model.initRow(row, i);

            if (decorator != null) {
                append(out, decorator.startRow());
            }

            Map<String, Object> rowAttributes = new HashMap<String, Object>();
            Set<String> rowClasses = DataListTableColumn.splitClasses(properties.getCssRow(i));
            if (decorator != null) {
                String addStyle = decorator.addRowClass();
                if (StringUtils.isNotBlank(addStyle)) {
                    rowClasses.add(addStyle);
                }
                String id = decorator.addRowId();
                if (StringUtils.isNotBlank(id)) {
                    rowAttributes.put("id", id);
                }
            }
            if (!rowClasses.isEmpty()) {
                rowAttributes.put("class", DataListTableColumn.joinClasses(rowClasses));
            }
            out.append("\n<tr").append(attributes(rowAttributes)).append(">");

            for (int c = 0; c < values.size(); c++) {
                out.append("\n<td").append(cellAttributes[c]).append(">");
                out.append(values.get(c));
                out.append("</td>");
            }
            if (model.isEmpty()) {
                out.append("\n<td>").append(String.valueOf(row)).append("</td>");
            }
            out.append("</tr>");

            if (decorator != null) {
                append(out, decorator.finishRow());
            }
        }
        if (pageRows.isEmpty()) {
            out.append(MessageFormat.format(properties.getEmptyListRowMessage(), new Object[]{model.getNumberOfColumns()}));
        }
        out.append("</tbody>");
        out.append("</table>");

        if (decorator != null) {
            append(out, decorator.finishTable());
        }

        // bottom banner, then export links
        if (properties.getAddPagingBannerBottom()) {
            writeSearchResultAndNavigation(out, baseHref, encoder, pagination, pageSize);
        }
        if (!pageRows.isEmpty() && getDatalist().getExportSettings().isExportAllowed()) {
            out.append(getExportLinks(getDatalist(), properties, baseHref.clone(), encoder));
        }

        return out.toString();
    }

    protected DataListHref getSortingHref(DataListTableModel model, DataListTableColumn column, DataListHref baseHref, DataListParamEncoder encoder) {
        DataListHref href = baseHref.clone();
        href.addParameter(encoder.encodeParameterName(DataListTableParameters.PARAMETER_SORT), column.getColumnNumber());
        boolean nowOrderAscending = !(column.isAlreadySorted() && model.isSortOrderAscending());
        int sortOrderParam = nowOrderAscending ? DataListSortOrder.ASCENDING.getCode() : DataListSortOrder.DESCENDING.getCode();
        href.addParameter(encoder.encodeParameterName(DataListTableParameters.PARAMETER_ORDER), sortOrderParam);
        href.addParameter(encoder.encodeParameterName(DataListTableParameters.PARAMETER_PAGE), 1);
        return href;
    }

    protected void writeSearchResultAndNavigation(StringBuilder out, DataListHref baseHref, DataListParamEncoder encoder, DataListPagination pagination, int pageSize) {
        if (pageSize != 0 && pagination != null) {
            DataListHref navigationHref = baseHref.clone();
            out.append(pagination.getSearchResultsSummary());
            out.append(pagination.getPageNavigationBar(navigationHref, encoder.encodeParameterName(DataListTableParameters.PARAMETER_PAGE)));
        }
    }

    /**
     * @param dataList the datalist, whose export settings choose the formats offered; null for every
     * format enabled in the properties
     * @param properties table properties
     * @param exportHref link to the current page; the export parameters are added to it
     * @param encoder parameter encoder of the datalist
     * @return the export links banner
     */
    public static String getExportLinks(DataList dataList, DataListTableProperties properties, DataListHref exportHref, DataListParamEncoder encoder) {
        DataListExportSettings settings = dataList != null ? dataList.getExportSettings() : null;
        StringBuilder buffer = new StringBuilder(200);
        for (DataListMediaType type : DataListMediaType.ALL) {
            if (settings != null ? settings.isFormatAllowed(type, properties) : properties.getAddExport(type)) {
                if (buffer.length() > 0) {
                    buffer.append(properties.getExportBannerSeparator());
                }
                exportHref.addParameter(encoder.encodeParameterName(DataListTableParameters.PARAMETER_EXPORTTYPE), type.getCode());
                exportHref.addParameter(DataListTableParameters.PARAMETER_EXPORTING, "1");
                buffer.append(DataListHref.anchor(exportHref, properties.getExportLabel(type)));
            }
        }
        return MessageFormat.format(properties.getExportBanner(), new Object[]{buffer.toString()});
    }

    /**
     * Writes the export. It is streamed through the export filter's {@link DataListExportOutput}
     * when the filter is mapped, otherwise straight to the response.
     */
    protected void doExport(HttpServletRequest request, HttpServletResponse response, DataListTableModel model,
            DataListTableProperties properties, DataListMediaType media) throws Exception {
        DataListExportSettings settings = getDatalist().getExportSettings();
        boolean exportFullList = properties.getExportFullList();
        boolean exportHeader = settings.isIncludeHeader(media, properties);
        boolean exportDecorated = properties.getExportDecorated();

        DataListExportOutput output = getExportOutput(request, response);
        try {
            if (settings.isReportPdf(media) && exportReportPdf(output, model, settings, properties, exportFullList, exportHeader, exportDecorated)) {
                return;
            }
            if (settings.isTemplatePdf(media)) {
                exportTemplatePdf(output, model, settings, properties, exportFullList);
                return;
            }
            DataListExportView exportView = createExportView(properties, media);
            exportView.setParameters(model, exportFullList, exportHeader, exportDecorated);
            String headerHtml = settings.getHeaderHtml(media);
            String footerHtml = settings.getFooterHtml(media);
            if (headerHtml != null || footerHtml != null || settings.getFirstPageFooterHtml(media) != null) {
                exportView.setHeaderFooterHtml(headerHtml, footerHtml, settings);
            }
            String filename = settings.getFileName(media, properties);
            exportFileName = filename;
            String mimeType = exportView.getMimeType();
            if (exportView instanceof DataListTextExportView) {
                Writer writer = output.openWriter(mimeType, filename);
                if (DataListMediaType.CSV == media && settings.isCsvBom()) {
                    // lets Excel read the file as UTF-8
                    writer.write('\uFEFF');
                }
                ((DataListTextExportView) exportView).doExport(writer);
                writer.flush();
            } else if (exportView instanceof DataListBinaryExportView) {
                OutputStream stream = output.openStream(mimeType, filename);
                ((DataListBinaryExportView) exportView).doExport(stream);
                stream.flush();
            } else {
                throw new IllegalStateException("Export view " + exportView.getClass().getName() + " must implement DataListTextExportView or DataListBinaryExportView");
            }
        } catch (Exception | Error e) {
            if (output.isUsed()) {
                output.failed(e);
            } else {
                // failed before the file was started (e.g. the export view): answer with an error, not the page
                try {
                    output.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, ResourceBundleUtil.getMessage("dbuilder.errorGenerating"));
                } catch (Exception ignored) {
                    // the error is thrown below
                }
            }
            throw e;
        } finally {
            exportWrittenToResponse = output.isUsed();
        }
    }

    /**
     * The PDF made from a Report Builder report: the report with the export's table (the same rows
     * and columns as the table PDF) added at the end of its body. The report supplies the page size,
     * margins, header and footer; the list's export header and footer are not added.
     * @return false when the report cannot be used (not found, or Report Builder could not make the
     * PDF): nothing has been written and the list exports its table PDF
     */
    protected boolean exportReportPdf(DataListExportOutput output, DataListTableModel model, DataListExportSettings settings,
            DataListTableProperties properties, boolean exportFullList, boolean exportHeader, boolean exportDecorated) throws Exception {
        DataList dataList = getDatalist();
        BuilderDefinition report = settings.getPdfReport(DataListMediaType.PDF);
        if (report == null) {
            LogUtil.warn(DataListTableTemplate.class.getName(), "Report " + settings.getPdfReportId() + " of datalist " + dataList.getId()
                    + " not found or Report Builder not installed: the table PDF is exported");
            return false;
        }
        String table = DataListExportReport.tableHtml(model, exportFullList, exportHeader, exportDecorated);
        byte[] pdf = DataListExportReport.render(report, table, DataListExportSettings.getPreviewRows(null) > 0);
        if (pdf == null) {
            LogUtil.warn(DataListTableTemplate.class.getName(), "Report " + report.getId() + " of datalist " + dataList.getId()
                    + " gave no PDF: the table PDF is exported");
            return false;
        }
        writePdf(output, settings, properties, pdf);
        return true;
    }

    /**
     * The PDF that follows the list template: the template's HTML for the exported rows (ticked rows
     * only when the list exports those), sanitised like the header and footer, made into a PDF with
     * the header, footer and the list's PDF style sheet (see FormPdfUtil). The rows were checked
     * against the template PDF's row limit before they were read.
     */
    protected void exportTemplatePdf(DataListExportOutput output, DataListTableModel model, DataListExportSettings settings,
            DataListTableProperties properties, boolean exportFullList) throws Exception {
        DataList dataList = getDatalist();
        DataListTemplate template = dataList.getTemplate();
        DataListCollection rows = new DataListCollection();
        rows.addAll(model.getRows(exportFullList));
        dataList.setRows(rows);
        Map<String, DataListColumn[]> columns = new HashMap<String, DataListColumn[]>();
        Map<String, DataListAction[]> actions = new HashMap<String, DataListAction[]>();
        String html;
        try {
            // the same columns as the table export, and no row actions
            for (String key : dataList.getColumnPlaceholderKeys()) {
                DataListColumn[] all = dataList.getColumnPlaceholder(key);
                columns.put(key, all);
                if (all != null) {
                    List<DataListColumn> exported = new ArrayList<DataListColumn>();
                    for (DataListColumn column : all) {
                        if (isExportedColumn(dataList, column)) {
                            exported.add(column);
                        }
                    }
                    dataList.setColumnPlaceholder(key, exported.toArray(new DataListColumn[0]));
                }
            }
            for (String key : dataList.getRowActionPlaceholderKeys()) {
                actions.put(key, dataList.getRowActionPlaceholder(key));
                dataList.setRowActionPlaceholder(key, new DataListAction[0]);
            }
            html = DataListExportHtml.sanitize(template.renderForExport(), DataListExportHtml.MAX_BODY_LENGTH);
            // the list's container, which the styles set in the List Builder are scoped to
            html = "<div class=\"dataList\" id=\"dataList_" + StringEscapeUtils.escapeHtml(dataList.getId()) + "\">" + html + "</div>";
        } finally {
            for (Map.Entry<String, DataListColumn[]> e : columns.entrySet()) {
                dataList.setColumnPlaceholder(e.getKey(), e.getValue());
            }
            for (Map.Entry<String, DataListAction[]> e : actions.entrySet()) {
                dataList.setRowActionPlaceholder(e.getKey(), e.getValue());
            }
        }
        // the template's own styles are cleaned here; the list's style sheet already is
        String templateCss = templatePdfCss(template);
        String builderCss = "";
        Map<String, String> styles = template.getStyles();
        if (styles != null && styles.get("STYLE") != null) {
            builderCss = styles.get("STYLE");
        }
        // images are read here (data URIs and public app resources) and embedded; the PDF renderer
        // gets nothing it could fetch over the network
        // header and footers first, so a body full of images cannot spend their share of the limits
        DataListExportImages images = new DataListExportImages();
        String headerHtml = images.inline(settings.getHeaderHtml(DataListMediaType.PDF));
        String footerHtml = images.inline(settings.getFooterHtml(DataListMediaType.PDF));
        String firstPageFooter = images.inline(settings.getFirstPageFooterHtml(DataListMediaType.PDF));
        html = images.inline(html);
        String header = headerHtml != null ? headerHtml : "";
        // a sans-serif font for Latin text (the form PDF's default is Times), the same fonts for the rest
        builderCss = "\n*{font-family:" + FormPdfUtil.getFontFamily("Helvetica") + ";}\n" + builderCss;
        String footer = footerHtml != null ? footerHtml : "";
        // the footer of page 1, when it differs: a running element placed by @page :first
        String pageCss = "";
        if (firstPageFooter != null) {
            html = "<div class=\"footer_first\">" + firstPageFooter + "</div>" + html;
            pageCss = FIRST_PAGE_FOOTER_CSS;
        }
        // the style sheets in order: base, template's PDF styles, builder styles, then the list's
        // own (already cleaned)
        byte[] pdf = templatePdf(html, header, footer, TEMPLATE_PDF_CSS + templateCss + builderCss, pageCss, settings);
        if (pdf == null && !templateCss.isEmpty()) {
            // the template's own PDF styles may be what the renderer cannot take: once more without them
            LogUtil.warn(DataListTableTemplate.class.getName(), "PDF of datalist " + dataList.getId() + " made without the PDF styles of template " + template.getClassName());
            pdf = templatePdf(html, header, footer, TEMPLATE_PDF_CSS + builderCss, pageCss, settings);
        }
        if (pdf == null) {
            throw new IllegalStateException("Unable to make the PDF of datalist " + dataList.getId() + " from its template");
        }
        writePdf(output, settings, properties, pdf);
    }

    /**
     * @param css style sheets to clean
     * @param pageCss Joget's own page rules (the first-page footer), added as they are
     */
    private static byte[] templatePdf(String html, String header, String footer, String css, String pageCss, DataListExportSettings settings) {
        return FormPdfUtil.createPdf(html, header, footer, DataListExportHtml.sanitizeCss(css) + "\n" + pageCss + "\n" + settings.getPdfCss(),
                false, settings.isRepeatHeader(), settings.isRepeatFooter(), false);
    }

    /** Sends a PDF made in memory as the export file. */
    private void writePdf(DataListExportOutput output, DataListExportSettings settings, DataListTableProperties properties, byte[] pdf) throws Exception {
        exportFileName = settings.getFileName(DataListMediaType.PDF, properties);
        OutputStream stream = output.openStream("application/pdf", exportFileName);
        stream.write(pdf);
        stream.flush();
    }

    /**
     * @return true when the table export would export the column: a hidden column only with
     * "include in export", a shown one unless "exclude from export", and not a column the user hid
     * when the list exports visible columns only
     */
    static boolean isExportedColumn(DataList dataList, DataListColumn column) {
        if (column.isHidden() ? !"true".equals(column.getPropertyString("include_export")) : "true".equals(column.getPropertyString("exclude_export"))) {
            return false;
        }
        return !(dataList.isExportVisibleColumnsOnly() && dataList.getUserHiddenColumnIds().contains(column.getPropertyString("id")));
    }

    /**
     * @return the template's own PDF style sheet ({@link DataListTemplatePdfCss}), or empty when it
     * has none or fails (the PDF is then made with the base styles)
     */
    static String templatePdfCss(DataListTemplate template) {
        if (!(template instanceof DataListTemplatePdfCss)) {
            return "";
        }
        try {
            String css = ((DataListTemplatePdfCss) template).getPdfCss();
            return css != null ? "\n" + css + "\n" : "";
        } catch (Exception e) {
            LogUtil.error(DataListTableTemplate.class.getName(), e, "PDF styles of template " + template.getClassName() + " not used");
            return "";
        }
    }

    /** Places the first-page footer on page 1, where it replaces the footer of the other pages. */
    static final String FIRST_PAGE_FOOTER_CSS = "div.footer_first{display:block;position:running(footerfirst);} "
            + "@page :first{@bottom-center{content:element(footerfirst);}}";

    /** Base styles of the template PDF; the list's PDF style sheet comes after them. */
    static final String TEMPLATE_PDF_CSS = "body{color:" + css(DataListPdfWriter.TEXT) + ";line-height:1.4;} "
            + "h1,h2,h3,h4,h5,h6{color:" + css(DataListPdfWriter.HEADER_TEXT) + ";margin:0 0 6px 0;} a{color:#2563eb;text-decoration:none;} "
            + "img{max-width:100%;} table{width:100%;border-collapse:collapse;} "
            + "th{background:" + css(DataListPdfWriter.HEADER_BACKGROUND) + ";color:" + css(DataListPdfWriter.HEADER_TEXT) + ";font-weight:bold;padding:6px;border-bottom:1px solid " + css(DataListPdfWriter.HEADER_LINE) + ";} "
            + "td{padding:5px 6px;border-bottom:0.5px solid " + css(DataListPdfWriter.ROW_LINE) + ";vertical-align:top;} "
            + ".header,.footer{width:100%;} @page{size:A4;margin:15mm;}";

    /**
     * Checks the export against the list's export settings. A refused export is answered with an
     * error page (403 when the format is not offered or the user may not export, 413 when the list
     * has more rows than the limit) and recorded in the audit trail when the list asks for it.
     * The formats enabled in the table properties only choose the links shown; as before, they
     * do not refuse an export asked for directly.
     * @param loadedRows the rows read for the export, checked against the limit with the list's count
     * (only these rows when the export is of the ticked rows)
     * @return true when the export may be produced
     */
    protected boolean checkExportAllowed(HttpServletRequest request, HttpServletResponse response,
            DataListTableProperties properties, DataListMediaType media, int loadedRows) throws Exception {
        if (DataListExportSettings.getPreviewRows(request) > 0) {
            // the List Builder's export preview: designers only, the list's export rules do not apply
            return true;
        }
        DataList dataList = getDatalist();
        DataListExportSettings settings = dataList.getExportSettings();
        int status = 0;
        String message = null;
        String reason = null;
        // ticked rows: their number (the rows are not read when there are too many of them)
        int rowCount = exportingSelectedRows ? Math.max(loadedRows, settings.getSelectedRowIds().size()) : Math.max(dataList.getSize(), loadedRows);
        if (!settings.isFormatAllowed(media, null)) {
            status = HttpServletResponse.SC_FORBIDDEN;
            message = deniedMessage(settings);
            reason = settings.isPermitted() ? "format not allowed" : "user not permitted";
        } else if (settings.getMaxRows() > 0 && rowCount > settings.getMaxRows()) {
            status = 413;
            message = exportingSelectedRows
                    ? ResourceBundleUtil.getMessage("dbuilder.export.tooManyTickedRows", new Object[]{rowCount, settings.getMaxRows()},
                            "You ticked {0} rows, more than the {1} rows an export may have. Tick fewer rows and export again.")
                    : ResourceBundleUtil.getMessage("dbuilder.export.tooManyRows", new Object[]{rowCount, settings.getMaxRows()},
                            "This list has {0} rows, more than the {1} rows an export may have. Filter the list and export again.");
            reason = rowCount + " rows, limit " + settings.getMaxRows();
        } else if (settings.isReportPdf(media) && !DataListExportReport.isPermitted(settings.getPdfReport(media))) {
            // the report's own permission, checked here so a denied user gets a refusal, not a blank PDF
            status = HttpServletResponse.SC_FORBIDDEN;
            message = deniedMessage(settings);
            reason = "report permission";
        } else if (settings.isReportPdf(media) && rowCount > settings.getTemplatePdfMaxRows()) {
            status = 413;
            message = ResourceBundleUtil.getMessage("dbuilder.export.tooManyRowsForReport", new Object[]{rowCount, settings.getTemplatePdfMaxRows()},
                    "This list has {0} rows, more than the {1} rows a PDF made from a report may have. Filter the list and export again.");
            reason = rowCount + " rows, report PDF limit " + settings.getTemplatePdfMaxRows();
        } else if (settings.isTemplatePdf(media) && rowCount > settings.getTemplatePdfMaxRows()) {
            status = 413;
            message = ResourceBundleUtil.getMessage("dbuilder.export.tooManyRowsForTemplate", new Object[]{rowCount, settings.getTemplatePdfMaxRows()},
                    "This list has {0} rows, more than the {1} rows a PDF that follows the list template may have. Filter the list and export again.");
            reason = rowCount + " rows, template PDF limit " + settings.getTemplatePdfMaxRows();
        }
        if (status == 0) {
            return true;
        }
        auditExport(media, "refused: " + reason);
        DataListExportOutput output = getExportOutput(request, response);
        output.sendError(status, message);
        exportWrittenToResponse = output.isUsed();
        return false;
    }

    /** The list's message for a refused export, or the default one. */
    private static String deniedMessage(DataListExportSettings settings) {
        return settings.getDeniedMessage() != null ? settings.getDeniedMessage()
                : ResourceBundleUtil.getMessage("dbuilder.export.notAllowed", "You are not allowed to export this list.");
    }

    /**
     * Records an export of the list in the audit trail, when the list asks for it.
     */
    protected void auditExport(DataListMediaType media, String result) {
        DataList dataList = getDatalist();
        if (!dataList.getExportSettings().isAuditTrail() || DataListExportSettings.getPreviewRows(null) > 0) {
            return;
        }
        try {
            AppDefinition appDef = AppUtil.getCurrentAppDefinition();
            String app = appDef != null ? appDef.getAppId() + " version " + appDef.getVersion() + ", " : "";
            AuditTrailManager auditTrailManager = (AuditTrailManager) AppUtil.getApplicationContext().getBean("auditTrailManager");
            auditTrailManager.addAuditTrail(DataListTableTemplate.class.getName(), "export",
                    "Datalist export by " + WorkflowUtil.getCurrentUsername() + ": " + app + "list " + dataList.getId() + ", " + media.getName() + ", " + result);
        } catch (Exception e) {
            LogUtil.error(DataListTableTemplate.class.getName(), e, "Unable to record the export of datalist " + dataList.getId() + " in the audit trail");
        }
    }

    /**
     * @return the export filter's output when the filter is mapped for this request, otherwise an
     * output writing straight to the response
     */
    protected DataListExportOutput getExportOutput(HttpServletRequest request, HttpServletResponse response) {
        Object bean = request.getAttribute(DataListTableParameters.EXPORT_CONTENT_ATTRIBUTE);
        if (bean instanceof Map) {
            Object output = ((Map) bean).get(DataListTableParameters.BEAN_OUTPUT);
            if (output instanceof DataListExportOutput) {
                return (DataListExportOutput) output;
            }
        }
        return new ResponseExportOutput(response, response::getCharacterEncoding);
    }

    /**
     * @param properties table properties
     * @param media export type
     * @return a new export view of the class configured for the type
     * @throws Exception when the class cannot be created
     */
    protected DataListExportView createExportView(DataListTableProperties properties, DataListMediaType media) throws Exception {
        String className = properties.getExportClassName(media);
        if (className == null || className.trim().isEmpty()) {
            throw new IllegalStateException("No export view configured for " + media.getName());
        }
        return newExportView(className.trim());
    }

    /**
     * Creates an export view. The class is checked to be an export view before it is initialised.
     * @param className the class name
     * @return the new export view
     * @throws Exception when the class cannot be found or created, or is not an export view
     */
    static DataListExportView newExportView(String className) throws Exception {
        Class<?> viewClass;
        try {
            viewClass = Class.forName(className, false, DataListTableTemplate.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            viewClass = Class.forName(className, false, Thread.currentThread().getContextClassLoader());
        }
        if (!DataListExportView.class.isAssignableFrom(viewClass)) {
            throw new IllegalStateException("Export view " + className + " is not a DataListExportView");
        }
        return (DataListExportView) viewClass.getDeclaredConstructor().newInstance();
    }

    /**
     * Rows given as something other than a List: a collection, array, map (its values), iterator,
     * enumeration, or a single object as one row.
     */
    protected static Iterator toIterator(Object rows) {
        if (rows == null) {
            return Collections.emptyIterator();
        } else if (rows instanceof Iterator) {
            return (Iterator) rows;
        } else if (rows instanceof Collection) {
            return ((Collection) rows).iterator();
        } else if (rows instanceof Map) {
            return ((Map) rows).values().iterator();
        } else if (rows instanceof java.util.Enumeration) {
            return Collections.list((java.util.Enumeration) rows).iterator();
        } else if (rows.getClass().isArray()) {
            List<Object> list = new ArrayList<Object>();
            for (int i = 0; i < Array.getLength(rows); i++) {
                list.add(Array.get(rows, i));
            }
            return list.iterator();
        }
        return Collections.singletonList(rows).iterator();
    }

    protected static Integer getIntParameter(HttpServletRequest request, String key) {
        String value = request.getParameter(key);
        if (value != null) {
            try {
                return Integer.valueOf(value);
            } catch (NumberFormatException e) {
                // ignore an invalid value, like an absent one
            }
        }
        return null;
    }

    /**
     * The td attributes, built in the same steps (and so the same order) as they always were: the
     * column's attributes, copied for the header cell, copied again with the per-row values added.
     * The copies are not redundant: HashMap.clone re-inserts the entries, which sets the order
     * "class" and "style" are written in.
     */
    private static Map<String, Object> cellAttributes(DataListTableColumn column) {
        String cssClass = column.getCssClass() != null ? DataListTableColumn.joinClasses(DataListTableColumn.splitClasses(column.getCssClass())) : null;
        HashMap<String, Object> columnAttributes = new HashMap<String, Object>();
        if (cssClass != null) {
            columnAttributes.put("class", cssClass);
        }
        if (column.getStyle() != null) {
            columnAttributes.put("style", column.getStyle());
        }
        HashMap<String, Object> attributes = (HashMap<String, Object>) columnAttributes.clone();
        if (cssClass != null || column.getStyle() != null) {
            HashMap<String, Object> perRow = new HashMap<String, Object>();
            if (column.getStyle() != null) {
                perRow.put("style", column.getStyle());
            }
            if (cssClass != null) {
                perRow.put("class", cssClass);
            }
            attributes = (HashMap<String, Object>) attributes.clone();
            attributes.putAll(perRow);
        }
        return attributes;
    }

    private static void addClass(Set<String> classes, String cssClass) {
        if (StringUtils.isNotBlank(cssClass)) {
            classes.add(cssClass);
        }
    }

    private static void append(StringBuilder out, String value) {
        if (value != null) {
            out.append(value);
        }
    }

    /**
     * Attributes in the order a HashMap of them iterates, which is the order datalist tables have
     * always written them in.
     */
    private static String attributes(Map<String, Object> attributes) {
        StringBuilder buffer = new StringBuilder();
        for (Map.Entry<String, Object> entry : attributes.entrySet()) {
            buffer.append(' ').append(entry.getKey()).append("=\"").append(entry.getValue()).append('"');
        }
        return buffer.toString();
    }

    private static String prop(Map props, String key) {
        if (props == null) {
            return "";
        }
        Object value = props.get(key);
        return value != null ? value.toString() : "";
    }

    /**
     * The JSP "empty" test: null, an empty string, collection, map or array.
     */
    private static boolean isEmpty(Object value) {
        if (value == null) {
            return true;
        } else if (value instanceof String) {
            return ((String) value).isEmpty();
        } else if (value instanceof Collection) {
            return ((Collection) value).isEmpty();
        } else if (value instanceof Map) {
            return ((Map) value).isEmpty();
        } else if (value.getClass().isArray()) {
            return Array.getLength(value) == 0;
        }
        return false;
    }
}
