package org.joget.apps.datalist.table;

import java.io.IOException;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.Locale;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.Properties;
import java.util.ResourceBundle;
import java.util.concurrent.ConcurrentHashMap;
import jakarta.servlet.http.HttpServletRequest;
import org.joget.apps.app.web.LocalLocaleResolver;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.ResourceBundleUtil;

/**
 * Text and settings of the datalist table: paging banner, page links, export links, css classes.
 *
 * Values are looked up in this order: the i18n message with the same key (so an app or system
 * message can override any of them), then the {@code displaytag} resource bundle for the request
 * locale ({@code displaytag.properties} and its translations in the web application), then the
 * built-in defaults in {@code datalist-table-defaults.properties}.
 *
 * The merged bundle values are cached per locale. They come only from class path resources, so the
 * cache holds nothing tenant-specific; i18n messages are always read at lookup time.
 */
public class DataListTableProperties {

    /** Base name of the resource bundle that overrides the defaults. */
    public static final String LOCAL_PROPERTIES = "displaytag";

    /** Class path resource holding the built-in defaults. */
    public static final String DEFAULT_FILENAME = "datalist-table-defaults.properties";

    public static final String PROPERTY_STRING_EXPORTBANNER = "export.banner";
    public static final String PROPERTY_STRING_EXPORTBANNER_SEPARATOR = "export.banner.sepchar";
    public static final String PROPERTY_BOOLEAN_EXPORTDECORATED = "export.decorated";
    public static final String PROPERTY_STRING_EXPORTAMOUNT = "export.amount";
    public static final String PROPERTY_BOOLEAN_SHOWHEADER = "basic.show.header";
    public static final String PROPERTY_STRING_EMPTYLIST_MESSAGE = "basic.msg.empty_list";
    public static final String PROPERTY_STRING_EMPTYLISTROW_MESSAGE = "basic.msg.empty_list_row";
    public static final String PROPERTY_BOOLEAN_EMPTYLIST_SHOWTABLE = "basic.empty.showtable";
    public static final String PROPERTY_STRING_BANNER_PLACEMENT = "paging.banner.placement";
    public static final String PROPERTY_STRING_PAGING_ITEM_NAME = "paging.banner.item_name";
    public static final String PROPERTY_STRING_PAGING_ITEMS_NAME = "paging.banner.items_name";
    public static final String PROPERTY_STRING_PAGING_NOITEMS = "paging.banner.no_items_found";
    public static final String PROPERTY_STRING_PAGING_FOUND_ONEITEM = "paging.banner.one_item_found";
    public static final String PROPERTY_STRING_PAGING_FOUND_ALLITEMS = "paging.banner.all_items_found";
    public static final String PROPERTY_STRING_PAGING_FOUND_SOMEITEMS = "paging.banner.some_items_found";
    public static final String PROPERTY_INT_PAGING_GROUPSIZE = "paging.banner.group_size";
    public static final String PROPERTY_STRING_PAGING_BANNER_ONEPAGE = "paging.banner.onepage";
    public static final String PROPERTY_STRING_PAGING_BANNER_FIRST = "paging.banner.first";
    public static final String PROPERTY_STRING_PAGING_BANNER_LAST = "paging.banner.last";
    public static final String PROPERTY_STRING_PAGING_BANNER_FULL = "paging.banner.full";
    public static final String PROPERTY_STRING_PAGING_PAGE_LINK = "paging.banner.page.link";
    public static final String PROPERTY_STRING_PAGING_PAGE_SELECTED = "paging.banner.page.selected";
    public static final String PROPERTY_STRING_PAGING_PAGE_SEPARATOR = "paging.banner.page.separator";
    public static final String PROPERTY_CSS_TR_EVEN = "css.tr.even";
    public static final String PROPERTY_CSS_TR_ODD = "css.tr.odd";
    public static final String PROPERTY_CSS_TABLE = "css.table";
    public static final String PROPERTY_CSS_TH_SORTABLE = "css.th.sortable";
    public static final String PROPERTY_CSS_TH_SORTED = "css.th.sorted";
    public static final String PROPERTY_CSS_TH_SORTED_ASCENDING = "css.th.ascending";
    public static final String PROPERTY_CSS_TH_SORTED_DESCENDING = "css.th.descending";
    public static final String PROPERTY_EXPORT_PREFIX = "export";
    public static final String EXPORTPROPERTY_STRING_LABEL = "label";
    public static final String EXPORTPROPERTY_STRING_CLASS = "class";
    public static final String EXPORTPROPERTY_BOOLEAN_EXPORTHEADER = "include_header";
    public static final String EXPORTPROPERTY_STRING_FILENAME = "filename";

