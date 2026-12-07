package org.joget.apps.datalist.table;

import java.io.StringWriter;
import java.util.HashMap;
import java.util.Map;
import org.joget.apps.datalist.model.DataList;
import org.joget.apps.datalist.model.DataListCsvWriter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Per-list export settings (List Builder, Properties, Export). A list without settings exports as
 * before.
 */
public class DataListExportSettingsTest {

    private static DataList list(String... keyValues) {
        DataList dataList = new DataList();
        dataList.setId("people");
        // setProperty keeps a plain map (setProperties adds hash variable support, which needs the app context)
        dataList.setProperty("id", "people");
        for (int i = 0; i < keyValues.length; i += 2) {
            dataList.setProperty(keyValues[i], keyValues[i + 1]);
        }
        return dataList;
    }

    @Test
    public void listWithoutSettingsExportsEveryFormatAsBefore() {
        DataListExportSettings settings = new DataListExportSettings(list());
        assertTrue(settings.isExportAllowed());
        for (DataListMediaType media : new DataListMediaType[]{DataListMediaType.CSV, DataListMediaType.EXCEL, DataListMediaType.XML, DataListMediaType.PDF}) {
            assertTrue(settings.isFormatAllowed(media, null), media.getName());
        }
        assertFalse(settings.isFormatAllowed(DataListMediaType.HTML, null), "html is the page, not an export");
        assertFalse(settings.isFormatAllowed(null, null));
        assertEquals(",", settings.getCsvDelimiter());
        assertFalse(settings.isCsvBom());
        assertFalse(settings.isAuditTrail());
        assertEquals(0, settings.getMaxRows());
        assertTrue(settings.isIncludeHeader(DataListMediaType.CSV, null));
        assertEquals(null, settings.getFileName(DataListMediaType.CSV, null));
    }

    @Test
    public void exportCanBeTurnedOff() {
        DataListExportSettings settings = new DataListExportSettings(list(DataListExportSettings.PROPERTY_DISABLED, "true"));
        assertFalse(settings.isExportAllowed());
        assertFalse(settings.isFormatAllowed(DataListMediaType.CSV, null));
    }

    @Test
    public void onlyTheChosenFormatsAreOffered() {
        DataListExportSettings settings = new DataListExportSettings(list(DataListExportSettings.PROPERTY_FORMATS, "csv;PDF"));
        assertTrue(settings.isFormatAllowed(DataListMediaType.CSV, null));
        assertTrue(settings.isFormatAllowed(DataListMediaType.PDF, null));
        assertFalse(settings.isFormatAllowed(DataListMediaType.EXCEL, null));
        assertFalse(settings.isFormatAllowed(DataListMediaType.XML, null));
    }

    @Test
    public void listWithoutPermissionIsOpenToEveryone() {
        Map<String, Object> permission = new HashMap<String, Object>();
        permission.put("className", "");
        DataList dataList = list();
        dataList.getProperties().put(DataListExportSettings.PROPERTY_PERMISSION, permission);
        assertTrue(new DataListExportSettings(dataList).isPermitted());
    }

