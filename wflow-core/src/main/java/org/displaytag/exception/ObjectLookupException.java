package org.displaytag.exception;

import org.joget.apps.datalist.table.DataListLookupException;

/**
 * Compatibility for plugins written against displaytag 1.2, which Joget no longer ships: thrown by
 * {@link org.displaytag.util.LookupUtil} when a property cannot be read. Unlike displaytag's, it is
 * not a JSP tag exception. New code uses {@link DataListLookupException}.
 */
@Deprecated
public class ObjectLookupException extends DataListLookupException {

    private static final long serialVersionUID = 1L;

    /**
     * @param source the class that looked the property up
     * @param beanObject the object read
     * @param beanProperty the property
     * @param cause the error
     */
    public ObjectLookupException(Class source, Object beanObject, String beanProperty, Throwable cause) {
        super(beanObject, beanProperty, cause);
    }
}
