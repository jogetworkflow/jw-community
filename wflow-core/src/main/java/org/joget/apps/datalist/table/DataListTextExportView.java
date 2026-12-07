package org.joget.apps.datalist.table;

import java.io.Writer;

/**
 * An export written as text, e.g. CSV or XML.
 */
public interface DataListTextExportView extends DataListExportView {

    /**
     * @param out where the export is written
     * @throws Exception when the export fails
     */
    void doExport(Writer out) throws Exception;
}