    @Test
    public void fileNameIsOneSafePathSegment() {
        assertEquals("Sales report", DataListExportSettings.cleanFileName(" Sales report "));
        assertEquals("_.._etc_passwd", DataListExportSettings.cleanFileName("/../etc/passwd"));
        assertEquals("a_b_c_d", DataListExportSettings.cleanFileName("a\"b\r\nc;d").replace("__", "_"));
        assertEquals("hidden", DataListExportSettings.cleanFileName("..hidden"));
        assertEquals("报告", DataListExportSettings.cleanFileName("报告"));
        assertEquals(150, DataListExportSettings.cleanFileName(new String(new char[400]).replace('\0', 'x')).length());
        String emoji = new String(Character.toChars(0x1F600));
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            many.append(emoji);
        }
        String cut = DataListExportSettings.cleanFileName(many.toString());
        assertEquals(150, cut.codePointCount(0, cut.length()), "cut by characters");
        assertTrue(Character.isSurrogatePair(cut.charAt(cut.length() - 2), cut.charAt(cut.length() - 1)), "no half emoji at the end");
    }

    @Test
    public void fileNameGetsTheFormatExtension() {
        DataListExportSettings settings = new DataListExportSettings(list(DataListExportSettings.PROPERTY_FILE_NAME, "Sales"));
        DataListTableProperties properties = DataListTableProperties.getInstance(java.util.Locale.ENGLISH);
        assertEquals("Sales.csv", settings.getFileName(DataListMediaType.CSV, properties));
        assertEquals("Sales.xlsx", settings.getFileName(DataListMediaType.EXCEL, properties));
        DataListExportSettings withExtension = new DataListExportSettings(list(DataListExportSettings.PROPERTY_FILE_NAME, "Sales.CSV"));
        assertEquals("Sales.CSV", withExtension.getFileName(DataListMediaType.CSV, properties));
        DataListExportSettings blank = new DataListExportSettings(list(DataListExportSettings.PROPERTY_FILE_NAME, " / "));
        assertEquals("_", blank.getFileName(DataListMediaType.CSV, properties).replace(".csv", ""));
    }

    @Test
    public void headerRowCanBeLeftOut() {
        assertFalse(new DataListExportSettings(list(DataListExportSettings.PROPERTY_NO_HEADER, "true")).isIncludeHeader(DataListMediaType.CSV, null));
    }

    @Test
    public void csvOptions() throws Exception {
        assertEquals(";", new DataListExportSettings(list(DataListExportSettings.PROPERTY_CSV_DELIMITER, ";")).getCsvDelimiter());
        assertEquals("\t", new DataListExportSettings(list(DataListExportSettings.PROPERTY_CSV_DELIMITER, "tab")).getCsvDelimiter());
        assertEquals(",", new DataListExportSettings(list(DataListExportSettings.PROPERTY_CSV_DELIMITER, "|")).getCsvDelimiter(), "only the offered delimiters");
        assertTrue(new DataListExportSettings(list(DataListExportSettings.PROPERTY_CSV_BOM, "true")).isCsvBom());

        StringWriter out = new StringWriter();
        DataListCsvWriter writer = new DataListCsvWriter(out, ";");
        writer.createNewRow();
        writer.addCell("a,b");
        writer.addCell("c;d");
        writer.addCell("e");
        assertEquals("a,b;\"c;d\";e", out.toString(), "the cell holding the delimiter is quoted");

        StringWriter plain = new StringWriter();
        DataListCsvWriter comma = new DataListCsvWriter(plain);
        comma.createNewRow();
        comma.addCell("a,b");
        comma.addCell("c;d");
        assertEquals("\"a,b\",c;d", plain.toString(), "default stays comma");
    }

    @Test
    public void maxRows() {
        assertEquals(500, new DataListExportSettings(list(DataListExportSettings.PROPERTY_MAX_ROWS, " 500 ")).getMaxRows());
        assertEquals(0, new DataListExportSettings(list(DataListExportSettings.PROPERTY_MAX_ROWS, "-3")).getMaxRows());
        assertEquals(0, new DataListExportSettings(list(DataListExportSettings.PROPERTY_MAX_ROWS, "many")).getMaxRows());
    }

    @Test
    public void tickedRowsOnlyAndDeniedMessage() {
        DataListExportSettings plain = new DataListExportSettings(list());
        assertFalse(plain.isSelectedRowsOnly());
        assertEquals(null, plain.getDeniedMessage());
        assertTrue(plain.getSelectedRowIds().isEmpty(), "no request, no ticked rows");
        DataListExportSettings settings = new DataListExportSettings(list(DataListExportSettings.PROPERTY_SELECTED_ROWS, "true",
                DataListExportSettings.PROPERTY_DENIED_MESSAGE, "  Ask your manager  "));
        assertTrue(settings.isSelectedRowsOnly());
        assertEquals("Ask your manager", settings.getDeniedMessage());
        assertEquals(null, settings.getSelectionParameterName(), "no binder, no selection");
    }

    @Test
    public void onlyTheTickedRowsAreKeptInListOrder() {
        java.util.List<Object> rows = new java.util.ArrayList<Object>();
        for (String id : new String[]{"r1", "r2", "r3", "r4"}) {
            Map<String, String> row = new HashMap<String, String>();
            row.put("id", id);
            rows.add(row);
        }
        java.util.Set<String> ids = new java.util.LinkedHashSet<String>(java.util.Arrays.asList("r4", "r2", "r9"));
        java.util.List<Object> selected = DataListTableTemplate.selectRows(rows, "id", ids);
        assertEquals(2, selected.size());
        assertEquals("r2", ((Map) selected.get(0)).get("id"));
        assertEquals("r4", ((Map) selected.get(1)).get("id"));
    }

    @Test
    public void visibleColumnsOnlyNeedsShowHideColumns() {
        assertFalse(new DataListExportSettings(list(DataListExportSettings.PROPERTY_VISIBLE_COLUMNS_ONLY, "true")).isVisibleColumnsOnly());
        assertTrue(new DataListExportSettings(list(DataListExportSettings.PROPERTY_VISIBLE_COLUMNS_ONLY, "true", "showhidecolumns", "true")).isVisibleColumnsOnly());
    }
}
