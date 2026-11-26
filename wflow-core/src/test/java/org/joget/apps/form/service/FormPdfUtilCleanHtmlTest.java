package org.joget.apps.form.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

public class FormPdfUtilCleanHtmlTest {

    @Test
    public void scriptAndStyleNeverSurviveAsEscapedText() {
        String html = "<div class=\"form-section\"><span>A<style>.x{color:red}</style>"
            + "<script type=\"text/javascript\">if (a && b) { x(); }</script></span></div>";
        String out = FormPdfUtil.cleanFormHtml(html, false);
        assertFalse(out.contains("&lt;script"), out);
        assertFalse(out.contains("a && b") || out.contains("a &amp;&amp; b"), out);
        assertFalse(out.contains("color:red"), out);
    }

    @Test
    public void userTextWithAmpersandIsStillEscaped() {
        String html = "<div class=\"form-section\"><span>Tom & Jerry</span></div>";
        String out = FormPdfUtil.cleanFormHtml(html, false);
        assertTrue(out.contains("Tom &amp; Jerry"), out);
    }
}