    private static final String SEP = ".";
    private static final Map<Locale, Properties> PROTOTYPES = new ConcurrentHashMap<Locale, Properties>();

    private final Locale locale;
    private final Properties properties;

    private DataListTableProperties(Locale locale, Properties properties) {
        this.locale = locale;
        this.properties = properties;
    }

    /**
     * @param request the current request, null to use the default locale
     * @return the table properties for the request locale
     */
    public static DataListTableProperties getInstance(HttpServletRequest request) {
        Locale locale;
        if (request != null) {
            locale = new LocalLocaleResolver().resolveLocale(request);
        } else {
            locale = Locale.getDefault();
        }
        return getInstance(locale);
    }

    /**
     * @param locale the locale, not null
     * @return the table properties for the locale
     */
    public static DataListTableProperties getInstance(Locale locale) {
        Properties props = PROTOTYPES.get(locale);
        if (props == null) {
            props = loadProperties(locale);
            Properties existing = PROTOTYPES.putIfAbsent(locale, props);
            if (existing != null) {
                props = existing;
            }
        }
        return new DataListTableProperties(locale, props);
    }

    private static Properties loadProperties(Locale locale) {
        Properties defaults = new Properties();
        try (InputStream is = DataListTableProperties.class.getResourceAsStream(DEFAULT_FILENAME)) {
            if (is != null) {
                defaults.load(is);
            } else {
                LogUtil.warn(DataListTableProperties.class.getName(), "Missing " + DEFAULT_FILENAME);
            }
        } catch (IOException e) {
            LogUtil.error(DataListTableProperties.class.getName(), e, "Error loading " + DEFAULT_FILENAME);
        }

        Properties props = new Properties(defaults);
        ResourceBundle bundle = loadBundle(locale);
        if (bundle != null) {
            Enumeration<String> keys = bundle.getKeys();
            while (keys.hasMoreElements()) {
                String key = keys.nextElement();
                props.setProperty(key, bundle.getString(key));
            }
        }
        return props;
    }

    private static ResourceBundle loadBundle(Locale locale) {
        try {
            return ResourceBundle.getBundle(LOCAL_PROPERTIES, locale, DataListTableProperties.class.getClassLoader());
        } catch (MissingResourceException e) {
            try {
                return ResourceBundle.getBundle(LOCAL_PROPERTIES, locale, Thread.currentThread().getContextClassLoader());
            } catch (MissingResourceException mre) {
                return null;
            }
        }
    }

    public Locale getLocale() {
        return locale;
    }

    /**
     * @param key property name
     * @return the i18n message for the key when there is one, else the property value, or null
     */
    public String getProperty(String key) {
        String value = ResourceBundleUtil.getMessage(key);
        if (value != null && !value.isEmpty()) {
            return value;
        }
        return properties.getProperty(key);
    }

    private boolean getBooleanProperty(String key) {
        return Boolean.TRUE.toString().equals(getProperty(key));
    }

