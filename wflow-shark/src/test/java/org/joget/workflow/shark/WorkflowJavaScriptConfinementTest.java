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

    /** The evaluation path the engine uses for transition and deadline conditions. */
    @Test
    public void testEngineEvaluationPathIsConfinedUnderVirtualHost() throws Exception {
        System.setProperty(HostManager.SYSTEM_PROPERTY_VIRTUALHOST, "true");
        File target = File.createTempFile("js-engine", ".txt");
        Files.delete(target.toPath());
        String expr = "(function(){var f=new java.util.Formatter('" + target.getAbsolutePath()
                + "');f.format('%s','x');f.close();return true;})()";
        try {
            WorkflowJavaScriptEvaluator.evaluate(expr, new java.util.HashMap(), "p1", "a1", Boolean.class);
            Assertions.fail("the file write must be refused");
        } catch (RuntimeException expected) {
            // refused by the class shutter
        }
        Assertions.assertFalse(target.exists());
        java.util.Map context = new java.util.HashMap();
        context.put("amount", Integer.valueOf(1200));
        Assertions.assertEquals(Boolean.TRUE, WorkflowJavaScriptEvaluator.evaluate("amount > 1000", context, "p1", "a1", Boolean.class));
        Assertions.assertNull(Context.getCurrentContext());
    }

    private static Object evalViaFactory(String expr) throws Exception {
        return WorkflowJavaScriptEvaluator.evaluate(expr, new java.util.HashMap(), null, null, null);
    }

    private static boolean deniedViaFactory(String expr) {
        try {
            evalViaFactory(expr);
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    @Test
    public void threadHoppingApisAreDenied() {
        for (String c : new String[] {"java.util.stream.Stream", "java.util.stream.Collectors",
                "java.util.concurrent.ForkJoinPool", "java.util.concurrent.CompletableFuture",
                "java.util.concurrent.Executors"}) {
            Assertions.assertFalse(org.joget.apps.app.service.ScriptClassShutter.INSTANCE.visibleToScripts(c), c);
        }
    }

    @Test
    public void parallelStreamHopCannotBeSetUpUnderVirtualHost() throws Exception {
        System.setProperty(HostManager.SYSTEM_PROPERTY_VIRTUALHOST, "true");
        Assertions.assertTrue(deniedViaFactory("var l = new java.util.ArrayList(); l.add(1); l.parallelStream();"));
    }

    @Test
    public void sandboxFactoryShuttersEveryContextItCreatesUnderVirtualHost() throws Exception {
        System.setProperty(HostManager.SYSTEM_PROPERTY_VIRTUALHOST, "true");
        java.lang.reflect.Field field = WorkflowJavaScriptEvaluator.class.getDeclaredField("SANDBOX_FACTORY");
        field.setAccessible(true);
        org.mozilla.javascript.ContextFactory factory = (org.mozilla.javascript.ContextFactory) field.get(null);
        java.lang.reflect.Method make = org.mozilla.javascript.ContextFactory.class.getDeclaredMethod("makeContext");
        make.setAccessible(true);
        Context cx = (Context) make.invoke(factory);
        Assertions.assertNull(cx.getClassShutterSetter(), "factory context must already carry the shutter");
    }

    @Test
    public void sandboxFactoryDoesNotShutterOutsideVirtualHost() throws Exception {
        System.clearProperty(HostManager.SYSTEM_PROPERTY_VIRTUALHOST);
        java.lang.reflect.Field field = WorkflowJavaScriptEvaluator.class.getDeclaredField("SANDBOX_FACTORY");
        field.setAccessible(true);
        org.mozilla.javascript.ContextFactory factory = (org.mozilla.javascript.ContextFactory) field.get(null);
        java.lang.reflect.Method make = org.mozilla.javascript.ContextFactory.class.getDeclaredMethod("makeContext");
        make.setAccessible(true);
        Context cx = (Context) make.invoke(factory);
        Assertions.assertNotNull(cx.getClassShutterSetter(), "no shutter outside virtual host");
    }

    @Test
    public void evaluateEntersThroughTheSandboxFactory() throws Exception {
        // Without virtual host there is no shutter, so the script can read the current context's factory.
        // evaluate() must enter through SANDBOX_FACTORY, so a script function created there captures it and runs
        // confined even on a pool thread; entering through the global Context.enter() would lose that.
        System.clearProperty(HostManager.SYSTEM_PROPERTY_VIRTUALHOST);
        java.lang.reflect.Field field = WorkflowJavaScriptEvaluator.class.getDeclaredField("SANDBOX_FACTORY");
        field.setAccessible(true);
        Object sandboxFactory = field.get(null);
        Object result = WorkflowJavaScriptEvaluator.evaluate(
                "org.mozilla.javascript.Context.getCurrentContext().getFactory()",
                new java.util.HashMap(), null, null, null);
        Object factory = (result instanceof org.mozilla.javascript.Wrapper)
                ? ((org.mozilla.javascript.Wrapper) result).unwrap() : result;
        Assertions.assertSame(sandboxFactory, factory, "evaluate must run in a SANDBOX_FACTORY context");
    }
}
