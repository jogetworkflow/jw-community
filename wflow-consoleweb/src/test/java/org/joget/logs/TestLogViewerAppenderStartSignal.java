package org.joget.logs;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.impl.Log4jLogEvent;
import org.apache.logging.log4j.message.SimpleMessage;
import org.joget.apps.datalist.table.DataListExportFilter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The log viewer only starts writing once the web application is up, which it learns from the
 * start message of the datalist export filter (the last filter initialised in web.xml).
 */
public class TestLogViewerAppenderStartSignal {

    private static LogEvent event(String loggerName) {
        return Log4jLogEvent.newBuilder().setLoggerName(loggerName).setLevel(Level.INFO)
                .setMessage(new SimpleMessage("Filter initialized. Response buffering is enabled")).build();
    }

    @Test
    public void startsOnlyAfterTheExportFilterHasStarted() {
        boolean wasLogging = LogViewerAppender.startLogging;
        LogViewerAppender appender = LogViewerAppender.createAppender("TEST", null, null);
        try {
            LogViewerAppender.startLogging = false;
            assertFalse(appender.checkStartLogging(event("org.joget.apps.app.service.AppServiceImpl")), "no logging before the web application has started");
            assertFalse(LogViewerAppender.startLogging);
            assertFalse(appender.checkStartLogging(event("org.displaytag.filter.ResponseOverrideFilter")), "the removed displaytag filter is no longer the signal");
            assertFalse(LogViewerAppender.startLogging);

            assertFalse(appender.checkStartLogging(event(DataListExportFilter.class.getName())), "the signal itself is not written");
            assertTrue(LogViewerAppender.startLogging, "the export filter's start message starts the log viewer");
            assertTrue(appender.checkStartLogging(event("org.joget.apps.app.service.AppServiceImpl")));
        } finally {
            LogViewerAppender.startLogging = wasLogging;
            appender.reset();
        }
    }
}
