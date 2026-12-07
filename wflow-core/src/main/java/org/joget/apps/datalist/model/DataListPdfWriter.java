package org.joget.apps.datalist.model;

import com.lowagie.text.BadElementException;
import com.lowagie.text.Chunk;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.Image;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.FontFactory;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.FontSelector;
import com.lowagie.text.pdf.ITextCustomOutputDevice;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import java.awt.Color;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.lang.StringUtils;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.SecurityUtil;
import org.joget.commons.util.SetupManager;

/**
 * A utility class used to create table in PDF for datalist pdf export
 * 
 */
public class DataListPdfWriter {
    /**
     * This is the table, added as an Element to the PDF document. It contains all the data, needed to represent the
     * visible table into the PDF
     */
    private PdfPTable mainTable;
    /**
     * This is the current editing table, it is null unless a inner table is created. 
     */
    private PdfPTable innerTable;
    
    /**
     * The default font used in the document.
     */
    private FontSelector selector;
    /** The table's fonts in selector order, to build styled selectors from. */
    private final List<Font> fonts = new ArrayList<Font>();
    /** The restyled copy of each font, per cell look, made once (a table has many cells). */
    private final Map<Font, Font> bodyFonts = new IdentityHashMap<Font, Font>();
    private final Map<Font, Font> headerFonts = new IdentityHashMap<Font, Font>();
    
    /** The table's look: a light header row, thin lines between rows, no lines between columns. */
    public static final Color HEADER_BACKGROUND = new Color(241, 245, 249);
    public static final Color HEADER_TEXT = new Color(15, 23, 42);
    public static final Color HEADER_LINE = new Color(148, 163, 184);
    public static final Color ROW_LINE = new Color(226, 232, 240);
    /** The background of every other row. */
    public static final Color STRIPE = new Color(248, 250, 252);
    public static final Color TEXT = new Color(51, 65, 85);
    /** Lighter text, e.g. the page number. */
    public static final Color MUTED_TEXT = new Color(100, 116, 139);

    /**
     * @return the colour as a CSS value, {@code rgb(r,g,b)}, for the HTML PDFs that share this look
     */
    public static String css(Color color) {
        return "rgb(" + color.getRed() + "," + color.getGreen() + "," + color.getBlue() + ")";
    }

    private void addFont(Font font) {
        selector.addFont(font);
        fonts.add(font);
    }

    /**
     * A font selector with the table's fonts (so every script the table can show is covered) in
     * another size, style and colour, e.g. for the export header and footer.
     * @param size font size in points
     * @param style Font.NORMAL, Font.BOLD, Font.ITALIC, Font.UNDERLINE, combined
     * @param color text colour, null for black
     * @return the selector
     */
    public FontSelector getSelector(float size, int style, Color color) {
        return styledSelector(size, style, color != null ? color : new Color(0, 0, 0));
    }

    /**
     * @return a selector with the table's fonts in their own sizes (a script may need a larger
     * size to be readable), in another style and colour
     */
    public FontSelector getSelector(int style, Color color) {
        return styledSelector(null, style, color);
    }

    /** @param size the size for the table's 7pt fonts, null to keep each font's size */
    private FontSelector styledSelector(Float size, int style, Color color) {
        FontSelector styled = new FontSelector();
        for (Font font : fonts) {
            Font copy = new Font(font);
            if (size != null) {
                // a font set larger than the table's 7pt to be readable keeps that proportion
                copy.setSize(size * font.getSize() / 7f);
            }
            copy.setStyle(style);
            copy.setColor(color);
            styled.addFont(copy);
        }
        return styled;
    }

