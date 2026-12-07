package org.joget.apps.displaytag.export;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.joget.apps.datalist.model.DataList;
import org.joget.apps.datalist.model.DataListColumn;
import org.joget.apps.datalist.table.DataListExportHtml;
import org.joget.apps.datalist.table.DataListExportSettings;
import org.joget.apps.datalist.table.DataListMediaType;
import org.joget.apps.datalist.table.DataListTableColumn;
import org.joget.apps.datalist.table.DataListTableModel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Export Header and Export Footer text in the four built-in exports, and the same files as before
 * when there is none.
 */
public class ExportHeaderFooterTextTest {

    private static final String HEADER = "=HYPERLINK(\"x\") Sales\n-2026 <b>&</b>";
    private static final String FOOTER = "@end, of \"report\"";

    private static DataListTableModel model(DataListMediaType media) {
        return model(media, 2);
    }

    private static DataListTableModel model(DataListMediaType media, int rowCount) {
        DataListColumn id = new DataListColumn("id", "ID", false);
        DataListColumn name = new DataListColumn("name", "Name", false);
        DataList dataList = new DataList();
        dataList.setId("people");
        dataList.setProperty("id", "people");
        dataList.setColumns(new DataListColumn[]{id, name});
        DataListTableModel model = new DataListTableModel(dataList, new CustomCsvViewerColumnMatchTest.MapDecorator(), media, null);
        DataListTableColumn idColumn = new DataListTableColumn("column(id)", "ID", false, null, null, null, false);
        idColumn.setDataListColumn(id);
        DataListTableColumn nameColumn = new DataListTableColumn("column(name)", "Name", false, null, null, null, false);
        nameColumn.setDataListColumn(name);
        model.addColumn(idColumn);
        model.addColumn(nameColumn);
        List<Object> rows = new ArrayList<Object>();
        for (int i = 1; i <= rowCount; i++) {
            Map<String, String> row = new HashMap<String, String>();
            row.put("id", "r" + i);
            row.put("name", "n" + i);
            rows.add(row);
        }
        model.setRowListFull(rows);
        model.setRowListPage(rows);
        return model;
    }

    private static String csv(String header, String footer) throws Exception {
        CustomCsvViewer viewer = new CustomCsvViewer();
        viewer.setParameters(model(DataListMediaType.CSV), true, true, true);
        if (header != null || footer != null) {
            viewer.setHeaderFooterText(header, footer);
        }
        StringWriter out = new StringWriter();
        viewer.doExport(out);
        return out.toString();
    }

    private static String xml(String header, String footer) throws Exception {
        CustomXmlViewer viewer = new CustomXmlViewer();
        viewer.setParameters(model(DataListMediaType.XML), true, true, true);
        if (header != null || footer != null) {
            viewer.setHeaderFooterText(header, footer);
        }
        StringWriter out = new StringWriter();
        viewer.doExport(out);
        return out.toString();
    }

    @Test
    public void csvWithoutTextIsUnchanged() throws Exception {
        assertEquals("ID,Name\nr1,n1\nr2,n2", csv(null, null));
    }

    @Test
    public void csvHasTextRowsAndNoFormulas() throws Exception {
        String out = csv(HEADER, FOOTER);
        String[] lines = out.split("\n");
        // each text line is one quoted cell, quotes doubled; a line starting with =, - or @ gets an apostrophe
        assertEquals("\"'=HYPERLINK(\"\"x\"\") Sales\"", lines[0]);
        assertEquals("\"'-2026 <b>&</b>\"", lines[1]);
        assertEquals("ID,Name", lines[2]);
        assertEquals("r2,n2", lines[4]);
        assertEquals("\"'@end, of \"\"report\"\"\"", lines[5]);
        assertEquals(6, lines.length);
    }

