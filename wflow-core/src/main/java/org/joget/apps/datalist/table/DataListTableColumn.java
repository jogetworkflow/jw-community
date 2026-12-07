package org.joget.apps.datalist.table;

import java.util.LinkedHashSet;
import java.util.Set;
import org.apache.commons.lang.StringEscapeUtils;
import org.apache.commons.lang.StringUtils;
import org.joget.apps.datalist.model.DataListColumn;
import org.joget.commons.util.StringUtil;

/**
 * A column of the datalist table: its header and how its cells are read and written.
 */
public class DataListTableColumn {

    private final String property;
    private final String title;
    private final boolean sortable;
    private final String headerClass;
    private final String cssClass;
    private final String style;
    private final boolean htmlOnly;
    private int columnNumber;
    private boolean alreadySorted;
    private DataListColumn dataListColumn;

    /**
     * @param property cell property read from the decorator or the row, e.g. "column(name)", "checkbox"
     * @param title header content, written as given (not escaped)
     * @param sortable header is a sort link
     * @param headerClass css classes of the th, null for no class attribute
     * @param cssClass css classes of the td, null for no class attribute
     * @param style style of the td, null for no style attribute
     * @param htmlOnly true when the column is left out of exports
     */
    public DataListTableColumn(String property, String title, boolean sortable, String headerClass, String cssClass, String style, boolean htmlOnly) {
        this.property = property;
        this.title = title;
        this.sortable = sortable;
        this.headerClass = headerClass;
        this.cssClass = cssClass;
        this.style = style;
        this.htmlOnly = htmlOnly;
    }

    public String getProperty() {
        return property;
    }

    /**
     * @return the datalist column this table column shows, or null for the selection, row action
     * and generated columns
     */
    public DataListColumn getDataListColumn() {
        return dataListColumn;
    }

    /**
     * @param dataListColumn the datalist column this table column shows
     */
    public void setDataListColumn(DataListColumn dataListColumn) {
        this.dataListColumn = dataListColumn;
    }

    /**
     * @return the header content, or the capitalised property name when no title was given
     */
    public String getTitle() {
        if (title != null) {
            return title;
        } else if (property != null) {
            return StringUtils.capitalize(property);
        }
        return "";
    }

    /**
     * @return the header as plain text for an export (tags removed, entities decoded), or the
     * capitalised property name when there is none
     */
    public String getExportTitle() {
        String text = StringEscapeUtils.unescapeHtml(StringUtil.stripAllHtmlTag(getTitle(), false));
        return text != null ? text : StringUtils.capitalize(getProperty());
    }

    public boolean isSortable() {
        return sortable;
    }

    public String getHeaderClass() {
        return headerClass;
    }

    public String getCssClass() {
        return cssClass;
    }

    public String getStyle() {
        return style;
    }

    public boolean isHtmlOnly() {
        return htmlOnly;
    }

    /**
     * @param media an output type
     * @return true when the column is written for the output type
     */
    public boolean isAvailableForMedia(DataListMediaType media) {
        return !htmlOnly || DataListMediaType.HTML == media;
    }

    /**
     * @return the column position in the table for the current output, starting at 0
     */
    public int getColumnNumber() {
        return columnNumber;
    }

    void setColumnNumber(int columnNumber) {
        this.columnNumber = columnNumber;
    }

    public boolean isAlreadySorted() {
        return alreadySorted;
    }

    void setAlreadySorted(boolean alreadySorted) {
        this.alreadySorted = alreadySorted;
    }

    /**
     * Splits a class attribute value into its classes, dropping repeats and keeping the first order.
     * @param value space separated classes, may be null
     * @return the classes
     */
    public static Set<String> splitClasses(String value) {
        Set<String> classes = new LinkedHashSet<String>();
        String[] parts = StringUtils.split(value);
        if (parts != null) {
            for (String part : parts) {
                if (!part.isEmpty()) {
                    classes.add(part);
                }
            }
        }
        return classes;
    }

    /**
     * @param classes css classes
     * @return the classes joined by single spaces
     */
    public static String joinClasses(Set<String> classes) {
        return StringUtils.join(classes, ' ');
    }
}