    public DataListPdfWriter(int numOfCols) throws BadElementException, DocumentException, IOException {
        mainTable = new PdfPTable(numOfCols);
        mainTable.getDefaultCell().setVerticalAlignment(Element.ALIGN_TOP);
        mainTable.setWidthPercentage(100);
        
        selector = new FontSelector();
        addFont(FontFactory.getFont(FontFactory.HELVETICA, 7, Font.NORMAL, new Color(0, 0, 0)));
        addFont(new Font(BaseFont.createFont("MSung-Light", "UniCNS-UCS2-H", BaseFont.EMBEDDED), 7, Font.NORMAL, new Color(0, 0, 0)));
        addFont(new Font(BaseFont.createFont("STSong-Light", "UniGB-UCS2-H", BaseFont.EMBEDDED), 7, Font.NORMAL, new Color(0, 0, 0)));
        addFont(new Font(BaseFont.createFont("HeiseiMin-W3", "UniJIS-UCS2-H", BaseFont.EMBEDDED), 7, Font.NORMAL, new Color(0, 0, 0)));
        addFont(new Font(BaseFont.createFont("HYGoThic-Medium", "UniKS-UCS2-H", BaseFont.EMBEDDED), 7, Font.NORMAL, new Color(0, 0, 0)));
        
        String path = SetupManager.getBaseDirectory() + File.separator + "fonts" + File.separator;
        File fontsFile = new File(path + "fonts.csv");
        if (fontsFile.exists()) {
            BufferedReader br = null;
            String line, name, fontPath, encoding = "";
            String[] parts = null;
            File fontFile = null;
            try {
                br = new BufferedReader(new FileReader(path + "fonts.csv"));
                while ((line = br.readLine()) != null) {
                    parts = line.split(",");
                    name = parts[0].trim();
                    fontPath = SecurityUtil.normalizedFileName(parts[1].trim());
                    
                    encoding = parts[2].trim();
                    fontFile = new File(path + fontPath);
                    if (fontFile.exists()) {
                        addFont(new Font(BaseFont.createFont(path + fontPath, encoding, BaseFont.EMBEDDED), 7, Font.NORMAL, new Color(0, 0, 0)));
                    }
                }
            } catch (Exception e) {
                LogUtil.error(DataListPdfWriter.class.getName(), e, "");
            } finally {
                if (br != null) {
                    try {
                        br.close();
                    } catch (IOException e) {}
                }
            }
        }
        addFont(new Font(BaseFont.createFont("fonts/NotoNaskhArabic/NotoNaskhArabic-Regular.ttf", BaseFont.IDENTITY_H, BaseFont.EMBEDDED), 7, Font.NORMAL, new Color(0, 0, 0)));
        addFont(new Font(BaseFont.createFont("fonts/Droid-Sans/DroidSans.ttf", BaseFont.IDENTITY_H, BaseFont.EMBEDDED), 7, Font.NORMAL, new Color(0, 0, 0)));
        addFont(new Font(BaseFont.createFont("fonts/THSarabun/THSarabun.ttf", BaseFont.IDENTITY_H, BaseFont.EMBEDDED), 10, Font.NORMAL, new Color(0, 0, 0)));
    }
    
    /**
     * Add header cell to the main table or current working inner table
     * @param text
     * @param color
     * @throws BadElementException 
     */
    public void addHeaderCell(String text, Color color) throws BadElementException {
        PdfPCell hdrCell = toHeaderCell(getCell(text));
        if (color != null) {
            hdrCell.setBackgroundColor(color);
        }
        getCurrentTable().addCell(hdrCell);
    }

    /**
     * Add a column name cell in the table's header style
     * @param text
     * @throws BadElementException
     */
    public void addHeaderCell(String text) throws BadElementException {
        addHeaderCell(text, HEADER_BACKGROUND);
    }
    
    /**
     * Complete the process of adding header cell to the main table or current working inner table
     */
    public void endHeaders() {
        getCurrentTable().setHeaderRows(0);
    }
    
    /**
     * Add cell to the main table or current working inner table
     * @param text
     * @param color
     * @throws BadElementException 
     */
    public void addCell(String text, Color color) throws BadElementException {
        PdfPCell cell = getCell(text);
        if (color != null) {
            cell.setBackgroundColor(color);
        }
        getCurrentTable().addCell(cell);
    }
    
