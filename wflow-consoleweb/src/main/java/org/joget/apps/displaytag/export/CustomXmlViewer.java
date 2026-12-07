package org.joget.apps.displaytag.export;

import java.io.Writer;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.lang.StringEscapeUtils;
import org.joget.apps.datalist.model.DataList;
import org.joget.apps.datalist.model.DataListColumn;
import org.joget.apps.datalist.model.DataListColumnFormat;
import org.joget.apps.datalist.model.DataListXmlExportFormatter;
import org.joget.apps.datalist.model.DataListXmlWriter;
import org.joget.apps.datalist.table.DataListTableColumn;
import org.joget.apps.datalist.table.DataListTableModel;
import org.joget.apps.datalist.table.DataListTextExportView;

/**
 * XML export of a datalist.
 */
public class CustomXmlViewer implements DataListTextExportView {
    /**
     * TableModel to render.
     */
    private DataListTableModel model;

    /**
     * export full list?
     */
    private boolean exportFull;

    /**
     * include header in export?
     */
    private boolean header;

    /**
     * decorate export?
     */
    private boolean decorated;
    /**
     * This is a utility class to create table
     */
    private DataListXmlWriter writer;
    /**
     * The datalist object of the current table
     */
    private DataList datalist;
    /**
     * A flag that indicate there is formatter to execute before row
     */
    private boolean isBeforeRow = false;
    /**
     * A flag that indicate there is formatter to execute after row
     */
    private boolean isAfterRow = false;
    /**
     * The XML formatter of each datalist column that has one. Matched by column, not by position:
     * the exported columns are not always all the datalist columns.
     */
    private Map<DataListColumn, DataListXmlExportFormatter> formatter = new IdentityHashMap<DataListColumn, DataListXmlExportFormatter>();

    @Override
    public void setParameters(DataListTableModel tableModel, boolean exportFullList, boolean includeHeader,
        boolean decorateValues)
    {
        this.model = tableModel;
        this.exportFull = exportFullList;
        this.header = includeHeader;
        this.decorated = decorateValues;

        datalist = tableModel.getDataList();
        if (datalist != null) {
            DataListColumn[] columns = datalist.getColumns();
            Collection<DataListColumnFormat> formats;
            DataListXmlExportFormatter ef;
            for (int i = 0; i < columns.length; i++) {
                formats = columns[i].getFormats();
                if (formats != null && !formats.isEmpty()) {
                    for (DataListColumnFormat f : formats) {
                        if (f instanceof DataListXmlExportFormatter) {
                            ef = (DataListXmlExportFormatter) f;
                            if (ef.isXmlBeforeRow()) {
                                isBeforeRow = true;
                            }
                            if (ef.isXmlAfterRow()) {
                                isAfterRow = true;
                            }
                            formatter.put(columns[i], ef);
                        }
                    }
                }
            }
        }
    }

    @Override
    public String getMimeType()
    {
        return "text/xml;charset=UTF-8";
    }

    /**
     * Export Header and Export Footer text, null for none.
     */
    private String headerText;
    private String footerText;

    @Override
    public void setHeaderFooterText(String headerText, String footerText) {
        this.headerText = headerText;
        this.footerText = footerText;
    }

    /**
     * Writes text as one element, e.g. {@code <header>...</header>}, escaped like the cells.
     */
    protected void writeTextElement(Writer out, String element, String text) throws Exception {
        if (text != null) {
            out.write("<" + element + ">" + StringEscapeUtils.escapeXml(text) + "</" + element + ">\n");
        }
    }

    @Override
    public void doExport(Writer out) throws Exception
    {
        writer = new DataListXmlWriter(out);
        writer.createXmlDocument();
        writeTextElement(out, "header", headerText);

        if (this.header)
        {
            String columnHeader;
            writer.createNewRow();
            for (DataListTableColumn headerCell : this.model.getHeaderCellList()) {
                columnHeader = headerCell.getExportTitle();
                writer.addColumn(columnHeader);
            }
            writer.endRow();
        }

        // get the correct rows (full or partial list according to the exportFull field)
        List<?> rows = this.model.getRows(this.exportFull);
        Object value = null;
        DataListXmlExportFormatter ef;
        // iterator on rows
        for (int r = 0; r < rows.size(); r++)
        {
            Object row = rows.get(r);
            this.model.initRow(row, r);
            writer.createNewRow();

            if (isBeforeRow) {
                // iterator on columns
                for (DataListTableColumn column : this.model.getHeaderCellList()) {
                    ef = formatter.get(column.getDataListColumn());
                    if (ef != null && ef.isXmlBeforeRow()) {
                        value = this.model.getValue(row, column, this.decorated);
                        ef.xmlBeforeRow(datalist, row, value, writer);
                    }
                }
            }

            for (DataListTableColumn column : this.model.getHeaderCellList()) {
                // Get the value to be displayed for the column
                value = this.model.getValue(row, column, this.decorated);
                writer.addColumn(value);
            }

            if (isAfterRow) {
                // iterator on columns
                for (DataListTableColumn column : this.model.getHeaderCellList()) {
                    ef = formatter.get(column.getDataListColumn());
                    if (ef != null && ef.isXmlAfterRow()) {
                        value = this.model.getValue(row, column, this.decorated);
                        ef.xmlAfterRow(datalist, row, value, writer);
                    }
                }
            }

            writer.endRow();
        }
        writeTextElement(out, "footer", footerText);
        writer.endXmlDocument();
    }

    public boolean outputPage() {
        return false;
    }
}
