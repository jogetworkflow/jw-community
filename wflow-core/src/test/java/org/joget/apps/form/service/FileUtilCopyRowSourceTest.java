package org.joget.apps.form.service;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.joget.apps.form.model.FormRow;
import org.joget.apps.form.model.FormRowSet;
import org.joget.commons.util.SetupManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * A grid row's copied-file reference ({copyRow}<rowId>/<file>) may only take a file from a row
 * confirmed to belong to the record being saved. A row id that only appears in the submitted rows
 * may be another record's row, and copying its file would disclose it.
 */
public class FileUtilCopyRowSourceTest {
    private ApplicationContext originalFileUtilContext;

    private File baseDir;
    private MockedStatic<SetupManager> setupManagerStatic;

    @BeforeEach
    public void setUp() throws Exception {
        // restored, not nulled: Spring injects this static once per cached test context, and later test
        // classes in the same JVM reuse that context
        originalFileUtilContext = FileUtil.getApplicationContext();
        baseDir = Files.createTempDirectory("copyrow-test").toFile();
        SetupManager setupManager = mock(SetupManager.class);
        ApplicationContext context = mock(ApplicationContext.class);
        when(context.getBean("setupManager")).thenReturn(setupManager);
        new FileUtil().setApplicationContext(context);
        setupManagerStatic = mockStatic(SetupManager.class);
        setupManagerStatic.when(SetupManager::getBaseDirectory).thenReturn(baseDir.getAbsolutePath());
        // files that exist, so a reference is only left unresolved because it was refused
        write("app_formuploads/t/original-1/a.pdf");
        write("app_formuploads/t/someone-elses-row/secret.pdf");
        write("app_formuploads/t/INV/2026/0001/secret.pdf");
        write("app_formuploads/t/INV/a\\b.pdf");
    }

    private void write(String path) throws Exception {
        File f = new File(baseDir, path);
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), "data".getBytes("UTF-8"));
    }

    @AfterEach
    public void clear() throws Exception {
        FileUtil.clearAllowedCopyRowSources();
        setupManagerStatic.close();
        new FileUtil().setApplicationContext(originalFileUtilContext);
        delete(baseDir);
    }

    private static void delete(File f) {
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) {
                delete(c);
            }
        }
        f.delete();
    }

    @Test
    public void aConfirmedRowsFileIsCopied() {
        FileUtil.setAllowedCopyRowSources(Arrays.asList("original-1"));
        assertNotEquals("{copyRow}original-1/a.pdf", resolve("{copyRow}original-1/a.pdf")[0]);
    }

    @Test
    public void onlyConfirmedRowsAreCopySources() {
        assertFalse(FileUtil.isAllowedCopyRowSource("any-row"), "nothing confirmed");
        FileUtil.setAllowedCopyRowSources(Arrays.asList("original-1"));
        assertTrue(FileUtil.isAllowedCopyRowSource("original-1"));
        assertFalse(FileUtil.isAllowedCopyRowSource("someone-elses-row"));
        assertFalse(FileUtil.isAllowedCopyRowSource(null));
        FileUtil.clearAllowedCopyRowSources();
        assertFalse(FileUtil.isAllowedCopyRowSource("original-1"), "cleared after the store");
    }

    private static String[] resolve(String reference) {
        FormRow row = new FormRow();
        row.setId("new-row");
        Map<String, String[]> temp = new HashMap<String, String[]>();
        temp.put("file", new String[]{reference});
        row.setTempFilePathMap(temp);
        FormRowSet rows = new FormRowSet();
        rows.add(row);
        FileUtil.resolveCopiedRowFiles(rows, "t");
        return row.getTempFilePathMap().get("file");
    }

    @Test
    public void aReferenceToAnUnconfirmedRowIsLeftUnresolved() {
        FileUtil.setAllowedCopyRowSources(Arrays.asList("original-1"));
        assertEquals("{copyRow}someone-elses-row/secret.pdf", resolve("{copyRow}someone-elses-row/secret.pdf")[0]);
    }

    @Test
    public void aFileNameWithAPathIsLeftUnresolvedEvenForAConfirmedRow() {
        // a row id like INV followed by 2026/0001/secret.pdf would reach the folder of row INV/2026/0001
        FileUtil.setAllowedCopyRowSources(Arrays.asList("INV"));
        assertEquals("{copyRow}INV/2026/0001/secret.pdf", resolve("{copyRow}INV/2026/0001/secret.pdf")[0]);
        assertEquals("{copyRow}INV/a\\b.pdf", resolve("{copyRow}INV/a\\b.pdf")[0]);
    }
}
