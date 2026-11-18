package org.joget.apps.app.service;

import java.util.Arrays;
import java.util.List;
import org.mozilla.javascript.ClassShutter;

/**
 * A default-deny {@link ClassShutter} for the XPDL JavaScript transition and deadline conditions that
 * {@code WorkflowJavaScriptEvaluator} runs under virtual host. Script access to Java classes (LiveConnect:
 * {@code Packages.*}, {@code java.*}, member access on wrapped Java objects) is limited to the JDK value types a
 * comparison needs. Everything else is denied: the platform's own classes ({@code org.joget.*}), reflection, class
 * loading, native access, {@code System}/{@code Runtime}/{@code ProcessBuilder}, threads, management beans, JDBC
 * drivers, JVM-wide defaults, and every class that opens a file ({@code java.io}, {@code java.nio},
 * {@code java.util.Formatter}, {@code java.util.zip}/{@code jar}). A condition runs with no tenant code on the stack,
 * so the multi-tenant SecurityManager does not stop what this lets through. A condition still compares process
 * variables (String, Number, Date, ...) with literals and operators as before.
 *
 * <p>A shutter works per class, so {@code Boolean.getBoolean}, {@code Integer.getInteger} and {@code Long.getLong}
 * still read a boolean or numeric system property; string-valued properties are not reachable.
 */
public class ScriptClassShutter implements ClassShutter {

    public static final ScriptClassShutter INSTANCE = new ScriptClassShutter();

    // Value-type packages a comparison may touch. Everything outside these is denied.
    private static final List<String> ALLOWED_PREFIXES = Arrays.asList(
            "java.lang.", "java.math.", "java.text.", "java.time.", "java.util.");

    // Single classes allowed outside those packages.
    private static final List<String> ALLOWED_CLASSES = Arrays.asList(
            "java.sql.Date", "java.sql.Time", "java.sql.Timestamp");

    // Denied even though they fall under an allowed package. Entries ending in '.' are package prefixes; the rest
    // match the class and its nested classes.
    private static final List<String> DENIED = Arrays.asList(
            // process, threads, class loading, JVM control
            "java.lang.System", "java.lang.Runtime", "java.lang.Process", "java.lang.ProcessBuilder",
            "java.lang.ProcessHandle", "java.lang.Thread", "java.lang.ThreadGroup", "java.lang.ClassLoader",
            "java.lang.Class", "java.lang.Compiler", "java.lang.SecurityManager", "java.lang.Module",
            "java.lang.ModuleLayer", "java.lang.Shutdown", "java.lang.StackWalker", "java.lang.Package",
            "java.lang.invoke.", "java.lang.reflect.", "java.lang.module.", "java.lang.ref.", "java.lang.annotation.",
            "java.lang.foreign.", "java.lang.management.", "java.lang.instrument.", "java.lang.runtime.",
            // files, threads, JVM-wide state and service loading under java.util
            "java.util.Formatter", "java.util.zip.", "java.util.jar.", "java.util.prefs.", "java.util.concurrent.",
            "java.util.Timer", "java.util.TimerTask", "java.util.ResourceBundle", "java.util.PropertyResourceBundle",
            "java.util.ListResourceBundle", "java.util.Locale", "java.util.TimeZone", "java.util.SimpleTimeZone",
            "java.util.ServiceLoader", "java.util.logging.", "java.util.spi.", "java.util.random.", "java.util.stream.",
            "java.text.spi.", "java.time.zone.");

    @Override
    public boolean visibleToScripts(String fullClassName) {
        if (ALLOWED_CLASSES.contains(fullClassName)) {
            return true;
        }
        boolean allowedPackage = false;
        for (String p : ALLOWED_PREFIXES) {
            if (fullClassName.startsWith(p)) {
                allowedPackage = true;
                break;
            }
        }
        if (!allowedPackage) {
            return false;
        }
        for (String d : DENIED) {
            if (d.endsWith(".") ? fullClassName.startsWith(d)
                    : (fullClassName.equals(d) || fullClassName.startsWith(d + "$"))) {
                return false;
            }
        }
        return true;
    }
}
