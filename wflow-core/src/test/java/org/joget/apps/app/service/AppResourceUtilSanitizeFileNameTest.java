package org.joget.apps.app.service;

import org.junit.Assert;
import org.junit.Test;

/**
 * Verifies that uploaded app resource file names cannot carry quotes or markup.
 */
public class AppResourceUtilSanitizeFileNameTest {

    @Test
    public void quotesAndMarkupAreReplaced() {
        String name = AppResourceUtil.sanitizeFileName("x'-alert(document.domain)-'.png");
        Assert.assertFalse(name, name.contains("'"));
        Assert.assertEquals("x_-alert(document.domain)-_.png", name);
        Assert.assertEquals("a_b_c__img_.png", AppResourceUtil.sanitizeFileName("a\"b<c><img>.png"));
    }

    @Test
    public void ordinaryNamesAreKept() {
        Assert.assertEquals("logo.png", AppResourceUtil.sanitizeFileName("logo.png"));
        Assert.assertEquals("report(1)-final_v2.pdf", AppResourceUtil.sanitizeFileName("report(1)-final_v2.pdf"));
        Assert.assertEquals("my_file.txt", AppResourceUtil.sanitizeFileName("my file.txt"));
        Assert.assertEquals("", AppResourceUtil.sanitizeFileName(null));
    }
}
