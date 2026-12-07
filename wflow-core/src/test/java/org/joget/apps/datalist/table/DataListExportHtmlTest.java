package org.joget.apps.datalist.table;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.joget.apps.datalist.model.DataList;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Export header and footer HTML: what is kept, how it reads as styled lines and as plain text.
 */
public class DataListExportHtmlTest {

    @Test
    public void scriptsEventsAndOtherServersAreRemoved() {
        String html = "<p onclick='x()'>Hi<script>alert(1)</script></p>"
                + "<img src='http://evil.example/x.png'><img src='//evil.example/y.png'><img src='javascript:alert(1)'>"
                + "<a href='http://evil.example'>link</a><iframe src='http://evil.example'></iframe>"
                + "<span style=\"background-image:url(http://evil.example/z); color:#ff0000\">red</span>"
                + "<link rel='stylesheet' href='http://evil.example/s.css'><style>@import url(http://evil.example)</style>";
        String clean = DataListExportHtml.sanitize(html);
        assertFalse(clean.contains("evil"), clean);
        assertFalse(clean.contains("script"), clean);
        assertFalse(clean.contains("onclick"), clean);
        assertFalse(clean.contains("iframe"), clean);
        assertFalse(clean.contains("url("), clean);
        assertTrue(clean.contains("<p>Hi</p>"), clean);
        assertTrue(clean.contains("color: #ff0000"), clean);
        assertTrue(clean.contains("link"), "the link text stays, without the link: " + clean);
    }

    @Test
    public void imagesFromDataUrisAndThisServerAreKept() {
        String data = "data:image/png;base64,iVBORw0KGgo=";
        String clean = DataListExportHtml.sanitize("<img src=\"" + data + "\" width=\"80\"><img src=\"/jw/web/app/crm/1/resources/logo.png\"><img src=\"/jw/../etc/passwd\">");
        assertTrue(clean.contains(data), clean);
        assertTrue(clean.contains("/jw/web/app/crm/1/resources/logo.png"), clean);
        assertFalse(clean.contains("passwd"), clean);
        assertFalse(DataListExportHtml.isSafeImageSource("data:text/html;base64,PHNjcmlwdD4="));
        assertFalse(DataListExportHtml.isSafeImageSource("/x\\..\\y"));
    }

    @Test
    public void linesKeepTheirStyles() {
        String html = DataListExportHtml.sanitize("<h1 style=\"text-align: center\">Sales</h1>"
                + "<p style=\"text-align: right\"><strong>Bold</strong> <em>it</em> <span style=\"font-size: 18pt; color: rgb(0, 128, 0)\">big</span></p>"
                + "<p>one<br>two</p>");
        List<DataListExportHtml.Block> blocks = DataListExportHtml.toBlocks(html);
        assertEquals(4, blocks.size());
        assertEquals("center", blocks.get(0).align);
        assertTrue(blocks.get(0).runs.get(0).bold, "headings are bold");
        assertEquals(20f, blocks.get(0).runs.get(0).size);
        DataListExportHtml.Block styled = blocks.get(1);
        assertEquals("right", styled.align);
        assertEquals("Bold it big", styled.getText());
        assertTrue(styled.runs.get(0).bold);
        assertTrue(styled.runs.get(2).italic);
        DataListExportHtml.Run big = styled.runs.get(styled.runs.size() - 1);
        assertEquals(18f, big.size);
        assertEquals("#008000", big.color);
        assertEquals("one", blocks.get(2).getText());
        assertEquals("two", blocks.get(3).getText());
    }

    @Test
    public void plainTextHasOneLinePerLine() {
        assertEquals("Sales\nBold it\none\ntwo", DataListExportHtml.toPlainText(DataListExportHtml.sanitize("<h2>Sales</h2><p><b>Bold</b> it</p><p>one<br/>two</p><img src='data:image/png;base64,AA=='>")));
        assertEquals("a < b & \"c\"\nnext", DataListExportHtml.toPlainText(DataListExportHtml.sanitize(DataListExportHtml.toHtml("a < b & \"c\"\nnext"))));
    }

