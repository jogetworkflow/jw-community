package org.joget.commons.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

public class TimeLimitedRegexTest {

    @Test
    public void ordinaryPatternsMatchLikeStringMatches() {
        String[][] cases = {{"Approved", "Appr.*"}, {"Approved", "Rejected|Draft"}, {"2025-07-01", "\\d{4}-\\d{2}-\\d{2}"},
            {"", ".*"}, {"Kuala Lumpur", "(?i)kuala.*"}};
        for (String[] c : cases) {
            assertEquals(c[0].matches(c[1]), TimeLimitedRegex.matches(c[0], c[1], 1000L), c[0] + " ~ " + c[1]);
        }
    }

    @Test
    @Timeout(value = 10000, unit = java.util.concurrent.TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void runawayBacktrackingIsStoppedAtTheLimit() {
        long started = System.currentTimeMillis();
        // takes minutes without a limit
        assertNull(TimeLimitedRegex.matches("Home Internet Claim (Remote Work)", "(.*?){14}Z", 300L));
        long took = System.currentTimeMillis() - started;
        assertTrue(took < 2000L, "took " + took + " ms");
    }

    /** Counted loops over an empty group never read the input, so they are refused before running. */
    @Test
    @Timeout(value = 10000, unit = java.util.concurrent.TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void nestedCountedRepetitionIsRefusedBeforeItRuns() {
        String[] patterns = {"(?:(?:){50000}){50000}a", "(?:(?:(?:){2000}){2000}){2000}a", "(?:(?=)){2000000000}a",
            "((a{100}){100}){100}"};
        for (String p : patterns) {
            long started = System.currentTimeMillis();
            assertNull(TimeLimitedRegex.matches("a", p, 1000L), p);
            assertTrue(System.currentTimeMillis() - started < 500L, p);
        }
    }

    @Test
    public void ordinaryCountsAreAllowed() {
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("2025-07-01", "\\d{4}-\\d{2}-\\d{2}", 1000L));
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("ab.cd.ef", "([a-z]{2,20}\\.?){1,5}", 1000L));
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("{x}", "\\{x\\}", 1000L));
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("a{5}", "\\Qa{5}\\E", 1000L));
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("x", "[{]?x", 1000L));
    }

    @Test
    public void countedRepetitionMultipliesAlongNesting() {
        assertEquals(1L, TimeLimitedRegex.countedRepetition("abc*+?"));
        assertEquals(4L, TimeLimitedRegex.countedRepetition("\\d{4}"));
        assertEquals(2L, TimeLimitedRegex.countedRepetition("([a-z]{2,20}\\.?){1,5}"), "only required counts repeat an empty group");
        assertEquals(1L, TimeLimitedRegex.countedRepetition("[a{9}]\\{9\\}\\Qx{9}\\E"));
        assertTrue(TimeLimitedRegex.countedRepetition("((x){200}){200}") > TimeLimitedRegex.MAX_COUNTED_REPETITION);
    }

    /** Comments mode lets whitespace or a comment separate a group from its count; such patterns are refused. */
    @Test
    @Timeout(value = 10000, unit = java.util.concurrent.TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void commentsModeIsRefused() {
        String[] patterns = {"(?x)(?:(?:(?:){9999}) {9999}) {30}abc", "(?ix:(?:(?:){9999}) {9999}) abc", "(?x)(a{2})#c\n{3}",
            "(?x)abc"};
        for (String p : patterns) {
            long started = System.currentTimeMillis();
            assertNull(TimeLimitedRegex.matches("abc", p, 1000L), p);
            assertTrue(System.currentTimeMillis() - started < 500L, p);
        }
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("abc", "(?i-x)ABC", 1000L), "turning comments off is fine");
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("x(?x)", "x\\(\\?x\\)", 1000L), "x outside a flag group is fine");
    }

    /** A quantifier between a group and its count does not hide the count. */
    @Test
    @Timeout(value = 10000, unit = java.util.concurrent.TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void stackedQuantifiersStillMultiply() {
        assertTrue(TimeLimitedRegex.isRefused("(?:(?:(?:){9999})*{9999})*{30}abc"));
        assertEquals(6L, TimeLimitedRegex.countedRepetition("(?:a{2})*{3}"));
        assertEquals(6L, TimeLimitedRegex.countedRepetition("(?:a{2})+?{3}"));
    }

    /** An optional count stops at the first empty match, so only the required count is limited. */
    @Test
    @Timeout(value = 10000, unit = java.util.concurrent.TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void optionalCountsAreNotRefused() {
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("x.com", ".{0,20000}", 1000L));
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("a.b.com", "(?:[a-z0-9-]{1,63}\\.){1,200}[a-z]{1,63}", 1000L));
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("a", "(?:(?:){0,20000}){0,20000}a", 1000L));
        assertTrue(TimeLimitedRegex.isRefused("(?:(?:){200,}){200}a"));
    }

    /** Escapes and classes are read as java.util.regex reads them, so they cannot hide a count. */
    @Test
    @Timeout(value = 10000, unit = java.util.concurrent.TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void escapesAndClassesCannotHideACount() {
        String nested = "(?:(?:(?:(?:(?:){200}){200}){200}){200}){200}";
        String[] patterns = {"\\c\\Q\\E[?" + nested, "[\\Q[\\E]?" + nested, "[\\Q[\\E]?(?x)abc", "(?:(?!\\c))" + nested.substring(3),
            "(?:(?![^])]))" + nested, "(?:(?:(?:){9999})\\Q\\E{9999})\\Q\\E{9999}a",
            "[\\s\\S]*(?:(?:(?:){9999})\\Q\\E\\Q\\E{9999})\\Q\\E{9999}a", "(?:(?:(?:){9999}){\\Q\\E9999}){\\Q\\E9999}a",
            "(?:(?:(?:){9999}){99\\Q\\E99}){9999\\Q\\E}a", "(?\\Q\\Ex)(?:(?:(?:){9999}) {9999}) {9999}a",
            "(?\\Qx\\E)(?:(?:(?:){9999}) {9999}) {9999}a", "(\\Q\\E?x)(?:(?:(?:){9999}) {9999}) {9999}a"};
        for (String p : patterns) {
            long started = System.currentTimeMillis();
            assertNull(TimeLimitedRegex.matches("hello world", p, 1000L), p);
            assertTrue(System.currentTimeMillis() - started < 500L, p);
        }
        assertEquals(6L, TimeLimitedRegex.countedRepetition("(?:a{2})\\Q\\E{3}"), "an empty quote does not hide a count");
        assertTrue(TimeLimitedRegex.isRefused("\\ca(?:(?:){200}){200}"));
        assertEquals(9L, TimeLimitedRegex.countedRepetition("\\cA{9}"));
        assertEquals(1L, TimeLimitedRegex.countedRepetition("a\\c{9}"));
        assertEquals(3L, TimeLimitedRegex.countedRepetition("\\x{41}{3}"), "\\x{..} braces are not a count");
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("AAA", "\\x{41}{3}", 1000L));
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("Ab", "\\p{Lu}{1}b", 1000L));
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("]a", "[]a]{2}", 1000L));
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("b", "[^]a]", 1000L));
    }

    /** Quoting is removed as java.util.regex removes it, so the scan reads the pattern the engine runs. */
    @Test
    public void quotingIsReadAsJavaReadsIt() {
        String[] patterns = {"\\Qa{5}\\E", "(?:\\Qa.\\E){2}", "\\Q(?x)\\E", "\\Q5{3}\\E", "a\\Q\\Eb", "\\QQ\\E\\\\E", "x\\Q1\\E{2}",
            "\\Qopen", "[\\Q]\\E]+"};
        String[] inputs = {"", "a{5}", "aaaaa", "a.a.", "(?x)", "x", "5{3}", "ab", "Q\\E", "x11", "x1", "open", "]]"};
        for (String p : patterns) {
            java.util.regex.Pattern engine = java.util.regex.Pattern.compile(p);
            java.util.regex.Pattern unquoted = java.util.regex.Pattern.compile(TimeLimitedRegex.removeQuoting(p));
            for (String in : inputs) {
                assertEquals(engine.matcher(in).matches(), unquoted.matcher(in).matches());
            }
            assertFalse(TimeLimitedRegex.isRefused(p));
        }
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("a.a.", "(?:\\Qa.\\E){2}", 1000L));
        assertEquals("abc", TimeLimitedRegex.removeQuoting("abc"));
        String[][] unquoted = {{"\\\\Q{9}", "\\\\Q{9}"}, {"a\\Q", "a"}, {"\\Q1\\E", "\\x31"}, {"\\Qa\\E\\Q1\\E", "a\\x31"},
            {"\\Qa\\b\\E", "a\\\\b"}, {"\\Q\\E\\\\Q(", "\\\\Q("}};
        for (String[] u : unquoted) {
            assertEquals(u[1], TimeLimitedRegex.removeQuoting(u[0]));
        }
        String nested = "(?:(?:(?:(?:(?:){200}){200}){200}){200}){200}";
        assertTrue(TimeLimitedRegex.isRefused("(?:\\\\Q)?" + nested));
        assertTrue(TimeLimitedRegex.isRefused("\\Q\\E\\\\Q" + nested));
        assertFalse(TimeLimitedRegex.isRefused(".*\\\\c\\\\.*"), "a literal \\c\\ path segment is an ordinary pattern");
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("C:\\c\\temp", "[A-Z]:\\\\c\\\\temp", 1000L));
    }

    /** A long pattern is refused: the deadline is checked between reads, and a long pattern works long between two. */
    @Test
    @Timeout(value = 10000, unit = java.util.concurrent.TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void longPatternsAreRefused() {
        StringBuilder p = new StringBuilder();
        while (p.length() <= TimeLimitedRegex.MAX_PATTERN_LENGTH) {
            p.append("a?");
        }
        assertTrue(TimeLimitedRegex.isRefused(p.toString()));
        assertNull(TimeLimitedRegex.matches("a", p.toString(), 1000L));
    }

    /** A refused pattern fails only its own match; a runaway one uses up the budget for every later match. */
    @Test
    @Timeout(value = 10000, unit = java.util.concurrent.TimeUnit.MILLISECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void budgetStopsOnlyOnTime() {
        TimeLimitedRegex.Budget budget = new TimeLimitedRegex.Budget(300L, TimeLimitedRegexTest.class.getName());
        assertNull(budget.matches("a", "((a{100}){100}){100}"));
        assertEquals(Boolean.TRUE, budget.matches("abc", "a.c"), "a refused pattern leaves the budget");
        assertEquals(Boolean.FALSE, budget.matches("abc", "x.c"));
        long started = System.currentTimeMillis();
        assertNull(budget.matches("Home Internet Claim (Remote Work)", "(.*?){14}Z"));
        assertTrue(System.currentTimeMillis() - started < 2000L);
        assertTrue(budget.isStopped());
        assertNull(budget.matches("abc", "a.c"), "used up: later matches are not run");
    }

    @Test
    public void budgetKeepsEachVerdictAcrossRows() {
        TimeLimitedRegex.Budget budget = new TimeLimitedRegex.Budget(60000L, TimeLimitedRegexTest.class.getName());
        for (int row = 0; row < 3; row++) {
            assertNull(budget.matches("a", "((a{100}){100}){100}"), "a refused pattern stays refused");
            assertEquals(Boolean.TRUE, budget.matches("AB123", "[A-Z]{2}\\d{3,5}"));
            assertEquals(Boolean.FALSE, budget.matches("AB12", "[A-Z]{2}\\d{3,5}"));
            assertThrows(java.util.regex.PatternSyntaxException.class, () -> budget.matches("x", "("),
                    "an invalid pattern fails on every row, as String.matches did");
        }
        assertFalse(budget.isStopped());
    }

    @Test
    public void invalidPatternIsReportedAsBefore() {
        assertThrows(java.util.regex.PatternSyntaxException.class, () -> TimeLimitedRegex.matches("x", "(", 1000L));
    }

    /** Ambiguous ways to match nothing backtrack without reading the input, so they are refused before running. */
    @Test
    @Timeout(value = 10000, unit = java.util.concurrent.TimeUnit.MILLISECONDS)
    public void ambiguousEmptyMatchesAreRefusedBeforeTheyRun() {
        String[] units = {"(?:a?|b?)", "(?:a?)?", "(?:a*)*", "(?:a?){0,2}", "(?:a?)*", "(?:a|)?", "(?:a?)+", "(?:a??)?",
            // groups that only match nothing, a lookaround, escapes and quoting java.util.regex reads as a?
            "(?:)?", "(?=)?", "(?:){0,1}", "(?:\\x61?)?", "(?:\\u0061?)?", "(?:\\0141?)?", "(?:a\\Q\\E?)?", "(?:\\1)?",
            // a count with no atom, a stacked count, a grapheme boundary
            "{0,1}", "(?:x|{0,1})", "a?{0,1}", "(?:\\b{g})?", "(?:\\b{g}|\\b{g})"};
        for (String unit : units) {
            StringBuilder p = new StringBuilder(unit.contains("\\1") ? "(a?)" : "");
            for (int k = 0; k < 40; k++) {
                p.append(unit);
            }
            p.append("(?!)");
            for (String input : new String[] {"", "hello"}) {
                long started = System.currentTimeMillis();
                assertNull(TimeLimitedRegex.matches(input, p.toString(), 1000L), unit);
                assertTrue(System.currentTimeMillis() - started < 500L, unit + " took too long");
            }
        }
    }

    /** The scan reads the whole pattern: a group it skips wrongly must not hide what follows. */
    @Test
    public void choicesAfterAtomicAndNamedGroupsAreCounted() {
        String tail = new String(new char[20]).replace("\0", "(?:a?|b?)") + "(?!)";
        for (String head : new String[] {"(?>())", "(?<n>a)", "(?i)", "(?i-s:a)", "(?<=a)", "[)(]", "\\Q)\\E"}) {
            assertTrue(TimeLimitedRegex.hasAmbiguousEmptyMatch(head + tail), head);
        }
        // required copies repeat the choices inside them
        assertTrue(TimeLimitedRegex.hasAmbiguousEmptyMatch("(?:(?:)?(?:)?){5}(?!)"));
    }

    /** A few ways to match nothing are cheap: exact counts, single choices, possessive quantifiers, common validators. */
    @Test
    public void unambiguousEmptyMatchesAreAllowed() {
        String[] patterns = {"(?:a?){2}", "(?:|b)", "(?:a|b|)", "(?:(?:){0,99})", "a?b?c?", "(a|b)+", "\\s*-?\\d+", "(?:a?)?+",
            "(?=a)?b", "(?:foo)?bar", "^(?:\\w+\\.)*\\w+$", "^(?:\\d*)?$", "(?:|)", "(?:a?|b?)?+", "^(?:\\Qab\\E?)*$",
            "^(\\+?\\d*)?$", "(?:(?:){0,20000}){0,20000}a", "^[A-Z][a-z]+(?: [A-Z][a-z]+)*$", "[^@]+@[^@]+\\.\\w+",
            "(?:a?|b?)(?:a?|b?)(?:a?|b?)(?:a?|b?)", "(a?)\\1?", "(?<y>\\d{4})-\\k<y>?",
            "(?:\\s*|\\t*|,*|;*|-*|_*|/*|:*|#*|=*)x", "a*?b+?c??", "a*+b++", "\\b{g}x"};
        for (String p : patterns) {
            assertFalse(TimeLimitedRegex.hasAmbiguousEmptyMatch(p), p);
        }
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("www.joget.org", "^(?:\\w+\\.)*\\w+$", 1000L));
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("-42", "\\s*-?\\d+", 1000L));
    }
}
