package org.joget.apps.displaytag.export;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.Image;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.ColumnText;
import com.lowagie.text.pdf.FontSelector;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfWriter;
import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.joget.apps.datalist.model.DataListPdfWriter;
import org.joget.apps.datalist.table.DataListExportHtml;
import org.joget.apps.datalist.table.DataListExportImages;
import org.joget.commons.util.LogUtil;

/**
 * The Export Header and Export Footer of the table PDF: styled paragraphs and images, either once
 * (header above the table, footer after it) or on every page in the page margins, with the page
 * number at the bottom.
 */
public class PdfHeaderFooter extends PdfPageEventHelper {

    /** The most lines of a header or footer. */
    static final int MAX_BLOCKS = 30;
    static final float DEFAULT_SIZE = 9f;
    static final float PAGE_NUMBER_Y = 20f;
    static final float GAP = 6f;

    private final DataListPdfWriter fonts;
    private final List<DataListExportHtml.Block> header;
    private final List<DataListExportHtml.Block> footer;
    /** The footer of page 1 when it differs (the other pages have {@link #footer}). */
    private final List<DataListExportHtml.Block> firstPageFooter;
    private final boolean repeatHeader;
    private final boolean repeatFooter;
    private float headerHeight;
    private float footerHeight;
    /** Each image once: drawn on every page, embedded in the file once. */
    private final Map<String, Image> images = new HashMap<String, Image>();
    /** The fonts of each text style, built once (the lines are laid out again on every page). */
    private final Map<String, FontSelector> selectors = new HashMap<String, FontSelector>();
    private FontSelector pageNumberSelector;
    private final DataListExportImages imageReader = new DataListExportImages();

    public PdfHeaderFooter(DataListPdfWriter fonts, String headerHtml, String footerHtml, boolean repeatHeader, boolean repeatFooter) {
        this(fonts, headerHtml, footerHtml, null, repeatHeader, repeatFooter);
    }

    /**
     * @param firstPageFooterHtml the footer of page 1 (the other pages have footerHtml); used only
     * with a footer on every page, null for none
     */
    public PdfHeaderFooter(DataListPdfWriter fonts, String headerHtml, String footerHtml, String firstPageFooterHtml, boolean repeatHeader, boolean repeatFooter) {
        this.fonts = fonts;
        this.header = limit(DataListExportHtml.toBlocks(headerHtml));
        this.footer = limit(DataListExportHtml.toBlocks(footerHtml));
        this.firstPageFooter = repeatFooter ? limit(DataListExportHtml.toBlocks(firstPageFooterHtml)) : new ArrayList<DataListExportHtml.Block>();
        this.repeatHeader = repeatHeader && !header.isEmpty();
        this.repeatFooter = repeatFooter && (!footer.isEmpty() || !firstPageFooter.isEmpty());
    }

    private static List<DataListExportHtml.Block> limit(List<DataListExportHtml.Block> blocks) {
        return blocks.size() > MAX_BLOCKS ? new ArrayList<DataListExportHtml.Block>(blocks.subList(0, MAX_BLOCKS)) : blocks;
    }

    /**
     * Sets the page margins so a repeated header or footer has room; call before the document opens.
     */
    public void prepare(Document document) {
        float width = document.getPageSize().getWidth() - document.leftMargin() - document.rightMargin();
        if (repeatHeader) {
            headerHeight = measure(header, width);
            document.setMargins(document.leftMargin(), document.rightMargin(), document.topMargin() + headerHeight + GAP, document.bottomMargin());
        }
        if (repeatFooter) {
            // room for the taller of the two footers
            footerHeight = Math.max(measure(footer, width), firstPageFooter.isEmpty() ? 0f : measure(firstPageFooter, width));
        }
        // a repeated header and footer together take at most half the page; what does not fit is cut
        float limit = document.getPageSize().getHeight() / 2;
        if (headerHeight + footerHeight > limit) {
            float scale = limit / (headerHeight + footerHeight);
            if (repeatHeader) {
                document.setMargins(document.leftMargin(), document.rightMargin(), document.topMargin() - headerHeight * (1 - scale), document.bottomMargin());
            }
            headerHeight *= scale;
            footerHeight *= scale;
        }
        if (repeatFooter) {
            document.setMargins(document.leftMargin(), document.rightMargin(), document.topMargin(), document.bottomMargin() + footerHeight + GAP);
        }
    }

