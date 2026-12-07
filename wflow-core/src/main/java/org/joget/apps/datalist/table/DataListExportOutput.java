package org.joget.apps.datalist.table;

import java.io.IOException;
import java.io.OutputStream;
import java.io.Writer;

/**
 * Where a datalist export is written. The export replaces the page it was requested from: opening
 * the output drops whatever the page wrote so far, so the file is streamed to the browser instead
 * of being held in memory.
 */
public interface DataListExportOutput {

    /**
     * Starts a binary export.
     * @param contentType content type of the file
     * @param fileName file name offered to the browser, or null for none
     * @return the stream to write the file to
     * @throws IOException when the response cannot be written
     */
    OutputStream openStream(String contentType, String fileName) throws IOException;

    /**
     * Starts a text export, encoded with the charset of the content type.
     * @param contentType content type of the file
     * @param fileName file name offered to the browser, or null for none
     * @return the writer to write the file to
     * @throws IOException when the response cannot be written
     */
    Writer openWriter(String contentType, String fileName) throws IOException;

    /**
     * Answers the export request with an error page instead of a file.
     * @param status http status
     * @param message plain text message shown to the user
     * @throws IOException when the response cannot be written
     */
    void sendError(int status, String message) throws IOException;

    /**
     * Records that the export failed after it was opened. Through the export filter the request is
     * then answered with an error instead of the short file.
     * @param error the cause
     */
    void failed(Throwable error);

    /**
     * @return true once a file or an error page has been written
     */
    boolean isUsed();
}
