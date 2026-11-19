package org.joget.apps.form.service;

import java.io.File;
import java.nio.file.Files;
import org.joget.commons.util.SetupManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * Guards for the upload-directory path construction in {@link FileUtil}. A primary key of "." or
 * ".." (which SecurityUtil.normalizedFileName lets through) used to resolve the upload path to the
 * table directory or the app_formuploads root, so a store wrote outside the record directory and a
 * delete recursively removed every app's uploads.
 */
public class FileUtilUploadPathTest {
    private ApplicationContext originalFileUtilContext;

    private File baseDir;
    private File uploads;
    private MockedStatic<SetupManager> setupManagerStatic;

    @BeforeEach
    public void setUp() throws Exception {
        // restored, not nulled: Spring injects this static once per cached test context, and later test
        // classes in the same JVM reuse that context
        originalFileUtilContext = FileUtil.getApplicationContext();
        baseDir = Files.createTempDirectory("fileutil-test").toFile();
        uploads = new File(baseDir, "app_formuploads");

        SetupManager setupManager = mock(SetupManager.class);
        when(setupManager.getSettingValue("dataFileBasePath")).thenReturn(null);
        ApplicationContext context = mock(ApplicationContext.class);
        when(context.getBean("setupManager")).thenReturn(setupManager);
        new FileUtil().setApplicationContext(context);

        setupManagerStatic = mockStatic(SetupManager.class);
        setupManagerStatic.when(SetupManager::getBaseDirectory).thenReturn(baseDir.getAbsolutePath());
    }

    @AfterEach
    public void tearDown() throws Exception {
        setupManagerStatic.close();
        new FileUtil().setApplicationContext(originalFileUtilContext);
        deleteRecursively(baseDir);
    }

