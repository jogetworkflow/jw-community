package org.joget.apps.datalist.table;

import java.util.HashMap;
import java.util.Map;
import org.joget.apps.datalist.model.DataList;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Export Header and Export Footer text, hash variables in the file name, and the export dialog's
 * choices. What the user chooses can only leave things out, and only counts when the list asks
 * for the dialog.
 */
public class DataListExportDialogSettingsTest {

    /**
     * The settings as the export uses them. The list's properties reach it with their hash
     * variables already replaced (by the properties map); the settings never replace them again,
     * so a value that holds a hash variable (e.g. a user's name set to "#envVariable.x#") stays text.
     */
    static class Settings extends DataListExportSettings {
        Settings(DataList dataList) {
            super(dataList);
        }
    }

    private static DataList list(Map<String, String[]> request, String... keyValues) {
        DataList dataList = new DataList();
        dataList.setId("people");
        dataList.setProperty("id", "people");
        for (int i = 0; i < keyValues.length; i += 2) {
            dataList.setProperty(keyValues[i], keyValues[i + 1]);
        }
        dataList.setRequestParamMap(request != null ? request : new HashMap<String, String[]>());
        return dataList;
    }

    /** The dialog's choices: a file name with a hash variable and a path, no column names, no header/footer text. */
    private static Map<String, String[]> userChoices(DataList forEncoding) {
        Map<String, String[]> request = new HashMap<String, String[]>();
        request.put(forEncoding.getDataListEncodedParamName(DataListExportSettings.PARAMETER_USER_FILE_NAME), new String[]{"../Mine #year#"});
        request.put(forEncoding.getDataListEncodedParamName(DataListExportSettings.PARAMETER_USER_NO_HEADER), new String[]{"1"});
        request.put(forEncoding.getDataListEncodedParamName(DataListExportSettings.PARAMETER_USER_NO_HEADER_FOOTER), new String[]{"1"});
        return request;
    }

    @Test
    public void listWithoutTheNewSettingsExportsAsBefore() {
        Settings settings = new Settings(list(null));
        for (DataListMediaType media : DataListMediaType.ALL) {
            assertNull(settings.getHeaderText(media), media.getName());
            assertNull(settings.getFooterText(media), media.getName());
        }
        assertFalse(settings.isHeaderFooterTextSet());
        assertFalse(settings.isConfirm());
        assertFalse(settings.isUserFileName());
        assertFalse(settings.isUserOptions());
        assertEquals("", settings.getDesignerFileName());
        assertEquals("", settings.getConfirmMessage());
        assertNull(settings.getFileName(DataListMediaType.CSV, null));
        assertTrue(settings.isIncludeHeader(DataListMediaType.CSV, null));
    }

    @Test
    public void headerAndFooterTextIsCleanedAndHashProcessed() {
        Settings settings = new Settings(list(null,
                DataListExportSettings.PROPERTY_HEADER_TEXT, "Sales #year#\r\nConfidential\u0007\t!\n\n  ",
                DataListExportSettings.PROPERTY_FOOTER_TEXT, "End"));
        assertTrue(settings.isHeaderFooterTextSet());
        // plain text is read as HTML text: runs of blanks (the tab) become one space
        assertEquals("Sales #year#\nConfidential !", settings.getHeaderText(DataListMediaType.CSV), "no second hash variable pass");
        assertEquals("End", settings.getFooterText(DataListMediaType.PDF));
        assertNull(settings.getHeaderText(DataListMediaType.HTML), "the page is not an export");
    }

    @Test
    public void headerAndFooterOnlyInTheChosenFormats() {
        Settings settings = new Settings(list(null,
                DataListExportSettings.PROPERTY_HEADER_TEXT, "Title",
                DataListExportSettings.PROPERTY_HEADER_FOOTER_FORMATS, "csv;PDF"));
        assertEquals("Title", settings.getHeaderText(DataListMediaType.CSV));
        assertEquals("Title", settings.getHeaderText(DataListMediaType.PDF));
        assertNull(settings.getHeaderText(DataListMediaType.EXCEL));
        assertNull(settings.getHeaderText(DataListMediaType.XML));
    }

    @Test
    public void textThatIsOnlyBlankOrAHashVariableThatIsEmptyIsNoText() {
        Settings settings = new Settings(list(null, DataListExportSettings.PROPERTY_HEADER_TEXT, " \n "));
        assertNull(settings.getHeaderText(DataListMediaType.CSV));
    }

    @Test
    public void designerFileNameIsNotHashProcessedAgain() {
        // the value as the properties map hands it over (hash variables already replaced)
        Settings settings = new Settings(list(null, DataListExportSettings.PROPERTY_FILE_NAME, "Orders 2026 #envVariable.secret#"));
        assertEquals("Orders 2026 #envVariable.secret#.csv", settings.getFileName(DataListMediaType.CSV, null), "a value holding a hash variable is not replaced again");
    }

