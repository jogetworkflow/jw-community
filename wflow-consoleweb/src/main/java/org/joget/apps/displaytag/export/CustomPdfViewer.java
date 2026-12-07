package org.joget.apps.displaytag.export;

import org.joget.apps.datalist.table.DataListMediaType;
import org.joget.commons.util.LogUtil;
import org.joget.apps.datalist.table.DataListExportImages;
import java.util.HashMap;
import java.util.ArrayList;
import com.lowagie.text.Image;
import java.awt.Color;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.lang.ObjectUtils;
import com.lowagie.text.BadElementException;
import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.HeaderFooter;
import com.lowagie.text.PageSize;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.PdfWriter;
import org.joget.apps.datalist.model.DataList;
import org.joget.apps.datalist.model.DataListColumn;
import org.joget.apps.datalist.model.DataListColumnFormat;
import org.joget.apps.datalist.model.DataListPdfExportFormatter;
import org.joget.apps.datalist.model.DataListPdfWriter;
import org.joget.apps.datalist.table.DataListBinaryExportView;
import org.joget.apps.datalist.table.DataListExportHtml;
import org.joget.apps.datalist.table.DataListExportSettings;
import org.joget.apps.datalist.table.DataListLookupException;
import org.joget.apps.datalist.table.DataListTableColumn;
import org.joget.apps.datalist.table.DataListTableModel;

/**
 * PDF export of a datalist.
 */
public class CustomPdfViewer implements DataListBinaryExportView {
    /* split up the large pdf report into smaller parts */

    private static final int FRAGMENT_SIZE = 512;
    /**
     * TableModel to render.
     */
    private DataListTableModel model;
    /**
     * export full list?
     */
    private boolean exportFull;
    /**
     * include header in export?
     */
    private boolean header;
    /**
     * decorate export?
     */
    private boolean decorated;
    /**
     * This is a utility class to create table
     */
    private DataListPdfWriter writer;
    /**
     * The datalist object of the current table
     */
    private DataList datalist;
    /**
     * A flag that indicate there is formatter to execute before row
     */
    private boolean isBeforeRow = false;
    /**
     * A flag that indicate there is formatter to execute after row
     */
    private boolean isAfterRow = false;
    /**
     * The PDF formatter of each datalist column that has one. Matched by column, not by position:
     * the exported columns are not always all the datalist columns.
     */
    private Map<DataListColumn, DataListPdfExportFormatter> formatter = new IdentityHashMap<DataListColumn, DataListPdfExportFormatter>();

    @Override
    public void setParameters(DataListTableModel tableModel, boolean exportFullList, boolean includeHeader,
            boolean decorateValues) {
        this.model = tableModel;
        this.exportFull = exportFullList;
        this.header = includeHeader;
        this.decorated = decorateValues;

        datalist = tableModel.getDataList();
        if (datalist != null) {
            DataListColumn[] columns = datalist.getColumns();
            Collection<DataListColumnFormat> formats;
            DataListPdfExportFormatter ef;
            for (int i = 0; i < columns.length; i++) {
                formats = columns[i].getFormats();
                if (formats != null && !formats.isEmpty()) {
                    for (DataListColumnFormat f : formats) {
                        if (f instanceof DataListPdfExportFormatter) {
                            ef = (DataListPdfExportFormatter) f;
                            if (ef.isPdfBeforeRow()) {
                                isBeforeRow = true;
                            }
                            if (ef.isPdfAfterRow()) {
                                isAfterRow = true;
                            }
                            formatter.put(columns[i], ef);
                        }
                    }
                }
            }
        }
    }

    /**
     * Initialize the main info holder table.
     * @throws BadElementException for errors during table initialization
     * @throws DocumentException
     * @throws IOException
     */
    protected void initTable() throws BadElementException, DocumentException, IOException{
        writer = new DataListPdfWriter(this.model.getNumberOfColumns());
    }

    @Override
    public String getMimeType() {
        return "application/pdf;charset=UTF-8"; //$NON-NLS-1$
    }

    /**
     * Export Header and Export Footer HTML (sanitised), null for none.
     */
    private String headerHtml;
    private String footerHtml;
    /** The footer of page 1, when the footer is on every page; null for none. */
    private String firstPageFooterHtml;
    private boolean repeatHeader = false;
    private boolean repeatFooter = true;

    @Override
    public void setHeaderFooterText(String headerText, String footerText) {
        // text is text: escaped, whatever it holds
        setHeaderFooterHtml(headerText != null ? DataListExportHtml.textToHtml(headerText) : null,
                footerText != null ? DataListExportHtml.textToHtml(footerText) : null, null);
    }

    @Override
    public void setHeaderFooterHtml(String headerHtml, String footerHtml, DataListExportSettings settings) {
        this.headerHtml = headerHtml;
        this.footerHtml = footerHtml;
        if (settings != null) {
            this.repeatHeader = settings.isRepeatHeader();
            this.repeatFooter = settings.isRepeatFooter();
            this.firstPageFooterHtml = settings.getFirstPageFooterHtml(DataListMediaType.PDF);
        }
    }

