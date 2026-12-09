package org.joget.apps.form.lib;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** File type check of the File Upload web service, including files with no extension. */
public class FileUploadFileTypeTest {

    @Test
    public void fileWithNoExtensionUploadsWhenNoTypeIsConfigured() {
        assertTrue(FileUpload.isAllowedFileType("qa2476_noext", ""), "used to fail with Range [-1, 12) out of bounds");
    }

    @Test
    public void fileWithNoExtensionIsRefusedWhenATypeIsConfigured() {
        assertFalse(FileUpload.isAllowedFileType("qa2476_noext", ".pdf;.png;"));
        assertFalse(FileUpload.isAllowedFileType("qa2476_noext", ".pdf"));
        assertFalse(FileUpload.isAllowedFileType("qa2476_noext", ";"));
    }

    @Test
    public void extensionsAreMatchedAsBefore() {
        assertTrue(FileUpload.isAllowedFileType("report.PDF", ".pdf;.png;"));
        assertTrue(FileUpload.isAllowedFileType("photo.png", ".pdf;.png"));
        assertFalse(FileUpload.isAllowedFileType("page.html", ".pdf;.png;"));
        assertTrue(FileUpload.isAllowedFileType("page.html", ""));
        assertFalse(FileUpload.isAllowedFileType("page.html", null), "a missing restriction refuses, as before");
    }
}
