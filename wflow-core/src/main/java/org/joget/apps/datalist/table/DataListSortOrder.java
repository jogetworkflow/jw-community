package org.joget.apps.datalist.table;

/**
 * Sort order of a datalist, with the codes used by the order URL parameter: 1 descending,
 * 2 ascending (see {@code DataList.ORDER_DESCENDING_VALUE}).
 */
public enum DataListSortOrder {
    DESCENDING(1, "descending"),
    ASCENDING(2, "ascending");

    private final int code;
    private final String name;

    DataListSortOrder(int code, String name) {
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
     * @param code 1 (descending) or 2 (ascending), may be null
     * @return the order, or null when the code is null or unknown
     */
    public static DataListSortOrder fromCode(Integer code) {
        if (code != null) {
            for (DataListSortOrder order : values()) {
                if (order.code == code) {
                    return order;
                }
            }
        }
        return null;
    }
}