    /**
     * Add a cell with images after its text (e.g. from the Image Formatter), each drawn inline at
     * the size given
     * @param text
     * @param color background colour, null for none
     * @param images the images, sized already
     * @throws BadElementException
     */
    public void addCell(String text, Color color, List<Image> images) throws BadElementException {
        PdfPCell cell = getCell(text);
        if (color != null) {
            cell.setBackgroundColor(color);
        }
        if (images != null && !images.isEmpty() && cell.getPhrase() != null) {
            Phrase phrase = cell.getPhrase();
            for (Image image : images) {
                if (!phrase.isEmpty()) {
                    phrase.add(new Chunk(" "));
                }
                phrase.add(new Chunk(image, 0, 0, true));
            }
        }
        getCurrentTable().addCell(cell);
    }

    /**
     * Create a inner table
     * @param numOfCols
     * @throws BadElementException 
     */
    public void createInnerTable(int numOfCols) throws BadElementException {
        if (innerTable == null) {
            innerTable = new PdfPTable(numOfCols);
            innerTable.getDefaultCell().setVerticalAlignment(Element.ALIGN_TOP);
            innerTable.setWidthPercentage(100);
        }
    }
    
    /**
     * Complete the inner table creation and add it to main table
     */
    public void endInnerTable() {
        if (innerTable != null) {
            PdfPCell cell = new PdfPCell(innerTable);
            cell.setColspan(mainTable.getNumberOfColumns());
            mainTable.addCell(cell);
            innerTable = null;
        }
    }
    
    /**
     * Get the cell object with configuration
     * @param value
     * @return
     * @throws BadElementException 
     */
    protected PdfPCell getCell(String value) throws BadElementException {
        value = StringUtils.trimToEmpty(value);
        if (ITextCustomOutputDevice.textIsRTL(value)) {
            value = ITextCustomOutputDevice.transformRTL(value);
        }
        PdfPCell cell = new PdfPCell(restyle(this.selector.process(value), Font.NORMAL, TEXT));
        cell.setVerticalAlignment(Element.ALIGN_TOP);
        cell.setLeading(0, 1.3f);
        cell.setPaddingLeft(6);
        cell.setPaddingRight(6);
        cell.setPaddingTop(4);
        cell.setPaddingBottom(5);
        cell.setBorder(Rectangle.BOTTOM);
        cell.setBorderColor(ROW_LINE);
        cell.setBorderWidth(0.5f);
        return cell;
    }

    /**
     * A cell from {@link #getCell(String)} in the header's look: bold dark text, more room, a
     * stronger line below
     */
    protected PdfPCell toHeaderCell(PdfPCell cell) {
        if (cell.getPhrase() != null) {
            restyle(cell.getPhrase(), Font.BOLD, HEADER_TEXT);
        }
        cell.setPaddingTop(6);
        cell.setPaddingBottom(6);
        cell.setBorderColor(HEADER_LINE);
        cell.setBorderWidth(1f);
        return cell;
    }

    /**
     * Sets the style and colour of every chunk of a phrase made by the font selector (each chunk
     * keeps the font the selector chose for its characters, so fonts added to {@link #getSelector()}
     * are used too)
     */
    private Phrase restyle(Phrase phrase, int style, Color color) {
        Map<Font, Font> styled = style == Font.BOLD ? headerFonts : bodyFonts;
        for (Object o : phrase.getChunks()) {
            Chunk chunk = (Chunk) o;
            chunk.setFont(styled.computeIfAbsent(chunk.getFont(), f -> {
                Font font = new Font(f);
                font.setStyle(style);
                font.setColor(color);
                return font;
            }));
        }
        return phrase;
    }

    /**
     * Get the current working table, it inner table is created and not yet added to main table,
     * inner table will be return, else main table will return
     * @return 
     */
    protected PdfPTable getCurrentTable() {
        if (innerTable != null) {
            return innerTable;
        } else {
            return mainTable;
        }
    }

    /**
     * Retrieve the resulted table
     * @return 
     */
    public PdfPTable getTable() {
        return mainTable;
    }

    /**
     * Retrieve the font selector of the PDF
     * @return 
     */
    public FontSelector getSelector() {
        return selector;
    }
}
