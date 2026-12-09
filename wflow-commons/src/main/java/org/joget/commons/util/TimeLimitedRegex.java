package org.joget.commons.util;

import java.util.regex.Pattern;

/**
 * Matches a regular expression with a wall-clock limit. Java's regex engine has no timeout, and a pattern with nested
 * or repeated groups can backtrack for minutes on a short input. The input is wrapped in a CharSequence that checks the
 * deadline as the engine reads it, so a runaway match is stopped and reported as {@code null}.
 * <p>
 * A loop over a group that matches nothing never reads the input, so the deadline cannot stop it. Such a loop only
 * repeats its required count: a pattern whose nested required counts multiply past {@link #MAX_COUNTED_REPETITION} is
 * refused before it runs. Comments mode ({@code (?x)}) lets whitespace and comments sit between a group and its count,
 * so a pattern that turns it on is refused too, and so is a pattern longer than {@link #MAX_PATTERN_LENGTH}.
 * <p>
 * Groups that can match nothing in two ways, such as {@code (?:a?|b?)} or {@code (?:)?} written out 28 times, also
 * backtrack without reading the input: each one doubles the ways to match nothing. A pattern with more than
 * 2^{@link #MAX_EMPTY_MATCH_CHOICES} ways is refused too.
 */
public final class TimeLimitedRegex {

    /** Largest product of nested required {n} / {n,m} / {n,} counts a pattern may have. */
    public static final long MAX_COUNTED_REPETITION = 10000L;

    /**
     * Longest pattern accepted. The deadline is checked every 1024 reads of the input, and a long pattern can do much
     * work between two reads.
     */
    public static final int MAX_PATTERN_LENGTH = 1000;

    /**
     * log2 of the most ways a pattern may have to match nothing (see {@link #hasAmbiguousEmptyMatch(String)}): 8 allows
     * 256 ways.
     */
    public static final int MAX_EMPTY_MATCH_CHOICES = 8;

    /** The body of a counted quantifier: {n}, {n,} or {n,m}. */
    private static final Pattern COUNT_BODY = Pattern.compile("\\d+(,\\d*)?");

    private TimeLimitedRegex() {
    }

    /**
     * Whether the whole input matches the pattern, like {@link String#matches(String)}.
     *
     * @return the result, or null when the pattern is refused ({@link #isRefused(String)}) or the match ran past the
     * limit
     * @throws java.util.regex.PatternSyntaxException for an invalid pattern
     */
    public static Boolean matches(String input, String regex, long limitMillis) {
        Pattern pattern = Pattern.compile(regex);
        if (isRefused(regex)) {
            return null;
        }
        return run(pattern, input, limitMillis);
    }

    /**
     * Whether the pattern is refused without running: it is longer than {@link #MAX_PATTERN_LENGTH}, its required
     * counts multiply past {@link #MAX_COUNTED_REPETITION}, or it turns on comments mode. Quoting ({@code \Q..\E}) and
     * control escapes ({@code \cX}) are read as java.util.regex reads them.
     */
    public static boolean isRefused(String regex) {
        return regex.length() > MAX_PATTERN_LENGTH || countedRepetition(regex) > MAX_COUNTED_REPETITION
                || hasAmbiguousEmptyMatch(regex);
    }

    private static Boolean run(Pattern pattern, String input, long limitMillis) {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(limitMillis);
        try {
            return pattern.matcher(new DeadlineCharSequence(input, deadline)).matches();
        } catch (DeadlinePassed e) {
            return null;
        }
    }

    /**
     * A time budget shared by several matches, such as all regex rules of one list render. Not thread-safe: use one per
     * render.
     */
    public static final class Budget {
        /** Distinct patterns one budget keeps compiled; a list has a few rules, each checked on every row. */
        private static final int MAX_CACHED_PATTERNS = 64;
        /** Marks a refused pattern in the cache. */
        private static final Pattern REFUSED = Pattern.compile("");
        private final String logger;
        private final java.util.Map<String, Pattern> compiled = new java.util.concurrent.ConcurrentHashMap<String, Pattern>();
        private long remainingNanos;
        private boolean stopped;
        private boolean refusedLogged;

        public Budget(long millis, String logger) {
            this.remainingNanos = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(millis);
            this.logger = logger;
        }

