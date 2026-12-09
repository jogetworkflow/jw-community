package org.joget.apps.app.service;

import java.util.Arrays;
import java.util.List;
import org.mozilla.javascript.ClassShutter;

/**
 * A default-deny {@link ClassShutter} for the tenant scripts {@link ScriptSandbox} runs under virtual host: XPDL
 * JavaScript transition and deadline conditions, and datalist Condition Formatter rules and formats. Script access to
 * Java classes (LiveConnect: {@code Packages.*}, {@code java.*}, member access on wrapped Java objects) is limited to
 * the JDK value and formatting types a comparison or a display format needs: boxed numbers, {@code Math}, dates and
 * calendars, {@code java.text} formats and {@code java.time}. Everything else is denied, including the platform's own
 * classes ({@code org.joget.*}), reflection, class loading, files, threads and thread-locals, and JVM-wide state. A
 * script runs with no tenant code on the stack, so the multi-tenant SecurityManager does not stop what this lets
 * through.
 *
 * <p>Also denied, because one call can run or allocate far longer than the script's own instructions and the time
 * limit only counts those: {@code StringBuilder} and {@code StringBuffer}, {@code java.math}, the {@code java.util}
 * collections and regular expressions, {@code DateTimeFormatterBuilder} (padding) and {@code ChoiceFormat} (its
 * choices are re-formatted by a MessageFormat; choices inside a message pattern still work). {@code java.lang.String},
 * {@code Locale} and {@code TimeZone} are visible, but {@link ScriptSandbox} refuses their members that run a regular
 * expression, size a result by a count or change a JVM-wide default. Every exception and error class is denied, so a
 * script cannot read server stack frames from a caught Java exception.
 *
 * <p>A shutter works per class, so {@code Boolean.getBoolean}, {@code Integer.getInteger} and {@code Long.getLong}
 * still read a boolean or numeric system property; string-valued properties are not reachable.
 */
public class ScriptClassShutter implements ClassShutter {

    public static final ScriptClassShutter INSTANCE = new ScriptClassShutter();

    // Formatting and date/time packages whose classes are visible unless denied below.
    private static final List<String> ALLOWED_PREFIXES = Arrays.asList("java.text.", "java.time.");

    // Single classes visible outside those packages, with their nested classes.
    private static final List<String> ALLOWED_CLASSES = Arrays.asList(
            "java.lang.Object", "java.lang.Boolean", "java.lang.Byte", "java.lang.Short", "java.lang.Integer",
            "java.lang.Long", "java.lang.Float", "java.lang.Double", "java.lang.Number", "java.lang.Character",
            "java.lang.Math", "java.lang.StrictMath", "java.lang.Comparable", "java.lang.Enum", "java.lang.String",
            "java.lang.CharSequence",
            "java.util.Date", "java.util.Calendar", "java.util.GregorianCalendar", "java.util.Currency", "java.util.UUID",
            "java.util.Locale", "java.util.TimeZone", "sun.util.calendar.ZoneInfo",
            "java.sql.Date", "java.sql.Time", "java.sql.Timestamp");

    // Denied inside the allowed packages. Entries ending in '.' are package prefixes; the rest match the class and its
    // nested classes.
    private static final List<String> DENIED = Arrays.asList(
            "java.text.spi.", "java.time.zone.", "java.time.format.DateTimeFormatterBuilder", "java.text.ChoiceFormat");

    @Override
    public boolean visibleToScripts(String fullClassName) {
        if (isThrowable(fullClassName)) {
            return false;
        }
        // Locale's nested Builder, LanguageRange, ... make locales from free text; only its Category enum is needed
        if (fullClassName.startsWith("java.util.Locale$") && !fullClassName.equals("java.util.Locale$Category")) {
            return false;
        }
        for (String c : ALLOWED_CLASSES) {
            if (matches(fullClassName, c)) {
                return true;
            }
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
            if (d.endsWith(".") ? fullClassName.startsWith(d) : matches(fullClassName, d)) {
                return false;
            }
        }
        return true;
    }

    private static boolean matches(String className, String c) {
        return className.equals(c) || className.startsWith(c + "$");
    }

    // Throwable and, by the JDK's naming convention, every exception and error class
    private static boolean isThrowable(String className) {
        int start = Math.max(className.lastIndexOf('.'), className.lastIndexOf('$')) + 1;
        String simpleName = className.substring(start);
        return simpleName.equals("Throwable") || simpleName.endsWith("Exception") || simpleName.endsWith("Error");
    }
}
