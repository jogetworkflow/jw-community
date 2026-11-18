package org.joget.apps.form.service;

import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * A user-uploaded file served from this server must not be able to run script in the viewer's
 * session: HTML, SVG, XML and unknown types are download-only and sandboxed, while images, PDF,
 * plain text, audio and video stay viewable inline.
 */
public class FileUtilUploadedFileSafetyTest {

    @Test
    public void scriptCapableAndUnknownTypesAreDownloadOnly() {
        for (String type : new String[]{"text/html", "text/html;charset=UTF-8", "image/svg+xml", "application/xhtml+xml",
                "application/xml", "text/xml", "application/javascript", "application/octet-stream", "TEXT/HTML", null}) {
            assertTrue(FileUtil.isDownloadOnlyUploadType(type), String.valueOf(type));
        }
    }

    @Test
    public void imagesPdfTextAudioAndVideoStayInline() {
        for (String type : new String[]{"image/png", "image/jpeg", "image/gif", "image/webp", "application/pdf",
                "text/plain", "text/plain; charset=UTF-8", "text/csv", "video/mp4", "audio/mpeg", "IMAGE/PNG"}) {
            assertFalse(FileUtil.isDownloadOnlyUploadType(type), type);
        }
    }

    @Test
    public void downloadOnlyTypesGetNosniffAndSandbox() {
        HttpServletResponse response = mock(HttpServletResponse.class);
        assertTrue(FileUtil.setUploadedFileSafetyHeaders(response, "text/html"));
        verify(response).setHeader("X-Content-Type-Options", "nosniff");
        verify(response).setHeader("Content-Security-Policy", "sandbox");
    }

    @Test
    public void inlineTypesGetNosniffOnly() {
        HttpServletResponse response = mock(HttpServletResponse.class);
        assertFalse(FileUtil.setUploadedFileSafetyHeaders(response, "image/png"));
        verify(response).setHeader("X-Content-Type-Options", "nosniff");
        verify(response, never()).setHeader(eq("Content-Security-Policy"), anyString());
    }
}
