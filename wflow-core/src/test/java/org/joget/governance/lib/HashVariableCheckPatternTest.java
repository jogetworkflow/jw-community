package org.joget.governance.lib;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.opentest4j.AssertionFailedError;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The governance check keeps its own copy of the escape pattern. It must give exactly the same
 * matches as the regex it replaced, and handle long values, on its own: the copy in AppUtil has
 * separate tests, so the two cannot drift apart unnoticed.
 */
public class HashVariableCheckPatternTest {

    /** The pattern HashVariableCheck.findUnsecureHash compiled before #2571. */
    private static final Pattern OLD_PATTERN = Pattern.compile("\\#([^#^\"^ ])*\\.([^#^\"])*\\#");

    /** 50,000 pairs of a plain letter and a character outside the BMP (a surrogate pair): 150,000 chars. */
    private static final String EMOJI_PAIRS = "a\uD83D\uDE00".repeat(50_000);

    @Test
    public void patternMatchesOldPatternExhaustively() {
        String alphabet = "#.a ^\"";
        int checked = 0;
        for (int length = 0; length <= 6; length++) {
            char[] chars = new char[length];
            int[] digits = new int[length];
            do {
                for (int i = 0; i < length; i++) {
                    chars[i] = alphabet.charAt(digits[i]);
                }
                String s = new String(chars);
                assertEquals(matches(OLD_PATTERN, s), matches(HashVariableCheck.ESCAPE_HASH_VARIABLE_PATTERN, s), "'" + s + "'");
                checked++;
            } while (increment(digits, alphabet.length()));
        }
        assertEquals(55987, checked);
    }

    @Test
    public void patternMatchesOldPatternOnFixedCases() {
        String[] cases = new String[] {
            "#form.table.field#", "#form.t.f[1]#", "#..a#", "#a..#", "#.a#", "#a.#", "#a b.c#", "#a^.b#c.d#",
            "#..a.#", "##a.b##", "x #form.t.c# y #currentUser.username# z", "#a.b#c.d#", "#\"a.b#", "#a.\"b#",
            "#.#", "#..#", "#a.b", "a.b#", "#requestParam.{requestParam.k}#", "",
            "#form.t.a\uD83D\uDE00b#", "#\uD83D.\uDE00#", "#a.\uDE00\uD83D#"
        };
        for (String s : cases) {
            assertEquals(matches(OLD_PATTERN, s), matches(HashVariableCheck.ESCAPE_HASH_VARIABLE_PATTERN, s), s);
        }
    }

    @Test
    public void patternIsLinearOnManyDots() {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertEquals(0, matches(HashVariableCheck.ESCAPE_HASH_VARIABLE_PATTERN, "#" + ".".repeat(200_000)).size()));
    }

    @Test
    public void patternHandlesLongEmojiValue() throws Throwable {
        onSmallStack(() -> assertEquals(1, matches(HashVariableCheck.ESCAPE_HASH_VARIABLE_PATTERN, "#form.t." + EMOJI_PAIRS + "#").size()));
    }

    @Test
    public void findUnsecureHashHandlesLongEmojiValue() throws Throwable {
        String value = "#form.t." + EMOJI_PAIRS + "#";
        Set<String> hashVariables = new HashSet<String>();
        onSmallStack(() -> new HashVariableCheck().findUnsecureHash(value, hashVariables));
        assertEquals(new HashSet<String>(Arrays.asList(value)), hashVariables);
    }

    /**
     * Runs the body on a 1 MB stack, the Linux x64 default thread stack. At 50,000 pairs the old pattern
     * overflows on any stack up to at least 8 MB, so the explicit size only makes the result the same on every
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
}