        /**
         * Like {@link TimeLimitedRegex#matches(String, String, long)} within what is left of the budget.
         *
         * @return the result, or null when this pattern is refused (later calls still run) or the budget is used up
         * (this and every later call return null)
         * @throws java.util.regex.PatternSyntaxException for an invalid pattern
         */
        public Boolean matches(String input, String regex) {
            if (stopped) {
                return null;
            }
            // the same rule is checked on every row: compile and scan it once per budget
            Pattern pattern = compiled.get(regex);
            if (pattern == null) {
                pattern = Pattern.compile(regex);
                if (isRefused(regex)) {
                    pattern = REFUSED;
                }
                if (compiled.size() < MAX_CACHED_PATTERNS) {
                    compiled.put(regex, pattern);
                }
            }
            if (pattern == REFUSED) {
                if (!refusedLogged) {
                    refusedLogged = true;
                    LogUtil.warn(logger, "Regular expression refused: it is too long, repeats too much, can match "
                            + "nothing in too many ways or uses comments mode (?x) | " + regex);
                }
                return null;
            }
            long started = System.nanoTime();
            Boolean result = run(pattern, input, Math.max(1L, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(remainingNanos)));
            remainingNanos -= System.nanoTime() - started;
            if (result == null || remainingNanos <= 0) {
                stopped = true;
                LogUtil.warn(logger, "Regular expressions stopped: they ran past their time budget; later ones are "
                        + "treated as not met | " + regex);
            }
            return result;
        }

        /** Whether the budget is used up. */
        public boolean isStopped() {
            return stopped;
        }
    }

    /**
     * The largest product of required {n} / {n,m} / {n,} counts along any group nesting path. Only the required count
     * repeats a group that matches nothing; the optional part stops at the first empty match. Escapes, \Q..\E and
     * character classes are skipped; * + ? and lazy or possessive suffixes keep the count of what they follow. A pattern
     * that turns on comments mode returns more than {@link #MAX_COUNTED_REPETITION}. Saturates just above it.
     */
    static long countedRepetition(String pattern) {
        // java.util.regex removes \Q..\E quoting before it parses, so a quote can sit anywhere, even inside a count or
        // a flag group: read the pattern as it does
        String regex = removeQuoting(pattern);
        final long cap = MAX_COUNTED_REPETITION + 1;
        java.util.ArrayDeque<long[]> groups = new java.util.ArrayDeque<long[]>();
        groups.push(new long[]{1});
        long last = 1;
        int n = regex.length();
        int i = 0;
        while (i < n) {
            char c = regex.charAt(i);
            if (c == '\\') {
                i = skipEscape(regex, i);
                last = 1;
            } else if (c == '[') {
                i = skipCharacterClass(regex, i);
                last = 1;
            } else if (c == '(') {
                if (turnsOnComments(regex, i)) {
                    return cap;
                }
                groups.push(new long[]{1});
                last = 1;
                i++;
            } else if (c == ')') {
                last = (groups.size() > 1) ? groups.pop()[0] : 1;
                groups.peek()[0] = Math.max(groups.peek()[0], last);
                i++;
            } else if (c == '{') {
                int close = regex.indexOf('}', i);
                String body = (close > i) ? regex.substring(i + 1, close) : "";
                if (COUNT_BODY.matcher(body).matches()) {
                    int comma = body.indexOf(',');
                    String required = (comma < 0) ? body : body.substring(0, comma);
                    long count = (required.length() > 6) ? cap : Math.min(cap, Long.parseLong(required));
                    long product = Math.min(cap, Math.max(1, count) * last);
                    groups.peek()[0] = Math.max(groups.peek()[0], product);
                    last = product;
                    i = close + 1;
                } else {
                    last = 1;
                    i++;
                }
            } else if (c == '*' || c == '+' || c == '?') {
                // a quantifier or a lazy/possessive suffix: a count after it still multiplies what came before
                i++;
            } else {
                last = 1;
                i++;
            }
        }
        long max = 1;
        for (long[] g : groups) {
            max = Math.max(max, g[0]);
        }
        return max;
    }

