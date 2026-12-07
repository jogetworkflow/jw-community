package org.displaytag.tags;

import org.joget.apps.datalist.table.DataListTableParameters;

/**
 * Compatibility for plugins written against displaytag 1.2, which Joget no longer ships: the same
 * constants with the same values, so those plugins build and run on Joget 9.2 unchanged. New code
 * uses {@link DataListTableParameters}.
 */
@Deprecated
public final class TableTagParameters {

    public static final String PARAMETER_SORT = DataListTableParameters.PARAMETER_SORT;
    public static final String PARAMETER_SORTUSINGNAME = DataListTableParameters.PARAMETER_SORTUSINGNAME;
    public static final String PARAMETER_PAGE = DataListTableParameters.PARAMETER_PAGE;
    public static final String PARAMETER_ORDER = DataListTableParameters.PARAMETER_ORDER;
    public static final String PARAMETER_EXPORTTYPE = DataListTableParameters.PARAMETER_EXPORTTYPE;
    public static final String PARAMETER_EXPORTING = DataListTableParameters.PARAMETER_EXPORTING;
    public static final String SORT_AMOUNT_PAGE = "page";
    public static final String SORT_AMOUNT_LIST = "list";
    public static final String SORT_AMOUNT_EXTERNAL = "external";
    public static final String CSS_EMPTYLIST = DataListTableParameters.CSS_EMPTYLIST;
    public static final String BEAN_BUFFER = DataListTableParameters.BEAN_BUFFER;
    public static final String BEAN_CONTENTTYPE = DataListTableParameters.BEAN_CONTENTTYPE;
    public static final String BEAN_FILENAME = DataListTableParameters.BEAN_FILENAME;
    public static final String BEAN_BODY = DataListTableParameters.BEAN_BODY;

    private TableTagParameters() {
    }
}
