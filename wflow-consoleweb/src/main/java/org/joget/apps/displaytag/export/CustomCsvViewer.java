package org.joget.apps.displaytag.export;

import java.io.Writer;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.joget.apps.datalist.model.DataList;
import org.joget.apps.datalist.model.DataListColumn;
import org.joget.apps.datalist.model.DataListColumnFormat;
import org.joget.apps.datalist.model.DataListCsvExportFormatter;
import org.joget.apps.datalist.model.DataListCsvWriter;
import org.joget.apps.datalist.table.DataListTableColumn;
import org.joget.apps.datalist.table.DataListTableModel;
import org.joget.apps.datalist.table.DataListTextExportView;

/**
 * CSV export of a datalist.
 */
public class CustomCsvViewer implements DataListTextExportView {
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
    private DataListCsvWriter writer;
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
     * The CSV formatter of each datalist column that has one. Matched by column, not by position:
     * the exported columns are not always all the datalist columns.
     */
    private Map<DataListColumn, DataListCsvExportFormatter> formatter = new IdentityHashMap<DataListColumn, DataListCsvExportFormatter>();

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
            DataListCsvExportFormatter ef;
            for (int i = 0; i < columns.length; i++) {
                formats = columns[i].getFormats();
                if (formats != null && !formats.isEmpty()) {
                    for (DataListColumnFormat f : formats) {
                        if (f instanceof DataListCsvExportFormatter) {
                            ef = (DataListCsvExportFormatter) f;
                            if (ef.isCsvBeforeRow()) {
                                isBeforeRow = true;
                            }
                            if (ef.isCsvAfterRow()) {
                                isAfterRow = true;
                            }
                            formatter.put(columns[i], ef);
                        }
                    }
                }
            }
        }
    }

    /**
     * Export Header and Export Footer text, null for none.
     */
    private String headerText;
    private String footerText;

    @Override
    public String getMimeType() {
        return "text/csv;charset=UTF-8"; //$NON-NLS-1$
    }

    @Override
    public void setHeaderFooterText(String headerText, String footerText) {
        this.headerText = headerText;
        this.footerText = footerText;
    }

    /**
     * Writes text as rows of one cell each, one row per line.
     */
    protected void writeTextRows(String text) throws Exception {
        if (text == null) {
            return;
        }
        for (String line : text.split("\n", -1)) {
            writer.createNewRow();
            // always one quoted cell with quotes doubled (RFC 4180), whatever the line holds, so a
            // quote or delimiter in the text cannot start a new cell
            writer.getWriter().write("\"" + escapeFormula(line).replace("\"", "\"\"") + "\"");
        }
    }

    /**
     * Keeps spreadsheet programs from reading a line as a formula: a line starting with =, +, -
     * or @, after any leading spaces or tabs, gets a leading apostrophe (and loses those blanks). Hash variables in the text can carry
     * values a user typed.
     * @param line one line of text
     * @return the line, safe to open in a spreadsheet
     */
    public static String escapeFormula(String line) {
        // the CSV writer trims cells, so the first character that counts is the first non-blank one
        String trimmed = line != null ? line.trim() : null;
        if (trimmed != null && !trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0) {
            return "'" + trimmed;
        }
        return line;
    }

    @Override
    public void doExport(Writer out) throws Exception
    {
        writer = new DataListCsvWriter(out, datalist != null ? datalist.getExportSettings().getCsvDelimiter() : null);
        writeTextRows(headerText);
        if (this.header)
        {
            String columnHeader;
            writer.createNewRow();
            for (DataListTableColumn headerCell : this.model.getHeaderCellList()) {
                columnHeader = headerCell.getExportTitle();
                writer.addCell(columnHeader);
            }
        }

        // get the correct rows (full or partial list according to the exportFull field)
        List<?> rows = this.model.getRows(this.exportFull);
        Object value = null;
        DataListCsvExportFormatter ef;
        // iterator on rows
        for (int r = 0; r < rows.size(); r++)
        {
            Object row = rows.get(r);
            this.model.initRow(row, r);

            if (isBeforeRow) {
                // iterator on columns
                for (DataListTableColumn column : this.model.getHeaderCellList()) {
                    ef = formatter.get(column.getDataListColumn());
                    if (ef != null && ef.isCsvBeforeRow()) {
                        value = this.model.getValue(row, column, this.decorated);
                        ef.csvBeforeRow(datalist, row, value, writer);
                    }
                }
            }

            writer.createNewRow();
            for (DataListTableColumn column : this.model.getHeaderCellList()) {
                // Get the value to be displayed for the column
                value = this.model.getValue(row, column, this.decorated);
                writer.addCell(value);
            }

            if (isAfterRow) {
                // iterator on columns
                for (DataListTableColumn column : this.model.getHeaderCellList()) {
                    ef = formatter.get(column.getDataListColumn());
                    if (ef != null && ef.isCsvAfterRow()) {
                        value = this.model.getValue(row, column, this.decorated);
                        ef.csvAfterRow(datalist, row, value, writer);
                    }
                }
            }
        }
        writeTextRows(footerText);
    }

    public boolean outputPage() {
        return false;
    }
}
