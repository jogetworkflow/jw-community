package org.joget.apps.datalist.table;

import java.io.PrintWriter;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletResponse;
import org.joget.apps.form.model.FormRow;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterConfig;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Codes, property lookup, properties and the export filter of the datalist table.
 */
public class DataListTableSupportTest {

    @Test
    public void codesAreTheOnesInSavedUrls() {
        assertEquals("s", DataListTableParameters.PARAMETER_SORT);
        assertEquals("o", DataListTableParameters.PARAMETER_ORDER);
        assertEquals("p", DataListTableParameters.PARAMETER_PAGE);
        assertEquals("e", DataListTableParameters.PARAMETER_EXPORTTYPE);
        assertEquals("6578706f7274", DataListTableParameters.PARAMETER_EXPORTING);

        assertEquals(0, DataListMediaType.HTML.getCode());
        assertEquals(1, DataListMediaType.CSV.getCode());
        assertEquals(2, DataListMediaType.EXCEL.getCode());
        assertEquals(3, DataListMediaType.XML.getCode());
        assertEquals(5, DataListMediaType.PDF.getCode());
        assertSame(DataListMediaType.PDF, DataListMediaType.fromParameter("5"));
        assertNull(DataListMediaType.fromParameter("4"));
        assertNull(DataListMediaType.fromParameter("x"));
        assertEquals(Arrays.asList("html", "csv", "excel", "xml", "pdf"),
                DataListMediaType.ALL.stream().map(DataListMediaType::getName).toList());

        //1 is descending, as DataList.ORDER_DESCENDING_VALUE says
        assertSame(DataListSortOrder.DESCENDING, DataListSortOrder.fromCode(1));
        assertSame(DataListSortOrder.ASCENDING, DataListSortOrder.fromCode(2));
        assertNull(DataListSortOrder.fromCode(3));
        assertNull(DataListSortOrder.fromCode(null));
    }

    public static class Bean {
        public String getName() {
            return "n";
        }
        public String getColumn(String key) {
            return "col:" + key;
        }
        public List<String> getItems() {
            return Arrays.asList("a", "b");
        }
        public Bean getChild() {
            return null;
        }
        public String getBroken() {
            throw new IllegalStateException("boom");
        }
    }

    @Test
    public void beanPropertyLookup() throws Exception {
        Map<String, Object> map = new HashMap<String, Object>();
        map.put("id", "r1");
        map.put("a.b", "dotted");
        Map<String, Object> inner = new HashMap<String, Object>();
        inner.put("x", "deep");
        map.put("nested", inner);
        assertEquals("r1", DataListBeanUtil.getBeanProperty(map, "id"));
        assertNull(DataListBeanUtil.getBeanProperty(map, "missing"));
        assertEquals("deep", DataListBeanUtil.getBeanProperty(map, "nested.x"));
        assertNull(DataListBeanUtil.getBeanProperty(map, "missing.x"));

        FormRow row = new FormRow();
        row.setProperty("title", "t");
        assertEquals("t", DataListBeanUtil.getBeanProperty(row, "title"));

        Bean bean = new Bean();
        assertEquals("n", DataListBeanUtil.getBeanProperty(bean, "name"));
        assertEquals("col:name", DataListBeanUtil.getBeanProperty(bean, "column(name)"));
        assertEquals("col:a.b", DataListBeanUtil.getBeanProperty(bean, "column(a.b)"));
        assertEquals("b", DataListBeanUtil.getBeanProperty(bean, "items[1]"));
        assertNull(DataListBeanUtil.getBeanProperty(bean, "child.name"));
        assertThrows(DataListLookupException.class, () -> DataListBeanUtil.getBeanProperty(bean, "nope"));
        assertThrows(DataListLookupException.class, () -> DataListBeanUtil.getBeanProperty(bean, "broken"));
        assertThrows(IllegalArgumentException.class, () -> DataListBeanUtil.getBeanProperty(null, "name"));
    }

    @Test
    public void defaultPropertiesAreDisplaytagDefaults() {
        DataListTableProperties props = DataListTableProperties.getInstance(Locale.US);
        assertEquals("odd", props.getCssRow(0));
        assertEquals("even", props.getCssRow(1));
        assertEquals("order1", props.getCssOrder(true));
        assertEquals("order2", props.getCssOrder(false));
        assertEquals("sortable", props.getCssSortable());
        assertEquals("sorted", props.getCssSorted());
        assertEquals(8, props.getPagingGroupSize());
        assertEquals(", ", props.getPagingPageSeparator());
        assertEquals("|", props.getExportBannerSeparator());
        assertTrue(props.getAddExport(DataListMediaType.CSV));
        assertFalse(props.getAddExport(DataListMediaType.HTML));
        assertFalse(props.getAddExport(DataListMediaType.PDF));
        assertEquals("<span class=\"export excel\">Excel </span>", props.getExportLabel(DataListMediaType.EXCEL));
        assertTrue(props.getExportFullList());
        assertTrue(props.getExportDecorated());
        assertTrue(props.getShowHeader());
        assertTrue(props.getAddPagingBannerTop());
        assertFalse(props.getAddPagingBannerBottom());
        assertEquals("<tr class=\"empty\"><td colspan=\"{0}\">Nothing found to display.</td></tr>", props.getEmptyListRowMessage());
    }