    /**
     * The pattern as java.util.regex parses it, with \Q..\E quoting removed: quoted letters and non-ASCII characters
     * are kept, other quoted characters are escaped, and a quoted digit at the start of a quote is written \x3n. The
     * same steps as {@code java.util.regex.Pattern.RemoveQEQuoting} (JDK 11 to 21).
     */
    static String removeQuoting(String regex) {
        int n = regex.length();
        int i = 0;
        while (i < n - 1) {
            if (regex.charAt(i) != '\\') {
                i += 1;
            } else if (regex.charAt(i + 1) != 'Q') {
                i += 2;
            } else {
                break;
            }
        }
        if (i >= n - 1) {
            return regex;
        }
        StringBuilder out = new StringBuilder(n + 16).append(regex, 0, i);
        i += 2;
        boolean inQuote = true;
        boolean beginQuote = true;
        while (i < n) {
            char c = regex.charAt(i++);
            char next = (i < n) ? regex.charAt(i) : 0;
            if (c >= 128 || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                out.append(c);
            } else if (c >= '0' && c <= '9') {
                if (beginQuote) {
                    out.append("\\x3");
                }
                out.append(c);
            } else if (c != '\\') {
                if (inQuote) {
                    out.append('\\');
                }
                out.append(c);
            } else if (inQuote) {
                if (next == 'E') {
                    i++;
                    inQuote = false;
                } else {
                    out.append("\\\\");
                }
            } else {
                if (next == 'Q') {
                    i++;
                    inQuote = true;
                    beginQuote = true;
                    continue;
                }
                out.append(c);
                if (i != n) {
                    out.append(regex.charAt(i++));
                }
            }
            beginQuote = false;
        }
        return out.toString();
    }

    /** Whether the group opening at {@code start} is an inline flag group, (?x) or (?x:...), that turns on comments. */
    private static boolean turnsOnComments(String regex, int start) {
        int i = start + 1;
        if (i >= regex.length() || regex.charAt(i) != '?') {
            return false;
        }
        i++;
        while (i < regex.length()) {
            char c = regex.charAt(i);
            if (c == 'x') {
                return true;
            }
            if (c == '-' || c == ':' || c == ')' || !Character.isLetter(c)) {
                return false;
            }
            i++;
        }
        return false;
    }

    /**
     * The index after the escape starting at {@code start}: a control escape \cX and the braces of \x{..}, \p{..},
     * \P{..} and \N{..} belong to the escape, as in java.util.regex. Quoting is removed before the scan, so the \Q
     * branch is only a fallback for patterns java.util.regex refuses to compile.
     */
    private static int skipEscape(String regex, int start) {
        int n = regex.length();
        if (start + 1 >= n) {
            return n;
        }
        char e = regex.charAt(start + 1);
        if (e == 'Q') {
            int end = regex.indexOf("\\E", start + 2);
            return (end < 0) ? n : end + 2;
        }
        if (e == 'c') {
            return Math.min(n, start + 3);
        }
        if ((e == 'x' || e == 'p' || e == 'P' || e == 'N') && start + 2 < n && regex.charAt(start + 2) == '{') {
            int close = regex.indexOf('}', start + 3);
            return (close < 0) ? n : close + 1;
        }
        return start + 2;
    }

    /**
     * The index after the character class starting at {@code start}. As in java.util.regex, a ']' right after '[' or
     * '[^' is a literal, escapes are skipped, and nested classes are followed.
     */
    private static int skipCharacterClass(String regex, int start) {
        int depth = 0;
        int i = start;
        int literalBracketAt = -1;
        while (i < regex.length()) {
            char c = regex.charAt(i);
            if (c == '\\') {
                i = skipEscape(regex, i);
                continue;
            }
            if (c == '[') {
                depth++;
                i++;
                if (i < regex.length() && regex.charAt(i) == '^') {
                    i++;
                }
                literalBracketAt = i;
                continue;
            }
            if (c == ']' && i != literalBracketAt) {
                depth--;
                if (depth == 0) {
                    return i + 1;
                }
            }
            i++;
        }
        return regex.length();
    }

    /**
     * Whether the pattern has more than 2^{@link #MAX_EMPTY_MATCH_CHOICES} ways to match nothing; the engine tries them
     * all without reading the input. An alternation with k branches that can match nothing ({@code (?:a?|b?)}) gives k
     * ways; a backtracking ?, *, + or {n,m} (m &gt; n) on something that can match nothing ({@code (?:a?)?},
     * {@code (?:)?}, {@code (?=x)?}) gives two; the ways inside a required count {n} multiply n times. A pattern the
     * scan cannot read, or with a count that has no atom or follows another quantifier, is refused.
     */
    static boolean hasAmbiguousEmptyMatch(String regex) {
        try {
            EmptyMatchScan scan = new EmptyMatchScan(removeQuoting(regex));
            scan.alternation(0);
            return !scan.atEnd() || scan.choices > MAX_EMPTY_MATCH_CHOICES;
        } catch (RuntimeException e) {
            return true;
        }
    }

