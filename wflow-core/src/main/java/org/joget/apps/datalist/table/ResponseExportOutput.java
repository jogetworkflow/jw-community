package org.joget.apps.datalist.table;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.lang.StringEscapeUtils;
import org.apache.commons.lang.StringUtils;

/**
 * Writes a datalist export straight to an http response, when the export filter is not mapped. Opening it resets the response, so headers and
 * content the page set before the export are dropped, as they were when the export replaced the
 * buffered page.
 */
class ResponseExportOutput implements DataListExportOutput {

    private final HttpServletResponse response;
    private final Supplier<String> pageEncoding;
    private boolean used = false;
    private Throwable failure;

    /**
     * @param response the response the export is written to
     * @param pageEncoding character encoding of the page, added to a content type without a charset
     */
    ResponseExportOutput(HttpServletResponse response, Supplier<String> pageEncoding) {
        this.response = response;
        this.pageEncoding = pageEncoding;
    }

    @Override
    public OutputStream openStream(String contentType, String fileName) throws IOException {
        start(contentType, fileName);
        return response.getOutputStream();
    }

    @Override
    public Writer openWriter(String contentType, String fileName) throws IOException {
        start(contentType, fileName);
        return response.getWriter();
    }

    @Override
    public void sendError(int status, String message) throws IOException {
        reset();
        writeErrorPage(response, status, message);
    }

    /**
     * Writes a short error page with the message, instead of the export.
     */
    static void writeErrorPage(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("text/html;charset=UTF-8");
        String text = StringEscapeUtils.escapeHtml(message);
        PrintWriter out = response.getWriter();
        out.write("<!DOCTYPE html><html><head><meta charset=\"UTF-8\"><title>" + text + "</title></head><body><p>" + text + "</p></body></html>");
        out.flush();
    }

    @Override
    public void failed(Throwable error) {
        if (failure == null) {
            failure = error;
        }
    }

    @Override
    public boolean isUsed() {
        return used;
    }

    /**
     * @return the error recorded by {@link #failed(Throwable)}, or null
     */
    Throwable getFailure() {
        return failure;
    }

    private void start(String contentType, String fileName) throws IOException {
        String encoding = pageEncoding != null ? pageEncoding.get() : null;
        reset();
        String type = contentType;
        if (encoding != null && type.indexOf("charset") == -1) {
            type += "; charset=" + encoding;
        }
        response.setContentType(type);
        if (StringUtils.isNotEmpty(fileName)) {
            response.setHeader("Content-Disposition", contentDisposition(fileName));
        }
    }

    /**
     * @return the Content-Disposition header of an attachment. A name with characters outside
     * printable ASCII also gets the UTF-8 form (RFC 6266), with an ASCII fallback for old browsers.
     */
    static String contentDisposition(String fileName) {
        boolean ascii = true;
        StringBuilder fallback = new StringBuilder(fileName.length());
        for (int i = 0; i < fileName.length(); i++) {
            char c = fileName.charAt(i);
            if (c < 0x20 || c > 0x7e || c == '"' || c == '\\') {
                ascii = false;
                fallback.append('_');
            } else {
                fallback.append(c);
            }
        }
        if (ascii) {
            return "attachment; filename=\"" + fileName + "\"";
        }
        StringBuilder encoded = new StringBuilder();
        for (byte b : fileName.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xff;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || "!#$&+-.^_`|~".indexOf(c) >= 0) {
                encoded.append((char) c);
            } else {
                encoded.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16))).append(Character.toUpperCase(Character.forDigit(c & 0xf, 16)));
            }
        }
        return "attachment; filename=\"" + fallback + "\"; filename*=UTF-8''" + encoded;
    }

    private void reset() {
        if (used) {
            throw new IllegalStateException("The datalist export has already been written");
        }
        if (response.isCommitted()) {
            throw new IllegalStateException("Unable to reset response before returning exported data. The datalist export filter is not mapped for this request and the page has already been sent.");
        }
        response.reset();
        used = true;
    }
}
