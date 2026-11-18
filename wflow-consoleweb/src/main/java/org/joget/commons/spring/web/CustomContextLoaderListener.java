package org.joget.commons.spring.web;

import jakarta.servlet.ServletContextEvent;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Set;
import org.joget.commons.util.LogUtil;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.web.context.ContextLoaderListener;
import org.springframework.web.context.WebApplicationContext;

/**
 * Overrides Spring's ContextLoaderListener to support re-initialization of the 
 * ApplicationContext if previous attempts fail.
 */
public class CustomContextLoaderListener extends ContextLoaderListener {

    /**
     * Hibernate's logger for JDBC errors. When it cannot connect to the database to detect the dialect, Hibernate
     * logs the JDBC error under this name and then fails without it as a cause.
     */
    static final String JDBC_ERROR_LOGGER = "org.hibernate.orm.jdbc.error";

    /**
     * Root cause of the last startup failure logged with its stack trace. The start is retried only when a caller
     * runs this listener again, as CustomDelegatingFilterProxy does when it finds no context; on that path a
     * repeated failure with the same root cause is logged in one line.
     */
    private static volatile String lastLoggedRootCause;

    public CustomContextLoaderListener() {
    }

    public CustomContextLoaderListener(WebApplicationContext context) {
        super(context);
    }

    @Override
    public void contextDestroyed(ServletContextEvent event) {
        super.contextDestroyed(event);
    }

    @Override
    public void contextInitialized(ServletContextEvent event) {
        try {
            System.out.println("===== Initializing WebApplicationContext =====");            
            LogUtil.info(getClass().getName(), "===== Initializing WebApplicationContext =====");
            super.contextInitialized(event);
        } catch(Exception e) {
            if (LogUtil.isDebugEnabled(getClass().getName())) { //if debug then log everything
                LogUtil.error(getClass().getName(), e, "===== Error initializing WebApplicationContext =====");
            } else {
                Exception exceptionToLog = (e instanceof BeanCreationException) ? null : e;
                if (exceptionToLog != null) {
                    LogUtil.error(getClass().getName(), exceptionToLog, "===== Error initializing WebApplicationContext =====");
                    exceptionToLog.printStackTrace();
                } else {
                    Throwable cause = rootCause(e);
                    
                    System.out.println("===== Error initializing WebApplicationContext =====");
                    // getMessage() can be null (e.g. a bare NullPointerException); an exception
                    // escaping this listener fails the whole /jw context and every URL returns 404
                    String message = cause.getMessage();
                    String rootCause = (message != null ? message : cause.toString());
                    if (message != null && message.contains("hibernate.dialect")) {
                        // no database configured yet (before setup), or it cannot be reached: one line on every
                        // attempt, with the database error when the exception carries one
                        String databaseError = findDatabaseError(e);
                        String detail = " (" + (databaseError != null ? databaseError
                                : "the database error is logged above by " + JDBC_ERROR_LOGGER) + ")";
                        System.out.println("ERROR : Fail to connect database" + detail);
                        LogUtil.error(getClass().getName(), null, "Fail to connect database: " + rootCause + detail);
                    } else {
                        System.out.println("ERROR : " + rootCause);
                        logStartupFailure(e, rootCause);
                    }
                }
            }
            contextDestroyed(event);
        }
    }

    /**
     * Logs the full exception the first time a root cause is seen, and one line when the same
     * root cause fails the next attempt.
     */
    private void logStartupFailure(Exception e, String rootCause) {
        if (rootCause.equals(lastLoggedRootCause)) {
            LogUtil.error(getClass().getName(), null, "===== Error initializing WebApplicationContext ===== " + rootCause + " (stack trace logged at the first failure)");
        } else {
            lastLoggedRootCause = rootCause;
            LogUtil.error(getClass().getName(), e, "===== Error initializing WebApplicationContext =====");
        }
    }

    /**
     * Returns the last exception in the cause chain. A cause seen before ends the walk, so a cyclic chain cannot loop.
     */
    private static Throwable rootCause(Throwable e) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.add(e);
        Throwable cause = e;
        for (Throwable next = unseenCause(cause, seen); next != null; next = unseenCause(cause, seen)) {
            cause = next;
        }
        return cause;
    }

    /**
     * Returns the message of the deepest SQLException among the exception's causes and suppressed exceptions,
     * or null if there is none.
     */
    static String findDatabaseError(Throwable e) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Throwable> level = new ArrayDeque<>();
        level.add(e);
        seen.add(e);
        SQLException deepest = null;
        while (!level.isEmpty()) {
            Deque<Throwable> next = new ArrayDeque<>();
            SQLException first = null;
            for (Throwable t : level) {
                if (first == null && t instanceof SQLException) {
                    first = (SQLException) t;
                }
                Throwable cause = unseenCause(t, seen);
                if (cause != null) {
                    next.add(cause);
                }
                for (Throwable suppressed : t.getSuppressed()) {
                    if (seen.add(suppressed)) {
                        next.add(suppressed);
                    }
                }
            }
            if (first != null) {
                deepest = first;
            }
            level = next;
        }
        if (deepest == null) {
            return null;
        }
        return deepest.getMessage() != null ? deepest.getMessage() : deepest.toString();
    }

    /**
     * Returns the exception's cause, or null when it has none or the cause is already in the identity set of
     * exceptions seen (a cycle). The guard for every walk over a cause chain here.
     */
    private static Throwable unseenCause(Throwable t, Set<Throwable> seen) {
        Throwable cause = t.getCause();
        return cause != null && seen.add(cause) ? cause : null;
    }

    /**
     * Forgets the last logged root cause, for tests.
     */
    static void resetLoggedStartupFailure() {
        lastLoggedRootCause = null;
    }

}
