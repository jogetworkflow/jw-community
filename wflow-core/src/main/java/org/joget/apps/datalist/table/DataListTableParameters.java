package org.joget.apps.datalist.table;

/**
 * Request parameter names used by the datalist table for sorting, paging and exporting.
 *
 * The values are the ones datalist URLs have always used, so existing bookmarks and links keep
 * working. Every name except {@link #PARAMETER_EXPORTING} is prefixed per datalist by
 * {@link DataListParamEncoder}.
 */
public final class DataListTableParameters {

    /** Sort column index. */
    public static final String PARAMETER_SORT = "s";

    /** Sort by column name instead of index. */
    public static final String PARAMETER_SORTUSINGNAME = "n";

    /** Page number, starting at 1. */
    public static final String PARAMETER_PAGE = "p";

    /** Sort order: 1 descending, 2 ascending. */
    public static final String PARAMETER_ORDER = "o";

    /** Export type code, see {@link DataListMediaType}. */
    public static final String PARAMETER_EXPORTTYPE = "e";

    /** Export marker, not prefixed. Its presence makes the export filter buffer the response. */
    public static final String PARAMETER_EXPORTING = "6578706f7274";

    /** Css class of the row shown for an empty list. */
    public static final String CSS_EMPTYLIST = "empty";

    /**
     * Request attribute holding the export content handed from the table to the export filter.
     * Keeps the name used before 9.2, so a plugin that bundles its own displaytag table still
     * hands its export to the filter.
     */
    public static final String EXPORT_CONTENT_ATTRIBUTE = "org.displaytag.filter.ResponseOverrideFilter.CONTENT_OVERRIDE_BODY";

    /** Key in the export content map: the response is buffered by the filter. */
    public static final String BEAN_BUFFER = "buffer";

    /** Key in the export content map: the {@link DataListExportOutput} the export is streamed to. */
    public static final String BEAN_OUTPUT = "output";

    /** Key in the export content map: export content type. */
    public static final String BEAN_CONTENTTYPE = "contenttype";

    /** Key in the export content map: export file name. */
    public static final String BEAN_FILENAME = "filename";

    /** Key in the export content map: export body, a String or a byte[]. */
    public static final String BEAN_BODY = "body";

    private DataListTableParameters() {
    }
}
