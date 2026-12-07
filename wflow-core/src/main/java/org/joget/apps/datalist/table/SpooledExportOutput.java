package org.joget.apps.datalist.table;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import org.apache.commons.lang.StringUtils;
import org.joget.commons.util.LogUtil;

/**
 * The export output of {@link DataListExportFilter}. The datalist is rendered inside the page (often
 * in an included JSP, where the response headers cannot be changed), so the export is spooled and
 * the filter writes it, with its headers, once the page is done.
 *
 * The first {@link #MEMORY_THRESHOLD} bytes are kept in memory; a larger export goes to a temporary
 * file, so a big export does not hold the whole file in memory. When no temporary file can be
 * created, the export stays in memory.
 */
class SpooledExportOutput implements DataListExportOutput {

    static final int MEMORY_THRESHOLD = 1024 * 1024;

    private final int threshold;
    private String contentType;
    private String fileName;
    private int status = 0;
    private String errorMessage;
    private boolean used = false;
    private Throwable failure;
    private SpoolStream spool;

    SpooledExportOutput() {
        this(MEMORY_THRESHOLD);
    }

    SpooledExportOutput(int threshold) {
        this.threshold = threshold;
    }

    @Override
    public OutputStream openStream(String contentType, String fileName) throws IOException {
        start(contentType, fileName);
        spool = new SpoolStream(threshold);
        return spool;
    }

    @Override
    public Writer openWriter(String contentType, String fileName) throws IOException {
        if (contentType != null && contentType.indexOf("charset") == -1) {
            // the text is written as UTF-8, so say so (the page charset would otherwise be added)
            contentType += ";charset=UTF-8";
        }
        start(contentType, fileName);
        spool = new SpoolStream(threshold);
        return new OutputStreamWriter(spool, charsetOf(contentType));
    }

    @Override
    public void sendError(int status, String message) throws IOException {
        start(null, null);
        this.status = status;
        this.errorMessage = message;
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

    Throwable getFailure() {
        return failure;
    }

    String getContentType() {
        return contentType;
    }

    String getFileName() {
        return fileName;
    }

    /**
     * @return the error status the export answers with, or 0 for a file
     */
    int getStatus() {
        return status;
    }

    String getErrorMessage() {
        return errorMessage;
    }

    /**
     * @return the number of bytes spooled
     */
    long getLength() {
        return spool != null ? spool.length : 0;
    }

    /**
     * @return true when the export went to a temporary file
     */
    boolean isOnDisk() {
        return spool != null && spool.file != null;
    }

    /**
     * Copies the spooled export to the stream.
     */
    void writeTo(OutputStream out) throws IOException {
        if (spool != null) {
            spool.writeTo(out);
        }
    }

    /**
     * Deletes the temporary file, if any.
     */
    void dispose() {
        if (spool != null) {
            spool.dispose();
        }
    }

    private void start(String contentType, String fileName) {
        if (used) {
            throw new IllegalStateException("The datalist export has already been written");
        }
        used = true;
        this.contentType = contentType;
        this.fileName = fileName;
    }

    static Charset charsetOf(String contentType) {
        String charset = contentType != null && contentType.indexOf("charset=") > -1 ? StringUtils.substringAfter(contentType, "charset=").trim() : null;
        if (charset != null && charset.indexOf(';') > -1) {
            charset = charset.substring(0, charset.indexOf(';')).trim();
        }
        try {
            return charset != null && !charset.isEmpty() ? Charset.forName(charset) : StandardCharsets.UTF_8;
        } catch (Exception e) {
            return StandardCharsets.UTF_8;
        }
    }

    /**
     * Keeps bytes in memory up to the threshold, then moves them to a temporary file.
     */
    static class SpoolStream extends FilterOutputStream {

        private final int threshold;
        private ByteArrayOutputStream memory = new ByteArrayOutputStream();
        private File file;
        private boolean diskFailed = false;
        private long length = 0;

        SpoolStream(int threshold) {
            super(null);
            this.threshold = threshold;
            this.out = memory;
        }

        @Override
        public void write(int b) throws IOException {
            beforeWrite(1);
            out.write(b);
            length++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            beforeWrite(len);
            out.write(b, off, len);
            length += len;
        }

        private void beforeWrite(int len) {
            if (file == null && !diskFailed && memory.size() + len > threshold) {
                File tempFile = null;
                FileOutputStream fileStream = null;
                try {
                    tempFile = createTempFile();
                    fileStream = new FileOutputStream(tempFile);
                    memory.writeTo(fileStream);
                    file = tempFile;
                    out = fileStream;
                    memory = null;
                } catch (IOException | SecurityException | UnsupportedOperationException e) {
                    if (fileStream != null) {
                        try {
                            fileStream.close();
                        } catch (IOException ce) {
                            // nothing more to do
                        }
                    }
                    if (tempFile != null && !tempFile.delete()) {
                        LogUtil.warn(SpooledExportOutput.class.getName(), "Unable to delete the temporary datalist export file " + tempFile.getName());
                    }
                    // no temporary file here: keep the export in memory
                    diskFailed = true;
                    LogUtil.warn(SpooledExportOutput.class.getName(), "Datalist export kept in memory, unable to create a temporary file: " + e.toString());
                }
            }
        }

        /**
         * @return a new temporary file readable only by this process's user where the file system
         * supports it (exports of every tenant share java.io.tmpdir)
         */
        private static File createTempFile() throws IOException {
            try {
                return Files.createTempFile("datalist-export-", ".tmp",
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))).toFile();
            } catch (UnsupportedOperationException e) {
                return Files.createTempFile("datalist-export-", ".tmp").toFile();
            }
        }

        @Override
        public void close() throws IOException {
            if (file != null) {
                out.close();
            }
        }

        void writeTo(OutputStream target) throws IOException {
            if (file == null) {
                if (memory != null) {
                    memory.writeTo(target);
                }
                return;
            }
            out.flush();
            byte[] buffer = new byte[64 * 1024];
            try (InputStream in = new FileInputStream(file)) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    target.write(buffer, 0, read);
                }
            }
        }

        void dispose() {
            if (file != null) {
                try {
                    out.close();
                } catch (IOException e) {
                    // closing a file we only read from
                }
                if (!file.delete()) {
                    LogUtil.warn(SpooledExportOutput.class.getName(), "Unable to delete the temporary datalist export file " + file.getName());
                }
                file = null;
            }
            memory = null;
        }
    }
}
