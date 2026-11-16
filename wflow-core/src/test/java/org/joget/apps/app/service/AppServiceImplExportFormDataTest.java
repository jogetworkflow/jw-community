package org.joget.apps.app.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.joget.apps.app.dao.FormDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.form.dao.FormDataDao;
import org.joget.apps.form.model.FormRow;
import org.joget.apps.form.model.FormRowSet;
import org.joget.apps.form.service.FileUtil;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Exporting an app's form data (#1693) only writes the tables of the app's own forms: form tables are shared across
 * apps, so a table requested from another app is skipped, whichever export path asks for it.
 */
public class AppServiceImplExportFormDataTest {

    protected List<String> exportedEntries(AppServiceImpl appService, String... tableNames) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // no uploaded files for the exported rows
        try (MockedStatic<FileUtil> fileUtil = Mockito.mockStatic(FileUtil.class);
                ZipOutputStream zip = new ZipOutputStream(out)) {
            fileUtil.when(() -> FileUtil.getUploadPath(any(String.class), any(String.class))).thenReturn("no-such-upload-dir");
            appService.exportFormData("crm", "1", zip, tableNames);
            zip.putNextEntry(new ZipEntry("end"));
            zip.closeEntry();
        }

        List<String> entries = new ArrayList<String>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (!"end".equals(entry.getName())) {
                    entries.add(entry.getName());
                }
            }
        }
        return entries;
    }

    @Test
    public void testOnlyTheAppTablesAreExported() throws Exception {
        AppDefinition appDef = new AppDefinition();
        appDef.setAppId("crm");
        appDef.setVersion(1L);

        AppServiceImpl appService = Mockito.spy(new AppServiceImpl());
        doReturn(appDef).when(appService).getAppDefinition("crm", "1");
        appService.formDefinitionDao = mock(FormDefinitionDao.class);
        when(appService.formDefinitionDao.getTableNameList(appDef)).thenReturn(Arrays.asList("crm_account"));

        FormRowSet rows = new FormRowSet();
        FormRow row = new FormRow();
        row.setId("1");
        row.setProperty("name", "Acme");
        rows.add(row);
        appService.formDataDao = mock(FormDataDao.class);
        when(appService.formDataDao.find(eq("crm_account"), eq("crm_account"), any(), any(), any(), any(), any(), any())).thenReturn(rows);

        Assertions.assertEquals(Arrays.asList("data/crm_account.json"), exportedEntries(appService, "crm_account", "hr_salary"));
        verify(appService.formDataDao, never()).find(eq("hr_salary"), eq("hr_salary"), any(), any(), any(), any(), any(), any());
    }

    @Test
    public void testNothingIsExportedForAnUnknownApp() throws Exception {
        AppServiceImpl appService = Mockito.spy(new AppServiceImpl());
        doReturn(null).when(appService).getAppDefinition("crm", "1");
        appService.formDataDao = mock(FormDataDao.class);

        Assertions.assertTrue(exportedEntries(appService, "crm_account").isEmpty());
        verify(appService.formDataDao, never()).find(any(String.class), any(String.class), any(), any(), any(), any(), any(), any());
    }
}