    private void deleteRecursively(File f) {
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) {
                deleteRecursively(c);
            }
        }
        f.delete();
    }

    private File seed(String relative) throws Exception {
        File file = new File(uploads, relative);
        file.getParentFile().mkdirs();
        Files.write(file.toPath(), "x".getBytes("UTF-8"));
        return file;
    }

    private void assertUploadPathRejected(String table, String pk) {
        try {
            FileUtil.getUploadPath(table, pk);
            fail("expected SecurityException for table=[" + table + "] pk=[" + pk + "]");
        } catch (SecurityException expected) {
            // ok
        }
    }

    @Test
    public void getUploadPathRejectsEscapingPrimaryKeys() {
        String[] bad = {
            // dot segments climb out of (or stay at) the table directory
            "..", ".", "a/./b", "./a", "a/.", "a/..", "a\\..", "..\\a",
            // Windows strips trailing dots and spaces, so these resolve to "." / ".." there
            ". ", ".. ", "a/.. /b", "a/. ", "...",
            // blank as a whole, or no non-blank segment: the record dir would be the table dir
            "", "   ", "/", "//", "\\", " / ", "/ /",
            "with\0nul", "%2e%2e", "%2E", "%2e%2e%2f", "%252e%252e"};
        for (String pk : bad) {
            assertUploadPathRejected("mytable", pk);
        }
        try {
            FileUtil.getUploadPath("mytable", null);
            fail("expected an exception for a null primary key");
        } catch (RuntimeException expected) {
            // ok: rejected (normalizedFileName fails on null before validation)
        }
    }

    /**
     * Legacy ids with empty or blank segments resolved to a record folder inside the table
     * directory before the fix; they must keep exactly the same path string (base + table + id),
     * so existing uploads stay reachable.
     */
    @Test
    public void getUploadPathKeepsPreFixPathForBlankSegmentIds() throws Exception {
        String prefix = uploads.getAbsolutePath() + File.separator + "app_fd_inv" + File.separator;
        String[] legacy = {"INV/", "A//B", "A/ /B", "/a", "a/", "\\a", "a\\\\b", " a", "a "};
        for (String pk : legacy) {
            String path = FileUtil.getUploadPath("app_fd_inv", pk);
            // pre-fix construction: base/app_formuploads/<table>/<id>/ with the id as-is
            assertEquals(prefix + pk + File.separator, path);
            File resolved = new File(path).getCanonicalFile();
            File table = new File(uploads, "app_fd_inv").getCanonicalFile();
            assertFalse(resolved.equals(table), "record dir must not be the table dir for [" + pk + "]");
            assertTrue(FileUtil.isWithinUploadBase(new File(path), "app_fd_inv"), "record dir must be inside the table dir for [" + pk + "]");
        }
        assertEquals(new File(uploads, "app_fd_inv/INV").getCanonicalFile(),
                new File(FileUtil.getUploadPath("app_fd_inv", "INV/")).getCanonicalFile());
        assertEquals(new File(uploads, "app_fd_inv/A/B").getCanonicalFile(),
                new File(FileUtil.getUploadPath("app_fd_inv", "A//B")).getCanonicalFile());
    }

    @Test
    public void storeAndGetFileWorkForBlankSegmentIds() throws Exception {
        File tmp = File.createTempFile("upload", ".txt", baseDir);
        FileUtil.storeFile(tmp, "app_fd_inv", "INV/");
        File stored = new File(uploads, "app_fd_inv/INV/" + tmp.getName());
        assertTrue(stored.exists());
        assertEquals(stored.getCanonicalFile(), FileUtil.getFile(tmp.getName(), "app_fd_inv", "INV/").getCanonicalFile());
    }

    @Test
    public void deleteFilesOfTrailingSlashIdRemovesOnlyThatRecordDirectory() throws Exception {
        File target = seed("app_fd_inv/INV/a.txt");
        File sibling = seed("app_fd_inv/rec2/b.txt");
        File otherApp = seed("app_fd_other/INV/c.txt");
        FileUtil.deleteFiles("app_fd_inv", "INV/");
        assertFalse(target.getParentFile().exists());
        assertTrue(new File(uploads, "app_fd_inv").isDirectory());
        assertTrue(sibling.exists());
        assertTrue(otherApp.exists());
    }

    @Test
    public void exportFormDataContinuesPastRowWithUnsafeId() throws Exception {
        seed("app_fd_inv/rec1/a.txt");
        seed("app_fd_inv/INV/b.txt");
        seed("app_fd_inv/c.txt"); // file directly in the table dir: must never be exported for a row

        org.joget.apps.form.model.FormRowSet rows = new org.joget.apps.form.model.FormRowSet();
        for (String id : new String[]{".", "rec1", "/", "INV/"}) {
            org.joget.apps.form.model.FormRow row = new org.joget.apps.form.model.FormRow();
            row.setId(id);
            rows.add(row);
        }
        org.joget.apps.form.dao.FormDataDao dao = mock(org.joget.apps.form.dao.FormDataDao.class);
        when(dao.find("app_fd_inv", "app_fd_inv", null, null, null, null, null, null)).thenReturn(rows);

        // exportFormData only exports the tables of the app's own forms, so the app owns app_fd_inv here
        org.joget.apps.app.model.AppDefinition appDef = new org.joget.apps.app.model.AppDefinition();
        appDef.setAppId("app");
        appDef.setVersion(1L);
        org.joget.apps.app.service.AppServiceImpl service = org.mockito.Mockito.spy(new org.joget.apps.app.service.AppServiceImpl());
        org.mockito.Mockito.doReturn(appDef).when(service).getAppDefinition("app", "1");
        org.joget.apps.app.dao.FormDefinitionDao formDefinitionDao = mock(org.joget.apps.app.dao.FormDefinitionDao.class);
        when(formDefinitionDao.getTableNameList(appDef)).thenReturn(java.util.Arrays.asList("app_fd_inv"));
        java.lang.reflect.Field field = org.joget.apps.app.service.AppServiceImpl.class.getDeclaredField("formDataDao");
        field.setAccessible(true);
        field.set(service, dao);
        field = org.joget.apps.app.service.AppServiceImpl.class.getDeclaredField("formDefinitionDao");
        field.setAccessible(true);
        field.set(service, formDefinitionDao);

        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(bytes);
        service.exportFormData("app", "1", zip, new String[]{"app_fd_inv"});
        zip.finish();
        zip.close();

        java.util.List<String> names = new java.util.ArrayList<String>();
        java.util.zip.ZipInputStream in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray()));
        for (java.util.zip.ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
            names.add(e.getName());
        }
        in.close();
        assertTrue(names.contains("data/app_fd_inv.json"), names.toString());
        assertTrue(names.contains("app_formuploads/app_fd_inv/rec1/a.txt"), names.toString());
        assertTrue(names.contains("app_formuploads/app_fd_inv/INV//b.txt"), names.toString());
        for (String n : names) {
            assertFalse(n.endsWith("/c.txt"), names.toString());
        }
    }

    @Test
    public void getUploadPathRejectsUnsafeTableNames() {
        String[] bad = {"..", ".", "", "a/b", "a\\b", "%2e%2e", "with\0nul"};
        for (String table : bad) {
            assertUploadPathRejected(table, "rec1");
        }
    }

    @Test
    public void getUploadPathAcceptsNormalAndNestedIds() {
        String prefix = baseDir.getAbsolutePath() + File.separator + "app_formuploads" + File.separator + "app_fd_inv" + File.separator;
        assertEquals(prefix + "3dc95ce6-7c6c-44b0-8597-57a9a9ba580c" + File.separator,
                FileUtil.getUploadPath("app_fd_inv", "3dc95ce6-7c6c-44b0-8597-57a9a9ba580c"));
        assertEquals(prefix + "Record 1" + File.separator, FileUtil.getUploadPath("app_fd_inv", "Record 1"));
        assertEquals(prefix + "id.with.dots" + File.separator, FileUtil.getUploadPath("app_fd_inv", "id.with.dots"));
        // ID generator formats such as INV/2026/0001 are stored as nested folders
        assertEquals(prefix + "INV/2026/0001" + File.separator, FileUtil.getUploadPath("app_fd_inv", "INV/2026/0001"));
        assertEquals(prefix + "a\\b" + File.separator, FileUtil.getUploadPath("app_fd_inv", "a\\b"));
    }

    @Test
    public void deleteFilesByElementUsesTheFormTable() throws Exception {
        File target = seed("app_fd_inv/rec1/a.txt");
        File other = seed("app_fd_other/rec1/b.txt");
        org.joget.apps.form.model.Form form = new org.joget.apps.form.model.Form();
        form.setProperty(org.joget.apps.form.service.FormUtil.PROPERTY_TABLE_NAME, "app_fd_inv");
        FileUtil.deleteFiles(form, "rec1");
        FileUtil.deleteFiles(form, "..");
        assertFalse(target.getParentFile().exists());
        assertTrue(other.exists());
    }

    @Test
    public void deleteFilesOnDotDotKeepsEveryOtherUpload() throws Exception {
        File sibling = seed("app_fd_inv/rec1/a.txt");
        File otherApp = seed("app_fd_other/rec9/b.txt");
        FileUtil.deleteFiles("app_fd_inv", "..");
        FileUtil.deleteFiles("app_fd_inv", ".");
        FileUtil.deleteFiles("app_fd_inv", "");
        FileUtil.deleteFiles("app_fd_inv", "/");
        FileUtil.deleteFiles("app_fd_inv", "//");
        FileUtil.deleteFiles("app_fd_inv", " / ");
        FileUtil.deleteFiles("app_fd_inv", "a/..");
        FileUtil.deleteFiles("app_fd_inv", ".. ");
        assertTrue(sibling.exists());
        assertTrue(otherApp.exists());
    }

    @Test
    public void deleteFilesRemovesOnlyTheRecordDirectory() throws Exception {
        File target = seed("app_fd_inv/rec1/a.txt");
        File sibling = seed("app_fd_inv/rec2/b.txt");
        File nested = seed("app_fd_inv/INV/2026/0001/c.txt");
        File nestedSibling = seed("app_fd_inv/INV/2026/0002/d.txt");
        FileUtil.deleteFiles("app_fd_inv", "rec1");
        FileUtil.deleteFiles("app_fd_inv", "INV/2026/0001");
        assertFalse(target.getParentFile().exists());
        assertFalse(nested.getParentFile().exists());
        assertTrue(sibling.exists());
        assertTrue(nestedSibling.exists());
    }

    @Test
    public void containmentRequiresStrictDescendantOfTableDirectory() throws Exception {
        seed("app_fd_inv/rec1/a.txt");
        seed("app_fd_other/rec9/b.txt");
        assertTrue(FileUtil.isWithinUploadBase(new File(uploads, "app_fd_inv/rec1"), "app_fd_inv"));
        assertFalse(FileUtil.isWithinUploadBase(new File(uploads, "app_fd_inv"), "app_fd_inv"));
        assertFalse(FileUtil.isWithinUploadBase(new File(uploads, "app_fd_inv/.."), "app_fd_inv"));
        assertFalse(FileUtil.isWithinUploadBase(uploads, "app_fd_inv"));
        assertFalse(FileUtil.isWithinUploadBase(new File(uploads, "app_fd_other/rec9"), "app_fd_inv"));
        assertFalse(FileUtil.isWithinUploadBase(baseDir, "app_fd_inv"));
    }

    @Test
    public void storeSkipsUploadedFilesOfARowWithNoId() throws Exception {
        File temp = new File(baseDir, "app_tempfile/t1/a.txt");
        temp.getParentFile().mkdirs();
        Files.write(temp.toPath(), "a".getBytes("UTF-8"));
        File blankTemp = new File(baseDir, "app_tempfile/t2/b.txt");
        blankTemp.getParentFile().mkdirs();
        Files.write(blankTemp.toPath(), "b".getBytes("UTF-8"));
        File spaceTemp = new File(baseDir, "app_tempfile/t3/c.txt");
        spaceTemp.getParentFile().mkdirs();
        Files.write(spaceTemp.toPath(), "c".getBytes("UTF-8"));

        org.joget.apps.form.model.FormRowSet rows = new org.joget.apps.form.model.FormRowSet();
        org.joget.apps.form.model.FormRow blank = new org.joget.apps.form.model.FormRow();
        blank.setId("");
        blank.putTempFilePath("file", "t2/b.txt");
        rows.add(blank);
        org.joget.apps.form.model.FormRow space = new org.joget.apps.form.model.FormRow();
        space.setId(" ");
        space.putTempFilePath("file", "t3/c.txt");
        rows.add(space);
        File nullTemp = new File(baseDir, "app_tempfile/t4/d.txt");
        nullTemp.getParentFile().mkdirs();
        Files.write(nullTemp.toPath(), "d".getBytes("UTF-8"));
        org.joget.apps.form.model.FormRow noId = new org.joget.apps.form.model.FormRow();
        noId.putTempFilePath("file", "t4/d.txt");
        rows.add(noId);
        org.joget.apps.form.model.FormRow named = new org.joget.apps.form.model.FormRow();
        named.setId("rec1");
        named.putTempFilePath("file", "t1/a.txt");
        rows.add(named);

        // a row with no id must not fail the save after its data was stored; its files are skipped
        FileUtil.storeFileFromFormRowSet(rows, "app_fd_inv", "rec1");

        assertTrue(new File(uploads, "app_fd_inv/rec1/a.txt").exists());
        assertFalse(new File(uploads, "app_fd_inv/b.txt").exists());
        assertFalse(new File(uploads, "app_fd_inv/c.txt").exists());
        assertTrue(blankTemp.exists());
        assertTrue(spaceTemp.exists());
        assertTrue(nullTemp.exists());
        assertFalse(new File(uploads, "app_fd_inv/null/d.txt").exists());
    }
}
