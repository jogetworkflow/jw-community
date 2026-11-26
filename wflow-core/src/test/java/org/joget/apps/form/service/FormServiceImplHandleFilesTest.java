package org.joget.apps.form.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import org.joget.apps.form.model.FormData;
import org.joget.commons.util.FileManager;
import org.joget.commons.util.FileStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.multipart.MultipartFile;

/**
 * Checks which uploaded files FormServiceImpl stores into the form data when a request is
 * marked as a direct submission for one form (API Builder addWithFiles / updateWithFiles,
 * JSON form store), and that unmarked requests keep the behaviour of #2071.
 * Run with -Dwflow.home pointing at a scratch directory: stored files land in its app_tempfile.
 */
public class FormServiceImplHandleFilesTest {

    private final FormServiceImpl formService = new FormServiceImpl();
    private MockHttpServletRequest request;

    @BeforeEach
    public void setUp() {
        request = new MockHttpServletRequest("POST", "/jw/api/form/f/addWithFiles");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        FileStore.clear();
    }

    @AfterEach
    public void tearDown() {
        FileStore.clear();
        RequestContextHolder.resetRequestAttributes();
    }

    @SuppressWarnings("unchecked")
    private static void putFiles(Map<String, MultipartFile[]> files) throws Exception {
        // FileStore.setFileMap reads the size limit from the Spring context; set the ThreadLocal directly
        Field f = FileStore.class.getDeclaredField("fileStore");
        f.setAccessible(true);
        ((ThreadLocal<Object>) f.get(null)).set(files);
    }

    private static Map<String, MultipartFile[]> fileMap(String field, String name, String content) {
        Map<String, MultipartFile[]> m = new HashMap<String, MultipartFile[]>();
        m.put(field, new MultipartFile[]{new MockMultipartFile(field, name, "text/plain", content.getBytes())});
        return m;
    }

    private static Map<String, String[]> params(String... kv) {
        Map<String, String[]> m = new HashMap<String, String[]>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], new String[]{kv[i + 1]});
        }
        return m;
    }

    private static void assertStored(FormData fd, String field, String name, String content) throws Exception {
        String[] values = fd.getRequestParameterValues(field);
        assertNotNull(values, field + " should carry the stored temp path");
        assertEquals(1, values.length);
        assertTrue(values[0].endsWith(name), "temp path ends with the file name: " + values[0]);
        File stored = new File(FileManager.getBaseDirectory(), values[0]);
        assertTrue(stored.isFile(), "stored file exists: " + stored);
        assertEquals(content, new String(java.nio.file.Files.readAllBytes(stored.toPath())));
        assertFalse(FileStore.getFileMap().containsKey(field), "processed file is removed from FileStore");
    }

    @Test
    public void directSubmissionStoresFileWhoseFieldIsNotARequestParameter() throws Exception {
        request.setAttribute(FormService.DIRECT_SUBMISSION, Boolean.TRUE);
        putFiles(fileMap("files", "a-direct.txt", "direct"));
        FormData fd = formService.retrieveFormDataFromRequestMap(new FormData(), params("name", "n1"));
        assertStored(fd, "files", "a-direct.txt", "direct");
        assertEquals("n1", fd.getRequestParameter("name"));
    }

    @Test
    public void directSubmissionWithEmptyKeyWorkaroundStoresExactlyOneFile() throws Exception {
        request.setAttribute(FormService.DIRECT_SUBMISSION, Boolean.TRUE);
        putFiles(fileMap("files", "b-both.txt", "both"));
        FormData fd = formService.retrieveFormDataFromRequestMap(new FormData(), params("name", "n2", "files", ""));
        assertStored(fd, "files", "b-both.txt", "both");
    }

    @Test
    public void unmarkedRequestLeavesFileOfAbsentFieldInFileStore() throws Exception {
        // #2071: a file the form has no parameter for belongs to another plugin on the page
        putFiles(fileMap("importFile", "c-other.xlsx", "other"));
        FormData fd = formService.retrieveFormDataFromRequestMap(new FormData(), params("name", "n3"));
        assertNull(fd.getRequestParameterValues("importFile"));
        assertTrue(FileStore.getFileMap().containsKey("importFile"), "file stays for its owner");
    }

    @Test
    public void unmarkedRequestStoresFileOfFieldThatIsARequestParameter() throws Exception {
        putFiles(fileMap("files", "d-param.txt", "param"));
        FormData fd = formService.retrieveFormDataFromRequestMap(new FormData(), params("files", ""));
        assertStored(fd, "files", "d-param.txt", "param");
    }

    @Test
    public void attributeOtherThanTrueIsIgnored() throws Exception {
        request.setAttribute(FormService.DIRECT_SUBMISSION, "true");
        putFiles(fileMap("files", "e-string.txt", "string"));
        FormData fd = formService.retrieveFormDataFromRequestMap(new FormData(), params("name", "n5"));
        assertNull(fd.getRequestParameterValues("files"));
        assertTrue(FileStore.getFileMap().containsKey("files"));
    }

    @Test
    public void noRequestOnThreadKeepsUnmarkedBehaviour() throws Exception {
        RequestContextHolder.resetRequestAttributes();
        putFiles(fileMap("files", "f-norequest.txt", "x"));
        FormData fd = formService.retrieveFormDataFromRequestMap(new FormData(), params("name", "n6"));
        assertNull(fd.getRequestParameterValues("files"));
        assertTrue(FileStore.getFileMap().containsKey("files"));
    }
}