    @Test
    public void plainTextIsEscapedNotRead() {
        assertFalse(DataListExportHtml.isHtml("a < b"));
        assertTrue(DataListExportHtml.isHtml("<p>x</p>"));
        assertEquals("<b>x</b>", DataListExportHtml.toHtml("<b>x</b>"), "HTML is kept as HTML");
        assertEquals("1 &lt; 2<br/>3", DataListExportHtml.toHtml("1 < 2\n3"), "plain text: < is escaped, & is left alone");
        assertEquals("Report <draft> 1 < 2 R&D", DataListExportHtml.toPlainText(DataListExportHtml.sanitize(DataListExportHtml.toHtml("Report <draft> 1 < 2 R&D"))));
        // "a<b and c>d" is a <b> tag with attributes: such text reads as HTML, as a browser would read it
        assertEquals("a & b", DataListExportHtml.toPlainText(DataListExportHtml.sanitize(DataListExportHtml.toHtml("a &amp; b"))), "an entity-encoded value is not encoded twice");
        assertEquals("Ref: A1", DataListExportHtml.toPlainText(DataListExportHtml.sanitize(DataListExportHtml.toHtml("Ref: <code>A1</code>"))), "a hash value with <code> reads as HTML, not as a literal tag");
        assertEquals("Name\nOwen\nAge\n3", DataListExportHtml.toPlainText(DataListExportHtml.sanitize("<dl><dt>Name</dt><dd>Owen</dd><dt>Age</dt><dd>3</dd></dl>")), "definition list items are lines");
        assertEquals("1 &lt; 2<br/>3", DataListExportHtml.textToHtml("1 < 2\n3"), "text given as text is escaped");
    }

    @Test
    public void cssLoadsNothing() {
        String css = DataListExportHtml.sanitizeCss("@import url(http://evil.example/a.css); .card{background:url('http://evil.example/b.png') no-repeat; color:red}"
                + " .logo{background:url(data:image/png;base64,AA==)} </style><script>x</script> @font-face{src:url(http://evil.example/f.woff)}");
        // what is left of an address is inert text: no url( (other than the image data URI), @import or @font-face
        assertNoLoad(css.replace("url(data:image/png;base64,AA==)", ""));
        assertFalse(css.contains("<"), css);
        assertTrue(css.contains("color:red"), css);
        assertTrue(css.contains("data:image/png;base64,AA=="), css);
    }

    @Test
    public void headerHtmlFromTheSettingsIsSafe() {
        DataList dataList = new DataList();
        dataList.setId("people");
        dataList.setProperty("id", "people");
        // as the properties map hands it over: the request value already escaped as HTML
        dataList.setProperty(DataListExportSettings.PROPERTY_HEADER_TEXT, "<h1 onmouseover='x()'>Report for &lt;img src=x onerror=alert(1)&gt; #envVariable.secret#</h1><script>bad()</script>");
        dataList.setRequestParamMap(new HashMap<String, String[]>());
        DataListExportSettings settings = new DataListExportSettings(dataList);
        String html = settings.getHeaderHtml(DataListMediaType.PDF);
        assertFalse(html.contains("<img"), html);
        assertFalse(html.contains("script"), html);
        assertFalse(html.contains("onmouseover"), html);
        assertEquals("Report for <img src=x onerror=alert(1)> #envVariable.secret#", settings.getHeaderText(DataListMediaType.CSV), "values stay text; no second hash variable pass");
        assertNull(settings.getFooterHtml(DataListMediaType.PDF));
        assertFalse(settings.isRepeatHeader());
        assertTrue(settings.isRepeatFooter(), "the footer is on every page unless the list says otherwise");
    }

