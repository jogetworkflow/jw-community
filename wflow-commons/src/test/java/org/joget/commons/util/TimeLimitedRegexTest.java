package org.joget.commons.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public class TimeLimitedRegexTest {

    @Test
    public void ordinaryPatternsMatchLikeStringMatches() {
        String[][] cases = {{"Approved", "Appr.*"}, {"Approved", "Rejected|Draft"}, {"2025-07-01", "\\d{4}-\\d{2}-\\d{2}"},
            {"", ".*"}, {"Kuala Lumpur", "(?i)kuala.*"}};
        for (String[] c : cases) {
            assertEquals(c[0] + " ~ " + c[1], c[0].matches(c[1]), TimeLimitedRegex.matches(c[0], c[1], 1000L));
        }
    }

    @Test(timeout = 10000)
    public void runawayBacktrackingIsStoppedAtTheLimit() {
        long started = System.currentTimeMillis();
        // takes minutes without a limit
        assertNull(TimeLimitedRegex.matches("Home Internet Claim (Remote Work)", "(.*?){14}Z", 300L));
        long took = System.currentTimeMillis() - started;
        assertTrue("took " + took + " ms", took < 2000L);
    }

    /** Counted loops over an empty group never read the input, so they are refused before running. */
    @Test(timeout = 10000)
    public void nestedCountedRepetitionIsRefusedBeforeItRuns() {
        String[] patterns = {"(?:(?:){50000}){50000}a", "(?:(?:(?:){2000}){2000}){2000}a", "(?:(?=)){2000000000}a",
            "((a{100}){100}){100}"};
        for (String p : patterns) {
            long started = System.currentTimeMillis();
            assertNull(p, TimeLimitedRegex.matches("a", p, 1000L));
            assertTrue(p, System.currentTimeMillis() - started < 500L);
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
        assertEquals("only required counts repeat an empty group", 2L, TimeLimitedRegex.countedRepetition("([a-z]{2,20}\\.?){1,5}"));
        assertEquals(1L, TimeLimitedRegex.countedRepetition("[a{9}]\\{9\\}\\Qx{9}\\E"));
        assertTrue(TimeLimitedRegex.countedRepetition("((x){200}){200}") > TimeLimitedRegex.MAX_COUNTED_REPETITION);
    }

    /** Comments mode lets whitespace or a comment separate a group from its count; such patterns are refused. */
    @Test(timeout = 10000)
    public void commentsModeIsRefused() {
        String[] patterns = {"(?x)(?:(?:(?:){9999}) {9999}) {30}abc", "(?ix:(?:(?:){9999}) {9999}) abc", "(?x)(a{2})#c\n{3}",
            "(?x)abc"};
        for (String p : patterns) {
            long started = System.currentTimeMillis();
            assertNull(p, TimeLimitedRegex.matches("abc", p, 1000L));
            assertTrue(p, System.currentTimeMillis() - started < 500L);
        }
        assertEquals("turning comments off is fine", Boolean.TRUE, TimeLimitedRegex.matches("abc", "(?i-x)ABC", 1000L));
        assertEquals("x outside a flag group is fine", Boolean.TRUE, TimeLimitedRegex.matches("x(?x)", "x\\(\\?x\\)", 1000L));
    }

    /** A quantifier between a group and its count does not hide the count. */
    @Test(timeout = 10000)
    public void stackedQuantifiersStillMultiply() {
        assertTrue(TimeLimitedRegex.isRefused("(?:(?:(?:){9999})*{9999})*{30}abc"));
        assertEquals(6L, TimeLimitedRegex.countedRepetition("(?:a{2})*{3}"));
        assertEquals(6L, TimeLimitedRegex.countedRepetition("(?:a{2})+?{3}"));
    }

    /** An optional count stops at the first empty match, so only the required count is limited. */
    @Test(timeout = 10000)
    public void optionalCountsAreNotRefused() {
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("x.com", ".{0,20000}", 1000L));
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("a.b.com", "(?:[a-z0-9-]{1,63}\\.){1,200}[a-z]{1,63}", 1000L));
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("a", "(?:(?:){0,20000}){0,20000}a", 1000L));
        assertTrue(TimeLimitedRegex.isRefused("(?:(?:){200,}){200}a"));
    }

    /** Escapes and classes are read as java.util.regex reads them, so they cannot hide a count. */
    @Test(timeout = 10000)
    public void escapesAndClassesCannotHideACount() {
        String nested = "(?:(?:(?:(?:(?:){200}){200}){200}){200}){200}";
        String[] patterns = {"\\c\\Q\\E[?" + nested, "[\\Q[\\E]?" + nested, "[\\Q[\\E]?(?x)abc", "(?:(?!\\c))" + nested.substring(3),
            "(?:(?![^])]))" + nested, "(?:(?:(?:){9999})\\Q\\E{9999})\\Q\\E{9999}a",
            "[\\s\\S]*(?:(?:(?:){9999})\\Q\\E\\Q\\E{9999})\\Q\\E{9999}a", "(?:(?:(?:){9999}){\\Q\\E9999}){\\Q\\E9999}a",
            "(?:(?:(?:){9999}){99\\Q\\E99}){9999\\Q\\E}a", "(?\\Q\\Ex)(?:(?:(?:){9999}) {9999}) {9999}a",
            "(?\\Qx\\E)(?:(?:(?:){9999}) {9999}) {9999}a", "(\\Q\\E?x)(?:(?:(?:){9999}) {9999}) {9999}a"};
        for (String p : patterns) {
            long started = System.currentTimeMillis();
            assertNull(p, TimeLimitedRegex.matches("hello world", p, 1000L));
            assertTrue(p, System.currentTimeMillis() - started < 500L);
        }
        assertEquals("an empty quote does not hide a count", 6L, TimeLimitedRegex.countedRepetition("(?:a{2})\\Q\\E{3}"));
        assertTrue(TimeLimitedRegex.isRefused("\\ca(?:(?:){200}){200}"));
        assertEquals(9L, TimeLimitedRegex.countedRepetition("\\cA{9}"));
        assertEquals(1L, TimeLimitedRegex.countedRepetition("a\\c{9}"));
        assertEquals("\\x{..} braces are not a count", 3L, TimeLimitedRegex.countedRepetition("\\x{41}{3}"));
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
        assertFalse("a literal \\c\\ path segment is an ordinary pattern", TimeLimitedRegex.isRefused(".*\\\\c\\\\.*"));
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("C:\\c\\temp", "[A-Z]:\\\\c\\\\temp", 1000L));
    }

    /** A long pattern is refused: the deadline is checked between reads, and a long pattern works long between two. */
    @Test(timeout = 10000)
    public void longPatternsAreRefused() {
        StringBuilder p = new StringBuilder();
        while (p.length() <= TimeLimitedRegex.MAX_PATTERN_LENGTH) {
            p.append("a?");
        }
        assertTrue(TimeLimitedRegex.isRefused(p.toString()));
        assertNull(TimeLimitedRegex.matches("a", p.toString(), 1000L));
    }

    /** A refused pattern fails only its own match; a runaway one uses up the budget for every later match. */
    @Test(timeout = 10000)
    public void budgetStopsOnlyOnTime() {
        TimeLimitedRegex.Budget budget = new TimeLimitedRegex.Budget(300L, TimeLimitedRegexTest.class.getName());
        assertNull(budget.matches("a", "((a{100}){100}){100}"));
        assertEquals("a refused pattern leaves the budget", Boolean.TRUE, budget.matches("abc", "a.c"));
        assertEquals(Boolean.FALSE, budget.matches("abc", "x.c"));
        long started = System.currentTimeMillis();
        assertNull(budget.matches("Home Internet Claim (Remote Work)", "(.*?){14}Z"));
        assertTrue(System.currentTimeMillis() - started < 2000L);
        assertTrue(budget.isStopped());
        assertNull("used up: later matches are not run", budget.matches("abc", "a.c"));
    }

    @Test
    public void budgetKeepsEachVerdictAcrossRows() {
        TimeLimitedRegex.Budget budget = new TimeLimitedRegex.Budget(60000L, TimeLimitedRegexTest.class.getName());
        for (int row = 0; row < 3; row++) {
            assertNull("a refused pattern stays refused", budget.matches("a", "((a{100}){100}){100}"));
            assertEquals(Boolean.TRUE, budget.matches("AB123", "[A-Z]{2}\\d{3,5}"));
            assertEquals(Boolean.FALSE, budget.matches("AB12", "[A-Z]{2}\\d{3,5}"));
            try {
                budget.matches("x", "(");
                fail("an invalid pattern fails on every row, as String.matches did");
            } catch (java.util.regex.PatternSyntaxException expected) {
                // reported as before
            }
        }
        assertFalse(budget.isStopped());
    }

    @Test(expected = java.util.regex.PatternSyntaxException.class)
    public void invalidPatternIsReportedAsBefore() {
        TimeLimitedRegex.matches("x", "(", 1000L);
    }

    /** Ambiguous ways to match nothing backtrack without reading the input, so they are refused before running. */
    @Test(timeout = 10000)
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
                assertNull(unit, TimeLimitedRegex.matches(input, p.toString(), 1000L));
                assertTrue(unit + " took too long", System.currentTimeMillis() - started < 500L);
            }
        }
    }

    /** The scan reads the whole pattern: a group it skips wrongly must not hide what follows. */
    @Test
    public void choicesAfterAtomicAndNamedGroupsAreCounted() {
        String tail = new String(new char[20]).replace("\0", "(?:a?|b?)") + "(?!)";
        for (String head : new String[] {"(?>())", "(?<n>a)", "(?i)", "(?i-s:a)", "(?<=a)", "[)(]", "\\Q)\\E"}) {
            assertTrue(head, TimeLimitedRegex.hasAmbiguousEmptyMatch(head + tail));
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
            assertFalse(p, TimeLimitedRegex.hasAmbiguousEmptyMatch(p));
        }
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("www.joget.org", "^(?:\\w+\\.)*\\w+$", 1000L));
        assertEquals(Boolean.TRUE, TimeLimitedRegex.matches("-42", "\\s*-?\\d+", 1000L));
    }
}
