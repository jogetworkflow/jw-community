package org.joget.apps.datalist.table;

import java.io.ByteArrayOutputStream;
import java.io.CharArrayWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.Arrays;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.apache.commons.lang.StringUtils;
import org.apache.commons.logging.LogFactory;
import org.joget.commons.util.LogUtil;

/**
 * Lets a datalist export replace the page it is on.
 *
 * Only requests with the export marker parameter are touched. For those the page is buffered and
 * the datalist table gets a {@link DataListExportOutput} (request attribute
 * {@link DataListTableParameters#EXPORT_CONTENT_ATTRIBUTE}, key {@link DataListTableParameters#BEAN_OUTPUT}).
 * The export is spooled (a large one to a temporary file, not memory) and written, with its headers,
 * instead of the page once the page is done: the table is often rendered in an included JSP, where
 * response headers cannot be set. A table that
 * instead stores the whole export in the attribute (content type, file name, body) still works: the
 * stored export is written after the page has rendered. When no datalist exported, the buffered
 * page is written unchanged.
 */
public class DataListExportFilter implements Filter {

    /** Response headers that the buffered page may not set (they would apply to the export). */
    static final Set<String> FILTERED_HEADERS = new HashSet<String>(Arrays.asList("cache-control", "expires", "pragma"));

    private boolean buffer = true;

    @Override
    public void init(FilterConfig filterConfig) {
        String bufferParam = filterConfig.getInitParameter("buffer");
        buffer = bufferParam == null || "true".equalsIgnoreCase(bufferParam);
        // Logged straight through commons-logging, not LogUtil: the log viewer appender waits for this
        // message (logger name = this class) as its sign that the web application has started.
        LogFactory.getLog(DataListExportFilter.class).info("Filter initialized. Response buffering is " + (buffer ? "enabled" : "disabled"));
    }

