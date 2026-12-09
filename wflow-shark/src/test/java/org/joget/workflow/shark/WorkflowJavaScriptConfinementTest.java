package org.joget.workflow.shark;

import java.io.File;
import java.nio.file.Files;
import org.joget.apps.app.service.ScriptClassShutter;
import org.joget.apps.app.service.ScriptSandbox;
import org.joget.commons.util.HostManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mozilla.javascript.Context;

/** Confinement of XPDL JavaScript transition and deadline conditions under virtual host. */
public class WorkflowJavaScriptConfinementTest {

    @AfterEach
    public void clearVirtualHost() {
        System.clearProperty(HostManager.SYSTEM_PROPERTY_VIRTUALHOST);
    }

    private static Object eval(String expr) throws Exception {
        return WorkflowJavaScriptEvaluator.evaluate(expr, new java.util.HashMap(), "p1", "a1", null);
    }

    private static boolean denied(String expr) {
        try {
            eval(expr);
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    @Test
    public void testValueTypesStayVisible() {
        for (String c : new String[] {"java.lang.Integer", "java.lang.Math", "java.text.SimpleDateFormat",
                "java.time.LocalDate", "java.util.Date", "java.util.Calendar", "java.sql.Timestamp", "java.sql.Date"}) {
            Assertions.assertTrue(ScriptClassShutter.INSTANCE.visibleToScripts(c), c);
        }
    }

    @Test
    public void testEscapesAreDenied() {
        for (String c : new String[] {"java.lang.System", "java.lang.System$Logger", "java.lang.Runtime$Version",
                "java.lang.ProcessBuilder$Redirect", "java.lang.Thread$Builder", "java.lang.foreign.Linker",
                "java.lang.management.ManagementFactory", "java.lang.instrument.Instrumentation",
                "java.util.Formatter", "java.util.zip.ZipFile", "java.util.jar.JarFile", "java.util.prefs.Preferences",
                "java.util.concurrent.Executors", "java.util.Timer", "java.util.ResourceBundle",
                "java.time.zone.ZoneRulesProvider", "java.sql.DriverManager", "java.sql.Connection",
                "java.io.File", "java.nio.file.Files", "org.joget.commons.util.HostManager",
                "java.util.stream.Stream", "java.util.stream.Collectors", "java.util.concurrent.ForkJoinPool",
                "java.util.concurrent.CompletableFuture"}) {
            Assertions.assertFalse(ScriptClassShutter.INSTANCE.visibleToScripts(c), c);
        }
    }

    /** The payload that wrote outside the tenant profile on a live JDK 25 multi-tenant node. */
    @Test
    public void testFileWriteIsDeniedUnderVirtualHost() throws Exception {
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
        Assertions.assertEquals(Boolean.TRUE, WorkflowJavaScriptEvaluator.evaluate(
                "java.lang.Integer.parseInt('1200') > 1000 && status == 'approved'",
                java.util.Collections.singletonMap("status", "approved"), "p1", "a1", Boolean.class));
        Assertions.assertNull(Context.getCurrentContext());
    }

    /** A deadline expression builds a java.util.Date from the activity times. */
    @Test
    public void testDeadlineExpressionStillWorksUnderVirtualHost() throws Exception {
        System.setProperty(HostManager.SYSTEM_PROPERTY_VIRTUALHOST, "true");
        java.util.Map context = new java.util.HashMap();
        context.put("ACTIVITY_ACTIVATED_TIME", new java.util.Date(1000000L));
        Object d = WorkflowJavaScriptEvaluator.evaluate(
                "var d = new java.util.Date(); d.setTime(ACTIVITY_ACTIVATED_TIME.getTime() + 3600000); d;",
                context, "p1", "a1", java.util.Date.class);
        Assertions.assertEquals(new java.util.Date(4600000L), d);
    }

    @Test
    public void testOtherDeploymentsKeepFullLiveConnect() throws Exception {
        Assertions.assertEquals(Boolean.TRUE, WorkflowJavaScriptEvaluator.evaluate(
                "java.lang.System.getProperty('java.version') != null", new java.util.HashMap(), null, null, Boolean.class));
    }

    /** An unconfined context already active on the engine thread does not carry into the sandboxed evaluation. */
    @Test
    public void testActiveOuterContextDoesNotLeakIn() {
        System.setProperty(HostManager.SYSTEM_PROPERTY_VIRTUALHOST, "true");
        Context outer = Context.enter();
        try {
            Assertions.assertTrue(denied("java.lang.System.getProperty('java.version')"));
            Assertions.assertSame(outer, Context.getCurrentContext());
        } finally {
            Context.exit();
        }
        Assertions.assertNull(Context.getCurrentContext());
    }

    @Test
    public void parallelStreamHopCannotBeSetUpUnderVirtualHost() {
        System.setProperty(HostManager.SYSTEM_PROPERTY_VIRTUALHOST, "true");
        Assertions.assertTrue(denied("var l = new java.util.ArrayList(); l.add(1); l.parallelStream();"));
    }

    /** Every context the sandbox factory makes, on any thread, carries the shutter. */
    @Test
    public void sandboxFactoryShuttersEveryContextItCreates() throws Exception {
        java.lang.reflect.Field field = ScriptSandbox.class.getDeclaredField("FACTORY");
        field.setAccessible(true);
        org.mozilla.javascript.ContextFactory factory = (org.mozilla.javascript.ContextFactory) field.get(null);
        java.lang.reflect.Method make = org.mozilla.javascript.ContextFactory.class.getDeclaredMethod("makeContext");
        make.setAccessible(true);
        Context cx = (Context) make.invoke(factory);
        Assertions.assertNull(cx.getClassShutterSetter(), "factory context must already carry the shutter");
    }

    /** A runaway condition used to hold the Shark engine thread with no limit at all (#2516). */
    @Test
    @Timeout(value = 30000, unit = java.util.concurrent.TimeUnit.MILLISECONDS)
    public void testRunawayConditionIsStoppedUnderVirtualHost() throws Exception {
        System.setProperty(HostManager.SYSTEM_PROPERTY_VIRTUALHOST, "true");
        java.lang.reflect.Field limit = ScriptSandbox.class.getDeclaredField("timeLimitMillis");
        limit.setAccessible(true);
        Object previous = limit.get(null);
        limit.set(null, 300L);
        try {
            long started = System.currentTimeMillis();
            try {
                WorkflowJavaScriptEvaluator.evaluate("while (true) {} true", new java.util.HashMap(), "p1", "a1", Boolean.class);
                Assertions.fail("a runaway condition must be stopped");
            } catch (ScriptSandbox.LimitException expected) {
                // the condition fails like any other condition error
            }
            Assertions.assertTrue(System.currentTimeMillis() - started < 5000L);
            started = System.currentTimeMillis();
            try {
                WorkflowJavaScriptEvaluator.evaluate("[].indexOf.call({length:1e15}, 1) < 0", new java.util.HashMap(), "p1", "a1", Boolean.class);
                Assertions.fail("a built-in call over a huge array-like must be refused");
            } catch (RuntimeException expected) {
                // refused by the sandbox guard
            }
            Assertions.assertTrue(System.currentTimeMillis() - started < 5000L);
            try {
                WorkflowJavaScriptEvaluator.evaluate("7n**100000000n > 0n", new java.util.HashMap(), "p1", "a1", Boolean.class);
                Assertions.fail("a BigInt literal must be refused");
            } catch (RuntimeException expected) {
                // BigInt arithmetic is one uninterruptible call
            }
        } finally {
            limit.set(null, previous);
        }
    }
}
