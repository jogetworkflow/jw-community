package org.joget.apps.displaytag.export;

import java.io.OutputStream;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.Map;

import java.util.List;

import org.apache.commons.lang.StringUtils;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.joget.apps.app.dao.FormDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.FormDefinition;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.datalist.model.DataList;
import org.joget.apps.datalist.model.DataListColumn;
import org.joget.apps.datalist.model.DataListColumnFormat;
import org.joget.apps.datalist.model.DataListExcelExportFormatter;
import org.joget.apps.datalist.model.DataListExcelWriter;
import org.joget.apps.datalist.table.DataListBinaryExportView;
import org.joget.apps.datalist.table.DataListExportHtml;
import org.joget.apps.datalist.table.DataListExportSettings;
import org.joget.apps.datalist.table.DataListTableColumn;
import org.joget.apps.datalist.table.DataListTableModel;
import org.joget.apps.form.model.Element;
import org.joget.apps.form.model.Form;
import org.joget.apps.form.service.FormService;
import org.joget.apps.form.service.FormUtil;
import org.joget.commons.util.LogUtil;

public class CustomExcelHssfView implements DataListBinaryExportView {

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
    private DataListExcelWriter writer;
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
     * The Excel formatter of each datalist column that has one. Matched by column, not by
     * position: the exported columns are not always all the datalist columns.
     */
    private Map<DataListColumn, DataListExcelExportFormatter> formatter = new IdentityHashMap<DataListColumn, DataListExcelExportFormatter>();

    /**
     * Datalist column → style preference ("us" / "euro"), populated from the form
     * element definitions during {@link #setParameters}.
     */
    private Map<DataListColumn, String> colPreferences = new IdentityHashMap<>();

    /**
     * Datalist column → the {prefix, postfix} its form element is configured
     * with, populated alongside {@link #colPreferences}.
     */
    private Map<DataListColumn, String[]> colAffixes = new IdentityHashMap<>();

    @Override
    public void setParameters(DataListTableModel tableModel, boolean exportFullList, boolean includeHeader,
            boolean decorateValues) {
        this.model = tableModel;
        this.exportFull = exportFullList;
        this.header = includeHeader;
        this.decorated = decorateValues;
        
        datalist = tableModel.getDataList();
        if (datalist == null) return;

        DataListColumn[] columns = datalist.getColumns();

        // Read numeric style preferences from the bound form
        loadColumnStylePreferences(columns);

        // Collect per-row Excel formatter hooks
        for (int i = 0; i < columns.length; i++) {
            Collection<DataListColumnFormat> formats = columns[i].getFormats();
            if (formats == null) continue;
            for (DataListColumnFormat f : formats) {
                if (f instanceof DataListExcelExportFormatter) {
                    DataListExcelExportFormatter ef = (DataListExcelExportFormatter) f;
                    if (ef.isExcelBeforeRow()) isBeforeRow = true;
                    if (ef.isExcelAfterRow())  isAfterRow  = true;
                    formatter.put(columns[i], ef);
                }
            }
        }
    }