    @Override
    public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse, FilterChain filterChain) throws IOException, ServletException {
        if (servletRequest.getParameter(DataListTableParameters.PARAMETER_EXPORTING) == null) {
            filterChain.doFilter(servletRequest, servletResponse);
            return;
        }

        HttpServletRequest request = (HttpServletRequest) servletRequest;
        HttpServletResponse response = (HttpServletResponse) servletResponse;
        BufferedResponseWrapper wrapper = new BufferedResponseWrapper(response);

        // the datalist writes its export to this output; it is sent below, once the page is done
        SpooledExportOutput output = new SpooledExportOutput();

        Map<String, Object> contentBean = new HashMap<String, Object>(4);
        if (buffer) {
            contentBean.put(DataListTableParameters.BEAN_BUFFER, Boolean.TRUE);
        }
        contentBean.put(DataListTableParameters.BEAN_OUTPUT, output);
        request.setAttribute(DataListTableParameters.EXPORT_CONTENT_ATTRIBUTE, contentBean);

        try {
            filterChain.doFilter(request, wrapper);
            contentBean.remove(DataListTableParameters.BEAN_OUTPUT);

            if (output.isUsed()) {
                writeOutput(request, response, wrapper, output);
                return;
            }
            writeExport(response, servletRequest, wrapper);
        } finally {
            contentBean.remove(DataListTableParameters.BEAN_OUTPUT);
            output.dispose();
        }
    }

    /**
     * Writes the export the datalist spooled, or its error page, instead of the page.
     */
    static void writeOutput(HttpServletRequest request, HttpServletResponse response, BufferedResponseWrapper wrapper, SpooledExportOutput output) throws IOException {
        String encoding = pageEncoding(response, wrapper);
        if (response.isCommitted()) {
            // something sent the page past the filter's buffer; the export cannot replace it
            LogUtil.warn(DataListExportFilter.class.getName(), "Datalist export not sent, the response was already committed");
            return;
        }
        response.reset();
        if (output.getFailure() != null) {
            LogUtil.error(DataListExportFilter.class.getName(), output.getFailure(), "Datalist export failed");
            response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
            return;
        }
        if (output.getStatus() != 0) {
            ResponseExportOutput.writeErrorPage(response, output.getStatus(), output.getErrorMessage());
            return;
        }
        String contentType = output.getContentType();
        if (encoding != null && contentType.indexOf("charset") == -1) {
            contentType += "; charset=" + encoding;
        }
        response.setContentType(contentType);
        if (StringUtils.isNotBlank(output.getFileName())) {
            String disposition = ResponseExportOutput.contentDisposition(output.getFileName());
            if (DataListExportSettings.getPreviewRows(request) > 0) {
                // the List Builder's export preview opens in the browser
                disposition = "inline" + disposition.substring("attachment".length());
            }
            response.setHeader("Content-Disposition", disposition);
        }
        response.setContentLengthLong(output.getLength());
        OutputStream out = response.getOutputStream();
        output.writeTo(out);
        out.flush();
    }

    /**
     * @return the character encoding of the page, used for an export content type without a charset
     */
    static String pageEncoding(HttpServletResponse response, BufferedResponseWrapper wrapper) {
        String encoding = response.getCharacterEncoding();
        String pageType = wrapper.getContentType();
        if (pageType != null && pageType.indexOf("charset") > -1) {
            encoding = StringUtils.substringAfter(pageType, "charset=");
        }
        return encoding;
    }

    @Override
    public void destroy() {
    }

    /**
     * Writes the export stored by the datalist table, or the buffered page when there is none.
     */
    protected static void writeExport(HttpServletResponse response, ServletRequest request, BufferedResponseWrapper wrapper) throws IOException {
        if (wrapper.isOutRequested()) {
            // the table wrote the export straight to the response
            return;
        }

        Map<String, Object> bean = (Map<String, Object>) request.getAttribute(DataListTableParameters.EXPORT_CONTENT_ATTRIBUTE);
        Object pageContent = bean != null ? bean.get(DataListTableParameters.BEAN_BODY) : null;

        if (pageContent == null) {
            response.setContentType(wrapper.getContentType());
            PrintWriter out = response.getWriter();
            out.write(wrapper.getContentAsString());
            out.flush();
            return;
        }

        if (!response.isCommitted()) {
            response.reset();
        }

        String filename = (String) bean.get(DataListTableParameters.BEAN_FILENAME);
        String contentType = (String) bean.get(DataListTableParameters.BEAN_CONTENTTYPE);

        if (StringUtils.isNotBlank(filename)) {
            response.setHeader("Content-Disposition", "attachment; filename=\"" + filename + "\"");
        }

        String characterEncoding = pageEncoding(response, wrapper);

        if (characterEncoding != null && contentType.indexOf("charset") == -1) {
            contentType += "; charset=" + characterEncoding;
        }

        response.setContentType(contentType);

        if (pageContent instanceof String) {
            if (characterEncoding != null) {
                response.setContentLength(((String) pageContent).getBytes(characterEncoding).length);
            } else {
                response.setContentLength(((String) pageContent).getBytes().length);
            }
            PrintWriter out = response.getWriter();
            out.write((String) pageContent);
            out.flush();
        } else {
            byte[] content = (byte[]) pageContent;
            response.setContentLength(content.length);
            OutputStream out = response.getOutputStream();
            out.write(content);
            out.flush();
        }
    }

    /**
     * Buffers the page while it renders. When the table signals an unbuffered export (header
     * {@link DataListTableParameters#PARAMETER_EXPORTING}), the next writer or stream goes to the real response.
     */
    protected static class BufferedResponseWrapper extends HttpServletResponseWrapper {

        private final CharArrayWriter outputWriter = new CharArrayWriter();
        private final SimpleServletOutputStream servletOutputStream = new SimpleServletOutputStream();
        private String contentType;
        private boolean state;
        private boolean outRequested;

        public BufferedResponseWrapper(HttpServletResponse httpServletResponse) {
            super(httpServletResponse);
        }

        @Override
        public String getContentType() {
            return this.contentType;
        }

        @Override
        public void setContentType(String theContentType) {
            if (state) {
                if (this.contentType != null && this.contentType.indexOf("charset") > -1) {
                    String charset = this.contentType.substring(this.contentType.indexOf("charset"));
                    getResponse().setContentType(StringUtils.substringBefore(theContentType, "charset") + '=' + charset);
                } else {
                    getResponse().setContentType(theContentType);
                }
            }
            this.contentType = theContentType;
        }

        @Override
        public PrintWriter getWriter() throws IOException {
            if (state && !outRequested) {
                this.servletOutputStream.reset();
                this.outputWriter.reset();
                this.outRequested = true;
                return ((HttpServletResponse) getResponse()).getWriter();
            }
            return new PrintWriter(this.outputWriter);
        }

        @Override
        public void flushBuffer() throws IOException {
            this.outputWriter.flush();
            this.servletOutputStream.reset();
        }

        @Override
        public ServletOutputStream getOutputStream() throws IOException {
            if (state && !outRequested) {
                this.servletOutputStream.reset();
                this.outputWriter.reset();
                this.outRequested = true;
                return ((HttpServletResponse) getResponse()).getOutputStream();
            }
            return this.servletOutputStream;
        }

        @Override
        public void addHeader(String name, String value) {
            if (DataListTableParameters.PARAMETER_EXPORTING.equals(name)) {
                state = true;
            } else if (!isFiltered(name)) {
                ((HttpServletResponse) getResponse()).addHeader(name, value);
            }
        }

        public boolean isOutRequested() {
            return this.outRequested;
        }


        public String getContentAsString() {
            return this.outputWriter.toString() + this.servletOutputStream.toString();
        }

        @Override
        public void setDateHeader(String name, long date) {
            if (!isFiltered(name)) {
                ((HttpServletResponse) getResponse()).setDateHeader(name, date);
            }
        }

        @Override
        public void addDateHeader(String name, long date) {
            if (!isFiltered(name)) {
                ((HttpServletResponse) getResponse()).addDateHeader(name, date);
            }
        }

        @Override
        public void setHeader(String name, String value) {
            if (!isFiltered(name)) {
                ((HttpServletResponse) getResponse()).setHeader(name, value);
            }
        }

        @Override
        public void setIntHeader(String name, int value) {
            if (!isFiltered(name)) {
                ((HttpServletResponse) getResponse()).setIntHeader(name, value);
            }
        }

        @Override
        public void addIntHeader(String name, int value) {
            if (!isFiltered(name)) {
                ((HttpServletResponse) getResponse()).addIntHeader(name, value);
            }
        }

        private static boolean isFiltered(String name) {
            return name != null && FILTERED_HEADERS.contains(StringUtils.lowerCase(name));
        }
    }

    /**
     * Collects bytes written to the buffered response.
     */
    protected static class SimpleServletOutputStream extends ServletOutputStream {

        private final ByteArrayOutputStream outputStream = new ByteArrayOutputStream();

        @Override
        public void write(int b) {
            this.outputStream.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) {
            this.outputStream.write(b, off, len);
        }

        @Override
        public String toString() {
            return this.outputStream.toString();
        }

        public void reset() {
            outputStream.reset();
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setWriteListener(WriteListener writeListener) {
        }
    }
}
