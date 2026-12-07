package org.joget.apps.datalist.service;

import org.joget.apps.datalist.table.DataListExportImages;
import java.util.Collections;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.lang.ObjectUtils;
import org.apache.commons.lang.StringEscapeUtils;
import org.joget.apps.datalist.model.DataList;
import org.joget.apps.datalist.model.DataListAction;
import org.joget.apps.datalist.model.DataListDisplayColumnProxy;
import org.joget.apps.datalist.model.DataListColumn;
import org.joget.apps.datalist.model.DataListColumnFormat;
import org.joget.apps.datalist.table.DataListMediaType;
import org.joget.apps.datalist.table.DataListTableParameters;
import org.joget.commons.util.ResourceBundleUtil;
import org.joget.commons.util.SecurityUtil;
import org.joget.commons.util.StringUtil;
import org.joget.commons.util.TimeLimitedRegex;
import org.joget.workflow.util.WorkflowUtil;
import org.mozilla.javascript.Scriptable;

/**
 * Formats the cells of a datalist table: column values (formatters, links), the selection
 * checkbox or radio, and the row actions. The table points it at each row with
 * {@link #initRow(Object, int, int)} before reading the row's cells.
 */
public class DataListDecorator {

    transient DataList dataList;
    List checkedIds = new ArrayList(0);
    String id;
    String fieldName;
    Boolean listRenderHtml = true;

    /** Output type of the table being written; null when not known, which is treated as html. */
    protected DataListMediaType media;
    /** The images of the cell formatted last, for the table PDF. */
    private List<DataListExportImages.CellImage> cellImages;

    private Object currentRowObject;
    private Object decoratedObject;
    private int rowCount = 0;
    private final Map<String, Boolean> getterCache = new HashMap<String, Boolean>();
    private int viewIndex = -1;
    private int listIndex = -1;

    /** Wall-clock time all row action rule regular expressions of one render may take together. */
    static final long ROW_ACTION_REGEX_BUDGET_MILLIS = 2000L;
    /** The regex time of this render; a decorator renders one list once. */
    private final TimeLimitedRegex.Budget regexBudget =
            new TimeLimitedRegex.Budget(ROW_ACTION_REGEX_BUDGET_MILLIS, DataListDecorator.class.getName());
    
    private int index = 0;

    public DataListDecorator() {
    }
    
    public DataListDecorator(DataList dataList) {
        this.dataList = dataList;
    }
    
    /**
     * Prepares the decorator for writing a table.
     * @param dataList the datalist, used when the decorator was created without one
     * @param request the current request; the selected values of the checkbox field are read from it
     * @param media output type of the table
     */
    public void init(DataList dataList, HttpServletRequest request, DataListMediaType media) {
        init(dataList, request, media, null, 0);
    }

    /**
     * Prepares the decorator for writing a table.
     * @param dataList the datalist, used when the decorator was created without one
     * @param request the current request; the selected values of the checkbox field are read from it
     * @param media output type of the table
     * @param rows the rows being written, returned by {@link #getDecoratedObject()}
     * @param rowCount number of rows written, used by {@link #isLastRow()}
     */
    public void init(DataList dataList, HttpServletRequest request, DataListMediaType media, Object rows, int rowCount) {
        this.decoratedObject = rows;
        this.rowCount = rowCount;
        if (this.dataList == null) {
            this.dataList = dataList;
        }
        this.media = media;

        if (fieldName != null && request != null) {
            String[] params = request.getParameterValues(fieldName);
            checkedIds = params != null ? new ArrayList(Arrays.asList(params)) : new ArrayList(0);
        } else {
            checkedIds = new ArrayList(0);
        }
        
        String disableListRenderHtml = WorkflowUtil.getSystemSetupValue("disableListRenderHtml");
        if (disableListRenderHtml != null && disableListRenderHtml.equals("true")) {
            listRenderHtml = false;
        } 
    }

    /**
     * Points the decorator at a row.
     * @param rowObject the row
     * @param currentViewIndex row position in the rows being written, starting at 0
     * @param currentListIndex row position in the whole list, starting at 0
     */
    public final void initRow(Object rowObject, int currentViewIndex, int currentListIndex) {
        this.currentRowObject = rowObject;
        this.viewIndex = currentViewIndex;
        this.listIndex = currentListIndex;
    }

