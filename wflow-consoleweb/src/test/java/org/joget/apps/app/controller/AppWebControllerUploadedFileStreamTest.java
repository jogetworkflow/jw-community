package org.joget.apps.app.controller;

import java.io.File;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Files that users upload into forms are served from this server, so one that could run script when
 * opened (HTML, SVG) must come back as a sandboxed attachment; images stay inline, and app resources
 * (designer-uploaded theme files) keep their existing behaviour.
 */
public class AppWebControllerUploadedFileStreamTest {

    private static MockHttpServletResponse stream(String fileName, boolean uploadedByUser) throws Exception {
        File dir = Files.createTempDirectory("stream").toFile();
        File file = new File(dir, fileName);
        Files.write(file.toPath(), "<script>document.title='x'</script>".getBytes("UTF-8"));
        try {
            MockHttpServletRequest request = new MockHttpServletRequest();
            MockHttpServletResponse response = new MockHttpServletResponse();
            new AppWebController().streamFile(request, response, file, fileName, null, uploadedByUser);
            return response;
        } finally {
            file.delete();
            dir.delete();
        }
    }

    @Test
    public void uploadedHtmlIsASandboxedAttachment() throws Exception {
        MockHttpServletResponse response = stream("x.html", true);
        assertTrue(response.getHeader("Content-Disposition").startsWith("attachment;"), response.getHeader("Content-Disposition"));
        assertEquals("sandbox", response.getHeader("Content-Security-Policy"));
        assertEquals("nosniff", response.getHeader("X-Content-Type-Options"));
    }

    @Test
    public void uploadedSvgIsASandboxedAttachment() throws Exception {
        MockHttpServletResponse response = stream("x.svg", true);
        assertTrue(response.getHeader("Content-Disposition").startsWith("attachment;"));
        assertEquals("sandbox", response.getHeader("Content-Security-Policy"));
    }

    @Test
    public void uploadedImageStaysInline() throws Exception {
        MockHttpServletResponse response = stream("x.png", true);
        assertTrue(response.getHeader("Content-Disposition").startsWith("inline;"));
        assertNull(response.getHeader("Content-Security-Policy"));
        assertEquals("nosniff", response.getHeader("X-Content-Type-Options"));
    }

    @Test
    public void appResourcesKeepTheirExistingBehaviour() throws Exception {
        MockHttpServletResponse response = stream("x.html", false);
        assertTrue(response.getHeader("Content-Disposition").startsWith("inline;"));
        assertNull(response.getHeader("Content-Security-Policy"));
        assertNull(response.getHeader("X-Content-Type-Options"));
    }

    @Test
    public void uploadedPdfStaysInline() throws Exception {
        MockHttpServletResponse response = stream("x.pdf", true);
        assertTrue(response.getHeader("Content-Disposition").startsWith("inline;"));
        assertNull(response.getHeader("Content-Security-Policy"));
    }

    @Test
    public void uploadedFileOfUnknownTypeIsASandboxedAttachment() throws Exception {
        MockHttpServletResponse response = stream("x.zzzunknown", true);
        assertTrue(response.getHeader("Content-Disposition").startsWith("attachment;"));
        assertEquals("sandbox", response.getHeader("Content-Security-Policy"));
    }
}
