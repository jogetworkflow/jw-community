package org.joget.apps.app.service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.joget.apps.app.model.HashVariablePlugin;
import org.joget.commons.util.StringUtil;
import org.joget.plugin.base.Plugin;
import org.joget.plugin.base.PluginManager;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.opentest4j.AssertionFailedError;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * The hash variable patterns and the nested hash variable scan must give exactly the same
 * results as the regexes they replaced, and run in linear time on long values.
 */
public class AppUtilHashVariablePatternTest {

    /** The escape pattern before #2571 (AppUtil.escapeHashVariable, HashVariableCheck). */
    private static final Pattern OLD_ESCAPE_PATTERN = Pattern.compile("\\#([^#^\"^ ])*\\.([^#^\"])*\\#");

    /** HASH_VARIABLE_PATTERN before #2571. */
    private static final Pattern OLD_HASH_VARIABLE_PATTERN = Pattern.compile("\\#([^#\" ]+)\\.([^#\"]+)\\#");

    /** The regex hasUnparsedNestedHashVariable used before #2571. */
    private static final Pattern OLD_NESTED_PATTERN = Pattern.compile("\\{[^\\}]+\\.[^\\}]+\\}");

    /** The NESTED_HASH_VARIABLE_PATTERN literal before its capture group was removed. */
    private static final Pattern OLD_NESTED_HASH_VARIABLE_PATTERN = Pattern.compile("\\{([^\\{\\}])*\\}");

    /** 50,000 pairs of a plain letter and a character outside the BMP (a surrogate pair): 150,000 chars. */
    private static final String EMOJI_PAIRS = "a\uD83D\uDE00".repeat(50_000);

    private static final String[] FIXED_HASH_CASES = new String[] {
        "#form.table.field#", "#form.t.f[1]#", "#..a#", "#a..#", "#.a#", "#a.#", "#a b.c#", "#a^.b#c.d#",
        "#..a.#", "##a.b##", "x #form.t.c# y #currentUser.username# z", "#a.b#c.d#", "#\"a.b#", "#a.\"b#",
        "#.#", "#..#", "#a.b", "a.b#", "#requestParam.{requestParam.k}#", "",
        "#form.t.a\uD83D\uDE00b#", "#\uD83D.\uDE00#", "#a.\uDE00\uD83D#"
    };

    private static final String[] FIXED_NESTED_CASES = new String[] {
        "{{a.b}", "{..a}", "{.b}", "{a.}", "{a.b}", "{a.b.c}", "x={form.t.c}", "{a}{b.c}", "{a.b}{c.d}",
        "}{a.b}", "{a.b}}", "{{{a..b}}", "{.}", "{..}", "{a{b.c}", "#form.{requestParam.k}#", "",
        "{a\uD83D\uDE00b}", "{\uDE00.\uD83D}"
    };

    // ---------------------------------------------------------------- equivalence

    @Test
    public void escapePatternMatchesOldPatternExhaustively() {
        assertSameMatchesExhaustively(OLD_ESCAPE_PATTERN, AppUtil.ESCAPE_HASH_VARIABLE_PATTERN, "#.a ^\"", 6);
    }

    @Test
    public void escapePatternMatchesOldPatternOnFixedCases() {
        for (String s : FIXED_HASH_CASES) {
            assertEquals(matches(OLD_ESCAPE_PATTERN, s), matches(AppUtil.ESCAPE_HASH_VARIABLE_PATTERN, s), s);
        }
        assertEquals(Arrays.asList("#form.table.field#"), groups(AppUtil.ESCAPE_HASH_VARIABLE_PATTERN, "#form.table.field#"));
        // the ^ stays excluded: "#a^.b#" is not a match, so "#c.d#" is
        assertEquals(Arrays.asList("#c.d#"), groups(AppUtil.ESCAPE_HASH_VARIABLE_PATTERN, "#a^.b#c.d#"));
    }

    @Test
    public void hashVariablePatternMatchesOldPatternExhaustively() {
        assertSameMatchesExhaustively(OLD_HASH_VARIABLE_PATTERN, AppUtil.HASH_VARIABLE_PATTERN, "#.a ^\"", 6);
    }

