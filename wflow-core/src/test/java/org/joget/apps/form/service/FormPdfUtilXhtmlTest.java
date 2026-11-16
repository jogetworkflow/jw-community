package org.joget.apps.form.service;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.joget.apps.form.dao.XMLUtil;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The PDF generation parses the XHTML produced by toXHTML with the hardened document
 * builder, which resolves no DTD. The XHTML must therefore never reference an entity
 * other than the ones XML declares itself.
 */
public class FormPdfUtilXhtmlTest {

    private static final String DOCTYPE = "<!DOCTYPE html>";
    private static final String NBSP = String.valueOf((char) 0x00a0);
    private static final String COPYRIGHT = String.valueOf((char) 0x00a9);
    private static final String E_ACUTE = String.valueOf((char) 0x00e9);
    private static final String CHINESE = new String(new char[]{(char) 0x4e2d, (char) 0x6587});

    private Document parseSecurely(String xhtml) throws Exception {
        return XMLUtil.newSecureDocumentBuilder()
                .parse(new ByteArrayInputStream(xhtml.getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * jsoup pretty prints, so the text of an element carries the indentation around it.
     */
    private String divText(Document doc) {
        return doc.getElementsByTagName("div").item(0).getTextContent().trim();
    }

    @Test
    public void toXhtmlEmitsNoNamedEntity() {
        String xhtml = FormPdfUtil.toXHTML(DOCTYPE + "<html><body><div>a&nbsp;b &amp; c " + NBSP + " d</div></body></html>");
        assertFalse(xhtml.contains("&nbsp;"), "a named entity would need a DTD to be declared");
    }

    @Test
    public void nonBreakingSpaceSurvivesTheSecureParse() throws Exception {
        String xhtml = FormPdfUtil.toXHTML(DOCTYPE + "<html><body><div>a&nbsp;b</div></body></html>");
        assertEquals("a" + NBSP + "b", divText(parseSecurely(xhtml)));
    }

    /**
     * Known boundary: jsoup writes the content of style and script elements verbatim, so the
     * escape mode never reaches it. A named entity inside a caller-supplied stylesheet is
     * therefore still emitted as-is and would abort the parse.
     */
    @Test
    public void escapeModeDoesNotReachStyleContent() {
        String xhtml = FormPdfUtil.toXHTML(DOCTYPE + "<html><head><style type=\"text/css\">"
                + "div:before{content:'a&nbsp;b';}</style></head><body><div>x</div></body></html>");
        assertTrue(xhtml.contains("a&nbsp;b"), "jsoup no longer writes style content verbatim");
    }

    @Test
    public void escapedMarkupSurvivesTheSecureParse() throws Exception {
        String xhtml = FormPdfUtil.toXHTML(DOCTYPE + "<html><body><div>A&amp;B &lt;tag&gt; &eacute; " + CHINESE + " &copy;</div></body></html>");
        assertEquals("A&B <tag> " + E_ACUTE + " " + CHINESE + " " + COPYRIGHT, divText(parseSecurely(xhtml)));
    }
}