    /** Adds a header shown once, above the table. */
    public void addHeaderOnce(Document document) throws DocumentException {
        if (!repeatHeader && !header.isEmpty()) {
            for (Element element : elements(header)) {
                document.add(element);
            }
            addGap(document);
        }
    }

    /** Adds a footer shown once, after the table. */
    public void addFooterOnce(Document document) throws DocumentException {
        if (!repeatFooter && !footer.isEmpty()) {
            addGap(document);
            for (Element element : elements(footer)) {
                document.add(element);
            }
        }
    }

    private static void addGap(Document document) throws DocumentException {
        Paragraph gap = new Paragraph(" ");
        gap.setLeading(GAP);
        document.add(gap);
    }

    @Override
    public void onEndPage(PdfWriter writer, Document document) {
        try {
            PdfContentByte canvas = writer.getDirectContent();
            Rectangle page = document.getPageSize();
            float left = document.leftMargin();
            float right = page.getWidth() - document.rightMargin();
            if (repeatHeader) {
                float top = page.getHeight() - (document.topMargin() - headerHeight - GAP);
                draw(canvas, header, left, top - headerHeight, right, top);
            }
            if (repeatFooter) {
                float bottom = PAGE_NUMBER_Y + 12f;
                List<DataListExportHtml.Block> blocks = writer.getPageNumber() == 1 && !firstPageFooter.isEmpty() ? firstPageFooter : footer;
                if (!blocks.isEmpty()) {
                    draw(canvas, blocks, left, bottom, right, bottom + footerHeight);
                }
            }
            // the page number, centred at the bottom as before
            if (pageNumberSelector == null) {
                pageNumberSelector = fonts.getSelector(Font.NORMAL, DataListPdfWriter.MUTED_TEXT);
            }
            ColumnText.showTextAligned(canvas, Element.ALIGN_CENTER, pageNumberSelector.process(String.valueOf(writer.getPageNumber())),
                    (left + right) / 2, PAGE_NUMBER_Y, 0);
        } catch (DocumentException e) {
            LogUtil.error(PdfHeaderFooter.class.getName(), e, "Unable to write the export header or footer");
        }
    }

    private void draw(PdfContentByte canvas, List<DataListExportHtml.Block> blocks, float left, float bottom, float right, float top) throws DocumentException {
        ColumnText column = column(canvas, blocks, left, bottom, right, top);
        column.go();
    }

    /** A column holding the lines, to draw or (canvas null) to measure. */
    private ColumnText column(PdfContentByte canvas, List<DataListExportHtml.Block> blocks, float left, float bottom, float right, float top) {
        ColumnText column = new ColumnText(canvas);
        column.setSimpleColumn(left, bottom, right, top);
        for (Element element : elements(blocks)) {
            column.addElement(element);
        }
        return column;
    }

    /**
     * The height the lines need: the smallest column height (in 2pt steps) in which they all fit,
     * found by laying them out without drawing, as {@link #draw} will.
     */
    private float measure(List<DataListExportHtml.Block> blocks, float width) {
        try {
            ColumnText first = column(null, blocks, 0, 0, width, 10000f);
            first.go(true);
            float height = Math.max(2f, 10000f - first.getYLine());
            while (height < 300f) {
                if (!ColumnText.hasMoreText(column(null, blocks, 0, 0, width, height).go(true))) {
                    return height;
                }
                height += 2f;
            }
            return 300f;
        } catch (DocumentException e) {
            return 0f;
        }
    }