    @Test
    public void hashVariablePatternMatchesOldPatternOnFixedCases() {
        for (String s : FIXED_HASH_CASES) {
            assertEquals(matches(OLD_HASH_VARIABLE_PATTERN, s), matches(AppUtil.HASH_VARIABLE_PATTERN, s), s);
        }
        assertEquals(Arrays.asList("#form.t.f[1]#"), groups(AppUtil.HASH_VARIABLE_PATTERN, "#form.t.f[1]#"));
        assertEquals(Arrays.asList("#..a.#"), groups(AppUtil.HASH_VARIABLE_PATTERN, "#..a.#"));
    }

    @Test
    public void nestedHashVariablePatternMatchesOldPatternExhaustively() {
        assertSameMatchesExhaustively(OLD_NESTED_HASH_VARIABLE_PATTERN, AppUtil.NESTED_HASH_VARIABLE_PATTERN, "{}a.\uD83D\uDE00", 6);
    }

    @Test
    public void nestedHashVariablePatternMatchesOldPatternOnFixedCases() {
        List<String> cases = new ArrayList<String>(Arrays.asList(FIXED_NESTED_CASES));
        cases.addAll(Arrays.asList("{requestParam.id}", "#form.t.f[{requestParam.id}]#", "{a{b}c}", "{{}}", "{}", "{a}{b}", "{", "}"));
        for (String s : cases) {
            assertEquals(matches(OLD_NESTED_HASH_VARIABLE_PATTERN, s), matches(AppUtil.NESTED_HASH_VARIABLE_PATTERN, s), s);
            assertEquals(groups(OLD_NESTED_HASH_VARIABLE_PATTERN, s), groups(AppUtil.NESTED_HASH_VARIABLE_PATTERN, s), s);
        }
    }

    @Test
    public void nestedPrefixesMatchOldRegexLoopExhaustively() {
        String alphabet = "{}.a";
        int maxLength = 8;
        int checked = 0;
        for (int length = 0; length <= maxLength; length++) {
            char[] chars = new char[length];
            int[] digits = new int[length];
            do {
                for (int i = 0; i < length; i++) {
                    chars[i] = alphabet.charAt(digits[i]);
                }
                String s = new String(chars);
                assertEquals(oldNestedPrefixes(s), AppUtil.findNestedHashVariablePrefixes(s), "'" + s + "'");
                checked++;
            } while (increment(digits, alphabet.length()));
        }
        assertEquals(87381, checked);
    }

    @Test
    public void nestedPrefixesMatchOldRegexLoopOnFixedCases() {
        for (String s : FIXED_NESTED_CASES) {
            assertEquals(oldNestedPrefixes(s), AppUtil.findNestedHashVariablePrefixes(s), s);
        }
        // quirks of the old regex, kept on purpose
        assertEquals(new HashSet<String>(Arrays.asList("{a")), AppUtil.findNestedHashVariablePrefixes("{{a.b}"));
        assertEquals(new HashSet<String>(Arrays.asList("")), AppUtil.findNestedHashVariablePrefixes("{..a}"));
        assertTrue(AppUtil.findNestedHashVariablePrefixes("{.b}").isEmpty());
        assertTrue(AppUtil.findNestedHashVariablePrefixes("{a.}").isEmpty());
        assertEquals(new HashSet<String>(Arrays.asList("form")), AppUtil.findNestedHashVariablePrefixes("x={form.t.c}"));
    }

    // ---------------------------------------------------------------- linear time

