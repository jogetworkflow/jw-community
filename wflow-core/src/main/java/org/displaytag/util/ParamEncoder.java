package org.displaytag.util;

import java.io.Serializable;
import org.joget.apps.datalist.table.DataListParamEncoder;

/**
 * Compatibility for plugins written against displaytag 1.2, which Joget no longer ships: encodes
 * table parameter names exactly as displaytag did. New code uses {@link DataListParamEncoder}.
 */
@Deprecated
public class ParamEncoder implements Serializable {

    private static final long serialVersionUID = 1L;

    private final String tableId;

    /**
     * @param tableId the table (datalist) id
     */
    public ParamEncoder(String tableId) {
        this.tableId = tableId;
    }

    public String encodeParameterName(String paramName) {
        return new DataListParamEncoder(tableId).encodeParameterName(paramName);
    }

    public boolean isParameterEncoded(String paramName) {
        return new DataListParamEncoder(tableId).isParameterEncoded(paramName);
    }
}
