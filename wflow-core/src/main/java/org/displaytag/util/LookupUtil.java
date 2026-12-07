package org.displaytag.util;

import java.lang.reflect.InvocationTargetException;
import org.displaytag.exception.ObjectLookupException;
import org.joget.apps.datalist.table.DataListBeanUtil;
import org.joget.apps.datalist.table.DataListLookupException;

/**
 * Compatibility for plugins written against displaytag 1.2, which Joget no longer ships: reads bean
 * properties exactly as displaytag did (nested, indexed and mapped). The PageContext lookup of
 * displaytag is not offered. New code uses {@link DataListBeanUtil}.
 */
@Deprecated
public final class LookupUtil {

    private LookupUtil() {
    }

    /**
     * @param bean the object to read
     * @param name property name, e.g. "a.b", "list[0]", "map(key)"
     * @return the value, or null when an object on the way is null
     * @throws ObjectLookupException when the property cannot be read
     */
    public static Object getBeanProperty(Object bean, String name) throws ObjectLookupException {
        try {
            return DataListBeanUtil.getBeanProperty(bean, name);
        } catch (DataListLookupException e) {
            throw new ObjectLookupException(LookupUtil.class, bean, name, e.getCause() != null ? e.getCause() : e);
        }
    }

    public static Object getProperty(Object bean, String name) throws IllegalAccessException, InvocationTargetException, NoSuchMethodException {
        return DataListBeanUtil.getProperty(bean, name);
    }

    public static Object getIndexedProperty(Object bean, String name) throws IllegalAccessException, InvocationTargetException, NoSuchMethodException {
        return DataListBeanUtil.getIndexedProperty(bean, name);
    }
}