    @Test
    public void escapePatternIsLinearOnManyDots() {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertEquals(0, matches(AppUtil.ESCAPE_HASH_VARIABLE_PATTERN, "#" + ".".repeat(200_000)).size()));
    }

    @Test
    public void escapePatternIsLinearOnManyDottedSegments() {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertEquals(0, matches(AppUtil.ESCAPE_HASH_VARIABLE_PATTERN, "#" + "a.".repeat(100_000)).size()));
    }

    @Test
    public void hashVariablePatternIsLinearOnManyDots() {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertEquals(0, matches(AppUtil.HASH_VARIABLE_PATTERN, "#" + ".".repeat(200_000)).size()));
    }

    @Test
    public void hashVariablePatternIsLinearOnManyDottedSegments() {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertEquals(0, matches(AppUtil.HASH_VARIABLE_PATTERN, "#" + "a.".repeat(100_000)).size()));
    }

    @Test
    public void nestedScanIsLinearOnManyDots() {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertTrue(AppUtil.findNestedHashVariablePrefixes("{" + ".".repeat(200_000)).isEmpty()));
    }

    @Test
    public void nestedScanIsLinearOnManyOpeningBraces() {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertTrue(AppUtil.findNestedHashVariablePrefixes("{".repeat(200_000) + "}").isEmpty()));
    }

    @Test
    public void nestedScanIsLinearOnManyOpeningBracesAndADot() {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertTrue(AppUtil.findNestedHashVariablePrefixes("{".repeat(200_000) + ".}").isEmpty()));
    }

    // the old regex was linear here too: this guards the scan against an indexOf/lastIndexOf rewrite
    @Test
    public void nestedScanIsLinearOnManyShortSpans() {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertTrue(AppUtil.findNestedHashVariablePrefixes("{a}".repeat(70_000)).isEmpty()));
    }

    // ---------------------------------------------------------------- characters outside the BMP

    @Test
    public void escapePatternHandlesLongEmojiValue() throws Throwable {
        onSmallStack(() -> assertEquals(1, matches(AppUtil.ESCAPE_HASH_VARIABLE_PATTERN, "#form.t." + EMOJI_PAIRS + "#").size()));
    }

    @Test
    public void hashVariablePatternHandlesLongEmojiValue() throws Throwable {
        onSmallStack(() -> assertEquals(1, matches(AppUtil.HASH_VARIABLE_PATTERN, "#form.t." + EMOJI_PAIRS + "#").size()));
    }

    @Test
    public void nestedHashVariablePatternHandlesLongEmojiValue() throws Throwable {
        String value = "{" + EMOJI_PAIRS + "}";
        onSmallStack(() -> assertEquals(Arrays.asList(value), groups(AppUtil.NESTED_HASH_VARIABLE_PATTERN, value)));
    }

    @Test
    public void nestedScanHandlesLongEmojiValue() throws Throwable {
        onSmallStack(() -> assertEquals(new HashSet<String>(Arrays.asList("form")),
                AppUtil.findNestedHashVariablePrefixes("{form." + EMOJI_PAIRS + "}")));
    }

    @Test
    public void escapeHashVariableHandlesLongEmojiValue() throws Throwable {
        ApplicationContext previous = AppUtil.appContext;
        AppUtil.appContext = contextWithHashVariablePrefix("form");
        try {
            onSmallStack(() -> assertEquals("&#35;form.t." + EMOJI_PAIRS + "&#35;",
                    AppUtil.escapeHashVariable("#form.t." + EMOJI_PAIRS + "#")));
        } finally {
            AppUtil.appContext = previous;
        }
    }

    // ---------------------------------------------------------------- public methods

    @Test
    public void escapeHashVariableEscapesRegisteredPrefixOnly() {
        ApplicationContext previous = AppUtil.appContext;
        AppUtil.appContext = contextWithHashVariablePrefix("form");
        try {
            assertEquals("&#35;form.t.c&#35;", AppUtil.escapeHashVariable("#form.t.c#"));
            assertEquals("a #other.x# b &#35;form.t.c&#35; c",
                    AppUtil.escapeHashVariable("a #other.x# b #form.t.c# c"));
            assertEquals("no hash here", AppUtil.escapeHashVariable("no hash here"));
            assertEquals("#form.t.c^x#", AppUtil.escapeHashVariable("#form.t.c^x#"));
        } finally {
            AppUtil.appContext = previous;
        }
    }

    @Test
    public void hasUnparsedNestedHashVariableChecksRegisteredPrefixes() {
        ApplicationContext previous = AppUtil.appContext;
        AppUtil.appContext = contextWithHashVariablePrefix("form");
        try {
            assertTrue(AppUtil.hasUnparsedNestedHashVariable("x={form.t.c}"));
            assertTrue(AppUtil.hasUnparsedNestedHashVariable("#datalist.list.{form.t.c}#"));
            assertFalse(AppUtil.hasUnparsedNestedHashVariable("{{form.t.c}"));
            assertFalse(AppUtil.hasUnparsedNestedHashVariable("x={other.t.c}"));
            assertFalse(AppUtil.hasUnparsedNestedHashVariable("x={form}"));
            assertFalse(AppUtil.hasUnparsedNestedHashVariable("{".repeat(10_000) + ".}"));
        } finally {
            AppUtil.appContext = previous;
        }
    }

    // ---------------------------------------------------------------- helpers

    private static ApplicationContext contextWithHashVariablePrefix(String prefix) {
        HashVariablePlugin plugin = Mockito.mock(HashVariablePlugin.class, Mockito.withSettings().extraInterfaces(Plugin.class));
        when(plugin.getPrefix()).thenReturn(prefix);
        // as DefaultHashVariablePlugin does: unescaped, a ^ in the variable would be a regex anchor
        // in escapeHashVariable's replaceAll and the value would be left alone whatever the pattern
        when(plugin.escapeHashVariable(anyString())).thenAnswer(
                invocation -> StringUtil.escapeString((String) invocation.getArgument(0), StringUtil.TYPE_REGEX, null));

        List<Plugin> plugins = new ArrayList<Plugin>();
        plugins.add((Plugin) plugin);
        PluginManager pluginManager = Mockito.mock(PluginManager.class);
        when(pluginManager.list(any(Class.class))).thenReturn(plugins);

        ApplicationContext context = Mockito.mock(ApplicationContext.class);
        when(context.getBean("pluginManager")).thenReturn(pluginManager);
        return context;
    }

    private static void assertSameMatchesExhaustively(Pattern oldPattern, Pattern newPattern, String alphabet, int maxLength) {
        int checked = 0;
        for (int length = 0; length <= maxLength; length++) {
            char[] chars = new char[length];
            int[] digits = new int[length];
            do {
                for (int i = 0; i < length; i++) {
                    chars[i] = alphabet.charAt(digits[i]);
                }
                String s = new String(chars);
                assertEquals(matches(oldPattern, s), matches(newPattern, s), "'" + s + "'");
                checked++;
            } while (increment(digits, alphabet.length()));
        }
        int expected = 0;
        int count = 1;
        for (int length = 0; length <= maxLength; length++) {
            expected += count;
            count *= alphabet.length();
        }
        assertEquals(expected, checked);
    }

    /**
     * Runs the body on a 1 MB stack, the Linux x64 default thread stack. At 50,000 pairs the old patterns
     * overflow on any stack up to at least 8 MB, so the explicit size only makes the result the same on every
     * platform, whatever stack size the test JVM runs with.
     */
    private static void onSmallStack(Runnable body) throws Throwable {
        Throwable[] thrown = new Throwable[1];
        Runnable wrapped = () -> {
            try {
                body.run();
            } catch (StackOverflowError e) {
                thrown[0] = new AssertionFailedError("StackOverflowError: is there a quantified capture group in the pattern again?", e);
            } catch (Throwable t) {
                thrown[0] = t;
            }
        };
        Thread thread = new Thread(null, wrapped, "small-stack", 1L << 20);
        thread.setDaemon(true);
        thread.start();
        thread.join(30_000);
        if (thread.isAlive()) {
            fail("still running after 30 s");
        }
        if (thrown[0] != null) {
            throw thrown[0];
        }
    }

    /** Advances the digits as a base-n counter; false once it wraps around. */
    private static boolean increment(int[] digits, int base) {
        for (int i = digits.length - 1; i >= 0; i--) {
            if (++digits[i] < base) {
                return true;
            }
            digits[i] = 0;
        }
        return false;
    }

    /** The (start, end) of every find(), in order. */
    private static List<String> matches(Pattern pattern, String s) {
        List<String> result = new ArrayList<String>();
        Matcher matcher = pattern.matcher(s);
        while (matcher.find()) {
            result.add(matcher.start() + "-" + matcher.end());
        }
        return result;
    }

    private static List<String> groups(Pattern pattern, String s) {
        List<String> result = new ArrayList<String>();
        Matcher matcher = pattern.matcher(s);
        while (matcher.find()) {
            result.add(matcher.group());
        }
        return result;
    }

    /** The prefixes the old hasUnparsedNestedHashVariable loop collected. */
    private static Set<String> oldNestedPrefixes(String s) {
        Set<String> found = new HashSet<String>();
        Matcher matcher = OLD_NESTED_PATTERN.matcher(s);
        while (matcher.find()) {
            String var = matcher.group();
            found.add(var.substring(1, var.indexOf(".")));
        }
        return found;
    }
}