    /**
     * The overall PDF table generator.
     * @param document the PDF document
     * @throws DataListLookupException for errors during value retrieving from the table model
     * @throws BadElementException IText exception
     * @throws DocumentException
     * @throws IOException
     */
    protected void generatePDFTable(Document document) throws DataListLookupException, BadElementException, DocumentException, IOException {
        if (this.header) {
            generateHeaders();
            // the column names again at the top of every page
            writer.getTable().setHeaderRows(1);
        } else {
            writer.endHeaders();
        }
        generateRows(document);
    }

    @Override
    public void doExport(OutputStream out) {
        Document document = null;

        try {
            // Initialize the table with the appropriate number of columns
            initTable();

            // Initialize the Document and register it with PdfWriter listener and the OutputStream
            document = new Document(PageSize.A4.rotate(), 60, 60, 40, 40);
            document.addCreationDate();

            PdfHeaderFooter headerFooter = null;
            if (headerHtml != null || footerHtml != null || firstPageFooterHtml != null) {
                // Export Header and Footer: they and the page number are written by a page event
                headerFooter = new PdfHeaderFooter(writer, headerHtml, footerHtml, firstPageFooterHtml, repeatHeader, repeatFooter);
                headerFooter.prepare(document);
                PdfWriter.getInstance(document, out).setPageEvent(headerFooter);
            } else {
                // the page number, as before
                HeaderFooter footer = new HeaderFooter(new com.lowagie.text.Phrase("", com.lowagie.text.FontFactory.getFont(com.lowagie.text.FontFactory.HELVETICA, 7, Font.NORMAL, DataListPdfWriter.MUTED_TEXT)), true);
                footer.setBorder(Rectangle.NO_BORDER);
                footer.setAlignment(Element.ALIGN_CENTER);
                PdfWriter.getInstance(document, out);
                document.setFooter(footer);
            }

            // Fill the virtual PDF table with the necessary data
            document.open();
            if (headerFooter != null) {
                headerFooter.addHeaderOnce(document);
            }
            generatePDFTable(document);
            if (headerFooter != null) {
                headerFooter.addFooterOnce(document);
            }
        } catch (Exception e) {
            throw new PdfGenerationException(e);
        } finally {
            if (document != null) {
                document.close();
            }
        }
    }

    /**
     * Generates the header cells, which persist on every page of the PDF document.
     * @throws BadElementException IText exception
     */
    protected void generateHeaders() throws BadElementException {
        for (DataListTableColumn headerCell : this.model.getHeaderCellList()) {
            String columnHeader = headerCell.getExportTitle();

            writer.addHeaderCell(columnHeader);
        }
    }

    /**
     * Generates all the row cells.
     * @param document the PDF document
     * @throws DataListLookupException for errors during value retrieving from the table model
     * @throws BadElementException errors while generating content
     * @throws DocumentException
     * @throws IOException
     */
    protected void generateRows(Document document) throws DataListLookupException, BadElementException, DocumentException, IOException {
        // get the correct rows (full or partial list according to the exportFull field)
        List<?> rows = this.model.getRows(this.exportFull);
        // the columns share the page's width equally; a cell has 6 pt of padding on each side
        int columns = Math.max(1, this.model.getHeaderCellList().size());
        cellImageMaxWidth = Math.max(1f, (document.right() - document.left()) / columns - 12f);
        int rowCnt = 0;
        Object value = null;
        DataListPdfExportFormatter ef;
        for (int r = 0; r < rows.size(); r++) {
            Object row = rows.get(r);
            this.model.initRow(row, r);

            if (isBeforeRow) {
                // iterator on columns
                for (DataListTableColumn column : this.model.getHeaderCellList()) {
                    ef = formatter.get(column.getDataListColumn());
                    if (ef != null && ef.isPdfBeforeRow()) {
                        value = this.model.getValue(row, column, this.decorated);
                        dropCellImages();
                        ef.pdfBeforeRow(datalist, row, value, writer);
                    }
                }
            }

            for (DataListTableColumn column : this.model.getHeaderCellList()) {
                // Get the value to be displayed for the column
                value = this.model.getValue(row, column, this.decorated);
                // the cell's images (e.g. from the Image Formatter), drawn after its text
                List<Image> images = this.decorated && this.model.getDecorator() != null
                        ? cellImages(this.model.getDecorator().takeCellImages()) : null;

                // every other row lightly shaded
                writer.addCell(ObjectUtils.toString(value), rowCnt % 2 == 1 ? DataListPdfWriter.STRIPE : null, images);
            }

            if (isAfterRow) {
                // iterator on columns
                for (DataListTableColumn column : this.model.getHeaderCellList()) {
                    ef = formatter.get(column.getDataListColumn());
                    if (ef != null && ef.isPdfAfterRow()) {
                        value = this.model.getValue(row, column, this.decorated);
                        dropCellImages();
                        ef.pdfAfterRow(datalist, row, value, writer);
                    }
                }
            }

            /* split up the pdf document to prevent OutOfMemoryExceptions */
            if (rowCnt % FRAGMENT_SIZE == FRAGMENT_SIZE - 1) {
                document.add(writer.getTable());
                initTable();
                if (this.header) {
                    // the next part of the table repeats the column names only on a new page
                    generateHeaders();
                    writer.getTable().setHeaderRows(1);
                    writer.getTable().setSkipFirstHeader(true);
                }
            }
            rowCnt++;
        }
        if (rowCnt == 0) {
            // a header row repeated over no rows is not drawn, and the document would have no page
            writer.getTable().setHeaderRows(0);
            if (!this.header) {
                // nothing at all to draw: one empty line, so the PDF has its page
                document.add(new com.lowagie.text.Paragraph(" "));
            }
        }
        /* add the rest of the table */
        document.add(writer.getTable());
    }

