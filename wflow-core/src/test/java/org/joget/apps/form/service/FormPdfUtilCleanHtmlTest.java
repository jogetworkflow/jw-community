package org.joget.apps.form.service;

import org.junit.Assert;
import org.junit.Test;

public class FormPdfUtilCleanHtmlTest {

    @Test
    public void scriptAndStyleNeverSurviveAsEscapedText() {
        String html = "<div class=\"form-section\"><span>A<style>.x{color:red}</style>"
            + "<script type=\"text/javascript\">if (a && b) { x(); }</script></span></div>";
        String out = FormPdfUtil.cleanFormHtml(html, false);
        Assert.assertFalse(out, out.contains("&lt;script"));
        Assert.assertFalse(out, out.contains("a && b") || out.contains("a &amp;&amp; b"));
        Assert.assertFalse(out, out.contains("color:red"));
    }

    @Test
    public void userTextWithAmpersandIsStillEscaped() {
        String html = "<div class=\"form-section\"><span>Tom & Jerry</span></div>";
        String out = FormPdfUtil.cleanFormHtml(html, false);
        Assert.assertTrue(out, out.contains("Tom &amp; Jerry"));
    }
}