    public final int getViewIndex() {
        return this.viewIndex;
    }

    public final int getListIndex() {
        return this.listIndex;
    }

    public final Object getCurrentRowObject() {
        return this.currentRowObject;
    }

    /**
     * @return html written before each row, or null
     */
    public String startRow() {
        return null;
    }

    /**
     * @return html written after each row, or null
     */
    public String finishRow() {
        return null;
    }

    /**
     * @return extra css class of the current row, or null
     */
    public String addRowClass() {
        return null;
    }

    /**
     * @return id of the current row, or null
     */
    public String addRowId() {
        return null;
    }

    /**
     * @param id name of the row property holding the value of the selection checkbox
     */
    public void setId(String id) {
        this.id = id;
    }

    /**
     * @param fieldName request parameter name of the selection checkbox
     */
    public void setFieldName(String fieldName) {
        this.fieldName = fieldName;
    }

    /**
     * @return the selection checkbox of the current row
     */
    public String getCheckbox() {
        String evaluatedId = "";
        boolean checked = false;
        if (id != null) {
            evaluatedId = ObjectUtils.toString(evaluate(id));
            checked = checkedIds.contains(evaluatedId);
        }

        StringBuffer buffer = new StringBuffer();
        buffer.append("<label><input class=\"form-check-input\" type=\"checkbox\" name=\"");
        buffer.append(fieldName);
        buffer.append("\" value=\"");
        buffer.append(StringEscapeUtils.escapeHtml(evaluatedId));
        buffer.append("\"");
        if (checked) {
            checkedIds.remove(evaluatedId);
            buffer.append(" checked=\"checked\"");
        }
        buffer.append("/><i></i></label>");

        return buffer.toString();
    }
    
    /**
     * @return the selection radio button of the current row
     */
    public String getRadio() {
        String evaluatedId = "";
        boolean checked = false;
        if (id != null) {
            evaluatedId = ObjectUtils.toString(evaluate(id));
            checked = checkedIds.contains(evaluatedId);
        }

        StringBuffer buffer = new StringBuffer();
        buffer.append("<label><input class=\"form-check-input\" type=\"radio\" name=\"");
        buffer.append(fieldName);
        buffer.append("\" value=\"");
        buffer.append(StringEscapeUtils.escapeHtml(evaluatedId));
        buffer.append("\"");
        if (checked) {
            checkedIds.remove(evaluatedId);
            buffer.append(" checked=\"checked\"");
        }
        buffer.append("/><i></i></label>");

        return buffer.toString();
    }

    /**
     * Decorator method for a column to display links. TODO: formatting?
     * @param columnName
     * @return
     */
    public Object getColumn(String columnName) {
        Object row = getCurrentRowObject();
        Object columnValue = evaluate(columnName);
        DataListColumn column = findColumn(columnName);

        // handle formatting
        String text = formatColumn(column, row, columnValue);

        // For the ListGrid picker popup only, also carry the true pre-formatter raw value
        // alongside the formatted display, so the picker can recover the original value even
        // for formatters that transform the text (not just visually decorate it).
        if (isEmbedPopupRequest()) {
            // Decrypt to match what formatColumn renders; otherwise an encrypted source column
            // hands the picker a security envelope and the grid stores ciphertext.
            String raw = (columnValue != null) ? SecurityUtil.decrypt(columnValue.toString()) : "";
            text = "<span class=\"dl-raw-value\" data-raw-value=\"" + StringEscapeUtils.escapeHtml(raw) + "\">" + text + "</span>";
        }

        return text;
    }