    @Test
    public void dialogChoicesAreIgnoredWithoutTheDialog() {
        DataList encoding = list(null);
        // the user options are allowed, but the list does not ask for the dialog
        Settings settings = new Settings(list(userChoices(encoding),
                DataListExportSettings.PROPERTY_FILE_NAME, "Orders",
                DataListExportSettings.PROPERTY_HEADER_TEXT, "Title",
                DataListExportSettings.PROPERTY_USER_FILE_NAME, "true",
                DataListExportSettings.PROPERTY_USER_OPTIONS, "true"));
        assertEquals("Orders.csv", settings.getFileName(DataListMediaType.CSV, null));
        assertTrue(settings.isIncludeHeader(DataListMediaType.CSV, null));
        assertEquals("Title", settings.getHeaderText(DataListMediaType.CSV));
    }

    @Test
    public void dialogChoicesNeedTheirOwnAllowance() {
        DataList encoding = list(null);
        // the dialog is on, but the user may not change the file name or the options
        Settings settings = new Settings(list(userChoices(encoding),
                DataListExportSettings.PROPERTY_FILE_NAME, "Orders",
                DataListExportSettings.PROPERTY_HEADER_TEXT, "Title",
                DataListExportSettings.PROPERTY_CONFIRM, "true"));
        assertEquals("Orders.csv", settings.getFileName(DataListMediaType.CSV, null));
        assertTrue(settings.isIncludeHeader(DataListMediaType.CSV, null));
        assertEquals("Title", settings.getHeaderText(DataListMediaType.CSV));
    }

    @Test
    public void dialogChoicesApplyWhenAllowed() {
        DataList encoding = list(null);
        Settings settings = new Settings(list(userChoices(encoding),
                DataListExportSettings.PROPERTY_FILE_NAME, "Orders",
                DataListExportSettings.PROPERTY_HEADER_TEXT, "Title",
                DataListExportSettings.PROPERTY_CONFIRM, "true",
                DataListExportSettings.PROPERTY_USER_FILE_NAME, "true",
                DataListExportSettings.PROPERTY_USER_OPTIONS, "true"));
        // the user's file name is cleaned and never hash-processed, and keeps the format's extension
        assertEquals("_Mine #year#.xlsx", settings.getFileName(DataListMediaType.EXCEL, null));
        assertFalse(settings.isIncludeHeader(DataListMediaType.CSV, null));
        assertNull(settings.getHeaderText(DataListMediaType.CSV));
    }

    @Test
    public void anEmptyUserFileNameFallsBackToTheListsName() {
        DataList encoding = list(null);
        Map<String, String[]> request = new HashMap<String, String[]>();
        request.put(encoding.getDataListEncodedParamName(DataListExportSettings.PARAMETER_USER_FILE_NAME), new String[]{" ./ "});
        Settings settings = new Settings(list(request,
                DataListExportSettings.PROPERTY_FILE_NAME, "Orders",
                DataListExportSettings.PROPERTY_CONFIRM, "true",
                DataListExportSettings.PROPERTY_USER_FILE_NAME, "true"));
        assertEquals("_.csv", settings.getFileName(DataListMediaType.CSV, null));
    }

    @Test
    public void dialogParametersAreNeverKeptInTheSession() {
        assertTrue(DataListExportSettings.isExportDialogParameter("efn"));
        assertTrue(DataListExportSettings.isExportDialogParameter("enh"));
        assertTrue(DataListExportSettings.isExportDialogParameter("enhf"));
        assertFalse(DataListExportSettings.isExportDialogParameter("e"));
        assertFalse(DataListExportSettings.isExportDialogParameter("fn_name"));
    }

    @Test
    public void confirmMessageIsHashProcessedAndCleaned() {
        Settings settings = new Settings(list(null,
                DataListExportSettings.PROPERTY_CONFIRM, "true",
                DataListExportSettings.PROPERTY_CONFIRM_MESSAGE, "Data of #year#\u0000\r\nKeep it safe"));
        assertEquals("Data of #year#\nKeep it safe", settings.getConfirmMessage());
    }

    @Test
    public void headerAndFooterTextIsBounded() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 30; i++) {
            text.append("line ").append(i).append('\n');
        }
        text.append(new String(new char[2000]).replace('\0', 'x'));
        Settings settings = new Settings(list(null, DataListExportSettings.PROPERTY_FOOTER_TEXT, text.toString()));
        String footer = settings.getFooterText(DataListMediaType.PDF);
        assertEquals(DataListExportSettings.MAX_TEXT_LINES, footer.split("\n").length);
        assertTrue(footer.startsWith("line 0\nline 1\n"));
        String longLine = new Settings(list(null, DataListExportSettings.PROPERTY_HEADER_TEXT, new String(new char[2000]).replace('\0', 'y'))).getHeaderText(DataListMediaType.CSV);
        assertEquals(DataListExportSettings.MAX_TEXT_LINE_LENGTH, longLine.length());
    }

    @Test
    public void textAndFileNamesLoseCharactersThatBreakFilesOrHideTheExtension() {
        assertEquals("ab", DataListExportSettings.cleanText("a\uFFFEb\uFFFF"));
        // a right-to-left override would show "report\u202Exslx.exe" as "reportexe.xlsx"
        assertEquals("report_xslx.exe".replace("_", ""), DataListExportSettings.cleanFileName("report\u202Exslx.exe").replace("_", ""));
        assertFalse(DataListExportSettings.cleanFileName("a\u200Eb\u202Ec").matches(".*[\u200E\u202E].*"));
    }

}