    @Test
    public void templatePdfImagesAreReadInTheServerOrDropped() {
        String data = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png(40, 20));
        String html = DataListExportHtml.sanitize("<p><img src=\"" + data + "\"><img src=\"/jw/web/client/app/crm/1/form/download/f/r1/photo.png\"><img src=\"/jw/web/app/other/1/resources/logo.png\"></p>");
        String inlined = new DataListExportImages().inline(html);
        assertEquals(1, inlined.split("<img", -1).length - 1, inlined);
        assertTrue(inlined.contains(data), "the data URI stays");
        assertFalse(inlined.contains("/jw/web/"), "uploaded files and other apps' resources are not fetched: " + inlined);
    }

    @Test
    public void rightToLeftLinesAreMarked() {
        List<DataListExportHtml.Block> blocks = DataListExportHtml.toBlocks(DataListExportHtml.sanitize(
                "<p>\u062a\u0642\u0631\u064a\u0631 2026</p><p dir=\"rtl\">Sales</p><p style=\"text-align: start\">\u05d3\u05d5\u05d7</p><p>English</p>"));
        assertTrue(blocks.get(0).rtl, "Arabic text");
        assertTrue(blocks.get(1).rtl, "dir=rtl");
        assertTrue(blocks.get(2).rtl);
        assertEquals("right", blocks.get(2).align, "start is the right side of a right-to-left line");
        assertFalse(blocks.get(3).rtl);
        assertEquals("left", blocks.get(3).align);
    }

    private static byte[] png(int w, int h) {
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", out);
            return out.toByteArray();
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    public void cssPiecesCannotJoinUpIntoAUrlOrImport() {
        String[] attacks = {
            "body{background-image:ur\\ur\\ll(http://169.254.169.254/x)}",
            "body{background:ururll(http://evil.example/x)}",
            "@imp@imp@import;ort;ort 'file:///etc/passwd';",
            "@font-face{src:url(http://evil.example/f.woff)} @fo@font-face{}nt-face{src:u\\rl(http://evil.example/g)}",
            "a{background:URL( 'http://evil.example' )}",
        };
        for (String attack : attacks) {
            String css = DataListExportHtml.sanitizeCss(attack);
            assertFalse(java.util.regex.Pattern.compile("(?i)url\\s*\\(|@import|@font-face").matcher(css).find(), attack + " -> " + css);
            assertFalse(css.contains("evil") && css.toLowerCase().contains("url("), css);
        }
        assertEquals(".curly{color:red}", DataListExportHtml.sanitizeCss(".curly{color:red}"), "the letters u, r, l alone are fine");
    }

    @Test
    public void textWithAngleBracketsIsText() {
        assertFalse(DataListExportHtml.isHtml("Report <draft>"));
        assertTrue(DataListExportHtml.isHtml("Report <b>final</b>"));
    }

    @Test
    public void imagePathsHaveNoQuery() {
        assertFalse(DataListExportHtml.isSafeImageSource("/jw/web/x?a=/web/client/app/&b=/form/download/"));
        assertFalse(DataListExportHtml.isSafeImageSource("/jw/web/x#/form/download/"));
        assertTrue(DataListExportHtml.isSafeImageSource("/jw/web/client/app/crm/1/form/download/f/r1/photo.png"));
    }

    @Test
    public void listHtmlForATemplatePdfIsNotCutAtTheHeaderLimit() {
        StringBuilder html = new StringBuilder();
        while (html.length() < DataListExportHtml.MAX_HTML_LENGTH + 1000) {
            html.append("<div class=\"card\">row</div>");
        }
        html.append("<div class=\"card\">last</div>");
        assertTrue(DataListExportHtml.sanitize(html.toString(), DataListExportHtml.MAX_BODY_LENGTH).contains("last"));
        assertFalse(DataListExportHtml.sanitize(html.toString()).contains("last"), "the header limit still applies to headers");
    }

    @Test
    public void cssCannotHideALoadInNulsOrDeepNesting() {
        assertNoLoad(DataListExportHtml.sanitizeCss("a{background:u\u0000rl(http://evil.example/x)}"));
        assertNoLoad(DataListExportHtml.sanitizeCss("@imp\u0000ort 'http://evil.example/x.css';"));
        assertNoLoad(DataListExportHtml.sanitizeCss("@font-f\u0000ace{src:url(http://evil.example/f)}"));
        StringBuilder nested = new StringBuilder("('http://evil.example/x')");
        for (int i = 0; i < 40; i++) {
            nested.insert(0, "ur").insert(nested.indexOf("("), "l");
        }
        assertNoLoad(DataListExportHtml.sanitizeCss("a{background:" + nested + "}"));
        StringBuilder imports = new StringBuilder("ort 'http://evil.example/y.css';");
        for (int i = 0; i < 40; i++) {
            imports.insert(0, "@imp").append("");
        }
        assertNoLoad(DataListExportHtml.sanitizeCss(imports.toString()));
        assertEquals("a{background:url(data:image/png;base64,AA==)}", DataListExportHtml.sanitizeCss("a{background:url('data:image/png;base64,AA==')}"));
    }

    private static void assertNoLoad(String css) {
        assertFalse(java.util.regex.Pattern.compile("(?i)url\\s*\\(|@import|@font-face").matcher(css).find(), css);
    }

    @Test
    public void cssCannotHideALoadInCharactersThePdfDropsLater() {
        for (String c : new String[]{"\uFFFF", "\uFFFE", "\uD800", "\u0085", "\u0000"}) {
            String css = DataListExportHtml.sanitizeCss("a{background:u" + c + "rl(http://evil.example/x)} @font-f" + c + "ace{src:u" + c + "rl(http://evil.example/f)}");
            // what the PDF code does next: drop every XML-illegal character
            String later = css.replaceAll("[^\u0009\r\n\u0020-\uD7FF\uE000-\uFFFD\ud800\udc00-\udbff\udfff]", "");
            assertNoLoad(later);
        }
        assertFalse(DataListExportHtml.sanitizeCss("a{content:']]>'}").contains("]]>"));
        assertEquals("ul > li{color:red}", DataListExportHtml.sanitizeCss("ul > li{color:red}"), "the child combinator stays");
    }

    @Test
    public void hostileCssIsCleanedQuickly() {
        String[] inputs = {
            new String(new char[16000]).replace("\0", "url") + "(",
            new String(new char[40000]).replace("\0", "url("),
            new String(new char[80000]).replace("\0", "<"),
            new String(new char[300000]).replace("\0", "a{b:c}"),
            new String(new char[40000]).replace("\0", "a{background:url(data:image/png;base64,A)}"),
        };
        for (String input : inputs) {
            long start = System.nanoTime();
            assertNoLoad(DataListExportHtml.sanitizeCss(input).replace("url(data:image/png;base64,A)", ""));
            long ms = (System.nanoTime() - start) / 1_000_000;
            assertTrue(ms < 3000, "took " + ms + " ms for " + input.length() + " characters");
        }
    }

    @Test
    public void anImageOnEveryRowCountsOnceAgainstTheBudget() {
        // about 30 KB of image data, 1,000 times: 30 MB if counted per use, 30 KB once
        java.awt.image.BufferedImage noise = new java.awt.image.BufferedImage(120, 120, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.util.Random random = new java.util.Random(1);
        for (int x = 0; x < 120; x++) {
            for (int y = 0; y < 120; y++) {
                noise.setRGB(x, y, random.nextInt());
            }
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try {
            javax.imageio.ImageIO.write(noise, "png", out);
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
        assertTrue(out.size() > 25_000, "image size " + out.size());
        String src = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(out.toByteArray());
        DataListExportImages images = new DataListExportImages();
        for (int i = 0; i < 1000; i++) {
            assertTrue(images.read(src) != null, "row " + i);
        }
        assertEquals(1, images.reads, "the repeated image is read once");
        // a source that cannot be read is read once and stays refused
        assertNull(images.read("/jw/web/app/other/1/resources/x.png"));
        assertNull(images.read("/jw/web/app/other/1/resources/x.png"));
        assertEquals(2, images.reads, "the refused source is read once");
    }
}