    protected boolean isEmbedPopupRequest() {
        try {
            HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
            return request != null && "true".equals(request.getAttribute("isEmbedPopup"));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Decorator method to display row actions as links
     * @return
     */
    public Object getActions() {
        String output = "";
        DataListAction[] actions = dataList.getRowActions();
        if (actions != null) {
            int i = 0;
            for (DataListAction action : actions) {
                String link = generateLink(action);
                
                if ("true".equals(dataList.getPropertyString("rowActionsMode")) || "dropdown".equals(dataList.getPropertyString("rowActionsMode"))) {
                    if (!link.isEmpty()) {
                        output += " <span class=\"row_action rowaction_body body_"+action.getPropertyString("id")+" " + action.getPropertyString("BUILDER_GENERATED_CSS") + "\">" + link + "</span> ";
                    }
                } else {
                    if (i > 0) {
                        String lastClass = "";
                        if (i == actions.length - 1) {
                            lastClass = "footable-last-column row_action_last";
                        }
                        output += "</td><td class=\"row_action rowaction_body "+lastClass+" body_"+action.getPropertyString("id")+" " + action.getPropertyString("BUILDER_GENERATED_CSS") + "\">";
                    }
                    
                    output += " <span class=\"row_action_inner\">" + link + "</span> ";
                }
                
                i++;
            }
        }
        
        if ("dropdown".equals(dataList.getPropertyString("rowActionsMode")) && !output.isEmpty()) {
            String btnStyle = actions[0].getPropertyString("link-css-display-type");
            if (btnStyle.isEmpty()) {
                btnStyle = "btn btn-sm btn-primary";
            }
            String label = dataList.getPropertyString("rowActionsDropdownLabel");
            if (label.isEmpty()) {
                label = ResourceBundleUtil.getMessage("dbuilder.rowActionsDropdownLabel.default");
            }
            output = output.replaceAll(StringUtil.escapeRegex("btn btn-sm btn-"), StringUtil.escapeRegex("xbtn xbtn-sm xbtn-")); //remove btn style
            output = "<div class=\"dropdown rowActionsDropdown\"><a data-bs-toggle=\"dropdown\" role=\"button\" class=\""+btnStyle+"\" href=\"javascript:;\">"+label+" <i class=\"fas fa-chevron-down\"></i></a><div class=\"dropdown-menu dropdown-menu-start rowActions\">"+output+"</div></div>";
        }
        
        return output;
    }
    
    protected DataListColumn findColumn(String columnName) {
        boolean skipHidden = false;
        String export =  dataList.getDataListParamString(DataListTableParameters.PARAMETER_EXPORTING);
        String exportType = dataList.getDataListParamString(DataListTableParameters.PARAMETER_EXPORTTYPE);
        if (("1".equals(export) && exportType != null && (exportType.equals("1") || exportType.equals("2") || exportType.equals("3") || exportType.equals("5")))) {
            skipHidden = true;
        }

        // columns excluded from this export by the user's runtime Show/Hide selection
        Set<String> exportHiddenColumnIds = dataList.getUserHiddenColumnIds();
        
        // get column, temporarily just iterate thru to find
        DataListColumn column = null;
        DataListColumn[] columns = dataList.getColumns();
        column = columns[index];
        if (index == columns.length - 1) {
            index = 0;
        } else {
            index++;
        }
        boolean userHidden = skipHidden && exportHiddenColumnIds.contains(column.getPropertyString("id"));
        if (!column.getName().equals(columnName) && ((skipHidden && column.isHidden()) || (!column.isHidden() && "true".equals(column.getPropertyString("exclude_export"))) || userHidden)) {
            column = findColumn(columnName);
        }
        
        return column;
    }
    
    public String generateLink(DataListAction action) {
        String label = StringUtil.stripHtmlRelaxed(action.getLinkLabel());
        String link = "";
        if (isRowActionVisible(action)) {
            String linkCss = action.getPropertyString("cssClasses");

            if (!action.getPropertyString("BUILDER_GENERATED_LINK_CSS").isEmpty()) {
                linkCss = action.getPropertyString("BUILDER_GENERATED_LINK_CSS");
            }

            linkCss += " link_" + action.getPropertyString("id");

            link = generateLink(action.getHref(), action.getTarget(), action.getHrefParam(), action.getHrefColumn(), label, action.getConfirmation(), linkCss);
        }
        return link;
    }

    protected String generateLink(String href, String target, String hrefParam, String hrefColumn, String text, String confirmation) {
        return generateLink(href, target, hrefParam, hrefColumn, text, confirmation, "");
    }
    
    protected String generateLink(String href, String target, String hrefParam, String hrefColumn, String text, String confirmation, String cssClasses) {
        return generateLink(getCurrentRowObject(), href, target, hrefParam, hrefColumn, text, confirmation, cssClasses);
    }
    
    public static String generateLink(Object row, String href, String target, String hrefParam, String hrefColumn, String text, String confirmation, String cssClasses) {
        // add links
        String link = "";
        String targetString = "";
        String confirmationString = "";
        String ariaLabel= "";

        if (href == null || text == null || text.isEmpty()) {
            link = text;
        } else {
            link = generateLinkAndMergeParams(hrefParam, hrefColumn, href, link, row);

            if (target != null && "popup".equalsIgnoreCase(target)) {
                if (confirmation == null) {
                    confirmation = "";
                }
                confirmation = StringUtil.stripAllHtmlTag(confirmation);
                targetString = " onclick=\"return dlPopupAction(this, '" + StringUtil.escapeString(confirmation, StringUtil.TYPE_JAVASCIPT + ";" + StringUtil.TYPE_HTML, null) + "')\"";
            } else if (target != null && "post".equalsIgnoreCase(target)) {
                if (confirmation == null) {
                    confirmation = "";
                }
                confirmation = StringUtil.stripAllHtmlTag(confirmation);
                targetString = " onclick=\"return dlPostAction(this, '" + StringUtil.escapeString(confirmation, StringUtil.TYPE_JAVASCIPT + ";" + StringUtil.TYPE_HTML, null) + "')\"";
            } else {
                if (target != null && target.trim().length() > 0) {
                    targetString = " target=\"" + StringUtil.escapeString(target, StringUtil.TYPE_HTML, null) + "\"";
                }
                if (confirmation != null && confirmation.trim().length() > 0) {
                    confirmation = StringUtil.stripAllHtmlTag(confirmation);
                    confirmationString = " onclick=\"return dlConfirm(this, '" + StringUtil.escapeString(confirmation, StringUtil.TYPE_JAVASCIPT + ";" + StringUtil.TYPE_HTML, null) + "')\"";
                }
            }
            if (StringUtil.stripAllHtmlTag(text).isEmpty()) {
                ariaLabel = " aria-label=\"link\"";
            }
            // Escaping the URL to avoid issues with HTML entities
            link = "<a href=\"" + StringUtil.escapeString(link, StringUtil.TYPE_HTML, null) + "\"" + targetString + confirmationString + ariaLabel + " class=\"" + StringUtil.escapeString(cssClasses, StringUtil.TYPE_HTML, null) + "\">" + text + "</a>";
        }
        return link;
    }

    public static String fillVariables(String variable, Object row) {
        if (variable != null && variable.contains("{") && variable.contains("}")) {
            Pattern pattern = Pattern.compile("\\{([a-zA-Z0-9_]+)\\}");
            Matcher matcher = pattern.matcher(variable);

            while (matcher.find()) {
                String replace = matcher.group(0);
                String column = matcher.group(1);

                Object value = DataListService.evaluateColumnValueFromRow(row, column);
                if (value != null) {
                    String temp = StringUtil.escapeString(value.toString(), StringUtil.TYPE_URL, null);
                    variable = variable.replaceAll(StringUtil.escapeRegex(replace), StringUtil.escapeRegex(temp));
                }
            }
        }
        return variable;
    }

    public static String generateLinkAndMergeParams(String hrefParam, String hrefColumn, String href, String link, Object row) {
        if (hrefParam != null && hrefColumn != null && !hrefColumn.isEmpty()) {
            String[] params = hrefParam.split(";");
            String[] columns = hrefColumn.split(";");

            for (int i = 0; i < columns.length; i++ ) {
                if (columns[i] != null && !columns[i].isEmpty()) {
                    boolean isValid = false;
                    if (params.length > i && params[i] != null && !params[i].isEmpty()) {
                        if (link.contains("?")) {
                            link += "&";
                        } else {
                            link += "?";
                        }
                        link += params[i];
                        link += "=";
                        isValid = true;
                    } else if (!link.contains("?")) {
                        if (!link.endsWith("/")) {
                            link += "/";
                        }
                        isValid = true;
                    }

                    if (isValid) {
                        Object paramValue = DataListService.evaluateColumnValueFromRow(row, columns[i]);
                        if (paramValue == null) {
                            paramValue = fillVariables(StringEscapeUtils.escapeHtml(columns[i]), row);
                        }
                        try {
                            link += (paramValue != null) ? URLEncoder.encode(paramValue.toString(), "UTF-8") : null;
                        } catch (UnsupportedEncodingException ex) {
                            link += paramValue;
                        }
                    }
                }
            }
        }

        // Merge logic: merge if href starts with http and contains a ?,
        // or if href does not start with http or javascript:
        if (!href.startsWith("javascript:") && href.contains("?")) {
            // Use mergeRequestQueryString to combine href and link
            link = StringUtil.mergeRequestQueryString(href, link);

            // Handle href containing "?"
            if (href.contains("?")) {
                String[] urlPart = href.split("\\?");
                link = (urlPart.length > 0 ? urlPart[0] : "") + "?" + link;
            }

        } else {
            // Append parameters directly if href does not contain a ?
            href = fillVariables(href, row);
            if (href.endsWith("/") && link.startsWith("/")){
                link = link.substring(1);
            }
            link = href + link;
        }
        return link;
    }

    /**
     * @return the images of the cell formatted last for a PDF export, and forgets them
     */
    public List<DataListExportImages.CellImage> takeCellImages() {
        List<DataListExportImages.CellImage> images = cellImages;
        cellImages = null;
        return images != null ? images : Collections.<DataListExportImages.CellImage>emptyList();
    }

    public String formatColumn(DataListColumn column, Object row, Object value) {
        cellImages = null;
        Object result = value;
        
        if (column instanceof DataListDisplayColumnProxy) {
            result = ((DataListDisplayColumnProxy) column).getRowValue(row, getViewIndex());
        }
        
        // decrypt protected data 
        if (result != null && result instanceof String) {
            result = SecurityUtil.decrypt(result.toString());
            
            // sanitize output
            String export =  dataList.getDataListParamString(DataListTableParameters.PARAMETER_EXPORTING);
            String exportType = dataList.getDataListParamString(DataListTableParameters.PARAMETER_EXPORTTYPE);
            if (!("1".equals(export) && exportType != null && (exportType.equals("1") || exportType.equals("2") || exportType.equals("3") || exportType.equals("5")))) {
                if (isRenderHtml(column)) {
                    result = StringUtil.stripHtmlRelaxed(result.toString());
                } else {
                    result = StringEscapeUtils.escapeHtml(result.toString());
                }
            }
        }

        Collection<DataListColumnFormat> formats = column.getFormats();
        if (formats != null) {
            for (DataListColumnFormat format : formats) {
                if (format != null) {
                    result = format.format(dataList, column, row, result);
                }
            }
        }

        String text = (result != null) ? result.toString() : null;
        
        // strip tags if media type is not HTML
        if (text != null) {
            if (media != null && DataListMediaType.HTML != media) {
                if (DataListMediaType.PDF == media && formats != null && !formats.isEmpty()) {
                    // the table PDF draws the images a formatter wrote (e.g. the Image Formatter)
                    cellImages = DataListExportImages.cellImages(text);
                }
                text = StringUtil.stripAllHtmlTag(text, false);
                text = StringEscapeUtils.unescapeXml(text);
            } else {
                if (text.equals(StringUtil.stripAllHtmlTag(text, false))) { //check it is not html text
                    text = StringUtil.escapeString(text, StringUtil.TYPE_NL2BR, null);
                }
            }
        }

        // handle links
        DataListAction action = dataList.getColumnAction(column);
        if (text != null && action != null && action.getHref() != null && action.getHref().trim().length() > 0 && (media == null || DataListMediaType.HTML == media)) {
            String href = action.getHref();
            String target = action.getTarget();
            String hrefParam = (action.getHrefParam() != null && action.getHrefParam().trim().length() > 0) ? action.getHrefParam() : "";
            String hrefColumn = (action.getHrefColumn() != null && action.getHrefColumn().trim().length() > 0) ? action.getHrefColumn() : "";
            String confirm = action.getConfirmation();
            String link = generateLink(href, target, hrefParam, hrefColumn, text.toString(), confirm, action.getPropertyString("cssClasses"));
            text = link;
        }
        
        return text;
    }
    
    /**
     * @param propertyName a column name
     * @return the value of the column in the current row
     */
    public Object evaluate(String propertyName) {
        return DataListService.evaluateColumnValueFromRow(getCurrentRowObject(), propertyName);
    }
    
    protected boolean isRowActionVisible(DataListAction rowAction) {
        boolean visible = true;
        
        Object[] rules = (Object[]) rowAction.getProperty("rules");
        if (rules != null && rules.length > 0) {
            String visibleRules = "";
            
            for (Object o : rules) {
                Map ruleMap = (HashMap) o;
                
                String join = ruleMap.get("join").toString();
                String fieldId = ruleMap.get("field").toString();
                String operator = ruleMap.get("operator").toString();
                String compareValue = ruleMap.get("value").toString();
                Object tempValue = evaluate(fieldId);
                String value = (tempValue != null)?tempValue.toString():"";
                
                if (!visibleRules.isEmpty() && !visibleRules.endsWith("(") && !")".equals(fieldId)) {
                    if ("OR".equals(join)) {
                        visibleRules += " || ";
                    } else {
                        visibleRules += " && ";
                    }
                }
                if (!")".equals(fieldId)) {
                    visibleRules += " ";
                }
                if ("(".equals(fieldId) || ")".equals(fieldId) ) {
                    visibleRules += fieldId;
                } else {
                    boolean result = false;
                    if (value != null) {
                        if ("=".equals(operator) && compareValue.equals(value)) {
                            result = true;
                        } else if ("<>".equals(operator) && !compareValue.equals(value)) {
                            result = true;
                        } else if (">".equals(operator) || "<".equals(operator) || ">=".equals(operator) || "<=".equals(operator)) {
                            try {
                                double valueNum = Double.parseDouble(value);
                                double compareValueNum = Double.parseDouble(compareValue);

                                if (">".equals(operator) && valueNum > compareValueNum) {
                                    result = true;
                                } else if ("<".equals(operator) && valueNum < compareValueNum) {
                                    result = true;
                                } else if (">=".equals(operator) && valueNum >= compareValueNum) {
                                    result = true;
                                } else if ("<=".equals(operator) && valueNum <= compareValueNum) {
                                    result = true;
                                }
                            } catch (NumberFormatException e) {}
                        } else if ("LIKE".equals(operator) && value.toLowerCase().contains(compareValue.toLowerCase())) {
                            result = true;
                        } else if ("NOT LIKE".equals(operator) && !value.toLowerCase().contains(compareValue.toLowerCase())) {
                            result = true;
                        } else if ("IN".equals(operator) || "NOT IN".equals(operator)) {
                            String[] compareValues = compareValue.split(";");
                            List<String> compareValuesList = new ArrayList<String>(Arrays.asList(compareValues));
                            if ("IN".equals(operator) && compareValuesList.contains(value)) {
                                result = true;
                            } else if ("NOT IN".equals(operator) && !compareValuesList.contains(value)) {
                                result = true;
                            }
                        } else if ("IS TRUE".equals(operator) || "IS FALSE".equals(operator)) {
                            try {
                                boolean valueBoolean = Boolean.parseBoolean(value);

                                if ("IS TRUE".equals(operator) && valueBoolean) {
                                    result = true;
                                } else if ("IS FALSE".equals(operator) && !valueBoolean) {
                                    result = true;
                                }
                            } catch(Exception e) {}
                        } else if ("IS NOT EMPTY".equals(operator)) {
                            result = true;
                        } else if ("REGEX".equals(operator) || "NOT REGEX".equals(operator)) {
                            // the pattern comes from the list's designer and runs on the request thread for every
                            // row: all regex rules of a render share one time budget, and a runaway or refused
                            // pattern hides the action instead of holding the thread
                            Boolean matched = regexBudget.matches(value, StringEscapeUtils.unescapeJavaScript(compareValue));
                            // refused or stopped (null): neither REGEX nor NOT REGEX is met
                            if (Boolean.TRUE.equals(matched)) {
                                if ("REGEX".equals(operator)) {
                                    result = true;
                                }
                            } else if (Boolean.FALSE.equals(matched)) {
                                if ("NOT REGEX".equals(operator)) {
                                    result = true;
                                }
                            }
                        }
                    } else if ("IS EMPTY".equals(operator)) {
                        result = true;
                    }
                    
                    visibleRules += result;
                }
            }
            
            org.mozilla.javascript.Context cx = org.mozilla.javascript.Context.enter();
            Scriptable scope = cx.initStandardObjects(null);
            try {
                visible = (Boolean) cx.evaluateString(scope, visibleRules, "", 1, null);
            } finally {
                org.mozilla.javascript.Context.exit();
            }
        }
        
        return visible;
    }
    
    protected boolean isRenderHtml(DataListColumn column) {
        if (column != null && column.isRenderHtml() != null) {
            return column.isRenderHtml();
        } else {
            return listRenderHtml;
        }
    }
    
    /**
     * Ends the table. Selected values that were not shown on this page are kept as hidden inputs,
     * so a selection made on other pages is still submitted. Calls {@link #finish()}.
     * @return the hidden inputs, or an empty string
     */
    public String finishTable() {
        StringBuilder buffer = new StringBuilder();
        if (checkedIds != null && !checkedIds.isEmpty()) {
            for (Iterator it = checkedIds.iterator(); it.hasNext();) {
                String name = (String) it.next();
                buffer.append("<input type=\"hidden\" name=\"");
                buffer.append(StringUtil.stripAllHtmlTag(fieldName));
                buffer.append("\" value=\"");
                buffer.append(StringUtil.stripAllHtmlTag(name));
                buffer.append("\">");
            }
            checkedIds.clear();
        }
        finish();
        return buffer.toString();
    }

    /**
     * Called when the table is complete. Clears the current row.
     */
    public void finish() {
        this.currentRowObject = null;
        this.decoratedObject = null;
    }

    /**
     * @return the rows of the table being written
     */
    public Object getDecoratedObject() {
        return decoratedObject;
    }

    /**
     * @return true when the current row is the last row written
     */
    public boolean isLastRow() {
        return getListIndex() == rowCount - 1;
    }

    /**
     * Called when a group of rows starts. Datalist tables do not group rows.
     */
    public void startOfGroup(String value, int group) {
    }

    /**
     * Called when a group of rows ends. Datalist tables do not group rows.
     */
    public void endOfGroup(String value, int groupThatHasEnded) {
    }

    /**
     * @return the cell value; datalist tables do not group rows
     */
    public String displayGroupedValue(String cellValue, short groupingStatus, int columnNumber) {
        return cellValue;
    }

    /**
     * @param propertyName a cell property, e.g. "column(name)"
     * @return true when this decorator has a getter for it
     */
    public boolean hasGetterFor(String propertyName) {
        String simpleProperty = propertyName;
        int indexOfDot = simpleProperty.indexOf('.');
        if (indexOfDot > 0) {
            simpleProperty = simpleProperty.substring(0, indexOfDot);
        }
        Boolean cached = getterCache.get(simpleProperty);
        if (cached == null) {
            cached = searchGetterFor(propertyName);
            getterCache.put(simpleProperty, cached);
        }
        return cached;
    }

    /**
     * @param propertyName a cell property
     * @return true when this decorator has a simple, mapped or indexed getter for it
     */
    public boolean searchGetterFor(String propertyName) {
        try {
            java.beans.PropertyDescriptor pd = org.apache.commons.beanutils.PropertyUtils.getPropertyDescriptor(this, propertyName);
            if (pd instanceof org.apache.commons.beanutils.MappedPropertyDescriptor) {
                return ((org.apache.commons.beanutils.MappedPropertyDescriptor) pd).getMappedReadMethod() != null;
            } else if (pd instanceof java.beans.IndexedPropertyDescriptor) {
                return ((java.beans.IndexedPropertyDescriptor) pd).getIndexedReadMethod() != null;
            } else if (pd != null) {
                return pd.getReadMethod() != null;
            }
        } catch (Exception e) {
            // no getter
        }
        return false;
    }
}
