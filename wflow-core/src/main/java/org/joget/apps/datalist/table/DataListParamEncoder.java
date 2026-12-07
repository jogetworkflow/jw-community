package org.joget.apps.datalist.table;

import java.io.Serializable;

/**
 * Builds the per-datalist prefix of the table parameters, "d-&lt;n&gt;-", where n is a checksum of
 * the datalist id. The algorithm must not change: the prefix is part of every saved datalist URL.
 */
public class DataListParamEncoder implements Serializable {

    private static final long serialVersionUID = 1L;

    private final String parameterIdentifier;

    public DataListParamEncoder(String id) {
        String stringIdentifier = "x-" + id;
        int checkSum = 17;
        for (int j = 0; j < stringIdentifier.length(); j++) {
            checkSum = 3 * checkSum + stringIdentifier.charAt(j);
        }
        checkSum &= 0x7fffff;
        this.parameterIdentifier = "d-" + checkSum + "-";
    }

    /**
     * @param paramName one of the {@link DataListTableParameters} names or any other datalist parameter
     * @return the parameter name prefixed for this datalist
     */
    public String encodeParameterName(String paramName) {
        return parameterIdentifier + paramName;
    }

    /**
     * @param paramName a request parameter name
     * @return true when the name carries this datalist's prefix
     */
    public boolean isParameterEncoded(String paramName) {
        return paramName != null && paramName.startsWith(parameterIdentifier);
    }
}