    @Test
    public void aQuoteInTheTextCannotStartANewCell() throws Exception {
        // with backslash escaping, Excel would end the cell at the first quote and read =cmd as a formula
        String out = csv("x\",=cmd|' /c calc'!A0,\"", null);
        String first = out.split("\n")[0];
        assertEquals("\"x\"\",=cmd|' /c calc'!A0,\"\"\"", first);
        // read back as RFC 4180: one cell holding the line as typed
        assertEquals("x\",=cmd|' /c calc'!A0,\"", first.substring(1, first.length() - 1).replace("\"\"", "\""));
    }

    @Test
    public void formulaEscapeOnlyForRiskyFirstCharacters() {
        assertEquals("'=1+1", CustomCsvViewer.escapeFormula("=1+1"));
        assertEquals("'+1", CustomCsvViewer.escapeFormula("+1"));
        assertEquals("Total = 3", CustomCsvViewer.escapeFormula("Total = 3"));
        assertEquals("", CustomCsvViewer.escapeFormula(""));
        assertEquals("'=1", CustomCsvViewer.escapeFormula("  =1"), "leading blanks do not hide a formula");
        assertEquals("'=1", CustomCsvViewer.escapeFormula("\t=1"), "a leading tab does not hide a formula");
    }

    @Test
    public void xmlWithoutTextIsUnchanged() throws Exception {
        String out = xml(null, null);
        assertTrue(out.startsWith("<?xml version=\"1.0\"?>\n<table>\n<row>\n"), out);
        assertTrue(!out.contains("<header>") && !out.contains("<footer>"));
    }

    @Test
    public void xmlHasEscapedHeaderAndFooterElements() throws Exception {
        String out = xml(HEADER, FOOTER);
        assertTrue(out.startsWith("<?xml version=\"1.0\"?>\n<table>\n<header>=HYPERLINK(&quot;x&quot;) Sales\n-2026 &lt;b&gt;&amp;&lt;/b&gt;</header>\n<row>\n"), out);
        assertTrue(out.endsWith("</row>\n<footer>@end, of &quot;report&quot;</footer>\n</table>\n"), out);
    }