    @Test
    public void filterPassesRequestsWithoutExportMarker() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/web/userview/a/b/_/c");
        MockHttpServletResponse response = new MockHttpServletResponse();
        final ServletResponse[] seen = new ServletResponse[1];
        newFilter().doFilter(request, response, (req, res) -> {
            seen[0] = res;
            res.getWriter().write("page");
        });
        assertSame(response, seen[0]);
        assertEquals("page", response.getContentAsString());
        assertNull(request.getAttribute(DataListTableParameters.EXPORT_CONTENT_ATTRIBUTE));
    }

    @Test
    public void filterWritesPageWhenNoExportWasStored() throws Exception {
        MockHttpServletRequest request = exportRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        newFilter().doFilter(request, response, (req, res) -> {
            res.setContentType("text/html;charset=UTF-8");
            ((HttpServletResponse) res).setHeader("Cache-Control", "no-cache");
            ((HttpServletResponse) res).setHeader("X-Test", "1");
            PrintWriter w = res.getWriter();
            w.write("<html>page</html>");
            w.flush();
        });
        assertEquals("<html>page</html>", response.getContentAsString());
        assertEquals("text/html;charset=UTF-8", response.getContentType());
        assertNull(response.getHeader("Cache-Control"), "cache headers of the page are dropped");
        assertEquals("1", response.getHeader("X-Test"));
    }

    @Test
    public void filterReplacesPageWithTextExport() throws Exception {
        MockHttpServletRequest request = exportRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setCharacterEncoding("UTF-8");
        newFilter().doFilter(request, response, (req, res) -> {
            res.setContentType("text/html;charset=UTF-8");
            res.getWriter().write("<html>page</html>");
            Map<String, Object> bean = (Map<String, Object>) req.getAttribute(DataListTableParameters.EXPORT_CONTENT_ATTRIBUTE);
            assertTrue(bean.containsKey(DataListTableParameters.BEAN_BUFFER));
            bean.put(DataListTableParameters.BEAN_CONTENTTYPE, "text/csv;charset=UTF-8");
            bean.put(DataListTableParameters.BEAN_FILENAME, "export.csv");
            bean.put(DataListTableParameters.BEAN_BODY, "a,b\n你,2\n");
        });
        assertEquals("a,b\n你,2\n", response.getContentAsString());
        assertEquals("attachment; filename=\"export.csv\"", response.getHeader("Content-Disposition"));
        assertTrue(response.getContentType().startsWith("text/csv"));
        assertEquals("a,b\n你,2\n".getBytes("UTF-8").length, response.getContentLength());
    }

    @Test
    public void filterReplacesPageWithBinaryExport() throws Exception {
        MockHttpServletRequest request = exportRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        final byte[] body = new byte[]{1, 2, 3, (byte) 0xff};
        newFilter().doFilter(request, response, (req, res) -> {
            res.getWriter().write("<html>page</html>");
            Map<String, Object> bean = (Map<String, Object>) req.getAttribute(DataListTableParameters.EXPORT_CONTENT_ATTRIBUTE);
            bean.put(DataListTableParameters.BEAN_CONTENTTYPE, "application/pdf;charset=UTF-8");
            bean.put(DataListTableParameters.BEAN_FILENAME, "export.pdf");
            bean.put(DataListTableParameters.BEAN_BODY, body);
        });
        assertArrayEquals(body, response.getContentAsByteArray());
        assertEquals("attachment; filename=\"export.pdf\"", response.getHeader("Content-Disposition"));
        assertEquals(4, response.getContentLength());
    }

    @Test
    public void unbufferedExportGoesStraightToResponse() throws Exception {
        MockHttpServletRequest request = exportRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        DataListExportFilter filter = new DataListExportFilter();
        MockFilterConfig config = new MockFilterConfig();
        config.addInitParameter("buffer", "false");
        filter.init(config);
        filter.doFilter(request, response, (req, res) -> {
            res.getWriter().write("ignored page");
            //the table signals an unbuffered export, then writes it itself
            ((HttpServletResponse) res).addHeader(DataListTableParameters.PARAMETER_EXPORTING, "");
            res.getWriter().write("x,y");
        });
        assertEquals("x,y", response.getContentAsString());
    }

    static volatile boolean notAnExportViewInitialised = false;

    /** Must never be initialised by the export view lookup. */
    public static class NotAnExportView {
        static {
            notAnExportViewInitialised = true;
        }
    }

    @Test
    public void exportViewMustBeAnExportViewBeforeItIsLoaded() {
        assertThrows(IllegalStateException.class, () -> DataListTableTemplate.newExportView(NotAnExportView.class.getName()),
                "a class that is not an export view is refused");
        assertThrows(ClassNotFoundException.class, () -> DataListTableTemplate.newExportView("no.such.View"));
        assertFalse(notAnExportViewInitialised, "the refused class is never initialised");
    }

    @Test
    public void decoratorKeepsItsTableDecoratorMethods() throws Exception {
        org.joget.apps.datalist.service.DataListDecorator decorator = new org.joget.apps.datalist.service.DataListDecorator();
        //plugins compiled against the old decorator call these
        assertEquals(void.class, decorator.getClass().getMethod("finish").getReturnType());
        assertTrue(decorator.hasGetterFor("column(name)"));
        assertTrue(decorator.hasGetterFor("checkbox"));
        assertFalse(decorator.hasGetterFor("nope"));
        decorator.initRow("b", 1, 3);
        assertEquals("b", decorator.getCurrentRowObject());
        assertEquals(1, decorator.getViewIndex());
        assertEquals(3, decorator.getListIndex());
        assertEquals("", decorator.finishTable());
        assertNull(decorator.getCurrentRowObject());
    }

    private static DataListExportFilter newFilter() throws ServletException {
        DataListExportFilter filter = new DataListExportFilter();
        filter.init(new MockFilterConfig());
        return filter;
    }

    private static MockHttpServletRequest exportRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/web/userview/a/b/_/c");
        request.addParameter(DataListTableParameters.PARAMETER_EXPORTING, "1");
        request.addParameter("d-3993561-e", "1");
        return request;
    }
}
