package org.joget.apps.displaytag.export;

import java.io.IOException;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.joget.apps.datalist.model.DataList;
import org.joget.apps.datalist.model.DataListColumn;
import org.joget.apps.datalist.model.DataListColumnFormat;
import org.joget.apps.datalist.model.DataListColumnFormatDefault;
import org.joget.apps.datalist.model.DataListCsvExportFormatter;
import org.joget.apps.datalist.model.DataListCsvWriter;
import org.joget.apps.datalist.service.DataListDecorator;
import org.joget.apps.datalist.table.DataListMediaType;
import org.joget.apps.datalist.table.DataListTableColumn;
import org.joget.apps.datalist.table.DataListTableModel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A column's CSV formatter runs for that column, also when a column before it is left out of the
 * export.
 */
public class CustomCsvViewerColumnMatchTest {

    /** Writes an extra row after each row, holding the value of the column it is set on. */
    public static class AfterRowFormatter extends DataListColumnFormatDefault implements DataListCsvExportFormatter {
        @Override public String format(DataList dataList, DataListColumn column, Object row, Object value) { return value != null ? value.toString() : ""; }
        @Override public String getName() { return "after"; }
        @Override public String getVersion() { return "1"; }
        @Override public String getDescription() { return ""; }
        @Override public String getLabel() { return "after"; }
        @Override public String getClassName() { return getClass().getName(); }
        @Override public String getPropertyOptions() { return ""; }
        @Override public boolean isCsvBeforeRow() { return false; }
        @Override public boolean isCsvAfterRow() { return true; }
        @Override public void csvBeforeRow(DataList datalist, Object row, Object value, DataListCsvWriter writer) { }
        @Override public void csvAfterRow(DataList datalist, Object row, Object value, DataListCsvWriter writer) {
            try {
                writer.createNewRow();
                writer.addCell("after:" + value);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
    }

    /** Reads the cell straight from the row map, without the app context. */
    public static class MapDecorator extends DataListDecorator {
        @Override
        public Object getColumn(String columnName) {
            return ((Map) getCurrentRowObject()).get(columnName);
        }
    }

    @Test
    public void formatterFollowsItsColumnWhenAnEarlierColumnIsNotExported() throws Exception {
        DataListColumn secret = new DataListColumn("secret", "Secret", false);
        DataListColumn name = new DataListColumn("name", "Name", false);
        List<DataListColumnFormat> formats = new ArrayList<DataListColumnFormat>();
        formats.add(new AfterRowFormatter());
        name.setFormats(formats);
        DataList dataList = new DataList();
        dataList.setColumns(new DataListColumn[]{secret, name});

        DataListTableModel model = new DataListTableModel(dataList, new MapDecorator(), DataListMediaType.CSV, null);
        DataListTableColumn secretColumn = new DataListTableColumn("column(secret)", "Secret", false, null, null, null, true);
        secretColumn.setDataListColumn(secret);
        DataListTableColumn nameColumn = new DataListTableColumn("column(name)", "Name", false, null, null, null, false);
        nameColumn.setDataListColumn(name);
        model.addColumn(secretColumn);
        model.addColumn(nameColumn);

        Map<String, String> row = new HashMap<String, String>();
        row.put("secret", "s1");
        row.put("name", "n1");
        List<Object> rows = new ArrayList<Object>(Arrays.asList(row));
        model.setRowListFull(rows);
        model.setRowListPage(rows);

        CustomCsvViewer viewer = new CustomCsvViewer();
        viewer.setParameters(model, true, true, true);
        StringWriter out = new StringWriter();
        viewer.doExport(out);

        // before the fix the formatter was looked up by position 0 (the left-out "secret" column) and never ran
        assertEquals("Name\nn1\nafter:n1", out.toString().trim().replace("\r", "").replace("\"", ""));
    }
}
