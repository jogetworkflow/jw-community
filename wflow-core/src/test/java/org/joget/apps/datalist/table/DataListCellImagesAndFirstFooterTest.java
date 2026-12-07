package org.joget.apps.datalist.table;

import java.util.HashMap;
import java.util.List;
import org.joget.apps.datalist.model.DataList;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The images of a table PDF cell (Image Formatter output), and the PDF's first-page footer.
 */
public class DataListCellImagesAndFirstFooterTest {

    @Test
    public void imagesOfTheImageFormatterOutput() {
        // without a size: an img; with a size: a div with a background image
        List<DataListExportImages.CellImage> plain = DataListExportImages.cellImages("<img src=\"/jw/web/client/app/a/1/form/download/f/p1/red.png.?timestamp=1\" />");
        assertEquals(1, plain.size());
        assertEquals("/jw/web/client/app/a/1/form/download/f/p1/red.png.?timestamp=1", plain.get(0).src);
        assertEquals(0f, plain.get(0).width);

        List<DataListExportImages.CellImage> sized = DataListExportImages.cellImages(
                "<a href=\"x\" target=\"_blank\"> <div style=\"background-image:url('/a.png?timestamp=2');height:40px;width:60px;background-size:cover;\" /></div></a> "
                + "<div style=\"background-image:url('/b.png');padding-top:50%;height:0px;width:80px;\" /></div>");
        assertEquals(2, sized.size());
        assertEquals("/a.png?timestamp=2", sized.get(0).src);
        assertEquals(60f, sized.get(0).width);
        assertEquals(40f, sized.get(0).height);
        assertEquals(80f, sized.get(1).width, "a percentage height is no size");
        assertEquals(0f, sized.get(1).height);

        assertTrue(DataListExportImages.cellImages("plain text").isEmpty());
        assertTrue(DataListExportImages.cellImages(null).isEmpty());
    }

    @Test
    public void notAllowedImagesAreNotRead() {
        // another server, a path that is neither an app resource nor a form upload, a script URL
        assertNull(DataListExportImages.readImage("http://example.invalid/x.png"));
        assertNull(DataListExportImages.readImage("/jw/web/json/console/app/x"));
        assertNull(DataListExportImages.readImage("javascript:alert(1)"));
    }

    /** A valid 1x1 PNG. */
    private static final String PNG_DATA_URI = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFBQIAX8jx0gAAAABJRU5ErkJggg==";

    @Test
    public void aLinkIsReadOnceWhateverItsTimestamp() {
        DataListExportImages reader = new DataListExportImages();
        reader.read("/jw/web/app/a/1/resources/x.png.?timestamp=1");
        reader.read("/jw/web/app/a/1/resources/x.png.?timestamp=2");
        reader.read("/jw/web/app/a/1/resources/x.png");
        assertEquals(1, reader.reads);
        assertEquals("/jw/web/client/app/a/1/form/download/f/p1/red.png", DataListExportImages.key("/jw/web/client/app/a/1/form/download/f/p1/red.png.?timestamp=99"));
    }

    @Test
    public void aCellImageIsAFileOfTheServerNeverADataUri() {
        DataListExportImages reader = new DataListExportImages();
        assertNotNull(reader.read(PNG_DATA_URI), "a data URI in a header or footer is read");
        assertNull(new DataListExportImages().readCellImage(PNG_DATA_URI), "not from a cell's value");
        assertNull(new DataListExportImages().readCellImage("http://example.invalid/x.png"));
    }

    @Test
    public void onlyPngJpegGifAndBmpFilesAreImages() {
        assertTrue(DataListExportImages.isImage(java.util.Base64.getDecoder().decode(PNG_DATA_URI.substring(PNG_DATA_URI.indexOf(',') + 1))));
        assertTrue(DataListExportImages.isImage(new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0, 0, 0, 0, 0}));
        assertTrue(DataListExportImages.isImage("GIF89a\0\0".getBytes()));
        assertTrue(DataListExportImages.isImage("BM\0\0\0\0\0\0".getBytes()));
        // TIFF, SVG, HTML: not taken, whatever ImageIO could read
        assertTrue(!DataListExportImages.isImage(new byte[]{'I', 'I', 42, 0, 8, 0, 0, 0}));
        assertTrue(!DataListExportImages.isImage("<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes()));
        assertTrue(!DataListExportImages.isImage("<html><body>".getBytes()));
    }

    @Test
    public void anExportReadsAtMostMaxReadsSources() {
        DataListExportImages reader = new DataListExportImages();
        for (int i = 0; i < DataListExportImages.MAX_READS + 50; i++) {
            reader.read("/jw/web/app/a/1/resources/x" + i + ".png");
        }
        assertEquals(DataListExportImages.MAX_READS, reader.reads);
    }

    @Test
    public void aHugeSizeFromRowDataIsBounded() {
        List<DataListExportImages.CellImage> images = DataListExportImages.cellImages(
                "<div style=\"background-image:url('/a.png');width:9999999999999999999999999999999999999999999px;height:30px\"></div>");
        assertEquals(DataListExportImages.MAX_CELL_IMAGE_PX, images.get(0).width);
        assertTrue(Float.isFinite(images.get(0).width));
    }

    @Test
    public void anImageOnEveryRowIsInlinedWithinTheLimit() {
        // a 1x1 PNG on many rows: each use counts towards the inlined characters
        DataListExportImages reader = new DataListExportImages();
        reader.inlineLimit = PNG_DATA_URI.length() * 5L;
        StringBuilder html = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            html.append("<img src=\"").append(PNG_DATA_URI).append("\">");
        }
        String out = reader.inline(html.toString());
        assertEquals(5, out.split("<img", -1).length - 1, "five fit, the rest are removed");
    }

    private static DataList list() {
        DataList dataList = new DataList();
        dataList.setId("people");
        dataList.setProperty("id", "people");
        dataList.setRequestParamMap(new HashMap<String, String[]>());
        return dataList;
    }

    @Test
    public void theFirstPageFooterIsForAPdfWithTheFooterOnEveryPage() {
        DataList dataList = list();
        dataList.setProperty(DataListExportSettings.PROPERTY_FIRST_PAGE_FOOTER_TEXT, "<p>First page footer</p>");
        DataListExportSettings settings = new DataListExportSettings(dataList);
        assertNotNull(settings.getFirstPageFooterHtml(DataListMediaType.PDF));
        assertTrue(settings.getFirstPageFooterHtml(DataListMediaType.PDF).contains("First page footer"));
        assertNull(settings.getFirstPageFooterHtml(DataListMediaType.CSV), "PDF only");
        assertNull(settings.getFirstPageFooterHtml(DataListMediaType.EXCEL));
        assertTrue(settings.isHeaderFooterTextSet(), "counts as header/footer text (the dialog's option)");

        DataList once = list();
        once.setProperty(DataListExportSettings.PROPERTY_FIRST_PAGE_FOOTER_TEXT, "<p>First page footer</p>");
        once.setProperty(DataListExportSettings.PROPERTY_FOOTER_AT_END, "true");
        assertNull(new DataListExportSettings(once).getFirstPageFooterHtml(DataListMediaType.PDF), "the footer once after the table: no page footers");

        assertNull(new DataListExportSettings(list()).getFirstPageFooterHtml(DataListMediaType.PDF), "not set");
    }
}
