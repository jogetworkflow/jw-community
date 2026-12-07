package org.joget.apps.datalist.table;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.joget.apps.datalist.model.DataList;
import org.joget.apps.datalist.service.DataListDecorator;

/**
 * The content of a datalist table for one output type: the columns written for that output, the
 * rows of the current page (or all rows for an export), and the decorator that formats the cells.
 * Export views read the table through this model.
 */
public class DataListTableModel {

    private final DataList dataList;
    private final DataListDecorator decorator;
    private final DataListMediaType media;
    private final DataListTableProperties properties;
    private final List<DataListTableColumn> columns = new ArrayList<DataListTableColumn>();
    private List<?> rowListFull = Collections.emptyList();
    private List<?> rowListPage = Collections.emptyList();
    private int pageOffset;
    private int sortedColumn = -1;
    private boolean sortOrderAscending = true;

    public DataListTableModel(DataList dataList, DataListDecorator decorator, DataListMediaType media, DataListTableProperties properties) {
        this.dataList = dataList;
        this.decorator = decorator;
        this.media = media;
        this.properties = properties;
    }

    public DataList getDataList() {
        return dataList;
    }

    public DataListDecorator getDecorator() {
        return decorator;
    }

    public DataListMediaType getMedia() {
        return media;
    }

    public DataListTableProperties getProperties() {
        return properties;
    }

    /**
     * Adds a column when it is written for this model's output type.
     * @param column the column
     */
    public void addColumn(DataListTableColumn column) {
        if (!column.isAvailableForMedia(media)) {
            return;
        }
        column.setColumnNumber(columns.size());
        column.setAlreadySorted(sortedColumn == columns.size());
        columns.add(column);
    }

    /**
     * @return the columns written for this output type, in order
     */
    public List<DataListTableColumn> getHeaderCellList() {
        return columns;
    }

    public int getNumberOfColumns() {
        return columns.size();
    }

    public boolean isEmpty() {
        return columns.isEmpty();
    }

    public int getSortedColumnNumber() {
        return sortedColumn;
    }

    /**
     * Set before the columns are added, so the sorted column gets marked.
     * @param sortedColumn column index, -1 for none
     */
    public void setSortedColumnNumber(int sortedColumn) {
        this.sortedColumn = sortedColumn;
    }

    public boolean isSortOrderAscending() {
        return sortOrderAscending;
    }

    public void setSortOrderAscending(boolean sortOrderAscending) {
        this.sortOrderAscending = sortOrderAscending;
    }

    public List<?> getRowListFull() {
        return rowListFull;
    }

    public void setRowListFull(List<?> rowListFull) {
        this.rowListFull = rowListFull != null ? rowListFull : Collections.emptyList();
    }

    public List<?> getRowListPage() {
        return rowListPage;
    }

    public void setRowListPage(List<?> rowListPage) {
        this.rowListPage = rowListPage != null ? rowListPage : Collections.emptyList();
    }

    public int getPageOffset() {
        return pageOffset;
    }

    public void setPageOffset(int pageOffset) {
        this.pageOffset = pageOffset;
    }

    /**
     * @param full true for every row, false for the current page
     * @return the rows
     */
    public List<?> getRows(boolean full) {
        return full ? rowListFull : rowListPage;
    }

    /**
     * Points the decorator at a row, before its cells are read.
     * @param row the row object
     * @param rowNumber the row position in the list being written, starting at 0
     */
    public void initRow(Object row, int rowNumber) {
        if (decorator != null) {
            decorator.initRow(row, rowNumber, rowNumber + pageOffset);
        }
    }

    /**
     * Reads a cell. Call {@link #initRow} for the row first.
     * @param row the row object
     * @param column the column
     * @param decorated read through the decorator (formatted) when it has a getter for the property
     * @return the value; null and "null" become an empty string
     * @throws DataListLookupException when the property cannot be read
     */
    public Object getValue(Object row, DataListTableColumn column, boolean decorated) throws DataListLookupException {
        Object object = null;
        String property = column.getProperty();
        if (property != null) {
            if (decorated && decorator != null && hasGetterFor(property)) {
                object = DataListBeanUtil.getBeanProperty(decorator, property);
            } else if (row != null) {
                object = DataListBeanUtil.getBeanProperty(row, property);
            }
        }
        if (object == null || "null".equals(object)) {
            object = "";
        }
        return object;
    }

    /**
     * @param propertyName a cell property
     * @return true when the decorator has a getter for it, e.g. getColumn(String) for "column(name)"
     */
    protected boolean hasGetterFor(String propertyName) {
        return decorator.hasGetterFor(propertyName);
    }
}