    /**
     * @return a paragraph (or image) per line, in the table's fonts with the line's styles
     */
    List<Element> elements(List<DataListExportHtml.Block> blocks) {
        List<Element> elements = new ArrayList<Element>();
        for (DataListExportHtml.Block block : blocks) {
            int align = "center".equals(block.align) ? Element.ALIGN_CENTER : ("right".equals(block.align) ? Element.ALIGN_RIGHT : Element.ALIGN_LEFT);
            if (block.image != null) {
                Image cached;
                if (images.containsKey(block.image)) {
                    cached = images.get(block.image);
                } else {
                    cached = loadImage(block.image);
                    images.put(block.image, cached);
                }
                // a copy per block (it gets its own size and alignment); it shares the cached
                // image's data, so the file holds the image once
                Image image = cached != null ? Image.getInstance(cached) : null;
                if (image != null) {
                    if (block.imageWidth > 0 && block.imageHeight > 0) {
                        image.scaleAbsolute(block.imageWidth * 0.75f, block.imageHeight * 0.75f);
                    } else if (block.imageWidth > 0) {
                        image.scaleAbsoluteWidth(block.imageWidth * 0.75f);
                        image.scaleAbsoluteHeight(image.getHeight() * block.imageWidth * 0.75f / image.getWidth());
                    } else {
                        image.scaleToFit(200f, 80f);
                    }
                    image.setAlignment(align == Element.ALIGN_CENTER ? Image.MIDDLE : (align == Element.ALIGN_RIGHT ? Image.RIGHT : Image.LEFT));
                    elements.add(image);
                }
                continue;
            }
            Paragraph paragraph = new Paragraph();
            paragraph.setAlignment(paragraphAlignment(align, block.rtl));
            float lineSize = DEFAULT_SIZE;
            for (DataListExportHtml.Run run : block.runs) {
                float size = run.size > 0 ? run.size : DEFAULT_SIZE;
                lineSize = Math.max(lineSize, size);
                int style = Font.NORMAL | (run.bold ? Font.BOLD : 0) | (run.italic ? Font.ITALIC : 0) | (run.underline ? Font.UNDERLINE : 0);
                String runColor = run.color;
                FontSelector selector = selectors.computeIfAbsent(size + "|" + style + "|" + runColor, k -> fonts.getSelector(size, style, color(runColor)));
                paragraph.add(selector.process(run.text.replace(' ', ' ')));
            }
            if (block.runs.isEmpty()) {
                paragraph.add(new Phrase(" "));
            }
            paragraph.setLeading(lineSize * 1.3f);
            if (block.rtl) {
                // right-to-left text (Arabic, Hebrew) is only shaped and ordered inside a table cell
                // or column with a right-to-left run direction
                PdfPTable line = new PdfPTable(1);
                line.setWidthPercentage(100);
                line.setRunDirection(PdfWriter.RUN_DIRECTION_RTL);
                PdfPCell cell = new PdfPCell();
                cell.setBorder(Rectangle.NO_BORDER);
                cell.setPadding(0);
                cell.setRunDirection(PdfWriter.RUN_DIRECTION_RTL);
                cell.addElement(paragraph);
                line.addCell(cell);
                elements.add(line);
            } else {
                elements.add(paragraph);
            }
        }
        return elements;
    }

    /**
     * @param align the line's alignment as it is seen (Element.ALIGN_LEFT, _CENTER, _RIGHT)
     * @param rtl true for a right-to-left line
     * @return the alignment to set: inside a right-to-left cell the library reads left and right
     * as start and end, so they are swapped to land on the side that is seen
     */
    static int paragraphAlignment(int align, boolean rtl) {
        if (!rtl || align == Element.ALIGN_CENTER) {
            return align;
        }
        return align == Element.ALIGN_RIGHT ? Element.ALIGN_LEFT : Element.ALIGN_RIGHT;
    }

    private static Color color(String hex) {
        if (hex == null) {
            return null;
        }
        try {
            return Color.decode(hex);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Reads an image the way {@link DataListExportImages} allows (data URI, or a current-app
     * resource with no permission; nothing is fetched), within the export's image budget.
     */
    Image loadImage(String src) {
        try {
            byte[] bytes = imageReader.read(src);
            return bytes != null ? Image.getInstance(bytes) : null;
        } catch (Exception e) {
            LogUtil.warn(PdfHeaderFooter.class.getName(), "Export header/footer image not shown: " + e.getMessage());
            return null;
        }
    }
}
