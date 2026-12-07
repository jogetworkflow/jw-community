package org.joget.apps.datalist.table;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Output types of a datalist table. The codes are the values of the export type URL parameter and
 * must not change (pdf is 5 because it was registered after a fourth, unused, type).
 */
public final class DataListMediaType {

    public static final DataListMediaType HTML = new DataListMediaType(0, "html");
    public static final DataListMediaType CSV = new DataListMediaType(1, "csv");
    public static final DataListMediaType EXCEL = new DataListMediaType(2, "excel");
    public static final DataListMediaType XML = new DataListMediaType(3, "xml");
    public static final DataListMediaType PDF = new DataListMediaType(5, "pdf");

    /** All types, in the order the export links are written. */
    public static final List<DataListMediaType> ALL = Collections.unmodifiableList(Arrays.asList(HTML, CSV, EXCEL, XML, PDF));

    private final int code;
    private final String name;

    private DataListMediaType(int code, String name) {
        this.code = code;
        this.name = name;
    }

    public int getCode() {
        return code;
    }

    public String getName() {
        return name;
    }

    /**
     * @param code an export type code, may be null
     * @return the type, or null when the code is null or unknown
     */
    public static DataListMediaType fromCode(Integer code) {
        if (code == null) {
            return null;
        }
        for (DataListMediaType type : ALL) {
            if (type.code == code) {
                return type;
            }
        }
        return null;
    }

    /**
     * @param value the raw export type parameter, may be null
     * @return the type, or null when the value is not a known code
     */
    public static DataListMediaType fromParameter(String value) {
        if (value == null) {
            return null;
        }
        try {
            return fromCode(Integer.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * @param name a type name such as "csv"
     * @return the type, or null
     */
    public static DataListMediaType fromName(String name) {
        for (DataListMediaType type : ALL) {
            if (type.name.equals(name)) {
                return type;
            }
        }
        return null;
    }

    @Override
    public String toString() {
        return name;
    }
}
