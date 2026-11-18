package org.joget.workflow.model.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.apache.commons.logging.Log;
import org.joget.commons.util.LogUtil;

/**
 * Test helper: records what {@link LogUtil} logs on any thread, through its "wflow.logger" system
 * property (a static mock of LogUtil only sees the thread that created it). Use in a
 * try-with-resources block; close() restores the property.
 */
public final class CapturedLogs implements AutoCloseable {

    private static final Queue<String[]> LINES = new ConcurrentLinkedQueue<String[]>();

    private final String previous;

    private CapturedLogs() {
        previous = System.getProperty(LogUtil.SYSTEM_PROPERTY_LOGGER);
        LINES.clear();
        System.setProperty(LogUtil.SYSTEM_PROPERTY_LOGGER, Recorder.class.getName());
    }

    public static CapturedLogs start() {
        return new CapturedLogs();
    }

    /** The messages logged so far at this level ("WARN", "ERROR", ...) by this class name that contain the text. */
    public List<String> find(String level, String className, String text) {
        List<String> found = new ArrayList<String>();
        for (String[] line : LINES) {
            if (line[0].equals(level) && line[1].equals(className) && line[2].contains(text)) {
                found.add(line[2]);
            }
        }
        return found;
    }

    @Override
    public void close() {
        if (previous == null) {
            System.clearProperty(LogUtil.SYSTEM_PROPERTY_LOGGER);
        } else {
            System.setProperty(LogUtil.SYSTEM_PROPERTY_LOGGER, previous);
        }
    }

    /** The Log implementation LogUtil creates for each call, with the logging class name. */
    public static final class Recorder implements Log {
        private final String name;

        public Recorder(String name) {
            this.name = name;
        }

        private void add(String level, Object message) {
            LINES.add(new String[]{level, name, String.valueOf(message)});
        }

        @Override
        public void trace(Object message) {
            add("TRACE", message);
        }

        @Override
        public void trace(Object message, Throwable t) {
            add("TRACE", message);
        }

        @Override
        public void debug(Object message) {
            add("DEBUG", message);
        }

        @Override
        public void debug(Object message, Throwable t) {
            add("DEBUG", message);
        }

        @Override
        public void info(Object message) {
            add("INFO", message);
        }

        @Override
        public void info(Object message, Throwable t) {
            add("INFO", message);
        }

        @Override
        public void warn(Object message) {
            add("WARN", message);
        }

        @Override
        public void warn(Object message, Throwable t) {
            add("WARN", message);
        }

        @Override
        public void error(Object message) {
            add("ERROR", message);
        }

        @Override
        public void error(Object message, Throwable t) {
            add("ERROR", message);
        }

        @Override
        public void fatal(Object message) {
            add("FATAL", message);
        }

        @Override
        public void fatal(Object message, Throwable t) {
            add("FATAL", message);
        }

        @Override
        public boolean isTraceEnabled() {
            return false;
        }

        @Override
        public boolean isDebugEnabled() {
            return false;
        }

        @Override
        public boolean isInfoEnabled() {
            return true;
        }

        @Override
        public boolean isWarnEnabled() {
            return true;
        }

        @Override
        public boolean isErrorEnabled() {
            return true;
        }

        @Override
        public boolean isFatalEnabled() {
            return true;
        }
    }
}