    /**
     * Export Header and Export Footer HTML (sanitised), null for none.
     */
    private String headerHtml;
    private String footerHtml;
    /** Fonts and cell styles shared by the header and footer rows, by style. */
    private final Map<String, Font> textFonts = new java.util.HashMap<String, Font>();
    private final Map<String, CellStyle> textStyles = new java.util.HashMap<String, CellStyle>();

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
    }

    /**
     * Writes header or footer HTML as rows above or below the table: one row per line, a text cell
     * (never a formula) merged across the table's width, aligned like the line, in the bold, italic,
     * underline, size and colour of the line's first styled text. Merged cells are left out of the
     * column widths.
     * Images are not written to Excel.
     */
    protected void writeTextRows(SXSSFWorkbook wb, SXSSFSheet sheet, String html) {
        if (html == null) {
            return;
        }
        int width = this.model.getHeaderCellList().size();
        int lines = 0;
        for (DataListExportHtml.Block block : DataListExportHtml.toBlocks(html)) {
            if (block.image != null || lines >= PdfHeaderFooter.MAX_BLOCKS) {
                continue;
            }
            lines++;
            writer.createNewRow();
            Cell cell = writer.getCurrentRow().createCell(0);
            String text = block.getText().replace('\u00A0', ' ');
            if (text.length() > 32000) {
                text = text.substring(0, 32000);
            }
            // one style per line (the first run with text): the streaming workbook writes inline
            // strings, which cannot hold styles per run
            DataListExportHtml.Run styled = null;
            for (DataListExportHtml.Run run : block.runs) {
                if (!run.text.trim().isEmpty()) {
                    styled = run;
                    break;
                }
            }
            cell.setCellValue(text);
            cell.setCellStyle(textStyle(wb, block.align, styled));
            if (width > 1) {
                int rowNum = writer.getCurrentRow().getRowNum();
                sheet.addMergedRegion(new CellRangeAddress(rowNum, rowNum, 0, width - 1));
            }
        }
    }

    private Font textFont(SXSSFWorkbook wb, DataListExportHtml.Run run) {
        String key = run.styleKey();
        Font font = textFonts.get(key);
        if (font == null) {
            font = wb.createFont();
            font.setBold(run.bold);
            font.setItalic(run.italic);
            if (run.underline) {
                font.setUnderline(Font.U_SINGLE);
            }
            if (run.size > 0) {
                font.setFontHeightInPoints((short) Math.round(run.size));
            }
            if (run.color != null && font instanceof XSSFFont) {
                try {
                    ((XSSFFont) font).setColor(new XSSFColor(java.awt.Color.decode(run.color), null));
                } catch (NumberFormatException e) {
                    // no colour
                }
            }
            textFonts.put(key, font);
        }
        return font;
    }

    private CellStyle textStyle(SXSSFWorkbook wb, String align, DataListExportHtml.Run run) {
        String key = align + "|" + (run != null ? run.styleKey() : "");
        CellStyle style = textStyles.get(key);
        if (style == null) {
            style = wb.createCellStyle();
            style.setAlignment("center".equals(align) ? HorizontalAlignment.CENTER : ("right".equals(align) ? HorizontalAlignment.RIGHT : HorizontalAlignment.LEFT));
            if (run != null) {
                style.setFont(textFont(wb, run));
            }
            textStyles.put(key, style);
        }
        return style;
    }

    /**
     * @return "application/vnd.ms-excel"
     */
    public String getMimeType() {
        return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet;charset=UTF-8";
    }

    @Override
    public void doExport(OutputStream out) {
        SXSSFWorkbook wb = null;
        try {
            wb = new SXSSFWorkbook(100); 
            SXSSFSheet sheet = (SXSSFSheet) wb.createSheet("-");
            writer = new DataListExcelWriter(wb, sheet);
            
            String columnHeader = null;
            
            // the writer takes the position of the exported column
            List<DataListTableColumn> exportColumns = this.model.getHeaderCellList();
            for (int c = 0; c < exportColumns.size(); c++) {
                DataListColumn column = exportColumns.get(c).getDataListColumn();
                if (column != null && colPreferences.containsKey(column)) {
                    writer.setColumnPreference(c, colPreferences.get(column));
                    String[] affixes = colAffixes.get(column);
                    if (affixes != null) {
                        writer.setColumnAffixes(c, affixes[0], affixes[1]);
                    }
                }
            }
            writeTextRows(wb, sheet, headerHtml);
            if (this.header) {
                // Create an header row
                writer.createNewRow();
                
                for (DataListTableColumn headerCell : this.model.getHeaderCellList()) {
                    columnHeader = headerCell.getExportTitle();
                    writer.addHeaderCell(columnHeader, null);
                }
            }

            // get the correct rows (full or partial list according to the exportFull field)
            List<?> rows = this.model.getRows(this.exportFull);
            Object value = null;
            DataListExcelExportFormatter ef;
            for (int r = 0; r < rows.size(); r++) {
                Object row = rows.get(r);
                this.model.initRow(row, r);
                
                if (isBeforeRow) {
                    // iterator on columns
                    for (DataListTableColumn column : this.model.getHeaderCellList()) {
                        ef = formatter.get(column.getDataListColumn());
                        if (ef != null && ef.isExcelBeforeRow()) {
                            value = this.model.getValue(row, column, this.decorated);
                            ef.excelBeforeRow(datalist, row, value, writer);
                        }
                    }
                }

                writer.createNewRow();
                for (DataListTableColumn column : this.model.getHeaderCellList()) {
                    // Get the value to be displayed for the column
                    value = this.model.getValue(row, column, this.decorated);
                    writer.addCell(value);
                }

                if (isAfterRow) {
                    // iterator on columns
                    for (DataListTableColumn column : this.model.getHeaderCellList()) {
                        ef = formatter.get(column.getDataListColumn());
                        if (ef != null && ef.isExcelAfterRow()) {
                            value = this.model.getValue(row, column, this.decorated);
                            ef.excelAfterRow(datalist, row, value, writer);
                        }
                    }
                }
            }

            writeTextRows(wb, sheet, footerHtml);
            writer.adjustColumnWidth();
            wb.write(out);
        } catch (Exception e) {
            LogUtil.error(CustomExcelHssfView.class.getName(), e, "Error during Excel export");
            throw new RuntimeException(e.getLocalizedMessage());
        } finally {
            if (wb != null) {
                try {
                    wb.dispose(); //should call this to remove all temp file
                    wb.close();
                } catch (Exception e) {}
            }
        }
    }

    /**
     * Walk each DataList column and look up the matching form element.
     * If the element carries a {@code "style"} property ("us" or "euro"), store
     * that as a column preference so the writer can resolve ambiguous numbers,
     * together with its configured prefix and postfix.
     */
    private void loadColumnStylePreferences(DataListColumn[] columns) {
        try {
            AppDefinition appDef = AppUtil.getCurrentAppDefinition();
            if (appDef == null) return;

            String formDefId = datalist.getBinder() != null
                               ? (String) datalist.getBinder().getProperty("formDefId")
                               : null;
            if (StringUtils.isBlank(formDefId)) return;

            FormDefinitionDao formDefinitionDao =
                (FormDefinitionDao) AppUtil.getApplicationContext().getBean("formDefinitionDao");
            FormService formService =
                (FormService) AppUtil.getApplicationContext().getBean("formService");

            FormDefinition formDef = formDefinitionDao.loadById(formDefId, appDef);
            if (formDef == null) return;

            Form form = (Form) formService.createElementFromJson(formDef.getJson(), false);

            for (int i = 0; i < columns.length; i++) {
                String  colName = columns[i].getName();
                Element el = FormUtil.findElement(colName, form, null);
                if (el == null) continue;

                String style = el.getPropertyString("style");
                if (StringUtils.isNotBlank(style)) {
                    colPreferences.put(columns[i], style.toLowerCase());
                    colAffixes.put(columns[i], new String[]{ el.getPropertyString("prefix"),
                                                    el.getPropertyString("postfix") });
                }
            }
        } catch (Exception e) {
            LogUtil.error(CustomExcelHssfView.class.getName(), e,
                          "Error reading form element styles for Excel export");
        }
    }
}