    /**
     * Recursive-descent scan over a pattern with quoting removed. Each method returns flags: {@link #EMPTY} when what it
     * read can match nothing, {@link #NON_EMPTY} when it can match something.
     */
    private static final class EmptyMatchScan {
        static final int EMPTY = 1;
        static final int NON_EMPTY = 2;
        private static final double SATURATED = 1e9;
        private final String re;
        private int i;
        /** log2 of the ways to match nothing. */
        double choices;

        EmptyMatchScan(String re) {
            this.re = re;
        }

        boolean atEnd() {
            return i == re.length();
        }

        private void addChoices(double n) {
            choices = Math.min(SATURATED, choices + n);
        }

        /** Branches separated by '|', up to ')' or the end. */
        int alternation(int depth) {
            if (depth > 200) {
                throw new IllegalArgumentException("nested too deep");
            }
            int emptyBranches = 0;
            int flags = 0;
            while (true) {
                int branch = sequence(depth);
                if ((branch & EMPTY) != 0) {
                    emptyBranches++;
                }
                flags |= branch;
                if (i < re.length() && re.charAt(i) == '|') {
                    i++;
                    continue;
                }
                break;
            }
            if (emptyBranches >= 2) {
                addChoices(Math.log(emptyBranches) / Math.log(2)); // k branches: k ways
            }
            return flags;
        }

        private int sequence(int depth) {
            boolean empty = true;
            boolean nonEmpty = false;
            while (i < re.length() && re.charAt(i) != '|' && re.charAt(i) != ')') {
                double before = choices;
                int atom = atom(depth);
                int element = quantified(atom, before);
                empty &= (element & EMPTY) != 0;
                nonEmpty |= (element & NON_EMPTY) != 0;
            }
            return (empty ? EMPTY : 0) | (nonEmpty ? NON_EMPTY : 0);
        }

        private int atom(int depth) {
            char c = re.charAt(i);
            if (c == '\\') {
                return escape();
            }
            if (c == '[') {
                i = skipCharacterClass(re, i);
                return NON_EMPTY;
            }
            if (c == '{' && isCount(i)) {
                // java.util.regex applies a count with nothing before it to an empty atom
                throw new IllegalArgumentException("count without an atom");
            }
            if (c == '^' || c == '$') {
                i++;
                return EMPTY;
            }
            if (c != '(') {
                i++;
                return NON_EMPTY;
            }
            i++;
            boolean lookaround = false;
            if (i < re.length() && re.charAt(i) == '?') {
                i++;
                char h = (i < re.length()) ? re.charAt(i) : 0;
                if (h == ':' || h == '>') {
                    i++; // non-capturing or atomic group
                } else if (h == '=' || h == '!') {
                    i++;
                    lookaround = true;
                } else if (h == '<' && i + 1 < re.length() && (re.charAt(i + 1) == '=' || re.charAt(i + 1) == '!')) {
                    i += 2;
                    lookaround = true;
                } else if (h == '<') {
                    int close = re.indexOf('>', i);
                    if (close < 0) {
                        throw new IllegalArgumentException("unclosed group name");
                    }
                    i = close + 1;
                } else {
                    // inline flags: (?i) matches nothing, (?i-s:...) is a group
                    while (i < re.length() && (Character.isLetter(re.charAt(i)) || re.charAt(i) == '-')) {
                        i++;
                    }
                    if (i < re.length() && re.charAt(i) == ')') {
                        i++;
                        return EMPTY;
                    }
                    if (i >= re.length() || re.charAt(i) != ':') {
                        throw new IllegalArgumentException("unknown group");
                    }
                    i++;
                }
            }
            int inner = alternation(depth + 1);
            if (i >= re.length() || re.charAt(i) != ')') {
                throw new IllegalArgumentException("unclosed group");
            }
            i++;
            // a lookaround matches nothing itself, whatever it looks at
            return lookaround ? EMPTY : inner;
        }

