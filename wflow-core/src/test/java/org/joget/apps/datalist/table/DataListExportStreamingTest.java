package org.joget.apps.datalist.table;

import java.io.File;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterConfig;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The export filter hands the datalist an output that streams the export straight to the response,
 * replacing whatever the page wrote, without holding the whole file in memory.
 */
public class DataListExportStreamingTest {

    private static DataListExportFilter filter() throws ServletException {
        DataListExportFilter filter = new DataListExportFilter();
        filter.init(new MockFilterConfig());
        return filter;
    }

    private static MockHttpServletRequest exportRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/web/userview/a/b/_/c");
        request.addParameter(DataListTableParameters.PARAMETER_EXPORTING, "1");
        request.addParameter("d-3993561-e", "1");
        return request;
    }

    private static DataListExportOutput output(ServletRequest request) {
        Map<String, Object> bean = (Map<String, Object>) request.getAttribute(DataListTableParameters.EXPORT_CONTENT_ATTRIBUTE);
        return (DataListExportOutput) bean.get(DataListTableParameters.BEAN_OUTPUT);
    }

    @Test
    public void textExportReplacesThePage() throws Exception {
        MockHttpServletRequest request = exportRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain page = (req, res) -> {
            res.setContentType("text/html;charset=UTF-8");
            ((HttpServletResponse) res).setHeader("X-Page", "1");
            res.getWriter().write("<html>page before the table");
            Writer writer = output(req).openWriter("text/csv;charset=UTF-8", "export.csv");
            writer.write("a,b\né,2\n");
            writer.flush();
            res.getWriter().write("page after the table</html>");
        };
        filter().doFilter(request, response, page);

        assertEquals("a,b\né,2\n", response.getContentAsString(StandardCharsets.UTF_8));
        assertEquals("text/csv;charset=UTF-8", response.getContentType());
        assertEquals("attachment; filename=\"export.csv\"", response.getHeader("Content-Disposition"));
        assertNull(response.getHeader("X-Page"), "headers the page set before the export are dropped");
        assertNull(request.getAttribute(DataListTableParameters.EXPORT_CONTENT_ATTRIBUTE) instanceof Map
                ? ((Map) request.getAttribute(DataListTableParameters.EXPORT_CONTENT_ATTRIBUTE)).get(DataListTableParameters.BEAN_OUTPUT) : null,
                "the output is not left in the request");
    }

    @Test
    public void binaryExportIsStreamed() throws Exception {
        MockHttpServletRequest request = exportRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain page = (req, res) -> {
            res.getWriter().write("<html>");
            OutputStream stream = output(req).openStream("application/pdf;charset=UTF-8", "export.pdf");
            stream.write(new byte[]{1, 2, 3});
            stream.flush();
        };
        filter().doFilter(request, response, page);

        assertEquals(3, response.getContentAsByteArray().length);
        assertEquals("application/pdf;charset=UTF-8", response.getContentType());
    }

    @Test
    public void exportWithoutCharsetGetsThePageCharset() throws Exception {
        MockHttpServletRequest request = exportRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain page = (req, res) -> {
            res.setContentType("text/html;charset=ISO-8859-1");
            output(req).openStream("application/x-test", null).flush();
        };
        filter().doFilter(request, response, page);
        assertTrue(response.getContentType().startsWith("application/x-test"));
        assertEquals("ISO-8859-1", response.getCharacterEncoding());
        assertNull(response.getHeader("Content-Disposition"));
    }

    @Test
    public void errorPageReplacesTheExport() throws Exception {
        MockHttpServletRequest request = exportRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain page = (req, res) -> {
            res.getWriter().write("<html>page");
            output(req).sendError(HttpServletResponse.SC_FORBIDDEN, "Not <allowed>");
        };
        filter().doFilter(request, response, page);
        assertEquals(403, response.getStatus());
        String body = response.getContentAsString();
        assertTrue(body.contains("Not &lt;allowed&gt;"), body);
        assertFalse(body.contains("page"));
    }

    @Test
    public void failedExportIsAServerErrorNotAShortFile() throws Exception {
        MockHttpServletRequest request = exportRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain page = (req, res) -> {
            DataListExportOutput output = output(req);
            Writer writer = output.openWriter("text/csv;charset=UTF-8", "export.csv");
            writer.write("a,b\n");
            writer.flush();
            output.failed(new IllegalStateException("database gone"));
        };
        filter().doFilter(request, response, page);
        assertEquals(500, response.getStatus());
        assertNull(response.getHeader("Content-Disposition"));
        assertFalse(response.getContentAsString().contains("a,b"));
    }

    @Test
    public void largeExportIsSpooledToATemporaryFileAndDeleted() throws Exception {
        SpooledExportOutput output = new SpooledExportOutput(16);
        Writer writer = output.openWriter("text/csv;charset=UTF-8", "export.csv");
        StringBuilder expected = new StringBuilder();
        for (int i = 0; i < 1000; i++) {
            String line = "row " + i + ",\u00e9\u4f60\n";
            expected.append(line);
            writer.write(line);
        }
        writer.flush();
        assertTrue(output.isOnDisk());
        java.io.ByteArrayOutputStream copy = new java.io.ByteArrayOutputStream();
        output.writeTo(copy);
        assertEquals(expected.toString(), copy.toString("UTF-8"));
        assertEquals(copy.size(), output.getLength());
        File[] before = tempFiles();
        output.dispose();
        assertEquals(before.length - 1, tempFiles().length, "the temporary file is deleted");
    }

    @Test
    public void temporaryFileIsReadableByTheServerUserOnly() throws Exception {
        java.nio.file.FileSystem fs = java.nio.file.FileSystems.getDefault();
        org.junit.jupiter.api.Assumptions.assumeTrue(fs.supportedFileAttributeViews().contains("posix"));
        File[] before = tempFiles();
        SpooledExportOutput output = new SpooledExportOutput(4);
        output.openStream("application/pdf", "export.pdf").write(new byte[64]);
        File created = null;
        for (File f : tempFiles()) {
            if (!java.util.Arrays.asList(before).contains(f)) {
                created = f;
            }
        }
        assertTrue(created != null);
        assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(java.nio.file.Files.getPosixFilePermissions(created.toPath())));
        output.dispose();
        assertFalse(created.exists());
    }

    @Test
    public void exportIsNotAppendedToACommittedPage() throws Exception {
        MockHttpServletRequest request = exportRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain page = (req, res) -> {
            Writer writer = output(req).openWriter("text/csv;charset=UTF-8", "export.csv");
            writer.write("a,b\n");
            writer.flush();
            // something wrote past the filter's buffer and sent the response
            response.getWriter().write("sent");
            response.flushBuffer();
        };
        filter().doFilter(request, response, page);
        assertEquals("sent", response.getContentAsString());
        assertNull(response.getHeader("Content-Disposition"));
    }

    @Test
    public void smallExportStaysInMemory() throws Exception {
        SpooledExportOutput output = new SpooledExportOutput();
        output.openStream("application/pdf", "export.pdf").write(new byte[]{1, 2});
        assertFalse(output.isOnDisk());
        assertEquals(2, output.getLength());
        output.dispose();
    }

    private static File[] tempFiles() {
        File[] files = new File(System.getProperty("java.io.tmpdir")).listFiles((dir, name) -> name.startsWith("datalist-export-"));
        return files != null ? files : new File[0];
    }

    @Test
    public void failureBeforeAnythingWasSentIsAServerError() throws Exception {
        MockHttpServletRequest request = exportRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain page = (req, res) -> {
            DataListExportOutput output = output(req);
            output.openWriter("text/csv;charset=UTF-8", "export.csv");
            output.failed(new IllegalStateException("formatter failed"));
        };
        filter().doFilter(request, response, page);
        assertEquals(500, response.getStatus());
        assertNull(response.getHeader("Content-Disposition"));
    }

    @Test
    public void outputCanOnlyBeOpenedOnce() throws Exception {
        MockHttpServletRequest request = exportRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain page = (req, res) -> {
            DataListExportOutput output = output(req);
            output.openWriter("text/csv;charset=UTF-8", "export.csv");
            assertThrows(IllegalStateException.class, () -> output.openStream("application/pdf", "export.pdf"));
        };
        filter().doFilter(request, response, page);
    }

    @Test
    public void pageWithoutExportIsWrittenUnchanged() throws Exception {
        MockHttpServletRequest request = exportRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain page = (req, res) -> {
            res.setContentType("text/html;charset=UTF-8");
            res.getWriter().write("<html>no list exported</html>");
        };
        filter().doFilter(request, response, page);
        assertEquals("<html>no list exported</html>", response.getContentAsString());
    }

    @Test
    public void nonAsciiFileNameGetsTheUtf8Form() {
        assertEquals("attachment; filename=\"export.csv\"", ResponseExportOutput.contentDisposition("export.csv"));
        assertEquals("attachment; filename=\"__.csv\"; filename*=UTF-8''%E6%8A%A5%E5%91%8A.csv", ResponseExportOutput.contentDisposition("\u62a5\u544a.csv"));
        assertEquals("attachment; filename=\"Caf_ 1.csv\"; filename*=UTF-8''Caf%C3%A9%201.csv", ResponseExportOutput.contentDisposition("Caf\u00e9 1.csv"));
    }

    @Test
    public void directOutputWithoutTheFilterRefusesACommittedResponse() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.getWriter().write("x");
        response.flushBuffer();
        ResponseExportOutput output = new ResponseExportOutput(response, response::getCharacterEncoding);
        assertThrows(IllegalStateException.class, () -> output.openWriter("text/csv;charset=UTF-8", "export.csv"));
    }
}
