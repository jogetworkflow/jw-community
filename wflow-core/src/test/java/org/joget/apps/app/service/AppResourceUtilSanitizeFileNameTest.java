package org.joget.apps.app.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Verifies that uploaded app resource file names cannot carry quotes or markup.
 */
public class AppResourceUtilSanitizeFileNameTest {

    @Test
    public void quotesAndMarkupAreReplaced() {
        String name = AppResourceUtil.sanitizeFileName("x'-alert(document.domain)-'.png");
        Assertions.assertFalse(name.contains("'"), name);
        Assertions.assertEquals("x_-alert(document.domain)-_.png", name);
        Assertions.assertEquals("a_b_c__img_.png", AppResourceUtil.sanitizeFileName("a\"b<c><img>.png"));
    }

    @Test
    public void ordinaryNamesAreKept() {
        Assertions.assertEquals("logo.png", AppResourceUtil.sanitizeFileName("logo.png"));
        Assertions.assertEquals("report(1)-final_v2.pdf", AppResourceUtil.sanitizeFileName("report(1)-final_v2.pdf"));
        Assertions.assertEquals("my_file.txt", AppResourceUtil.sanitizeFileName("my file.txt"));
        Assertions.assertEquals("", AppResourceUtil.sanitizeFileName(null));
    }
}
