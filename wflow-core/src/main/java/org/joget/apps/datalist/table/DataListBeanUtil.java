package org.joget.apps.datalist.table;

import java.lang.reflect.InvocationTargetException;
import java.util.List;
import java.util.Map;
import org.apache.commons.beanutils.NestedNullException;
import org.apache.commons.beanutils.PropertyUtils;

/**
 * Reads a property from a datalist row: a Map key, a bean getter, a mapped property such as
 * {@code column(name)}, an indexed property such as {@code items[0]}, or a nested path of these
 * separated by dots. Maps are looked up by key at every level.
 */
public final class DataListBeanUtil {

    private DataListBeanUtil() {
    }

    /**
     * @param bean the row or bean, not null
     * @param name the property path, not null
     * @return the value, or null when a step of a nested path is null or the path is not valid for the bean
     * @throws DataListLookupException when the property does not exist or its getter fails
     */
    public static Object getBeanProperty(Object bean, String name) throws DataListLookupException {
        if (bean == null) {
            throw new IllegalArgumentException("No bean specified");
        }
        if (name == null) {
            throw new IllegalArgumentException("No name specified");
        }
        try {
            return getProperty(bean, name);
        } catch (IllegalAccessException e) {
            throw new DataListLookupException(bean, name, e);
        } catch (InvocationTargetException e) {
            throw new DataListLookupException(bean, name, e);
        } catch (NoSuchMethodException e) {
            throw new DataListLookupException(bean, name, e);
        } catch (NestedNullException nne) {
            return null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Same as {@link #getBeanProperty(Object, String)} but without wrapping the reflection exceptions.
     * @param bean the row or bean
     * @param name the property path
     * @return the value
     * @throws IllegalAccessException getter not accessible
     * @throws InvocationTargetException getter failed
     * @throws NoSuchMethodException no such property
     */
    public static Object getProperty(Object bean, String name) throws IllegalAccessException, InvocationTargetException, NoSuchMethodException {
        if (bean == null) {
            throw new IllegalArgumentException("No bean specified");
        }
        if (name == null) {
            throw new IllegalArgumentException("No name specified");
        }

        Object evalBean = bean;
        String evalName = name;

        int indexOfINDEXEDDELIM;
        int indexOfMAPPEDDELIM;
        int indexOfMAPPEDDELIM2;
        int indexOfNESTEDDELIM;
        while (true) {
            indexOfNESTEDDELIM = evalName.indexOf(PropertyUtils.NESTED_DELIM);
            indexOfMAPPEDDELIM = evalName.indexOf(PropertyUtils.MAPPED_DELIM);
            indexOfMAPPEDDELIM2 = evalName.indexOf(PropertyUtils.MAPPED_DELIM2);
            if (indexOfMAPPEDDELIM2 >= 0 && indexOfMAPPEDDELIM >= 0 && (indexOfNESTEDDELIM < 0 || indexOfNESTEDDELIM > indexOfMAPPEDDELIM)) {
                indexOfNESTEDDELIM = evalName.indexOf(PropertyUtils.NESTED_DELIM, indexOfMAPPEDDELIM2);
            } else {
                indexOfNESTEDDELIM = evalName.indexOf(PropertyUtils.NESTED_DELIM);
            }
            if (indexOfNESTEDDELIM < 0) {
                break;
            }
            String next = evalName.substring(0, indexOfNESTEDDELIM);
            indexOfINDEXEDDELIM = next.indexOf(PropertyUtils.INDEXED_DELIM);
            indexOfMAPPEDDELIM = next.indexOf(PropertyUtils.MAPPED_DELIM);
            if (evalBean instanceof Map) {
                evalBean = ((Map) evalBean).get(next);
            } else if (indexOfMAPPEDDELIM >= 0) {
                evalBean = PropertyUtils.getMappedProperty(evalBean, next);
            } else if (indexOfINDEXEDDELIM >= 0) {
                evalBean = getIndexedProperty(evalBean, next);
            } else {
                evalBean = PropertyUtils.getSimpleProperty(evalBean, next);
            }

            if (evalBean == null) {
                return null;
            }
            evalName = evalName.substring(indexOfNESTEDDELIM + 1);
        }

        indexOfINDEXEDDELIM = evalName.indexOf(PropertyUtils.INDEXED_DELIM);
        indexOfMAPPEDDELIM = evalName.indexOf(PropertyUtils.MAPPED_DELIM);

        if (evalBean instanceof Map) {
            evalBean = ((Map) evalBean).get(evalName);
        } else if (indexOfMAPPEDDELIM >= 0) {
            evalBean = PropertyUtils.getMappedProperty(evalBean, evalName);
        } else if (indexOfINDEXEDDELIM >= 0) {
            evalBean = getIndexedProperty(evalBean, evalName);
        } else {
            evalBean = PropertyUtils.getSimpleProperty(evalBean, evalName);
        }

        return evalBean;
    }

    /**
     * @param bean a bean, list or array
     * @param name an indexed property such as "items[0]", or "[0]" for the bean itself
     * @return the element
     * @throws IllegalAccessException getter not accessible
     * @throws InvocationTargetException getter failed
     * @throws NoSuchMethodException no such property
     */
    public static Object getIndexedProperty(Object bean, String name) throws IllegalAccessException, InvocationTargetException, NoSuchMethodException {
        String evalName = name;
        int delim = evalName.indexOf(PropertyUtils.INDEXED_DELIM);
        int delim2 = evalName.indexOf(PropertyUtils.INDEXED_DELIM2);
        if ((delim < 0) || (delim2 <= delim)) {
            throw new IllegalArgumentException("Invalid indexed property '" + evalName + "'");
        }
        int index;
        try {
            index = Integer.parseInt(evalName.substring(delim + 1, delim2));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid indexed property '" + evalName + "'");
        }
        evalName = evalName.substring(0, delim);
        if (evalName.isEmpty()) {
            if (bean instanceof List) {
                return ((List) bean).get(index);
            } else if (bean.getClass().isArray()) {
                return ((Object[]) bean)[index];
            }
        }
        return PropertyUtils.getIndexedProperty(bean, evalName, index);
    }
}
