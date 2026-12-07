package org.joget.apps.datalist.table;

import java.io.OutputStream;

/**
 * An export written as bytes, e.g. Excel or PDF.
 */
public interface DataListBinaryExportView extends DataListExportView {

    /**
     * @param out where the export is written
     * @throws Exception when the export fails
     */
    void doExport(OutputStream out) throws Exception;
}
