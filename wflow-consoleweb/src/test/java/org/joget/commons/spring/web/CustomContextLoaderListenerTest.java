package org.joget.commons.spring.web;

import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletContextEvent;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.web.context.ContextLoader;
import org.springframework.web.context.WebApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class CustomContextLoaderListenerTest {

    public static class NullMessageBean {
        public NullMessageBean() {
            throw new NullPointerException();
        }
    }

    public static class FailingBean {
        public FailingBean() {
            throw new IllegalStateException("Test bean failed to start");
        }
    }

    static final String NO_DIALECT = "Unable to determine Dialect without JDBC metadata (please set 'hibernate.dialect')";

    static final String DATABASE_ERROR_POINTER = "(the database error is logged above by org.hibernate.orm.jdbc.error)";

    public static class NoDatabaseBean {
        public NoDatabaseBean() {
            throw new IllegalStateException(NO_DIALECT);
        }
    }

    /** The no-database failure with two database errors in its cause chain, above the root cause. */
    public static class NoDatabaseSqlCauseBean {
        public NoDatabaseSqlCauseBean() {
            throw new IllegalStateException("Test session factory failed",
                    new SQLException("Test outer database error",
                            new SQLException("Access denied for user 'test' to database 'missing'",
                                    new IllegalStateException(NO_DIALECT))));
        }
    }

    /** The no-database failure with the database error as a suppressed exception. */
    public static class NoDatabaseSuppressedSqlBean {
        public NoDatabaseSuppressedSqlBean() {
            IllegalStateException e = new IllegalStateException(NO_DIALECT);
            e.addSuppressed(new SQLException("Test connection refused"));
            throw e;
        }
    }

    /** A failure whose cause chain is a cycle: the root-cause walk must end. */
    public static class CyclicCauseBean {
        public CyclicCauseBean() {
            IllegalStateException first = new IllegalStateException("Test cyclic failure, first");
            IllegalStateException second = new IllegalStateException("Test cyclic failure, second", first);
            first.initCause(second);
            throw first;
        }
    }

    /** Collects the listener's ERROR events. */
    static class CapturingAppender extends AbstractAppender {
        final List<LogEvent> events = Collections.synchronizedList(new ArrayList<>());

        CapturingAppender() {
            super("CustomContextLoaderListenerTest", null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent event) {
            if (CustomContextLoaderListener.class.getName().equals(event.getLoggerName()) && event.getLevel() == Level.ERROR) {
                events.add(event.toImmutable());
            }
        }
    }

    @BeforeEach
    @AfterEach
    public void resetLoggedStartupFailure() {
        CustomContextLoaderListener.resetLoggedStartupFailure();
    }

    /**
     * A startup failure whose root cause has no message must still be handled by the listener.
     * If it escapes, Tomcat fails the whole /jw context and every URL, /jw/setup included,
     * returns 404.
     */
    @Test
    public void testRootCauseWithoutMessageDoesNotEscape() {
        Map<String, Object> attributes = new HashMap<>();

        start("nullMessageBeanContext.xml", attributes);

        assertNull(attributes.get(WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE));
    }

    /**
     * The first startup failure is logged with its stack trace, so the cause reaches the log file.
     */
    @Test
    public void testFirstFailureIsLoggedWithStackTrace() {
        List<LogEvent> events = capture(() -> start("failingBeanContext.xml", new HashMap<>()));

        assertEquals(1, events.size());
        assertInstanceOf(BeanCreationException.class, events.get(0).getThrown());
        assertTrue(events.get(0).getMessage().getFormattedMessage().contains("Error initializing WebApplicationContext"));
    }

    /**
     * Without a reset the same root cause is logged in one line; after a reset it is logged with its stack trace
     * again. Checked within one test, so it does not depend on what earlier tests left behind.
     */
    @Test
    public void testResetLogsTheStackTraceAgain() {
        capture(() -> start("failingBeanContext.xml", new HashMap<>()));
        List<LogEvent> repeated = capture(() -> start("failingBeanContext.xml", new HashMap<>()));
        assertEquals(1, repeated.size());
        assertNull(repeated.get(0).getThrown(), "same root cause without a reset: one line");

        CustomContextLoaderListener.resetLoggedStartupFailure();

        List<LogEvent> afterReset = capture(() -> start("failingBeanContext.xml", new HashMap<>()));
        assertEquals(1, afterReset.size());
        assertInstanceOf(BeanCreationException.class, afterReset.get(0).getThrown(), "after a reset: full stack trace");
    }

    /**
     * When a caller runs the listener again (the filter proxy does when it finds no context), a repeated failure
     * with the same root cause is logged in one line. A general failure is not a database failure, so neither line
     * points to the database error.
     */
    @Test
    public void testRepeatedFailureIsLoggedInOneLine() {
        String[] stdout = new String[1];
        capture(() -> stdout[0] = captureStdout(() -> start("failingBeanContext.xml", new HashMap<>())));
        assertTrue(stdout[0].contains("ERROR : Test bean failed to start"), stdout[0]);
        assertFalse(stdout[0].contains("database error"), stdout[0]);

        List<LogEvent> events = capture(() -> start("failingBeanContext.xml", new HashMap<>()));

        assertEquals(1, events.size());
        assertNull(events.get(0).getThrown());
        String message = events.get(0).getMessage().getFormattedMessage();
        assertTrue(message.contains("Test bean failed to start (stack trace logged at the first failure)"), message);
        assertFalse(message.contains("database error"), message);
    }

    /**
     * The one-line repeat is keyed on the root cause: a failure with another root cause after a logged one is logged
     * with its own stack trace.
     */
    @Test
    public void testDifferentRootCauseIsLoggedWithItsStackTrace() {
        capture(() -> start("failingBeanContext.xml", new HashMap<>()));

        List<LogEvent> events = capture(() -> start("nullMessageBeanContext.xml", new HashMap<>()));

        assertEquals(1, events.size());
        assertInstanceOf(BeanCreationException.class, events.get(0).getThrown(),
                "a new root cause is logged with its stack trace: " + events.get(0).getMessage().getFormattedMessage());
    }

    /**
     * The root-cause walk ends on a cyclic cause chain, and the failure is logged and does not escape.
     */
    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testCyclicCauseChainIsLogged() {
        Map<String, Object> attributes = new HashMap<>();

        List<LogEvent> events = capture(() -> start("cyclicCauseBeanContext.xml", attributes));

        assertEquals(1, events.size());
        assertInstanceOf(BeanCreationException.class, events.get(0).getThrown());
        assertNull(attributes.get(WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE));
    }

    /**
     * Before setup there is no database: one line on every attempt, without a stack trace.
     */
    @Test
    public void testNoDatabaseIsLoggedInOneLine() {
        for (int attempt = 1; attempt <= 2; attempt++) {
            List<LogEvent> events = capture(() -> start("noDatabaseBeanContext.xml", new HashMap<>()));

            assertEquals(1, events.size(), "attempt " + attempt);
            assertNull(events.get(0).getThrown(), "attempt " + attempt);
            assertTrue(events.get(0).getMessage().getFormattedMessage().contains("Fail to connect database"), "attempt " + attempt);
        }
    }

    /**
     * Hibernate logs the JDBC error itself and fails without it as a cause, so the line points to Hibernate's log.
     */
    @Test
    public void testNoDatabaseWithoutDatabaseErrorPointsToHibernateLog() {
        String[] stdout = new String[1];
        List<LogEvent> events = capture(() -> stdout[0] = captureStdout(() -> start("noDatabaseBeanContext.xml", new HashMap<>())));

        assertEquals(1, events.size());
        assertNull(events.get(0).getThrown());
        String message = events.get(0).getMessage().getFormattedMessage();
        assertTrue(message.contains("Fail to connect database: " + NO_DIALECT + " " + DATABASE_ERROR_POINTER), message);
        assertTrue(stdout[0].contains("ERROR : Fail to connect database " + DATABASE_ERROR_POINTER), stdout[0]);
    }

    /**
     * A database error in the exception is added to the one line: the deepest one in the cause chain.
     */
    @Test
    public void testNoDatabaseWithDatabaseErrorInCauseChainAddsIt() {
        String[] stdout = new String[1];
        List<LogEvent> events = capture(() -> stdout[0] = captureStdout(() -> start("noDatabaseSqlCauseBeanContext.xml", new HashMap<>())));

        assertEquals(1, events.size());
        assertNull(events.get(0).getThrown());
        String message = events.get(0).getMessage().getFormattedMessage();
        assertTrue(message.contains("Fail to connect database: " + NO_DIALECT + " (Access denied for user 'test' to database 'missing')"), message);
        assertFalse(message.contains("Test outer database error"), message);
        assertFalse(message.contains(DATABASE_ERROR_POINTER), message);
        assertTrue(stdout[0].contains("ERROR : Fail to connect database (Access denied for user 'test' to database 'missing')"), stdout[0]);
    }

    /**
     * A database error attached as a suppressed exception is added to the one line too.
     */
    @Test
    public void testNoDatabaseWithSuppressedDatabaseErrorAddsIt() {
        List<LogEvent> events = capture(() -> start("noDatabaseSuppressedSqlBeanContext.xml", new HashMap<>()));

        assertEquals(1, events.size());
        assertNull(events.get(0).getThrown());
        String message = events.get(0).getMessage().getFormattedMessage();
        assertTrue(message.contains("Fail to connect database: " + NO_DIALECT + " (Test connection refused)"), message);
    }

    /**
     * The search for the database error walks causes and suppressed exceptions without looping on a cycle, and
     * falls back to the exception's string when it has no message.
     */
    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testFindDatabaseErrorHandlesCyclesAndMissingMessages() {
        IllegalStateException a = new IllegalStateException("a");
        IllegalStateException b = new IllegalStateException("b", new SQLException("Test database error"));
        a.addSuppressed(b);
        b.addSuppressed(a);
        assertEquals("Test database error", CustomContextLoaderListener.findDatabaseError(a));

        assertEquals("java.sql.SQLException", CustomContextLoaderListener.findDatabaseError(new IllegalStateException(new SQLException())));
        assertNull(CustomContextLoaderListener.findDatabaseError(new IllegalStateException(NO_DIALECT)));
    }

    private void start(String contextXml, Map<String, Object> attributes) {
        ServletContext servletContext = mock(ServletContext.class);
        when(servletContext.getInitParameter(ContextLoader.CONFIG_LOCATION_PARAM))
                .thenReturn("classpath:org/joget/commons/spring/web/" + contextXml);
        // without this the refresh fails on the mock before the test bean is created
        when(servletContext.getInitParameterNames()).thenReturn(Collections.emptyEnumeration());
        when(servletContext.getClassLoader()).thenReturn(getClass().getClassLoader());
        doAnswer(i -> attributes.put(i.getArgument(0), i.getArgument(1)))
                .when(servletContext).setAttribute(anyString(), any());
        when(servletContext.getAttribute(anyString())).thenAnswer(i -> attributes.get((String) i.getArgument(0)));
        doAnswer(i -> attributes.remove((String) i.getArgument(0)))
                .when(servletContext).removeAttribute(anyString());
        when(servletContext.getAttributeNames()).thenAnswer(i -> Collections.enumeration(new ArrayList<>(attributes.keySet())));

        new CustomContextLoaderListener().contextInitialized(new ServletContextEvent(servletContext));
    }

    /** Runs the work and returns what it printed to System.out. */
    private static String captureStdout(Runnable work) {
        PrintStream original = System.out;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
        try {
            work.run();
        } finally {
            System.setOut(original);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    /** Runs the work with an appender on the root logger and returns the listener's ERROR events. */
    private static List<LogEvent> capture(Runnable work) {
        LoggerContext context = LoggerContext.getContext(false);
        LoggerConfig root = context.getConfiguration().getRootLogger();
        CapturingAppender appender = new CapturingAppender();
        appender.start();
        root.addAppender(appender, null, null);
        context.updateLoggers();
        try {
            work.run();
            return new ArrayList<>(appender.events);
        } finally {
            root.removeAppender(appender.getName());
            context.updateLoggers();
            appender.stop();
        }
    }
}
