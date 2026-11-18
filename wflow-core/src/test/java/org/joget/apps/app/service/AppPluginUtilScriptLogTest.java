package org.joget.apps.app.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import org.apache.commons.logging.Log;
import org.joget.commons.util.LogUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BeanShell scripts reach AppPluginUtil.executeScript after hash variables (with decryption) were
 * processed, so the script text can hold decrypted secrets. The debug log must not contain it.
 */
public class AppPluginUtilScriptLogTest {

    private static final String SECRET = "dummy-secret-01";
    static final List<String> MESSAGES = new ArrayList<>();

    /** Log implementation picked up by LogUtil through the wflow.logger system property. */
    public static class CapturingLog implements Log {
        public CapturingLog(String name) {
        }
        private void add(Object m) {
            synchronized (MESSAGES) {
                MESSAGES.add(String.valueOf(m));
            }
        }
        /** Records the throwable as an appender would print it (toString and stack trace). */
        private void add(Object m, Throwable t) {
            java.io.StringWriter sw = new java.io.StringWriter();
            if (t != null) {
                t.printStackTrace(new java.io.PrintWriter(sw));
            }
            add(m + " " + sw);
        }
        public void debug(Object m) { add(m); }
        public void debug(Object m, Throwable t) { add(m, t); }
        public void error(Object m) { add(m); }
        public void error(Object m, Throwable t) { add(m, t); }
        public void fatal(Object m) { add(m); }
        public void fatal(Object m, Throwable t) { add(m, t); }
        public void info(Object m) { add(m); }
        public void info(Object m, Throwable t) { add(m, t); }
        public void trace(Object m) { add(m); }
        public void trace(Object m, Throwable t) { add(m, t); }
        public void warn(Object m) { add(m); }
        public void warn(Object m, Throwable t) { add(m, t); }
        public boolean isDebugEnabled() { return true; }
        public boolean isErrorEnabled() { return true; }
        public boolean isFatalEnabled() { return true; }
        public boolean isInfoEnabled() { return true; }
        public boolean isTraceEnabled() { return true; }
        public boolean isWarnEnabled() { return true; }
    }

    private String previous;

    @BeforeEach
    public void capture() {
        previous = System.getProperty(LogUtil.SYSTEM_PROPERTY_LOGGER);
        System.setProperty(LogUtil.SYSTEM_PROPERTY_LOGGER, CapturingLog.class.getName());
        MESSAGES.clear();
    }

    @AfterEach
    public void restore() {
        if (previous == null) {
            System.clearProperty(LogUtil.SYSTEM_PROPERTY_LOGGER);
        } else {
            System.setProperty(LogUtil.SYSTEM_PROPERTY_LOGGER, previous);
        }
    }

    @Test
    public void scriptTextNotLogged() {
        String script = "String k = \"" + SECRET + "\"; return \"len=\" + k.length();";
        Object result = AppPluginUtil.executeScript(script, new HashMap(), true, false);

        // the script still runs
        assertEquals("len=15", result);
        boolean executingLogged = false;
        for (String m : MESSAGES) {
            assertFalse(m.contains(SECRET), "secret logged: " + m);
            executingLogged |= m.contains("Executing script");
        }
        assertTrue(executingLogged, "debug line still emitted: " + MESSAGES);
    }

    private void assertErrorLoggedWithoutScript(String script, String expectedClass) {
        assertErrorLoggedWithoutScript(script, expectedClass, null);
    }

    /** expectedDetail, when given, is diagnostic message text that must still reach the log. */
    private void assertErrorLoggedWithoutScript(String script, String expectedClass, String expectedDetail) {
        MESSAGES.clear();
        try {
            AppPluginUtil.executeScript(script, new HashMap(), true, false);
            org.junit.jupiter.api.Assertions.fail("expected the script to fail");
        } catch (RuntimeException expected) {
            assertEquals("Error executing script", expected.getMessage());
        }
        boolean lineLogged = false;
        for (String m : MESSAGES) {
            assertFalse(m.contains(SECRET), "script text logged: " + m);
            assertFalse(m.contains("``String"), "script source quoted in log: " + m);
            assertFalse(m.contains("\tat "), "stack trace logged: " + m);
            lineLogged |= m.contains("line number: 1") && m.contains(expectedClass)
                    && (expectedDetail == null || m.contains(expectedDetail));
        }
        assertTrue(lineLogged, "error line and class still logged: " + MESSAGES);
    }

    @Test
    public void runtimeErrorDoesNotLogScript() {
        assertErrorLoggedWithoutScript("String k = \"" + SECRET + "\"; k.noSuchMethodProbe();", "bsh.EvalError", "noSuchMethodProbe");
    }

    @Test
    public void targetErrorDoesNotLogScript() {
        assertErrorLoggedWithoutScript("String k = \"" + SECRET + "\"; Integer.parseInt(k);", "java.lang.NumberFormatException", "For input string");
    }

    @Test
    public void syntaxErrorDoesNotLogScript() {
        assertErrorLoggedWithoutScript("String k = \"" + SECRET + "\"; int x = ;", "bsh.ParseException");
    }

    @Test
    public void quotedTextIsMaskedAndLengthBounded() {
        assertEquals("Sourced file: inline evaluation of: [quoted text removed] : x",
                AppPluginUtil.maskQuotedText("Sourced file: inline evaluation of: ``String k = \"" + SECRET + "\";'' : x"));
        // a script holding '' (an SQL-escaped quote) must not end the source quote early
        assertEquals("Sourced file: inline evaluation of: [quoted text removed] : y",
                AppPluginUtil.maskQuotedText("Sourced file: inline evaluation of: ``q = \"x='O''Brien'\"; k = " + SECRET + ";'' : y"));
        assertEquals("For input string: [quoted text removed]",
                AppPluginUtil.maskQuotedText("For input string: \"" + SECRET + "\""));
        assertEquals("a [quoted text removed]", AppPluginUtil.maskQuotedText("a '" + SECRET + "' "));
        assertEquals("unterminated [quoted text removed]", AppPluginUtil.maskQuotedText("unterminated \"" + SECRET));
        StringBuilder longMessage = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            longMessage.append("abcdefghij");
        }
        assertEquals(303, AppPluginUtil.maskQuotedText(longMessage.toString()).length());
    }
}
