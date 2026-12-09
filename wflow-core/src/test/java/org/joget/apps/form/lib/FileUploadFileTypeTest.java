package org.joget.apps.form.lib;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** File type check of the File Upload web service, including files with no extension. */
public class FileUploadFileTypeTest {

    @Test
    public void fileWithNoExtensionUploadsWhenNoTypeIsConfigured() {
        assertTrue("used to fail with Range [-1, 12) out of bounds", FileUpload.isAllowedFileType("qa2476_noext", ""));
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
        assertFalse("a missing restriction refuses, as before", FileUpload.isAllowedFileType("page.html", null));
    }
}