    private int getIntProperty(String key, int defaultValue) {
        try {
            return Integer.parseInt(getProperty(key));
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    public String getPagingItemName() {
        return getProperty(PROPERTY_STRING_PAGING_ITEM_NAME);
    }

    public String getPagingItemsName() {
        return getProperty(PROPERTY_STRING_PAGING_ITEMS_NAME);
    }

    public String getPagingFoundNoItems() {
        return getProperty(PROPERTY_STRING_PAGING_NOITEMS);
    }

    public String getPagingFoundOneItem() {
        return getProperty(PROPERTY_STRING_PAGING_FOUND_ONEITEM);
    }

    public String getPagingFoundAllItems() {
        return getProperty(PROPERTY_STRING_PAGING_FOUND_ALLITEMS);
    }

    public String getPagingFoundSomeItems() {
        return getProperty(PROPERTY_STRING_PAGING_FOUND_SOMEITEMS);
    }

    public int getPagingGroupSize() {
        return getIntProperty(PROPERTY_INT_PAGING_GROUPSIZE, 8);
    }

    public String getPagingBannerOnePage() {
        return getProperty(PROPERTY_STRING_PAGING_BANNER_ONEPAGE);
    }

    public String getPagingBannerFirst() {
        return getProperty(PROPERTY_STRING_PAGING_BANNER_FIRST);
    }

    public String getPagingBannerLast() {
        return getProperty(PROPERTY_STRING_PAGING_BANNER_LAST);
    }

    public String getPagingBannerFull() {
        return getProperty(PROPERTY_STRING_PAGING_BANNER_FULL);
    }

    public String getPagingPageLink() {
        return getProperty(PROPERTY_STRING_PAGING_PAGE_LINK);
    }

    public String getPagingPageSelected() {
        return getProperty(PROPERTY_STRING_PAGING_PAGE_SELECTED);
    }

    public String getPagingPageSeparator() {
        return getProperty(PROPERTY_STRING_PAGING_PAGE_SEPARATOR);
    }

    /**
     * @param exportType an export type
     * @return true when the export link for the type is shown
     */
    public boolean getAddExport(DataListMediaType exportType) {
        return getBooleanProperty(PROPERTY_EXPORT_PREFIX + SEP + exportType.getName());
    }

    public boolean getExportHeader(DataListMediaType exportType) {
        return getBooleanProperty(PROPERTY_EXPORT_PREFIX + SEP + exportType.getName() + SEP + EXPORTPROPERTY_BOOLEAN_EXPORTHEADER);
    }

    public String getExportLabel(DataListMediaType exportType) {
        return getProperty(PROPERTY_EXPORT_PREFIX + SEP + exportType.getName() + SEP + EXPORTPROPERTY_STRING_LABEL);
    }

    public String getExportFileName(DataListMediaType exportType) {
        return getProperty(PROPERTY_EXPORT_PREFIX + SEP + exportType.getName() + SEP + EXPORTPROPERTY_STRING_FILENAME);
    }

    /**
     * @param exportType an export type
     * @return the class name of the export view for the type, or null
     */
    public String getExportClassName(DataListMediaType exportType) {
        // class names come from the class path bundles only, never from i18n messages, which app
        // designers and tenant admins can edit
        return properties.getProperty(PROPERTY_EXPORT_PREFIX + SEP + exportType.getName() + SEP + EXPORTPROPERTY_STRING_CLASS);
    }

    public boolean getExportDecorated() {
        return getBooleanProperty(PROPERTY_BOOLEAN_EXPORTDECORATED);
    }

    public String getExportBanner() {
        return getProperty(PROPERTY_STRING_EXPORTBANNER);
    }

    public String getExportBannerSeparator() {
        return getProperty(PROPERTY_STRING_EXPORTBANNER_SEPARATOR);
    }

    public boolean getShowHeader() {
        return getBooleanProperty(PROPERTY_BOOLEAN_SHOWHEADER);
    }

    public String getEmptyListMessage() {
        return getProperty(PROPERTY_STRING_EMPTYLIST_MESSAGE);
    }

    public String getEmptyListRowMessage() {
        return getProperty(PROPERTY_STRING_EMPTYLISTROW_MESSAGE);
    }

    public boolean getEmptyListShowTable() {
        return getBooleanProperty(PROPERTY_BOOLEAN_EMPTYLIST_SHOWTABLE);
    }

    public boolean getExportFullList() {
        return "list".equals(getProperty(PROPERTY_STRING_EXPORTAMOUNT));
    }

    public boolean getAddPagingBannerTop() {
        String placement = getProperty(PROPERTY_STRING_BANNER_PLACEMENT);
        return "top".equals(placement) || "both".equals(placement);
    }

    public boolean getAddPagingBannerBottom() {
        String placement = getProperty(PROPERTY_STRING_BANNER_PLACEMENT);
        return "bottom".equals(placement) || "both".equals(placement);
    }

    /**
     * @param rowNumber row number in the page, starting at 0
     * @return the css class of the row: odd for 0, 2, 4...
     */
    public String getCssRow(int rowNumber) {
        return getProperty((rowNumber % 2 == 0) ? PROPERTY_CSS_TR_ODD : PROPERTY_CSS_TR_EVEN);
    }

    public String getCssOrder(boolean ascending) {
        return getProperty(ascending ? PROPERTY_CSS_TH_SORTED_ASCENDING : PROPERTY_CSS_TH_SORTED_DESCENDING);
    }

    public String getCssSorted() {
        return getProperty(PROPERTY_CSS_TH_SORTED);
    }

    public String getCssTable() {
        return getProperty(PROPERTY_CSS_TABLE);
    }

    public String getCssSortable() {
        return getProperty(PROPERTY_CSS_TH_SORTABLE);
    }
}
