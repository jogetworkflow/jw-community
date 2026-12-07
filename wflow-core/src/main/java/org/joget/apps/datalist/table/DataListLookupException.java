package org.joget.apps.datalist.table;

/**
 * Thrown when a property cannot be read from a datalist row or bean.
 */
public class DataListLookupException extends Exception {

    private static final long serialVersionUID = 1L;

    public DataListLookupException(Object bean, String propertyName, Throwable cause) {
        super("Error looking up property \"" + propertyName + "\" in object type \""
                + (bean != null ? bean.getClass().getName() : "null") + "\"", cause);
    }
}
