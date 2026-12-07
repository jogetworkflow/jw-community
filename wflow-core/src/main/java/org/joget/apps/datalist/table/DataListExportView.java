package org.joget.apps.datalist.table;

/**
 * Writes a datalist table to an export format. Implementations are named in the
 * {@code export.<type>.class} entries of {@code displaytag.properties} and must also implement
 * {@link DataListTextExportView} or {@link DataListBinaryExportView}.
 */
public interface DataListExportView {

    /**
     * @param model the table to export
     * @param exportFullList export every row, not only the current page
     * @param includeHeader write a header row
     * @param decorateValues read cells through the datalist decorator (formatted values)
     */
    void setParameters(DataListTableModel model, boolean exportFullList, boolean includeHeader, boolean decorateValues);

    /**
     * @return the content type of the export
     */
    String getMimeType();

    /**
     * Text the list's designer wants before and after the table (Export Header and Export Footer).
     * Called after {@link #setParameters} and before the export is written. Lines are separated by
     * "\n"; the text has no other control characters. Export views that do not write it may ignore it.
     * @param headerText text before the table, null for none
     * @param footerText text after the table, null for none
     */
    default void setHeaderFooterText(String headerText, String footerText) {
    }

    /**
     * The same header and footer as HTML (sanitised, see {@link DataListExportHtml}), for export
     * views that can style it. Called instead of {@link #setHeaderFooterText(String, String)}; the
     * default passes the text on to it.
     * @param headerHtml header HTML, null for none
     * @param footerHtml footer HTML, null for none
     * @param settings the list's export settings (e.g. whether a PDF repeats the header)
     */
    default void setHeaderFooterHtml(String headerHtml, String footerHtml, DataListExportSettings settings) {
        String header = DataListExportSettings.plainText(headerHtml);
        String footer = DataListExportSettings.plainText(footerHtml);
        if (header != null || footer != null) {
            setHeaderFooterText(header, footer);
        }
    }
}