    /** Images of a value read for a formatter's own row, not for a cell: not drawn. */
    private void dropCellImages() {
        if (this.decorated && this.model.getDecorator() != null) {
            this.model.getDecorator().takeCellImages();
        }
    }

    /** The width a cell image may take: the column's, less the cell's padding (points). */
    private float cellImageMaxWidth = CELL_IMAGE_MAX_WIDTH;

    /** The images of the export, each read and decoded once. */
    private final DataListExportImages imageReader = new DataListExportImages();
    private final Map<String, Image> decodedImages = new HashMap<String, Image>();

    /**
     * @return the images of a cell, read in the server (see {@link DataListExportImages}; others
     * are left out) and sized as the formatter gave them, else fitted in a small box
     */
    List<Image> cellImages(List<DataListExportImages.CellImage> refs) {
        if (refs == null || refs.isEmpty()) {
            return null;
        }
        List<Image> images = new ArrayList<Image>();
        for (DataListExportImages.CellImage ref : refs) {
            String key = DataListExportImages.key(ref.src);
            Image decoded = decodedImages.get(key);
            if (decoded == null && !decodedImages.containsKey(key)) {
                byte[] bytes = imageReader.readCellImage(ref.src);
                if (bytes == null) {
                    continue;
                }
                try {
                    decoded = Image.getInstance(bytes);
                } catch (Exception e) {
                    LogUtil.warn(CustomPdfViewer.class.getName(), "Export image not shown: " + e.getMessage());
                }
                // one entry per source read (null when it could not be decoded); the reader caps how many
                decodedImages.put(key, decoded);
            }
            if (decoded == null) {
                continue;
            }
            // a copy per cell (its own size); it shares the decoded image, so the file holds it once
            Image image = Image.getInstance(decoded);
            if (ref.width > 0 && ref.height > 0) {
                image.scaleAbsolute(ref.width * 0.75f, ref.height * 0.75f);
            } else if (ref.width > 0) {
                image.scaleAbsolute(ref.width * 0.75f, image.getHeight() * ref.width / image.getWidth() * 0.75f);
            } else if (ref.height > 0) {
                image.scaleAbsolute(image.getWidth() * ref.height / image.getHeight() * 0.75f, ref.height * 0.75f);
            } else {
                image.scaleToFit(CELL_IMAGE_WIDTH, CELL_IMAGE_HEIGHT);
            }
            // never wider than the column (an inline image is not wrapped) nor than the maximum box
            float maxWidth = Math.min(CELL_IMAGE_MAX_WIDTH, cellImageMaxWidth);
            if (image.getScaledWidth() > maxWidth || image.getScaledHeight() > CELL_IMAGE_MAX_HEIGHT) {
                // a size larger than a cell can hold: fitted, keeping its shape
                float fit = Math.min(maxWidth / image.getScaledWidth(), CELL_IMAGE_MAX_HEIGHT / image.getScaledHeight());
                image.scaleAbsolute(image.getScaledWidth() * fit, image.getScaledHeight() * fit);
            }
            images.add(image);
        }
        return images.isEmpty() ? null : images;
    }

    /** The box an image without a size is fitted in (points). */
    static final float CELL_IMAGE_WIDTH = 90f;
    static final float CELL_IMAGE_HEIGHT = 60f;
    /** The largest an image of a cell is drawn (points), whatever size the formatter gave. */
    static final float CELL_IMAGE_MAX_WIDTH = 200f;
    static final float CELL_IMAGE_MAX_HEIGHT = 150f;

    /**
     * Wraps errors raised while writing the PDF.
     */
    static class PdfGenerationException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        public PdfGenerationException(Throwable cause) {
            super("Error exporting table to PDF", cause);
        }
    }
}
