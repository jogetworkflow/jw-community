package org.joget.apps.datalist.table;

import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.List;

/**
 * Paging of a datalist table: works out the current page and writes the "N items found" banner and
 * the page links. Banner and link formats come from {@link DataListTableProperties}.
 */
public class DataListPagination {

    private final List<?> fullList;
    private final int fullListSize;
    private final int pageSize;
    private final int pageCount;
    private final boolean partialList;
    private final DataListTableProperties properties;
    private int currentPage;

    /**
     * @param list the rows: the full list, or only the current page when partialList is true
     * @param fullSize the total number of rows
     * @param itemsInPage page size, greater than 0
     * @param tableProperties banner and link formats
     * @param partialList true when list only holds the current page
     */
    public DataListPagination(List<?> list, int fullSize, int itemsInPage, DataListTableProperties tableProperties, boolean partialList) {
        this.properties = tableProperties;
        this.pageSize = itemsInPage;
        this.fullList = list;
        this.fullListSize = fullSize;
        this.pageCount = computedPageCount();
        this.currentPage = 1;
        this.partialList = partialList;
    }

    protected final int computedPageCount() {
        int div = fullListSize / pageSize;
        return (fullListSize % pageSize == 0) ? div : div + 1;
    }

    public int getPageCount() {
        return pageCount;
    }

    public int getCurrentPage() {
        return currentPage;
    }

    public int getFirstIndexForCurrentPage() {
        return getFirstIndexForPage(currentPage);
    }

    protected int getLastIndexForCurrentPage() {
        return getLastIndexForPage(currentPage);
    }

    protected int getFirstIndexForPage(int pageNumber) {
        int retval = (pageNumber - 1) * pageSize;
        return retval >= 0 ? retval : 0;
    }

    protected int getLastIndexForPage(int pageNumber) {
        int firstIndex = getFirstIndexForPage(pageNumber);
        int pageIndex = pageSize - 1;
        int lastIndex = fullListSize - 1;
        return Math.min(firstIndex + pageIndex, lastIndex);
    }

    /**
     * @return the rows of the current page
     */
    public List<?> getListForCurrentPage() {
        int firstIndex = getFirstIndexForPage(currentPage);
        int lastIndex = getLastIndexForPage(currentPage);
        if (partialList) {
            firstIndex = 0;
            lastIndex = Math.min(pageSize - 1, fullList.size() - 1);
        }
        return fullList.subList(firstIndex, lastIndex + 1);
    }

    /**
     * Sets the current page. A page below 1 becomes 1 and a page after the last becomes the last.
     * @param pageNumber the requested page
     */
    public void setCurrentPage(int pageNumber) {
        if (pageNumber < 1) {
            currentPage = 1;
        } else if (pageNumber != 1 && pageNumber > pageCount) {
            currentPage = pageCount;
        } else {
            currentPage = pageNumber;
        }
    }

    /**
     * @return the banner, e.g. "23 items found, displaying 1 to 5."
     */
    public String getSearchResultsSummary() {
        Object[] objs;
        String message;

        if (fullListSize == 0) {
            objs = new Object[]{properties.getPagingItemsName()};
            message = properties.getPagingFoundNoItems();
        } else if (fullListSize == 1) {
            objs = new Object[]{properties.getPagingItemName()};
            message = properties.getPagingFoundOneItem();
        } else if (computedPageCount() == 1) {
            objs = new Object[]{fullListSize, properties.getPagingItemsName(), properties.getPagingItemsName()};
            message = properties.getPagingFoundAllItems();
        } else {
            objs = new Object[]{
                fullListSize,
                properties.getPagingItemsName(),
                getFirstIndexForCurrentPage() + 1,
                getLastIndexForCurrentPage() + 1,
                currentPage,
                pageCount};
            message = properties.getPagingFoundSomeItems();
        }

        return MessageFormat.format(message, objs);
    }

    /**
     * @param baseHref link to the current page, cloned for every page link
     * @param pageParameter the encoded page parameter name
     * @return the page links
     */
    public String getPageNavigationBar(DataListHref baseHref, String pageParameter) {
        int groupSize = properties.getPagingGroupSize();
        List<Integer> pages = new ArrayList<Integer>();
        List<Boolean> selectedPages = new ArrayList<Boolean>();
        Integer first = null;
        Integer previous = null;
        Integer next = null;
        Integer last = null;

        if (pageCount == 0) {
            pages.add(1);
            selectedPages.add(Boolean.TRUE);
        }

        int startPage = Math.max(Math.min(currentPage - groupSize / 2, pageCount - (groupSize - 1)), 1);
        int endPage = Math.min(startPage + groupSize - 1, pageCount);

        if (currentPage != 1) {
            first = 1;
            previous = currentPage - 1;
        }

        for (int j = startPage; j <= endPage; j++) {
            pages.add(j);
            selectedPages.add(j == currentPage);
        }

        if (currentPage != pageCount) {
            next = currentPage + 1;
            last = pageCount;
        }

        String bannerFormat;
        if (pages.size() <= 1) {
            bannerFormat = properties.getPagingBannerOnePage();
        } else if (first == null) {
            bannerFormat = properties.getPagingBannerFirst();
        } else if (last == null) {
            bannerFormat = properties.getPagingBannerLast();
        } else {
            bannerFormat = properties.getPagingBannerFull();
        }

        StringBuilder buffer = new StringBuilder(100);
        String pageFormat = properties.getPagingPageLink();
        String selectedFormat = properties.getPagingPageSelected();
        String separator = properties.getPagingPageSeparator();
        for (int i = 0; i < pages.size(); i++) {
            Integer pageNumber = pages.get(i);
            String urlString = baseHref.clone().addParameter(pageParameter, pageNumber).toString();
            Object[] pageObjects = {pageNumber, urlString};
            String format = selectedPages.get(i) ? selectedFormat : pageFormat;
            buffer.append(new MessageFormat(format, properties.getLocale()).format(pageObjects));
            if (i < pages.size() - 1) {
                buffer.append(separator);
            }
        }

        Object[] bannerObjects = {
            buffer.toString(),
            baseHref.clone().addParameter(pageParameter, first),
            baseHref.clone().addParameter(pageParameter, previous),
            baseHref.clone().addParameter(pageParameter, next),
            baseHref.clone().addParameter(pageParameter, last),
            currentPage,
            last == null ? currentPage : last};

        return MessageFormat.format(bannerFormat, bannerObjects);
    }
}