    @Test
    public void excelHasTextCellsMergedAcrossTheTable() throws Exception {
        CustomExcelHssfView viewer = new CustomExcelHssfView();
        viewer.setParameters(model(DataListMediaType.EXCEL), true, true, true);
        viewer.setHeaderFooterText(HEADER, FOOTER);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        viewer.doExport(out);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()))) {
            Sheet sheet = wb.getSheetAt(0);
            assertEquals(CellType.STRING, sheet.getRow(0).getCell(0).getCellType(), "text, never a formula");
            assertEquals("=HYPERLINK(\"x\") Sales", sheet.getRow(0).getCell(0).getStringCellValue());
            assertEquals("-2026 <b>&</b>", sheet.getRow(1).getCell(0).getStringCellValue());
            assertEquals("ID", sheet.getRow(2).getCell(0).getStringCellValue());
            assertEquals("n2", sheet.getRow(4).getCell(1).getStringCellValue());
            assertEquals(FOOTER, sheet.getRow(5).getCell(0).getStringCellValue());
            assertEquals(3, sheet.getNumMergedRegions());
            assertEquals(1, sheet.getMergedRegion(0).getLastColumn());
        }
    }

    @Test
    public void excelWithoutTextStartsWithTheColumnNames() throws Exception {
        CustomExcelHssfView viewer = new CustomExcelHssfView();
        viewer.setParameters(model(DataListMediaType.EXCEL), true, true, true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        viewer.doExport(out);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()))) {
            Sheet sheet = wb.getSheetAt(0);
            assertEquals("ID", sheet.getRow(0).getCell(0).getStringCellValue());
            assertEquals(0, sheet.getNumMergedRegions());
            assertEquals(2, sheet.getLastRowNum());
        }
    }

    @Test
    public void pdfHasTheTitleAboveTheTableAndTheFooterOnThePage() throws Exception {
        CustomPdfViewer viewer = new CustomPdfViewer();
        viewer.setParameters(model(DataListMediaType.PDF), true, true, true);
        viewer.setHeaderFooterText(HEADER, FOOTER);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        viewer.doExport(out);
        PdfReader reader = new PdfReader(out.toByteArray());
        try {
            String text = new PdfTextExtractor(reader).getTextFromPage(1);
            int title = text.indexOf("Sales");
            int table = text.indexOf("ID");
            // the page footer is read first: it is its own block, with the page number under the text
            assertTrue(title >= 0 && table > title, text);
            assertTrue(text.contains("@end, of \"report\""), text);
            assertTrue(text.matches("(?s).*(^|\\n)\\s*1\\s*(\\n|$).*"), "page number: " + text);
        } finally {
            reader.close();
        }
    }

    @Test
    public void excelKeepsTheStylesOfTheHtml() throws Exception {
        CustomExcelHssfView viewer = new CustomExcelHssfView();
        viewer.setParameters(model(DataListMediaType.EXCEL), true, true, true);
        String header = DataListExportHtml.sanitize("<h1 style=\"text-align: center\">Sales</h1><p style=\"text-align: right\"><b>Bold</b> <span style=\"color: #ff0000\">red</span></p>");
        viewer.setHeaderFooterHtml(header, DataListExportHtml.sanitize("<p><i>end</i></p>"), null);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        viewer.doExport(out);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()))) {
            Sheet sheet = wb.getSheetAt(0);
            org.apache.poi.xssf.usermodel.XSSFCell title = (org.apache.poi.xssf.usermodel.XSSFCell) sheet.getRow(0).getCell(0);
            assertEquals("Sales", title.getStringCellValue());
            assertEquals(org.apache.poi.ss.usermodel.HorizontalAlignment.CENTER, title.getCellStyle().getAlignment());
            assertTrue(wb.getFontAt(title.getCellStyle().getFontIndex()).getBold(), "h1 is bold");
            assertEquals(20, wb.getFontAt(title.getCellStyle().getFontIndex()).getFontHeightInPoints());
            org.apache.poi.xssf.usermodel.XSSFCell line = (org.apache.poi.xssf.usermodel.XSSFCell) sheet.getRow(1).getCell(0);
            assertEquals("Bold red", line.getStringCellValue());
            assertEquals(org.apache.poi.ss.usermodel.HorizontalAlignment.RIGHT, line.getCellStyle().getAlignment());
            assertTrue(wb.getFontAt(line.getCellStyle().getFontIndex()).getBold(), "the line takes the style of its first text");
            assertEquals("ID", sheet.getRow(2).getCell(0).getStringCellValue());
            org.apache.poi.xssf.usermodel.XSSFCell end = (org.apache.poi.xssf.usermodel.XSSFCell) sheet.getRow(5).getCell(0);
            assertEquals("end", end.getStringCellValue());
            assertTrue(wb.getFontAt(end.getCellStyle().getFontIndex()).getItalic());
        }
    }

    @Test
    public void pdfRepeatsTheHeaderAndShowsAnImage() throws Exception {
        CustomPdfViewer viewer = new CustomPdfViewer();
        DataListTableModel model = model(DataListMediaType.PDF);
        // enough rows for three pages
        List<Object> rows = new ArrayList<Object>();
        for (int i = 1; i <= 120; i++) {
            Map<String, String> row = new HashMap<String, String>();
            row.put("id", "r" + i);
            row.put("name", "n" + i);
            rows.add(row);
        }
        model.setRowListFull(rows);
        model.setRowListPage(rows);
        viewer.setParameters(model, true, true, true);
        // a 1x1 PNG
        String png = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==";
        String header = DataListExportHtml.sanitize("<p><img src=\"" + png + "\" width=\"40\" height=\"20\"></p><h2 style=\"text-align:center\">Repeated title</h2>");
        String footer = DataListExportHtml.sanitize("<p style=\"text-align:right\">Footer once</p>");
        DataList dataList = model.getDataList();
        dataList.setProperty(DataListExportSettings.PROPERTY_REPEAT_HEADER, "true");
        dataList.setProperty(DataListExportSettings.PROPERTY_FOOTER_AT_END, "true");
        viewer.setHeaderFooterHtml(header, footer, new DataListExportSettings(dataList));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        viewer.doExport(out);
        PdfReader reader = new PdfReader(out.toByteArray());
        try {
            int pages = reader.getNumberOfPages();
            assertTrue(pages >= 2, "pages: " + pages);
            PdfTextExtractor extractor = new PdfTextExtractor(reader);
            for (int p = 1; p <= pages; p++) {
                String text = extractor.getTextFromPage(p);
                assertTrue(text.contains("Repeated title"), "page " + p + ": " + text);
                assertTrue(text.contains(String.valueOf(p)), "page number on page " + p);
            }
            assertFalse(extractor.getTextFromPage(1).contains("Footer once"), "the footer is only after the table");
            assertTrue(extractor.getTextFromPage(pages).contains("Footer once"));
            // the image is in the page resources
            assertTrue(new String(out.toByteArray(), java.nio.charset.StandardCharsets.ISO_8859_1).contains("/Subtype/Image"), "image written");
        } finally {
            reader.close();
        }
    }

    @Test
    public void aHugeImageInASmallFileIsNotDecoded() throws Exception {
        // a 20000 x 20000 PNG header (400 million pixels) in a few bytes
        java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
        java.awt.image.BufferedImage small = new java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_RGB);
        javax.imageio.ImageIO.write(small, "png", png);
        byte[] bytes = png.toByteArray();
        // IHDR width and height are at bytes 16-23
        java.nio.ByteBuffer.wrap(bytes, 16, 8).putInt(20000).putInt(20000);
        // keep the IHDR checksum valid, so the size is what is refused
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(bytes, 12, 17);
        java.nio.ByteBuffer.wrap(bytes, 29, 4).putInt((int) crc.getValue());
        javax.imageio.ImageReader reader = javax.imageio.ImageIO.getImageReadersByFormatName("png").next();
        reader.setInput(javax.imageio.ImageIO.createImageInputStream(new java.io.ByteArrayInputStream(bytes)));
        assertEquals(20000, reader.getWidth(0), "the test image really claims 20000 pixels");
        assertFalse(org.joget.apps.datalist.table.DataListExportImages.reasonableSize(bytes));
        assertTrue(org.joget.apps.datalist.table.DataListExportImages.reasonableSize(smallPng()));
    }

    private static byte[] smallPng() throws Exception {
        java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(40, 20, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", png);
        return png.toByteArray();
    }

    @Test
    public void oneImageUsedTwiceKeepsEachSizeAndIsStoredOnce() throws Exception {
        String png = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(smallPng());
        String header = DataListExportHtml.sanitize("<p style=\"text-align:left\"><img src=\"" + png + "\" width=\"40\" height=\"20\"></p>"
                + "<p style=\"text-align:right\"><img src=\"" + png + "\" width=\"200\" height=\"100\"></p>");
        PdfHeaderFooter hf = new PdfHeaderFooter(new org.joget.apps.datalist.model.DataListPdfWriter(2), header, null, true, false);
        List<com.lowagie.text.Element> elements = hf.elements(DataListExportHtml.toBlocks(header));
        com.lowagie.text.Image first = (com.lowagie.text.Image) elements.get(0);
        com.lowagie.text.Image second = (com.lowagie.text.Image) elements.get(1);
        assertEquals(30f, first.getScaledWidth(), 0.01f);
        assertEquals(150f, second.getScaledWidth(), 0.01f);
        assertEquals(first.getMySerialId(), second.getMySerialId(), "the same image data");

        CustomPdfViewer viewer = new CustomPdfViewer();
        DataListTableModel model = model(DataListMediaType.PDF);
        viewer.setParameters(model, true, true, true);
        DataList dataList = model.getDataList();
        dataList.setProperty(DataListExportSettings.PROPERTY_REPEAT_HEADER, "true");
        viewer.setHeaderFooterHtml(header, null, new DataListExportSettings(dataList));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        viewer.doExport(out);
        String pdf = new String(out.toByteArray(), java.nio.charset.StandardCharsets.ISO_8859_1);
        assertEquals(1, pdf.split("/Subtype/Image", -1).length - 1, "the image is stored once");
    }

    @Test
    public void rightToLeftLinesLandOnTheSideThatIsSeen() {
        // inside a right-to-left cell the library reads left/right as start/end
        assertEquals(com.lowagie.text.Element.ALIGN_LEFT, PdfHeaderFooter.paragraphAlignment(com.lowagie.text.Element.ALIGN_RIGHT, true));
        assertEquals(com.lowagie.text.Element.ALIGN_RIGHT, PdfHeaderFooter.paragraphAlignment(com.lowagie.text.Element.ALIGN_LEFT, true));
        assertEquals(com.lowagie.text.Element.ALIGN_CENTER, PdfHeaderFooter.paragraphAlignment(com.lowagie.text.Element.ALIGN_CENTER, true));
        assertEquals(com.lowagie.text.Element.ALIGN_RIGHT, PdfHeaderFooter.paragraphAlignment(com.lowagie.text.Element.ALIGN_RIGHT, false));
    }

    @Test
    public void everyPageOfTheTableStartsWithTheColumnNamesOnce() throws Exception {
        // 700 rows: several pages, and the table is written in two parts (512 rows each)
        CustomPdfViewer viewer = new CustomPdfViewer();
        viewer.setParameters(model(DataListMediaType.PDF, 700), true, true, true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        viewer.doExport(out);
        PdfReader reader = new PdfReader(out.toByteArray());
        try {
            assertTrue(reader.getNumberOfPages() > 2, "pages: " + reader.getNumberOfPages());
            for (int page = 1; page <= reader.getNumberOfPages(); page++) {
                String text = new PdfTextExtractor(reader).getTextFromPage(page);
                java.util.regex.Matcher names = java.util.regex.Pattern.compile("(?m)^\\s*ID\\s+Name\\s*$").matcher(text);
                int count = 0;
                while (names.find()) {
                    count++;
                }
                assertEquals(1, count, "column names on page " + page + ": " + text);
            }
            String last = new PdfTextExtractor(reader).getTextFromPage(reader.getNumberOfPages());
            assertTrue(last.contains("r700"), last);
        } finally {
            reader.close();
        }
    }

    @Test
    public void theTableHasALightHeaderAndRowLinesOnly() throws Exception {
        org.joget.apps.datalist.model.DataListPdfWriter writer = new org.joget.apps.datalist.model.DataListPdfWriter(2) {
            com.lowagie.text.pdf.PdfPCell header() throws Exception { return toHeaderCell(getCell("ID")); }
            com.lowagie.text.pdf.PdfPCell body() throws Exception { return getCell("r1"); }
        };
        java.lang.reflect.Method h = writer.getClass().getDeclaredMethod("header");
        java.lang.reflect.Method b = writer.getClass().getDeclaredMethod("body");
        h.setAccessible(true);
        b.setAccessible(true);
        com.lowagie.text.pdf.PdfPCell header = (com.lowagie.text.pdf.PdfPCell) h.invoke(writer);
        com.lowagie.text.pdf.PdfPCell body = (com.lowagie.text.pdf.PdfPCell) b.invoke(writer);
        assertEquals(com.lowagie.text.Rectangle.BOTTOM, header.getBorder(), "no lines between columns");
        assertEquals(com.lowagie.text.Rectangle.BOTTOM, body.getBorder());
        assertEquals(org.joget.apps.datalist.model.DataListPdfWriter.HEADER_LINE, header.getBorderColor());
        assertEquals(org.joget.apps.datalist.model.DataListPdfWriter.ROW_LINE, body.getBorderColor());
        assertTrue(body.getPaddingLeft() >= 6 && body.getPaddingTop() >= 4, "padded");
        com.lowagie.text.Chunk name = (com.lowagie.text.Chunk) header.getPhrase().getChunks().get(0);
        assertTrue(name.getFont().isBold(), "bold column names");
        assertEquals(org.joget.apps.datalist.model.DataListPdfWriter.HEADER_TEXT, name.getFont().getColor());
        com.lowagie.text.Chunk value = (com.lowagie.text.Chunk) body.getPhrase().getChunks().get(0);
        assertEquals(org.joget.apps.datalist.model.DataListPdfWriter.TEXT, value.getFont().getColor());
    }

    @Test
    public void anEmptyListStillGivesAPdfWithTheColumnNames() throws Exception {
        CustomPdfViewer viewer = new CustomPdfViewer();
        viewer.setParameters(model(DataListMediaType.PDF, 0), true, true, true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        viewer.doExport(out);
        PdfReader reader = new PdfReader(out.toByteArray());
        try {
            String text = new PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("ID") && text.contains("Name"), text);
        } finally {
            reader.close();
        }
    }

    @Test
    public void aFontAddedToTheSelectorIsUsedByTheCells() throws Exception {
        org.joget.apps.datalist.model.DataListPdfWriter writer = new org.joget.apps.datalist.model.DataListPdfWriter(1);
        com.lowagie.text.Font added = new com.lowagie.text.Font(com.lowagie.text.pdf.BaseFont.createFont(com.lowagie.text.pdf.BaseFont.COURIER, com.lowagie.text.pdf.BaseFont.WINANSI, false), 7);
        // a plugin puts its font first (a selector picks the first font that has the character)
        com.lowagie.text.pdf.FontSelector selector = writer.getSelector();
        java.lang.reflect.Field fonts = selector.getClass().getDeclaredField("fonts");
        fonts.setAccessible(true);
        ((java.util.List) fonts.get(selector)).add(0, added);
        writer.addCell("abc", null);
        com.lowagie.text.pdf.PdfPCell cell = writer.getTable().getRow(0).getCells()[0];
        com.lowagie.text.Chunk chunk = (com.lowagie.text.Chunk) cell.getPhrase().getChunks().get(0);
        assertEquals("Courier", chunk.getFont().getBaseFont().getPostscriptFontName(), "the plugin's font");
        assertEquals(org.joget.apps.datalist.model.DataListPdfWriter.TEXT, chunk.getFont().getColor());
    }

    @Test
    public void page1HasTheFirstPageFooterAndTheOtherPagesTheFooter() throws Exception {
        CustomPdfViewer viewer = new CustomPdfViewer();
        DataListTableModel model = model(DataListMediaType.PDF, 150);
        viewer.setParameters(model, true, true, true);
        DataList dataList = model.getDataList();
        dataList.setProperty(DataListExportSettings.PROPERTY_FIRST_PAGE_FOOTER_TEXT, "<p>First page footer</p>");
        viewer.setHeaderFooterHtml(null, DataListExportHtml.sanitize("<p>Footer of other pages</p>"), new DataListExportSettings(dataList));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        viewer.doExport(out);
        PdfReader reader = new PdfReader(out.toByteArray());
        try {
            assertTrue(reader.getNumberOfPages() > 2);
            String first = new PdfTextExtractor(reader).getTextFromPage(1);
            String second = new PdfTextExtractor(reader).getTextFromPage(2);
            assertTrue(first.contains("First page footer") && !first.contains("Footer of other pages"), first);
            assertTrue(second.contains("Footer of other pages") && !second.contains("First page footer"), second);
        } finally {
            reader.close();
        }
    }

    @Test
    public void aCellCanHoldImagesAfterItsText() throws Exception {
        org.joget.apps.datalist.model.DataListPdfWriter writer = new org.joget.apps.datalist.model.DataListPdfWriter(1);
        byte[] png = java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");
        com.lowagie.text.Image image = com.lowagie.text.Image.getInstance(png);
        image.scaleAbsolute(30, 20);
        writer.addCell("photo", null, java.util.Arrays.asList(image));
        com.lowagie.text.pdf.PdfPCell cell = writer.getTable().getRow(0).getCells()[0];
        boolean hasImage = false;
        for (Object o : cell.getPhrase().getChunks()) {
            hasImage |= ((com.lowagie.text.Chunk) o).getImage() != null;
        }
        assertTrue(hasImage, "the image is in the cell");
        assertTrue(cell.getPhrase().getContent().startsWith("photo"), "after the text");
    }
}