        /** Reads a whole escape, as java.util.regex does, and returns its flags. */
        private int escape() {
            int n = re.length();
            if (i + 1 >= n) {
                throw new IllegalArgumentException("trailing backslash");
            }
            char e = re.charAt(i + 1);
            i += 2;
            if ("bBAzZG".indexOf(e) >= 0) {
                if (e == 'b' && re.startsWith("{g}", i)) {
                    i += 3; // grapheme cluster boundary
                }
                return EMPTY; // zero-width assertions
            }
            if (e == 'x' || e == 'p' || e == 'P' || e == 'N') {
                if (i < n && re.charAt(i) == '{') {
                    int close = re.indexOf('}', i);
                    i = (close < 0) ? n : close + 1;
                } else if (e == 'x') {
                    i = Math.min(n, i + 2);
                } else if (e != 'N') {
                    i = Math.min(n, i + 1); // \pL
                }
                return NON_EMPTY;
            }
            if (e == 'u') {
                i = Math.min(n, i + 4);
                return NON_EMPTY;
            }
            if (e == 'c') {
                i = Math.min(n, i + 1);
                return NON_EMPTY;
            }
            if (e == '0') {
                int digits = (i < n && re.charAt(i) <= '3') ? 3 : 2;
                while (digits-- > 0 && i < n && re.charAt(i) >= '0' && re.charAt(i) <= '7') {
                    i++;
                }
                return NON_EMPTY;
            }
            if (e >= '1' && e <= '9') {
                while (i < n && Character.isDigit(re.charAt(i))) {
                    i++;
                }
                return EMPTY | NON_EMPTY; // a back reference matches what its group matched, possibly nothing
            }
            if (e == 'k') {
                int close = re.indexOf('>', i);
                i = (close < 0) ? n : close + 1;
                return EMPTY | NON_EMPTY;
            }
            return NON_EMPTY;
        }

        /**
         * Reads an optional quantifier after an atom whose own choices were counted from {@code before}, and returns
         * the flags of the quantified atom.
         */
        private boolean isCount(int at) {
            int close = re.indexOf('}', at);
            return close > at && COUNT_BODY.matcher(re.substring(at + 1, close)).matches();
        }

        private int quantified(int atom, double before) {
            if (i >= re.length()) {
                return atom;
            }
            char c = re.charAt(i);
            long min;
            long max;
            if (c == '?' || c == '*' || c == '+') {
                i++;
                min = (c == '+') ? 1 : 0;
                max = (c == '?') ? 1 : Long.MAX_VALUE;
            } else if (c == '{') {
                int close = re.indexOf('}', i);
                String body = (close > i) ? re.substring(i + 1, close) : "";
                if (!COUNT_BODY.matcher(body).matches()) {
                    i++;
                    return atom; // a literal brace
                }
                String[] parts = body.split(",", -1);
                min = parts[0].length() > 9 ? Long.MAX_VALUE : Long.parseLong(parts[0]);
                max = (parts.length == 1) ? min : (parts[1].isEmpty() ? Long.MAX_VALUE
                        : (parts[1].length() > 9 ? Long.MAX_VALUE : Long.parseLong(parts[1])));
                i = close + 1;
            } else {
                return atom;
            }
            boolean possessive = false;
            if (i < re.length() && (re.charAt(i) == '?' || re.charAt(i) == '+')) {
                possessive = re.charAt(i) == '+';
                i++;
            }
            if (i < re.length() && ("?*+".indexOf(re.charAt(i)) >= 0 || (re.charAt(i) == '{' && isCount(i)))) {
                throw new IllegalArgumentException("stacked quantifiers");
            }
            // the atom's own choices repeat with each required copy
            double inner = choices - before;
            if (inner > 0 && min > 1) {
                choices = before;
                addChoices(inner * Math.min(min, (long) SATURATED));
            }
            if ((atom & EMPTY) != 0 && !possessive && max > min) {
                addChoices(1);
            }
            int flags = 0;
            if ((atom & EMPTY) != 0 || min == 0) {
                flags |= EMPTY;
            }
            if ((atom & NON_EMPTY) != 0 && max > 0) {
                flags |= NON_EMPTY;
            }
            return flags;
        }
    }

    private static final class DeadlinePassed extends RuntimeException {
        private static final long serialVersionUID = 1L;

        DeadlinePassed() {
            super(null, null, false, false);
        }
    }

    private static final class DeadlineCharSequence implements CharSequence {
        private final CharSequence inner;
        private final long deadline;
        private int reads;

        DeadlineCharSequence(CharSequence inner, long deadline) {
            this.inner = inner;
            this.deadline = deadline;
        }

        @Override
        public char charAt(int index) {
            // reading the clock on every character would slow ordinary matches; every 1024 reads is enough
            if ((++reads & 1023) == 0 && System.nanoTime() - deadline > 0) {
                throw new DeadlinePassed();
            }
            return inner.charAt(index);
        }

        @Override
        public int length() {
            return inner.length();
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return new DeadlineCharSequence(inner.subSequence(start, end), deadline);
        }

        @Override
        public String toString() {
            return inner.toString();
        }
    }
}
