package org.joget.workflow.shark;

import java.io.File;
import java.nio.file.Files;
import org.joget.apps.app.service.ScriptClassShutter;
import org.joget.commons.util.HostManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Scriptable;

/** LiveConnect confinement of XPDL JavaScript conditions under virtual host. */
public class WorkflowJavaScriptConfinementTest {

    @AfterEach
    public void clearVirtualHost() {
        System.clearProperty(HostManager.SYSTEM_PROPERTY_VIRTUALHOST);
    }

    private static Object eval(String expr) {
        Context cx = Context.enter();
        try {
            WorkflowJavaScriptEvaluator.confine(cx);
            Scriptable scope = cx.initStandardObjects(null);
            return cx.evaluateString(scope, expr, "", 1, null);
        } finally {
            Context.exit();
        }
    }

    private static boolean denied(String expr) {
        try {
            eval(expr);
            return false;
        } catch (RuntimeException e) {
            return true;
        }
    }

    @Test
    public void testValueTypesStayVisible() {
        for (String c : new String[] {"java.lang.String", "java.lang.Integer", "java.lang.Math", "java.math.BigDecimal",
                "java.text.SimpleDateFormat", "java.time.LocalDate", "java.util.Date", "java.util.ArrayList",
                "java.util.regex.Pattern", "java.sql.Timestamp", "java.sql.Date"}) {
            Assertions.assertTrue(ScriptClassShutter.INSTANCE.visibleToScripts(c), c);
        }
    }

    @Test
    public void testEscapesAreDenied() {
        for (String c : new String[] {"java.lang.System", "java.lang.System$Logger", "java.lang.Runtime$Version",
                "java.lang.ProcessBuilder$Redirect", "java.lang.Thread$Builder", "java.lang.foreign.Linker",
                "java.lang.management.ManagementFactory", "java.lang.instrument.Instrumentation",
                "java.util.Formatter", "java.util.zip.ZipFile", "java.util.jar.JarFile", "java.util.prefs.Preferences",
                "java.util.concurrent.Executors", "java.util.Timer", "java.util.ResourceBundle", "java.util.Locale",
                "java.util.TimeZone", "java.time.zone.ZoneRulesProvider", "java.sql.DriverManager", "java.sql.Connection",
                "java.io.File", "java.nio.file.Files", "org.joget.commons.util.HostManager"}) {
            Assertions.assertFalse(ScriptClassShutter.INSTANCE.visibleToScripts(c), c);
        }
    }

    /** The payload that wrote outside the tenant profile on a live JDK 25 multi-tenant node. */
    @Test
    public void testFormatterFileWriteIsDeniedUnderVirtualHost() throws Exception {
        System.setProperty(HostManager.SYSTEM_PROPERTY_VIRTUALHOST, "true");
        File target = File.createTempFile("js-confine", ".txt");
        Files.delete(target.toPath());
        String expr = "(function(){var f=new java.util.Formatter('" + target.getAbsolutePath()
                + "');f.format('%s','x');f.close();return true;})()";
        Assertions.assertTrue(denied(expr));
        Assertions.assertFalse(target.exists());
        Assertions.assertEquals(Boolean.TRUE, eval("java.lang.Integer.parseInt('1200') > 1000"));
    }

    @Test
    public void testOtherDeploymentsKeepFullLiveConnect() {
        Assertions.assertEquals(Boolean.TRUE, eval("java.lang.System.getProperty('java.version') != null"));
    }

    /** Rhino reuses an entered context, whose shutter can be set only once; the exit must still run. */
    @Test
    public void testNestedEvaluationKeepsShutterAndExits() {
        System.setProperty(HostManager.SYSTEM_PROPERTY_VIRTUALHOST, "true");
        Context outer = Context.enter();
        try {
            WorkflowJavaScriptEvaluator.confine(outer);
            Assertions.assertEquals(Boolean.TRUE, eval("java.lang.Integer.parseInt('1200') > 1000"));
            Assertions.assertTrue(denied("java.lang.System.getProperty('java.version')"));
            Assertions.assertSame(outer, Context.getCurrentContext());
        } finally {
            Context.exit();
        }
        Assertions.assertNull(Context.getCurrentContext());
    }
}
