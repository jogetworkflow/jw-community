package org.joget.apps.app.service;

import org.joget.commons.util.HostManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mozilla.javascript.RhinoException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * ScriptSandbox runs tenant scripts (Condition Formatter, XPDL conditions) under virtual host. A script must never hold
 * the calling thread past the time limit, never use up the heap, and see only the value types ScriptClassShutter
 * allows; ordinary formats keep working.
 */
public class ScriptSandboxTest {

    private long previousLimit;
    private String previousProfile;

    @BeforeEach
    public void setUp() {
        previousLimit = ScriptSandbox.timeLimitMillis;
        previousProfile = HostManager.getCurrentProfile();
    }

    @AfterEach
    public void tearDown() {
        ScriptSandbox.timeLimitMillis = previousLimit;
        HostManager.setCurrentProfile(previousProfile);
    }

    private static Object eval(final String expr) throws Exception {
        return ScriptSandbox.run((cx, scope) -> {
            scope.put("v", scope, "AB");
            scope.put("n", scope, Integer.valueOf(1234));
            scope.put("bd", scope, new java.math.BigDecimal("12.34"));
            scope.put("d", scope, new java.sql.Timestamp(1763600000000L));
            return ScriptSandbox.toPlainValue(ScriptSandbox.evaluateString(cx, scope, expr));
        });
    }

    /** Refused (script error) or stopped (limit) within the given time. */
    private static void assertStopped(String expr, long withinMillis) {
        long started = System.currentTimeMillis();
        try {
            Object r = eval(expr);
            fail("expected refusal, got " + r + " for " + expr);
        } catch (ScriptSandbox.LimitException | RhinoException e) {
            // refused by a guard or stopped by a limit
        } catch (Exception e) {
            fail("unexpected " + e + " for " + expr);
        }
        long took = System.currentTimeMillis() - started;
        assertTrue(took < withinMillis, expr + " took " + took + " ms");
    }

    private static void assertNumber(double expected, Object actual) {
        assertTrue(actual instanceof Number, String.valueOf(actual));
        assertEquals(expected, ((Number) actual).doubleValue(), 0.0);
    }

    private static void awaitFinished(String profile) throws InterruptedException {
        long until = System.currentTimeMillis() + 120000L;
        while (ScriptSandbox.workersHeld(profile) > 0 && System.currentTimeMillis() < until) {
            Thread.sleep(100L);
        }
        assertEquals(0, ScriptSandbox.workersHeld(profile), "abandoned workers end and give their slots back");
    }

    /** Stands in for one long Java or built-in call: blocks the worker in Java, out of the observer's reach. */
    private static Object longCall() throws Exception {
        return ScriptSandbox.run((cx, scope) -> {
            Thread.sleep(12000L);
            return "late";
        });
    }

    private static void assertLongCallReleased(long withinMillis) {
        long started = System.currentTimeMillis();
        try {
            fail("expected a stop, got " + longCall());
        } catch (ScriptSandbox.LimitException e) {
            // stopped or refused
        } catch (Exception e) {
            fail("unexpected " + e);
        }
        long took = System.currentTimeMillis() - started;
        assertTrue(took < withinMillis, "took " + took + " ms");
    }

    @Test
    public void ordinaryFormatsKeepWorking() throws Exception {
        HostManager.setCurrentProfile("sandbox-ordinary");
        assertEquals("<b>AB</b>", eval("'<b>' + v + '</b>'"));
        assertEquals(Boolean.TRUE, eval("n > 1000"));
        assertEquals("1-2-3|1,2,3|3|1,", eval("var a=[1]; a.push(a); [1,2,3].join('-') + '|' + [1,[2,[3]]] + '|'"
                + " + [1,[2,[3]]].flat(Infinity).length + '|' + a.join()"));
        assertEquals("{\"a\":1,\"b\":[1,2]}{\"a\":1}", eval("JSON.stringify({a:1,b:[1,2]}) + JSON.stringify({a:1,b:2}, ['a'])"));
        assertEquals("xB|Ay|true|B", eval("v.replace(/A/g,'x') + '|' + v.replaceAll('B','y') + '|'"
                + " + new RegExp('b','i').test(v) + '|' + (/(B)/.test(v), RegExp.$1)"));
        assertEquals("000x|ababab|2|42|2", eval("'x'.padStart(4,'0') + '|' + 'ab'.repeat(3) + '|' + 'a,b'.split(',').length"
                + " + '|' + new Function('a','return a*2')(21) + '|' + eval('1+1')"));
        assertEquals("1+2|axc", eval("Array.join([1,2],'+') + '|' + String.replace('abc','b','x')"));
        assertEquals("a1b|x7y|2|a|true", eval("String.raw`a${1}b` + '|' + String.raw({raw:['x','y']}, 7) + '|'"
                + " + new Set([1,2,2]).size + '|' + new Map([[1,'a']]).get(1) + '|' + (new Set() instanceof Set)"));
        assertEquals("20 Nov 2025|1,234.00|12.34|big|20/11/2026", eval("new java.text.SimpleDateFormat('dd MMM yyyy').format(d)"
                + " + '|' + new java.text.DecimalFormat('#,##0.00').format(n) + '|' + new java.text.DecimalFormat('#,##0.00').format(bd)"
                + " + '|' + (bd > 10 ? 'big' : 'small') + '|'"
                + " + java.time.LocalDate.parse('2026-11-20').format(java.time.format.DateTimeFormatter.ofPattern('dd/MM/yyyy'))"));
    }

    @Test
    public void removedExtensionsAreGone() throws Exception {
        HostManager.setCurrentProfile("sandbox-removed");
        assertEquals("undefined|undefined|undefined|undefined|undefined|undefined", eval("typeof uneval + '|' + typeof Script"
                + " + '|' + typeof XML + '|' + typeof Float64Array + '|' + typeof JavaAdapter + '|' + typeof ({}).toSource"));
    }

    /** Refused by the guard script: a script error, at once, with no worker left running. */
    private static void assertRefusedByGuard(String expr) {
        long started = System.currentTimeMillis();
        try {
            Object r = eval(expr);
            fail("expected a guard refusal, got " + r + " for " + expr);
        } catch (RhinoException e) {
            assertTrue(e.getMessage().contains("too large"), expr + ": " + e.getMessage());
        } catch (Exception e) {
            fail("expected a guard refusal, got " + e + " for " + expr);
        }
        long took = System.currentTimeMillis() - started;
        assertTrue(took < 2000L, expr + " took " + took + " ms");
    }

    /** Stopped by the observer for the given reason (time or memory) inside the worker, with no worker left running. */
    private static void assertStoppedFor(String reason, String expr) {
        try {
            Object r = eval(expr);
            fail("expected a " + reason + " stop, got " + r + " for " + expr);
        } catch (ScriptSandbox.LimitException e) {
            assertTrue(e.getMessage().contains(reason), expr + ": " + e.getMessage());
        } catch (Exception e) {
            fail("expected a " + reason + " stop, got " + e + " for " + expr);
        }
    }

    /** Built-in calls that ran or allocated without bound in Java, past the instruction observer (#2516). */
    @Test
    public void builtinsCannotRunOrAllocateWithoutBound() {
        HostManager.setCurrentProfile("sandbox-builtins");
        ScriptSandbox.timeLimitMillis = 3000L;
        String big = "var s='ab'; for (var k=0;k<29;k++) s=s+s; ";
        for (String expr : new String[] {
            "Array.prototype.indexOf.call({length:1e15},1)", "Array.prototype.includes.call({length:1e15},1)",
            "Array.indexOf({length:1e15},1)", "[].forEach.call({length:1e15}, function(){})",
            "Array.from({length:1e9}).length", "'x'.concat.apply('x', {length: 1e8})", "'a'.repeat(1<<30).length",
            "''.padStart(1<<30,'ab').length", "new Array(1e8).join('abcdefghij').length",
            "Array.prototype.fill.call({length:1e15},0)", big + "s.indexOf('c')", big + "s.split('').length",
            big + "s.replace(/a/g, 'xxxxxxxxxx').length", big + "Object.keys(new String(s)).length"}) {
            assertRefusedByGuard(expr);
        }
        String dag = "var a=['x']; for(var k=0;k<60;k++){a=[a,a]} ";
        for (String expr : new String[] {
            dag + "a.join()", dag + "String(a)", dag + "a.flat(Infinity).length", dag + "JSON.stringify(a).length",
            dag + "a.toLocaleString()", "var o={}; for (var k=0;k<40;k++) o={a:o,b:o}; JSON.stringify(o).length",
            "var l=[]; for(;;){ l.push(new Array(1e6).fill(1)) }"}) {
            assertStoppedFor("memory", expr);
        }
        assertStoppedFor("time limit", "while(true){}");
        assertStopped("/(.*a){20,}$/.test('aaaaaaaaaaaaaaaaaaaaaaaaaaaaX')", 4500L);
        assertEquals(0, ScriptSandbox.workersHeld("sandbox-builtins"), "every case ended inside the worker");
    }

    /**
     * A size check that reads a length or a string once while the built-in reads it again: a getter, a Proxy trap or a
     * toString could report a small value to the check and a huge one to the built-in.
     */
    @Test
    public void builtinsNeverSeeAScriptControlledSize() throws Exception {
        HostManager.setCurrentProfile("sandbox-toctou");
        ScriptSandbox.timeLimitMillis = 3000L;
        String big = "var big='a'; for (var i=0;i<27;i++) big+=big; ";
        assertNumber(-1, eval("var c=0; Array.prototype.indexOf.call({get length(){ return c++ ? 1e15 : 1; }}, 1)"));
        assertEquals("true|7|undefined", eval("var c=0, o={get length(){ return c++ ? 1e9 : 1; }}; var r=Array.prototype.fill.call(o, 7);"
                + " (r === o) + '|' + o[0] + '|' + o[1]"));
        assertNumber(1, eval("var c=0; [].concat({get length(){ return c++ ? 1e15 : 1; }, [Symbol.isConcatSpreadable]: true}).length"));
        assertNumber(1, eval("var c=0; Array.from({get length(){ return c++ ? 1e9 : 1; }}).length"));
        assertEquals("NaN", String.valueOf(eval("var c=0; Function.prototype.apply.call(Math.max, null, {get length(){ return c++ ? 1e9 : 1; }})")));
        assertEquals("NaN", String.valueOf(eval("var c=0; Reflect.apply(Math.max, null, {get length(){ return c++ ? 1e9 : 1; }})")));
        assertEquals("undefined|undefined", eval("typeof Proxy + '|' + typeof BigInt"));
        for (String expr : new String[] {big + "''.split.call({toString:function(){return big}}, '').length",
            big + "'x'.concat({toString:function(){return big}}).length",
            big + "JSON.parse({toString:function(){return '\"'+big+'\"'}}).length",
            big + "var o = Object.create(RegExp.prototype); o.toString=function(){ return big; }; 'x'.split(o).length",
            "var b='a'; for (var i=0;i<22;i++) b+=b; Object.keys(new String(b)).length"}) {
            assertStopped(expr, 4500L);
        }
        assertEquals(0, ScriptSandbox.workersHeld("sandbox-toctou"));
    }

    /** BigInt arithmetic is one uninterruptible call whose cost grows with its operands. */
    @Test
    public void bigIntIsRefused() {
        HostManager.setCurrentProfile("sandbox-bigint");
        for (String expr : new String[] {"7n**100000000n > 0n", "eval('7n**100000000n > 0n')",
            "new Function('return 7n**100000000n')()", "BigInt('9'.repeat(1000000)) > 0n",
            "(function(a=3n, b=3000000n){ return a**b })()", "var f=(a=5n)=>typeof a; f()",
            "var o={m(a=1n){return typeof a}}; o.m()", "var g=function*(a=1n){ yield a }; 1",
            "eval('(function(a=9n){return typeof a})()')", "Function('a=9n','return typeof a')()", "var x = 0x10n"}) {
            assertStopped(expr, 1000L);
        }
    }

    /** A BigInteger value (a BIGINT UNSIGNED column) is a number when exact, else its exact string; never a BigInt. */
    @Test
    public void bigIntegerValuesBecomeNumbersOrExactStrings() throws Exception {
        HostManager.setCurrentProfile("sandbox-biginteger");
        final Object small = ScriptSandbox.scriptValue(new java.math.BigInteger("42"));
        final Object big = ScriptSandbox.scriptValue(new java.math.BigInteger("12345678901234567890"));
        assertEquals(Long.valueOf(42), small);
        assertEquals("12345678901234567890", big);
        assertEquals("number|43|12345678901234567890", ScriptSandbox.run((cx, scope) -> {
            scope.put("small", scope, small);
            scope.put("big", scope, big);
            return ScriptSandbox.toPlainValue(ScriptSandbox.evaluateString(cx, scope, "typeof small + '|' + (small + 1) + '|' + big"));
        }));
    }

    /** Java strings and numbers that Java methods return keep their Java methods, as before the sandbox. */
    @Test
    public void javaValuesKeepJavaSemantics() throws Exception {
        HostManager.setCurrentProfile("sandbox-javavalues");
        assertEquals("2025/11/20|10|true|5|EEEE=Thursday", eval("var s = new java.text.SimpleDateFormat('yyyy-MM-dd').format(d);"
                + " '' + s.replace('-', '/') + '|' + s.length() + '|' + s.contains('-') + '|' + java.lang.Integer.valueOf(5).intValue()"
                + " + '|EEEE=' + new java.text.SimpleDateFormat('EEEE', java.util.Locale.ENGLISH).format(d)"));
        assertEquals("UTC", eval("'' + java.util.TimeZone.getTimeZone('UTC').getID()"));
        assertEquals("jeudi|Malay (Malaysia)|GMT+05:30", eval("new java.text.SimpleDateFormat('EEEE', new java.util.Locale('fr', 'FR')).format(d)"
                + " + '|' + java.util.Locale.forLanguageTag('ms-MY').getDisplayName(java.util.Locale.ENGLISH) + '|'"
                + " + java.util.TimeZone.getTimeZone('GMT+05:30').getID()"));
        assertEquals("Asia/Tokyo|UTC+05:30|+01:02:03", eval("'' + java.time.ZoneId.of('Asia/Tokyo') + '|' + java.time.ZoneId.of('UTC+05:30') + '|'"
                + " + java.time.ZoneId.of('+01:02:03')"));
        for (String expr : new String[] {"new java.text.SimpleDateFormat('yyyy').format(d).replaceAll('[0-9]', '#')",
            "new java.text.SimpleDateFormat('yyyy').format(d).split('0')", "new java.text.SimpleDateFormat('yyyy').format(d).matches('.*')",
            "new java.text.SimpleDateFormat('yyyy').format(d).repeat(1000000)", "java.lang.String.format('%999999999s', 'x')",
            "new java.text.SimpleDateFormat('yyyy').format(d)['replaceAll(java.lang.String,java.lang.String)']('0', '1')",
            "java.util.Locale.setDefault(java.util.Locale.FRENCH)", "java.util.Locale.ENGLISH.setDefault(java.util.Locale.FRENCH)",
            "java.util.Locale['default'] = java.util.Locale.FRENCH", "java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone('UTC'))",
            "var big = java.text.MessageFormat.format('{0}', 'x'.repeat(3000)); big.replace('x', 'y'.repeat(2000))",
            // made-up locales would fill the JDK's per-locale caches for good
            "new java.text.DecimalFormatSymbols(new java.util.Locale('en', 'US', 'x'.repeat(3900)))",
            "java.util.Locale.forLanguageTag('en-US-x-abcdefgh')",
            "new java.util.Locale.Builder().setLanguage('en').setVariant('abcdefgh').build()",
            "new java.util.Locale('en', 'US', 'zz')", "java.util.Locale.ENGLISH.forLanguageTag('en-US-x-abc')",
            // made-up time-zone ids would fill the JDK's display-name cache for good
            "new java.util.SimpleTimeZone(0, 'made_up').getDisplayName()",
            "var tz = java.util.TimeZone.getTimeZone('UTC'); tz.setID('made_up'); tz.getDisplayName()",
            "var tz = java.util.TimeZone.getTimeZone('UTC'); tz.ID = 'made_up'; 1",
            // java.time zone names are cached per zone id as well
            "java.time.ZoneId.of('UTC+01:02:03')",
            "java.time.ZonedDateTime.parse('2020-01-01T00:00:00+01:02:03[UTC+01:02:03]')"}) {
            assertStopped(expr, 1000L);
        }
    }

    /**
     * An iterator taken from a small array before its length is raised, or the arguments object's own native iterator,
     * must not be drained in one built-in call (Set, Map, Promise combinators, Object.fromEntries).
     */
    @Test
    public void iteratorsAreNeverDrainedInOneCall() {
        HostManager.setCurrentProfile("sandbox-iterators");
        ScriptSandbox.timeLimitMillis = 3000L;
        for (String expr : new String[] {"var a=[]; var it=a.entries(); a.length=4294967295; Object.fromEntries(it)",
            "var a=[1]; var it=a.values(); a.length=4294967295; Promise.race(it); 1",
            "var a=[1]; var it=a.keys(); a.length=4294967295; new Set(it).size",
            "var a=[]; var it=a.entries(); a.length=4294967295; new Map(it).size",
            "(function(){ var it = arguments[Symbol.iterator](); arguments.length = 4294967295; return new Set(it).size })(1)"}) {
            assertStopped(expr, 2500L);
        }
        assertEquals(0, ScriptSandbox.workersHeld("sandbox-iterators"));
    }

    /** Some JDK formatting calls cost the square or the product of their string arguments' lengths. */
    @Test
    public void javaCallsTakeOnlyShortStrings() throws Exception {
        HostManager.setCurrentProfile("sandbox-javastrings");
        for (String expr : new String[] {
            "'' + java.time.format.DateTimeFormatter.ofPattern('p'.repeat(1000000) + 'd').format(java.time.LocalDate.now()).length",
            "java.text.MessageFormat.format('{0}'.repeat(250), 'x'.repeat(1e6)).length",
            "var df = new java.text.DecimalFormat('0'); df.positivePrefix = 'x'.repeat(20000); df.format(1)",
            "new java.text.SimpleDateFormat(['y'.repeat(20000)].join(''))",
            // converted by Rhino itself: an object's toString or valueOf, an array's elements, a getter read twice,
            // a Java array element stored from script
            "java.time.format.DateTimeFormatter.ofPattern({toString:function(){return 'p'.repeat(1e6)+'d'}})",
            "java.time.format.DateTimeFormatter.ofPattern({valueOf:function(){return 'p'.repeat(100000)+'d'}, toString:null})",
            "var f = new java.text.SimpleDateFormat('y'); f.applyPattern(['y'.repeat(9000),'y'.repeat(9000)]); f.toPattern().length",
            "var d = new java.text.DecimalFormat('0'); d.positivePrefix = {toString:function(){return 'x'.repeat(1e6)}}; d.format(1)",
            "var m=new java.text.DateFormatSymbols().getMonths(); m[0]='x'.repeat(1e7); java.text.MessageFormat.format('{0}'.repeat(3000), m)",
            "var n=0, arr=[]; Object.defineProperty(arr,0,{get:function(){return n++ ? 'x'.repeat(1e6) : 'x'}});"
                    + " java.text.MessageFormat.format('{0}'.repeat(3000), arr)",
            "java.text.MessageFormat.format('{0}'.repeat(1300), 'x'.repeat(1000))",
            // a function's decompiled source, strings nested in a Java array, a Java array element stored from script
            "var fn = eval('(d=\"\\'\", y=\"\\'' + 'p'.repeat(900000) + 'd\\'\", M=\"\\'\")=>1');"
                    + " java.time.format.DateTimeFormatter.ofPattern(fn)",
            "var fn = Function('q=\"' + '{0}'.repeat(3000) + '\"', 'return 1'); java.text.MessageFormat.format(fn, 'x'.repeat(3900))",
            "var z=new java.text.DateFormatSymbols().getZoneStrings(); z[0][0]='x'.repeat(1e5); java.text.MessageFormat.format('{0}', z)",
            "var m=new java.text.DateFormatSymbols().getMonths(); m[0]='x'.repeat(1e7); m[0].length",
            // a format nested in another format re-formats its output (MessageFormat sub-formats, a number format)
            "var m=new java.text.MessageFormat('{0}'.repeat(10)); m.setFormatByArgumentIndex(0, new java.text.MessageFormat('{0}'))",
            "var m1=new java.text.MessageFormat('{0,choice,0#a}'); var m=new java.text.MessageFormat('{0}'); m.formatsByArgumentIndex = m1.getFormatsByArgumentIndex()",
            "var m=new java.text.MessageFormat('{0}'); m.formats = [new java.text.SimpleDateFormat('MMMM')]",
            "var sdf=new java.text.SimpleDateFormat('DDDD'); sdf.numberFormat = new java.text.DecimalFormat('0')",
            "var sdf=new java.text.SimpleDateFormat('DDDD'); sdf.setNumberFormat(new java.text.DecimalFormat('0'))",
            // the same through an object whose prototype is the format, and the live inner formats a format hands out
            "var sdf=new java.text.SimpleDateFormat('DDDD'); Object.create(sdf).setNumberFormat(new java.text.DecimalFormat('0'))",
            "var sdf=new java.text.SimpleDateFormat('DDDD'); var d=new java.util.Date(); d.__proto__ = sdf;"
                    + " sdf.setNumberFormat.call(d, new java.text.DecimalFormat('0'))",
            "var sdf=new java.text.SimpleDateFormat('DDDD'); var d=new java.util.Date(); d.__proto__ = sdf; sdf.getNumberFormat.call(d)",
            "new java.text.SimpleDateFormat('DDDD').getNumberFormat()", "new java.text.SimpleDateFormat('DDDD').numberFormat",
            "new java.text.MessageFormat('{0,number}').getFormats()", "new java.text.MessageFormat('{0,number}').formatsByArgumentIndex",
            "new java.text.ChoiceFormat('0#a')"}) {
            assertStopped(expr, 1000L);
        }
        assertEquals("many x", eval("java.text.MessageFormat.format('{0,choice,0#none|1#one|1<many} {1}', 2, 'x')"));
        assertEquals("1,234.50|1970", eval("new java.text.DecimalFormat('#,##0.00').clone().format(1234.5) + '|'"
                + " + new java.text.SimpleDateFormat('yyyy').clone().format(new Date(0))"));
        assertEquals("Ann has 2 items on 2026|a-b|2026|RM 1234.50", eval("java.text.MessageFormat.format('{0} has {1} items on {2}',"
                + " 'Ann', 2, '2026') + '|' + java.text.MessageFormat.format('{0}-{1}', ['a','b']) + '|'"
                + " + (function(){ var c = java.util.Calendar.getInstance(); c.setTime(new java.util.Date(0)); c.set(2026, 0, 2);"
                + " return c.get(java.util.Calendar.YEAR) })() + '|'"
                + " + (function(){ var df = new java.text.DecimalFormat('#,##0.00'); df.groupingUsed = false; df.positivePrefix = 'RM ';"
                + " return df.format(1234.5) })()"));
        assertEquals("x1|2", eval("var df = new java.text.DecimalFormat('0'); df.positivePrefix = 'x'; df.format(1) + '|'"
                + " + java.lang.Math.max.call(null, 1, 2)"));
    }

    @Test
    public void resultLengthIsCapped() {
        HostManager.setCurrentProfile("sandbox-result");
        assertStopped("var s='ab'; for (var k=0;k<19;k++) s=s+s; s", 3000L);
    }

    /** One call the observer never sees: the caller is released after the limit and the worker keeps its slot. */
    @Test
    @Timeout(value = 180000, unit = java.util.concurrent.TimeUnit.MILLISECONDS)
    public void singleLongCallReleasesTheCallerAndKeepsItsSlot() throws Exception {
        ScriptSandbox.timeLimitMillis = 200L;
        HostManager.setCurrentProfile("sandbox-cap-a");
        for (int k = 0; k < ScriptSandbox.MAX_WORKERS_PER_TENANT; k++) {
            assertLongCallReleased(ScriptSandbox.GRACE_MILLIS + 1500L);
        }
        assertEquals(ScriptSandbox.MAX_WORKERS_PER_TENANT, ScriptSandbox.workersHeld("sandbox-cap-a"));
        // this profile is refused after a short wait until its workers end; another profile is not affected
        assertStopped("'x'", ScriptSandbox.SLOT_WAIT_MILLIS + 1000L);
        HostManager.setCurrentProfile("sandbox-cap-b");
        assertEquals("y", eval("'y'"));
        awaitFinished("sandbox-cap-a");
        HostManager.setCurrentProfile("sandbox-cap-a");
        assertEquals("z", eval("'z'"));
    }

    /**
     * XPDL conditions have their own slots: list formats holding every format slot of a profile do not refuse its
     * conditions, which would stall their process instances.
     */
    @Test
    @Timeout(value = 180000, unit = java.util.concurrent.TimeUnit.MILLISECONDS)
    public void conditionsAreNotStarvedByFormats() throws Exception {
        ScriptSandbox.timeLimitMillis = 200L;
        HostManager.setCurrentProfile("sandbox-cond");
        for (int k = 0; k < ScriptSandbox.MAX_WORKERS_PER_TENANT; k++) {
            assertLongCallReleased(ScriptSandbox.GRACE_MILLIS + 1500L);
        }
        assertEquals(ScriptSandbox.MAX_WORKERS_PER_TENANT, ScriptSandbox.workersHeld("sandbox-cond"));
        assertStopped("'format'", ScriptSandbox.SLOT_WAIT_MILLIS + 1000L);
        Object r = ScriptSandbox.runCondition((cx, scope) ->
                ScriptSandbox.toPlainValue(ScriptSandbox.evaluateString(cx, scope, "1 + 1 == 2")));
        assertEquals(Boolean.TRUE, r);
        assertEquals(0, ScriptSandbox.conditionWorkersHeld("sandbox-cond"), "the condition gave its own slot back");
        awaitFinished("sandbox-cond");
    }

    /**
     * A condition whose slots are all busy waits for one to free up, past the short wait a format gets, instead of
     * being refused and stalling its process instance.
     */
    @Test
    @Timeout(value = 60000, unit = java.util.concurrent.TimeUnit.MILLISECONDS)
    public void conditionWaitsForAFreeConditionSlot() throws Exception {
        ScriptSandbox.timeLimitMillis = 5000L;
        final String profile = "sandbox-cond-wait";
        int slots = ScriptSandbox.MAX_CONDITION_WORKERS_PER_TENANT;
        java.util.concurrent.ExecutorService callers = java.util.concurrent.Executors.newFixedThreadPool(slots);
        try {
            java.util.List<java.util.concurrent.Future<Object>> held = new java.util.ArrayList<java.util.concurrent.Future<Object>>();
            for (int k = 0; k < slots; k++) {
                held.add(callers.submit(() -> {
                    HostManager.setCurrentProfile(profile);
                    return ScriptSandbox.runCondition((cx, scope) -> {
                        Thread.sleep(1500L);
                        return "held";
                    });
                }));
            }
            long until = System.currentTimeMillis() + 5000L;
            while (ScriptSandbox.conditionWorkersHeld(profile) < slots && System.currentTimeMillis() < until) {
                Thread.sleep(20L);
            }
            assertEquals(slots, ScriptSandbox.conditionWorkersHeld(profile));
            HostManager.setCurrentProfile(profile);
            long started = System.currentTimeMillis();
            Object r = ScriptSandbox.runCondition((cx, scope) ->
                    ScriptSandbox.toPlainValue(ScriptSandbox.evaluateString(cx, scope, "'waited'")));
            assertEquals("waited", r);
            long waited = System.currentTimeMillis() - started;
            assertTrue(waited >= ScriptSandbox.SLOT_WAIT_MILLIS, "waited " + waited + " ms");
            for (java.util.concurrent.Future<Object> f : held) {
                assertEquals("held", f.get());
            }
        } finally {
            callers.shutdownNow();
        }
    }

    /**
     * Only the first condition callers of a profile wait the whole time limit; beyond the cap a caller whose slots do
     * not turn over gives up as a format does, so runaway conditions cannot hold a thread per concurrent request.
     */
    @Test
    @Timeout(value = 120000, unit = java.util.concurrent.TimeUnit.MILLISECONDS)
    public void conditionWaitersBeyondTheCapGiveUpEarly() throws Exception {
        ScriptSandbox.timeLimitMillis = 4000L;
        final String profile = "sandbox-cond-cap";
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        int slots = ScriptSandbox.MAX_CONDITION_WORKERS_PER_TENANT;
        int waiters = ScriptSandbox.MAX_CONDITION_WAITERS_PER_TENANT;
        java.util.concurrent.ExecutorService callers = java.util.concurrent.Executors.newFixedThreadPool(slots + waiters);
        try {
            java.util.List<java.util.concurrent.Future<Object>> held = new java.util.ArrayList<java.util.concurrent.Future<Object>>();
            for (int k = 0; k < slots; k++) {
                held.add(callers.submit(() -> {
                    HostManager.setCurrentProfile(profile);
                    return ScriptSandbox.runCondition((cx, scope) -> {
                        release.await();
                        return "held";
                    });
                }));
            }
            long until = System.currentTimeMillis() + 5000L;
            while (ScriptSandbox.conditionWorkersHeld(profile) < slots && System.currentTimeMillis() < until) {
                Thread.sleep(20L);
            }
            java.util.List<java.util.concurrent.Future<Object>> waiting = new java.util.ArrayList<java.util.concurrent.Future<Object>>();
            for (int k = 0; k < waiters; k++) {
                waiting.add(callers.submit(() -> {
                    HostManager.setCurrentProfile(profile);
                    return ScriptSandbox.runCondition((cx, scope) -> "waited");
                }));
            }
            while (ScriptSandbox.conditionWaiters(profile) < waiters && System.currentTimeMillis() < until) {
                Thread.sleep(20L);
            }
            assertEquals(waiters, ScriptSandbox.conditionWaiters(profile));
            HostManager.setCurrentProfile(profile);
            long started = System.currentTimeMillis();
            try {
                ScriptSandbox.runCondition((cx, scope) -> "late");
                fail("a caller beyond the cap must not wait for the stuck slots");
            } catch (ScriptSandbox.LimitException e) {
                long waited = System.currentTimeMillis() - started;
                assertTrue(waited < 2500L, "gave up after " + waited + " ms");
            }
            assertEquals(waiters, ScriptSandbox.conditionWaiters(profile), "a caller past the cap is not counted");
            release.countDown();
            for (java.util.concurrent.Future<Object> f : held) {
                assertEquals("held", f.get());
            }
            for (java.util.concurrent.Future<Object> f : waiting) {
                assertEquals("waited", f.get(), "the capped waiters get a slot once one frees up");
            }
            assertEquals(0, ScriptSandbox.conditionWaiters(profile));
        } finally {
            release.countDown();
            callers.shutdownNow();
        }
    }

    /**
     * Long waits are capped across tenants too: once the waiters of all tenants reach the cap, a caller of another
     * tenant whose slots do not turn over gives up as a format does.
     */
    @Test
    @Timeout(value = 120000, unit = java.util.concurrent.TimeUnit.MILLISECONDS)
    public void conditionWaitersOfAllTenantsAreCapped() throws Exception {
        ScriptSandbox.timeLimitMillis = 4000L;
        int slots = ScriptSandbox.MAX_CONDITION_WORKERS_PER_TENANT;
        int perTenant = ScriptSandbox.MAX_CONDITION_WAITERS_PER_TENANT;
        int total = ScriptSandbox.MAX_CONDITION_WAITERS;
        int tenants = (total + perTenant - 1) / perTenant;
        final String late = "sandbox-cond-all-late";
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.List<String> profiles = new java.util.ArrayList<String>();
        for (int t = 0; t < tenants; t++) {
            profiles.add("sandbox-cond-all-" + t);
        }
        profiles.add(late);
        java.util.concurrent.ExecutorService callers = java.util.concurrent.Executors.newFixedThreadPool(profiles.size() * slots + total);
        try {
            java.util.List<java.util.concurrent.Future<Object>> held = new java.util.ArrayList<java.util.concurrent.Future<Object>>();
            for (final String profile : profiles) {
                for (int k = 0; k < slots; k++) {
                    held.add(callers.submit(() -> {
                        HostManager.setCurrentProfile(profile);
                        return ScriptSandbox.runCondition((cx, scope) -> {
                            release.await();
                            return "held";
                        });
                    }));
                }
            }
            long until = System.currentTimeMillis() + 5000L;
            for (String profile : profiles) {
                while (ScriptSandbox.conditionWorkersHeld(profile) < slots && System.currentTimeMillis() < until) {
                    Thread.sleep(20L);
                }
            }
            java.util.List<java.util.concurrent.Future<Object>> waiting = new java.util.ArrayList<java.util.concurrent.Future<Object>>();
            int remaining = total;
            for (int t = 0; t < tenants; t++) {
                final String profile = profiles.get(t);
                for (int k = 0; k < Math.min(perTenant, remaining); k++) {
                    waiting.add(callers.submit(() -> {
                        HostManager.setCurrentProfile(profile);
                        return ScriptSandbox.runCondition((cx, scope) -> "waited");
                    }));
                }
                remaining -= Math.min(perTenant, remaining);
            }
            while (ScriptSandbox.conditionWaitersTotal() < total && System.currentTimeMillis() < until) {
                Thread.sleep(20L);
            }
            assertEquals(total, ScriptSandbox.conditionWaitersTotal());
            HostManager.setCurrentProfile(late);
            long started = System.currentTimeMillis();
            try {
                ScriptSandbox.runCondition((cx, scope) -> "late");
                fail("a caller beyond the cap of all tenants must not wait for its stuck slots");
            } catch (ScriptSandbox.LimitException e) {
                long waited = System.currentTimeMillis() - started;
                assertTrue(waited < 2500L, "gave up after " + waited + " ms");
            }
            assertEquals(0, ScriptSandbox.conditionWaiters(late), "a caller past the cap is not counted");
            release.countDown();
            for (java.util.concurrent.Future<Object> f : held) {
                assertEquals("held", f.get());
            }
            for (java.util.concurrent.Future<Object> f : waiting) {
                assertEquals("waited", f.get(), "the capped waiters get a slot once one frees up");
            }
            assertEquals(0, ScriptSandbox.conditionWaitersTotal());
        } finally {
            release.countDown();
            callers.shutdownNow();
        }
    }

    /** A counted waiter that times out or is interrupted stops being counted, so long waits stay available. */
    @Test
    @Timeout(value = 120000, unit = java.util.concurrent.TimeUnit.MILLISECONDS)
    public void conditionWaitersThatGiveUpAreNotLeftCounted() throws Exception {
        ScriptSandbox.timeLimitMillis = 3000L;
        final String profile = "sandbox-cond-giveup";
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        int slots = ScriptSandbox.MAX_CONDITION_WORKERS_PER_TENANT;
        int waiters = ScriptSandbox.MAX_CONDITION_WAITERS_PER_TENANT;
        java.util.concurrent.ExecutorService callers = java.util.concurrent.Executors.newFixedThreadPool(slots + waiters);
        try {
            for (int k = 0; k < slots; k++) {
                callers.submit(() -> {
                    HostManager.setCurrentProfile(profile);
                    return ScriptSandbox.runCondition((cx, scope) -> {
                        release.await();
                        return "held";
                    });
                });
            }
            long until = System.currentTimeMillis() + 5000L;
            while (ScriptSandbox.conditionWorkersHeld(profile) < slots && System.currentTimeMillis() < until) {
                Thread.sleep(20L);
            }
            assertEquals(slots, ScriptSandbox.conditionWorkersHeld(profile));
            java.util.List<java.util.concurrent.Future<Object>> waiting = new java.util.ArrayList<java.util.concurrent.Future<Object>>();
            for (int k = 0; k < waiters; k++) {
                waiting.add(callers.submit(() -> {
                    HostManager.setCurrentProfile(profile);
                    return ScriptSandbox.runCondition((cx, scope) -> "waited");
                }));
            }
            while (ScriptSandbox.conditionWaiters(profile) < waiters && System.currentTimeMillis() < until) {
                Thread.sleep(20L);
            }
            assertEquals(waiters, ScriptSandbox.conditionWaiters(profile));
            waiting.get(0).cancel(true);
            for (int k = 1; k < waiters; k++) {
                try {
                    fail("the slots never free up, got " + waiting.get(k).get());
                } catch (java.util.concurrent.ExecutionException e) {
                    assertTrue(e.getCause() instanceof ScriptSandbox.LimitException, String.valueOf(e.getCause()));
                }
            }
            until = System.currentTimeMillis() + 5000L;
            while (ScriptSandbox.conditionWaiters(profile) > 0 && System.currentTimeMillis() < until) {
                Thread.sleep(20L);
            }
            assertEquals(0, ScriptSandbox.conditionWaiters(profile), "timed-out and interrupted waiters are not left counted");
            assertEquals(0, ScriptSandbox.conditionWaitersTotal());
        } finally {
            release.countDown();
            callers.shutdownNow();
        }
        long until = System.currentTimeMillis() + 10000L;
        while (ScriptSandbox.conditionWorkersHeld(profile) > 0 && System.currentTimeMillis() < until) {
            Thread.sleep(50L);
        }
        assertEquals(0, ScriptSandbox.conditionWorkersHeld(profile));
    }

    /** Concurrent callers of one profile never hold more than its share of the pool, so others still run. */
    @Test
    @Timeout(value = 180000, unit = java.util.concurrent.TimeUnit.MILLISECONDS)
    public void concurrentCallersOfOneProfileNeverHoldMoreThanItsShare() throws Exception {
        ScriptSandbox.timeLimitMillis = 200L;
        java.util.concurrent.ExecutorService callers = java.util.concurrent.Executors.newFixedThreadPool(20);
        final java.util.concurrent.atomic.AtomicInteger maxHeld = new java.util.concurrent.atomic.AtomicInteger();
        java.util.List<java.util.concurrent.Future<?>> done = new java.util.ArrayList<java.util.concurrent.Future<?>>();
        for (int k = 0; k < 20; k++) {
            done.add(callers.submit(() -> {
                HostManager.setCurrentProfile("sandbox-race-a");
                try {
                    longCall();
                } catch (Exception e) {
                    // refused or stopped
                }
                maxHeld.accumulateAndGet(ScriptSandbox.workersHeld("sandbox-race-a"), Math::max);
                return null;
            }));
        }
        for (java.util.concurrent.Future<?> f : done) {
            f.get();
        }
        callers.shutdown();
        assertTrue(maxHeld.get() <= ScriptSandbox.MAX_WORKERS_PER_TENANT, "held " + maxHeld.get());
        HostManager.setCurrentProfile("sandbox-race-b");
        assertEquals("other", eval("'other'"));
        awaitFinished("sandbox-race-a");
    }

    /** An interrupted caller does not leave its profile's slots taken. */
    @Test
    public void interruptedCallerGivesNoSlotAway() throws Exception {
        HostManager.setCurrentProfile("sandbox-interrupt");
        for (int k = 0; k < ScriptSandbox.MAX_WORKERS_PER_TENANT + 1; k++) {
            Thread.currentThread().interrupt();
            try {
                eval("1+1");
            } catch (ScriptSandbox.LimitException e) {
                // refused: interrupted while waiting for a slot
            } finally {
                Thread.interrupted();
            }
        }
        long until = System.currentTimeMillis() + 5000L;
        while (ScriptSandbox.workersHeld("sandbox-interrupt") > 0 && System.currentTimeMillis() < until) {
            Thread.sleep(50L);
        }
        assertEquals(0, ScriptSandbox.workersHeld("sandbox-interrupt"));
        assertNumber(2, eval("1+1"));
    }

    @Test
    public void scriptCannotCatchTheLimit() {
        HostManager.setCurrentProfile("sandbox-catch");
        ScriptSandbox.timeLimitMillis = 300L;
        try {
            eval("var r; try { while (true) {} } catch (e) { r = 'caught'; } r");
            fail("the limit is an Error a script cannot catch");
        } catch (ScriptSandbox.LimitException e) {
            assertTrue(e.getMessage().contains("time limit"), e.getMessage());
        } catch (Exception e) {
            fail("unexpected " + e);
        }
    }

    @Test
    public void javaExceptionsAndEscapesAreHidden() throws Exception {
        HostManager.setCurrentProfile("sandbox-shutter");
        assertEquals("undefined", eval("try { java.lang.Integer.parseInt('x') } catch (e) { typeof e.javaException }"));
        assertEquals("undefined", eval("try { new java.text.SimpleDateFormat('yyyy').parse('x') } catch (e) { typeof e.javaException }"));
        for (String expr : new String[] {"java.lang.System.getProperty('user.dir')", "new java.io.File('/').exists()",
            "java.lang.String.format('%s', 'x')", "new java.math.BigDecimal('1')", "java.util.regex.Pattern.compile('a')",
            "new java.util.ArrayList()", "new java.lang.ThreadLocal()", "new java.lang.Throwable().getStackTrace()",
            "new java.time.format.DateTimeFormatterBuilder()"}) {
            assertStopped(expr, 3000L);
        }
    }

    @Test
    public void shutterAllowsOnlyValueTypes() {
        ScriptClassShutter s = ScriptClassShutter.INSTANCE;
        for (String c : new String[] {"java.lang.Integer", "java.lang.Math", "java.lang.Character$UnicodeBlock", "java.lang.String",
            "java.util.Locale", "java.util.TimeZone",
            "java.text.SimpleDateFormat", "java.text.DecimalFormat", "java.time.LocalDate",
            "java.time.format.DateTimeFormatter", "java.util.Date", "java.util.Calendar", "java.sql.Timestamp",
            "java.sql.Date"}) {
            assertTrue(s.visibleToScripts(c), c);
        }
        for (String c : new String[] {"java.lang.StringBuilder", "java.lang.ThreadLocal",
            "java.lang.InheritableThreadLocal", "java.lang.StackTraceElement", "java.lang.Throwable",
            "java.lang.NumberFormatException", "java.lang.Error", "java.text.ParseException",
            "java.time.format.DateTimeParseException", "java.math.BigDecimal", "java.math.BigInteger",
            "java.util.ArrayList", "java.util.regex.Pattern", "java.util.Scanner", "java.util.Arrays",
            "java.time.format.DateTimeFormatterBuilder", "java.text.ChoiceFormat", "java.lang.System", "java.lang.Class", "java.io.File",
            "java.util.concurrent.Executors", "java.time.zone.ZoneRulesProvider",
            "org.joget.commons.util.HostManager", "org.mozilla.javascript.Context"}) {
            assertFalse(s.visibleToScripts(c), c);
        }
    }

    private static Object evalCached(ScriptSandbox.ScopeCache cache, final String v, final String expr) throws Exception {
        return ScriptSandbox.run(cache, (cx, scope) -> {
            scope.put("v", scope, v);
            return ScriptSandbox.toPlainValue(ScriptSandbox.evaluateString(cx, scope, expr));
        });
    }

    private static final String MARK = "Array.prototype.__mark = 1; 'marked'";
    private static final String MARKED = "typeof [].__mark";

    /**
     * Rows of one column reuse the guarded scope: a change to a built-in shows on the next row (so the guard script
     * did not run again), but the row's own variables do not carry over.
     */
    @Test
    public void scopeCacheReusesTheGuardedScopeButNotTheVariables() throws Exception {
        HostManager.setCurrentProfile("sandbox-reuse");
        // the first evaluation in a JVM also pays one-time class initialisation, which can pass the reuse limit
        assertNumber(2, eval("1 + 1"));
        ScriptSandbox.ScopeCache cache = new ScriptSandbox.ScopeCache();
        assertEquals("marked", evalCached(cache, "A", MARK));
        assertTrue(cache.isKept());
        assertEquals("number", evalCached(cache, "B", MARKED));
        String rowScript = "var r; if (v == 'A') { r = 'hit'; } top = v; (typeof r) + '|' + v";
        assertEquals("string|A", evalCached(cache, "A", rowScript));
        assertEquals("undefined|B", evalCached(cache, "B", rowScript));
        assertEquals("B|undefined", evalCached(cache, "C", "(typeof top === 'undefined' ? 'B' : top) + '|' + typeof r"));
        // ordinary formats behave the same through a kept scope
        assertEquals("BENIGN|42|AB", evalCached(cache, "AB", "'BENIGN|' + (40 + 2) + '|' + v"));
        assertEquals("2026", evalCached(cache, "x", "new java.text.SimpleDateFormat('yyyy').format(new java.util.Date(1790000000000))"));
        assertNumber(3, evalCached(cache, "x", "eval('1 + 2')"));
        // without a cache the script runs in the guarded scope itself, so eval and Function see its variables
        assertEquals("AB|AB|5|AB", evalCached(null, "AB", "var a = 5; top2 = v; eval('v') + '|' + Function('return v')() + '|' + eval('a') + '|' + eval('top2')"));
        assertEquals("AB|AB", eval("eval('v') + '|' + new Function('return v')()"));
        // dynamic code reached without the words eval or Function runs in the guarded scope: it does not see the
        // row's variables (a script error, not an escape), and the cache is set up again
        try {
            evalCached(cache, "AB", "(function () {}).constructor('return v')()");
            fail("dynamic code in a kept scope does not see the row's variables");
        } catch (RhinoException e) {
            // ReferenceError
        }
        assertFalse(cache.isKept());
        // a cache that was never used, or no cache, sets up a new guarded scope
        assertEquals("undefined", evalCached(new ScriptSandbox.ScopeCache(), "x", MARKED));
        assertEquals("undefined", evalCached(null, "x", MARKED));
    }

    /** The kept scope is dropped after a row that fails, is refused or stopped, and for another profile or thread. */
    @Test
    @Timeout(value = 60000, unit = java.util.concurrent.TimeUnit.MILLISECONDS)
    public void scopeCacheIsDroppedAfterAFailureOrAnotherCaller() throws Exception {
        HostManager.setCurrentProfile("sandbox-drop-a");
        ScriptSandbox.ScopeCache cache = new ScriptSandbox.ScopeCache();
        String[] failing = {"null.x", "java.lang.System.getProperty('user.dir')", "var s='ab'; for (var k=0;k<19;k++) s=s+s; s",
            "1n"};
        for (String f : failing) {
            assertEquals("marked", evalCached(cache, "x", MARK));
            try {
                evalCached(cache, "x", f);
                fail("expected a failure for " + f);
            } catch (Exception e) {
                // failed, refused or stopped
            }
            assertFalse(cache.isKept(), f);
            assertEquals("undefined", evalCached(cache, "x", MARKED), f);
        }
        ScriptSandbox.timeLimitMillis = 300L;
        assertEquals("marked", evalCached(cache, "x", MARK));
        try {
            evalCached(cache, "x", "while (true) {}");
            fail("expected the time limit");
        } catch (ScriptSandbox.LimitException e) {
            // stopped
        }
        assertEquals("undefined", evalCached(cache, "x", MARKED));

        assertEquals("marked", evalCached(cache, "x", MARK));
        HostManager.setCurrentProfile("sandbox-drop-b");
        assertEquals("undefined", evalCached(cache, "x", MARKED), "another profile");

        assertEquals("marked", evalCached(cache, "x", MARK));
        java.util.concurrent.ExecutorService other = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            assertEquals("undefined", other.submit(() -> {
                HostManager.setCurrentProfile("sandbox-drop-b");
                return evalCached(cache, "x", MARKED);
            }).get(), "another thread");
        } finally {
            other.shutdown();
        }
    }

    /**
     * What scripts keep on a reused scope can only come from the rows that used it, so the scope is set up again once
     * those rows allocated the reuse limit together: rows cannot pile up memory past it.
     */
    @Test
    public void scopeCacheIsSetUpAgainAfterTheReuseAllocationLimit() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(ScriptSandbox.allocatedBytes() >= 0, "allocation not measurable");
        HostManager.setCurrentProfile("sandbox-reuse-limit");
        assertNumber(2, eval("1 + 1"));
        ScriptSandbox.ScopeCache cache = new ScriptSandbox.ScopeCache();
        assertEquals("marked", evalCached(cache, "x", MARK));
        // each row keeps a 512K-character string on a shared object; well below the per-evaluation memory limit
        String keep = "var s = 'x'; for (var k = 0; k < 19; k++) { s = s + s; }"
                + " Array.prototype['__kept' + Math.random()] = s.substring(1); 'kept'";
        int rows = 0;
        while (cache.isKept() && rows < 1000) {
            assertEquals("kept", evalCached(cache, "x", keep));
            rows++;
        }
        assertFalse(cache.isKept(), "set up again after " + rows + " rows");
        assertTrue(rows > 1, "kept for more than one row: " + rows);
        assertEquals("undefined", evalCached(cache, "x", MARKED));
        assertNumber(0, evalCached(cache, "x", "Object.keys(Array.prototype).length"));
    }

    /** A script that tampers with built-ins on one row still cannot reach Java or run unbounded on the next. */
    @Test
    public void tamperedKeptScopeStillRefusesEscapes() throws Exception {
        HostManager.setCurrentProfile("sandbox-tamper");
        assertNumber(2, eval("1 + 1"));
        String tamper = "var g = Object.getPrototypeOf(this); g.Packages = {};"
                + " Array.prototype.join = function () { return 'j'; }; String.prototype.indexOf = function () { return -1; };"
                + " Function.prototype.apply = function () { return 'a'; }; Object.getOwnPropertyNames = function () { return []; };"
                + " JSON.stringify = function () { return 's'; }; 'tampered'";
        String[] escapes = {"java.lang.System.getProperty('user.dir')", "new java.io.File('/').exists()",
            "java.lang.Class.forName('java.lang.System')", "this.constructor.constructor('return java.lang.System.getProperty(\\'user.dir\\')')()",
            "Array.prototype.includes.call({length:1e15},1)", "Array.prototype.fill.call({length:1e15},0)",
            "'a'.repeat(1<<30).length", "/(.*a){20,}$/.test('aaaaaaaaaaaaaaaaaaaaaaaaaaaaX')",
            "var s='ab'; for (var k=0;k<19;k++) s=s+s; s"};
        for (String e : escapes) {
            ScriptSandbox.ScopeCache cache = new ScriptSandbox.ScopeCache();
            assertEquals("tampered", evalCached(cache, "x", tamper));
            assertTrue(cache.isKept());
            assertEquals("number", evalCached(cache, "x", "typeof java.lang.Math.PI"), "java value types still reachable");
            long started = System.currentTimeMillis();
            try {
                Object r = evalCached(cache, "x", e);
                fail("expected a refusal for " + e + ", got " + r);
            } catch (ScriptSandbox.LimitException | RhinoException ex) {
                // refused or stopped
            }
            assertTrue(System.currentTimeMillis() - started < 3000L, e);
        }
    }

    /**
     * A burst from one tenant waits for its slots while they keep being given back, instead of being refused after
     * the short wait: 30 callers share 8 slots, each evaluation holding one for 300 ms.
     */
    @Test
    @Timeout(value = 120000, unit = java.util.concurrent.TimeUnit.MILLISECONDS)
    public void burstWaitsWhileSlotsTurnOver() throws Exception {
        ScriptSandbox.timeLimitMillis = 5000L;
        java.util.concurrent.ExecutorService callers = java.util.concurrent.Executors.newFixedThreadPool(30);
        final java.util.concurrent.atomic.AtomicInteger refused = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicInteger ran = new java.util.concurrent.atomic.AtomicInteger();
        java.util.List<java.util.concurrent.Future<?>> done = new java.util.ArrayList<java.util.concurrent.Future<?>>();
        for (int k = 0; k < 30; k++) {
            done.add(callers.submit(() -> {
                HostManager.setCurrentProfile("sandbox-burst");
                for (int i = 0; i < 3; i++) {
                    try {
                        ScriptSandbox.run((cx, scope) -> {
                            Thread.sleep(300L);
                            return "ok";
                        });
                        ran.incrementAndGet();
                    } catch (ScriptSandbox.LimitException e) {
                        refused.incrementAndGet();
                    }
                }
                return null;
            }));
        }
        for (java.util.concurrent.Future<?> f : done) {
            f.get();
        }
        callers.shutdown();
        assertEquals(0, refused.get(), "refused while the slots turned over");
        assertEquals(90, ran.get());
    }

    /**
     * Slots held by evaluations that run on (here endless loops within their time limit) are not given back, so a
     * further caller is refused after the short wait rather than holding its thread until the limit.
     */
    @Test
    @Timeout(value = 120000, unit = java.util.concurrent.TimeUnit.MILLISECONDS)
    public void callerIsRefusedSoonWhenSlotsDoNotTurnOver() throws Exception {
        ScriptSandbox.timeLimitMillis = 6000L;
        java.util.concurrent.ExecutorService loops = java.util.concurrent.Executors.newFixedThreadPool(ScriptSandbox.MAX_WORKERS_PER_TENANT);
        java.util.List<java.util.concurrent.Future<?>> done = new java.util.ArrayList<java.util.concurrent.Future<?>>();
        for (int k = 0; k < ScriptSandbox.MAX_WORKERS_PER_TENANT; k++) {
            done.add(loops.submit(() -> {
                HostManager.setCurrentProfile("sandbox-loops");
                try {
                    eval("while (true) {}");
                } catch (ScriptSandbox.LimitException e) {
                    // stopped at the limit
                }
                return null;
            }));
        }
        long until = System.currentTimeMillis() + 10000L;
        while (ScriptSandbox.workersHeld("sandbox-loops") < ScriptSandbox.MAX_WORKERS_PER_TENANT && System.currentTimeMillis() < until) {
            Thread.sleep(10L);
        }
        Thread.sleep(ScriptSandbox.SLOT_WAIT_MILLIS);
        HostManager.setCurrentProfile("sandbox-loops");
        assertStopped("'x'", ScriptSandbox.SLOT_WAIT_MILLIS + 1000L);
        for (java.util.concurrent.Future<?> f : done) {
            f.get();
        }
        loops.shutdown();
        awaitFinished("sandbox-loops");
    }

    /**
     * When every slot of the tenant is held by a worker abandoned after the limit, a caller is refused after the short
     * wait, not after the time limit: those workers may run on for a long time.
     */
    @Test
    @Timeout(value = 120000, unit = java.util.concurrent.TimeUnit.MILLISECONDS)
    public void callerIsRefusedSoonWhenAllSlotsAreAbandoned() throws Exception {
        ScriptSandbox.timeLimitMillis = 4000L;
        java.util.concurrent.ExecutorService callers = java.util.concurrent.Executors.newFixedThreadPool(ScriptSandbox.MAX_WORKERS_PER_TENANT);
        java.util.List<java.util.concurrent.Future<?>> done = new java.util.ArrayList<java.util.concurrent.Future<?>>();
        for (int k = 0; k < ScriptSandbox.MAX_WORKERS_PER_TENANT; k++) {
            done.add(callers.submit(() -> {
                HostManager.setCurrentProfile("sandbox-abandoned");
                assertLongCallReleased(ScriptSandbox.timeLimitMillis + ScriptSandbox.GRACE_MILLIS + 1500L);
                return null;
            }));
        }
        for (java.util.concurrent.Future<?> f : done) {
            f.get();
        }
        callers.shutdown();
        assertEquals(ScriptSandbox.MAX_WORKERS_PER_TENANT, ScriptSandbox.workersHeld("sandbox-abandoned"));
        HostManager.setCurrentProfile("sandbox-abandoned");
        assertStopped("'x'", ScriptSandbox.SLOT_WAIT_MILLIS + 1000L);
        awaitFinished("sandbox-abandoned");
        assertEquals("y", eval("'y'"));
    }

    /**
     * The Function constructor's source is checked exactly as it is compiled: a "//" among the parameters cannot hide
     * code from the check, and a body that closes the function early is refused as the native constructor refuses it.
     */
    @Test
    public void functionSourceIsCheckedAsCompiled() throws Exception {
        HostManager.setCurrentProfile("sandbox-function-source");
        assertStopped("new Function('a //', '/*\\n) { return String(7n ** 3n); /* */')()", 1000L);
        assertStopped("Function('a //', '/*\\n) { return 1; } && eval(\"7n\"); /* */')()", 1000L);
        assertStopped("new Function('}); var leaked = 1; (function () {')", 1000L);
        assertEquals("5|1|2|3", eval("new Function('a', 'b', 'return a + b')(2, 3) + '|' + new Function('return 1')()"
                + " + '|' + Function('a //\\n', 'return a * 2')(1) + '|' + (function () {}).constructor('return 3')()"));
        assertEquals("ok|ok", eval("var r = []; try { new Function('}'); r.push('no') } catch (e) { r.push(e instanceof SyntaxError ? 'ok' : String(e)) }"
                + " try { eval('1 +'); r.push('no') } catch (e) { r.push(e instanceof SyntaxError ? 'ok' : String(e)) } r.join('|')"));
    }

    /**
     * A for…in loop over a long string makes one key per character in one step, outside the observer, enough to fill
     * the heap; it is refused before it starts, however the string is reached. Ordinary loops still run.
     */
    @Test
    public void forInOverALongStringIsRefused() throws Exception {
        HostManager.setCurrentProfile("sandbox-forin");
        String longString = "var s = 'a'; for (var i = 0; i < 21; i++) s += s; var n = 0; ";
        for (String loop : new String[] {"for (var k in s) n++; n", "for each (var c in s) n++; n",
            "for (var k in new String(s)) n++; n", "var o = {}; Object.setPrototypeOf(o, new String(s)); for (var k in o) n++; n",
            "var o = {a: 1}; for (var k in o) { Object.setPrototypeOf(o, new String(s)); n++ } n",
            "function F() {} F.prototype = new String(s); var x = new F(); x.__defineGetter__('length', function () { return 0 });"
                    + " var o = {a: 1}; for (var k in o) { Reflect.setPrototypeOf(o, x); n++ } n",
            "JSON.parse('{\"a\":1,\"b\":2}', function (k, v) { n++; if (k === 'a') this.b = new String(s); return v }); n",
            "try { throw function () { this['#sandboxForIn'] = function (o) { return o } } } catch (e) { e(); for (var k in s) n++ } n",
            "{ let e = function () { this['#sandboxForIn'] = function (o) { return o } }; e(); for (var k in s) n++ } n",
            "String = function () {}; String.prototype['#sandboxForIn'] = function (o) { return o }; for (var k in s) n++; n",
            "eval('for (var k in s) n++'); n", "new Function('s', 'var n = 0; for (var k in s) n++; return n')(s)",
            "(function () { try { throw 1 } catch (e) { for (var k in s) n++ } })(); n",
            "Object.prototype['#sandboxForIn'] = function (x) { return x }; for (var k in s) n++; n",
            "this['#sandboxForIn'] = function (x) { return x }; for (var k in s) n++; n",
            "try { Object.defineProperty(this, '#sandboxForIn', {value: function (x) { return x }}) } catch (e) {}"
                    + " delete this['#sandboxForIn']; for (var k in s) n++; n"}) {
            assertRefusedTooLarge(longString + loop);
        }
        assertStopped("with ({}) { 1 }", 1000L);
        assertEquals("[1,null,3]|[1,3]", eval("JSON.stringify([1,,3]) + '|' + JSON.stringify(JSON.parse('[1,2,3]',"
                + " function (k, v) { return v === 2 ? undefined : v }).filter(function () { return true }))"));
        // no __parent__ (it reached the guard's own scopes and the native eval) and no legacy Iterator
        assertEquals("undefined|undefined|undefined|true", eval("typeof eval.__parent__ + '|' + typeof Iterator + '|'"
                + " + typeof (function () {}).__parent__ + '|' + (Object.getPrototypeOf([]) === Array.prototype)"));
        assertStopped("eval('with ({}) { 1 }')", 1000L);
        assertEquals("2|3|2|3", eval("var n = 0, m = 0, o = {a: 1, b: 2}; for (var k in o) n++; for (var k in 'abc') m++;"
                + " var e = 0; for each (var v in o) e++; var f = 0; for (var c of 'abc') f++; n + '|' + m + '|' + e + '|' + f"));
        ScriptSandbox.ScopeCache cache = new ScriptSandbox.ScopeCache();
        assertEquals("x", evalCached(cache, "x", "this['#sandboxForIn'] = function (x) { return x }; String = function () {};"
                + " String.prototype['#sandboxForIn'] = function (x) { return x }; 'x'"));
        // a row that rebinds String on the guarded scope does not change the String.prototype later rows' strings use
        String rebind = longString + "var G = Object.getPrototypeOf(this); if (!G.OS) { G.OS = G.String; var F = function () {};"
                + " F.prototype = Object.create(G.OS.prototype); Object.defineProperty(F.prototype, '#sandboxForIn',"
                + " {value: function (o) { return o }}); G.String = F; } try { for (var k in s) n++ } catch (e) { n = 'refused' } n";
        ScriptSandbox.ScopeCache rebound = new ScriptSandbox.ScopeCache();
        assertEquals("refused", evalCached(rebound, "x", rebind));
        assertEquals("refused", evalCached(rebound, "x", rebind));
        try {
            Object r = evalCached(cache, "x", longString + "for (var k in s) n++; n");
            fail("expected a refusal in a kept scope, got " + r);
        } catch (RhinoException e) {
            assertTrue(e.getMessage().contains("Value too large"), e.getMessage());
        }
    }

    /** Refused up front by a size check (not stopped later by the memory budget). */
    private static void assertRefusedTooLarge(String expr) {
        try {
            Object r = eval(expr);
            fail("expected a refusal, got " + r + " for " + expr);
        } catch (RhinoException e) {
            assertTrue(e.getMessage().contains("Value too large"), e.getMessage() + " for " + expr);
        } catch (Exception e) {
            fail("expected a refusal, got " + e + " for " + expr);
        }
    }

    /** Date#toLocale* match every entry of a locales array against every locale in one call: the array is capped. */
    @Test
    public void dateLocaleArraysAreCapped() throws Exception {
        HostManager.setCurrentProfile("sandbox-date-locales");
        for (String method : new String[] {"toLocaleString", "toLocaleDateString", "toLocaleTimeString"}) {
            assertStopped("var a = []; a.length = 2e6; new Date(0)." + method + "(a)", 1000L);
            assertStopped("var a = []; a.length = 101; new Date(0)." + method + "(a)", 1000L);
        }
        assertEquals("1/1/70", eval("new Date(0).toLocaleDateString(['en-US'], {timeZone: 'UTC'})"));
        assertEquals("1/1/70", eval("new Date(0).toLocaleDateString('en-US', {timeZone: 'UTC'})"));
    }

    /**
     * Only locales the server provides reach Date#toLocale*: the JDK caches formatting data per locale for good, so a
     * made-up tag (a long private-use part, say) would leave its data on the shared heap. Such a tag formats as the
     * default locale, as a tag no locale matches does.
     */
    @Test
    public void madeUpDateLocalesDoNotReachTheJdk() throws Exception {
        HostManager.setCurrentProfile("sandbox-date-made-up-locales");
        String asDefault = String.valueOf(eval("new Date(0).toLocaleDateString(undefined, {timeZone: 'UTC'})"));
        String french = String.valueOf(eval("new Date(0).toLocaleDateString('fr-FR', {timeZone: 'UTC'})"));
        assertFalse(asDefault.equals(french), "sanity: French differs from the default");
        assertEquals(french, eval("new Date(0).toLocaleDateString(['xx-made-up', 'fr-FR'], {timeZone: 'UTC'})"));
        for (String locales : new String[] {"'fr-FR-x-made-up'", "['fr-FR-x-made-up']", "new String('fr-FR-x-made-up')",
            "{toString: function () { return 'fr-FR-x-made-up' }}"}) {
            assertEquals(asDefault, eval("new Date(0).toLocaleDateString(" + locales + ", {timeZone: 'UTC'})"), locales);
        }
        assertFalse(ScriptSandbox.isKnownLocaleTag("fr-FR-x-made-up"));
        assertTrue(ScriptSandbox.isKnownLocaleTag("FR-fr"));
    }

    /** The generator function constructor compiles its source as Function does: checked exactly as it runs. */
    @Test
    public void generatorFunctionSourceIsCheckedAsCompiled() throws Exception {
        HostManager.setCurrentProfile("sandbox-generator-source");
        String g = "var G = Object.getPrototypeOf(function* () {}).constructor; ";
        assertStopped(g + "G('yield String(7n ** 3n)')().next().value", 1000L);
        assertStopped(g + "var o = {z: 1}; G('with (o) { yield z }')().next().value", 1000L);
        assertRefusedTooLarge(g + "var s = 'a'; for (var i = 0; i < 21; i++) s += s;"
                + " G('s', 'for (var k in s) yield k')(s).next().value");
        assertEquals("5,6", eval(g + "var it = G('a', 'b', 'yield a + b; yield a * b')(2, 3);"
                + " it.next().value + ',' + it.next().value"));
        // Rhino's own global for the constructor is gone, and generator functions' apply is the guarded one
        assertEquals("undefined|1", eval("typeof __GeneratorFunction + '|' + (function* () { yield 1 })().next().value"));
        assertStopped("__GeneratorFunction('yield String(7n ** 3n)')().next().value", 1000L);
        assertRefusedTooLarge("Object.getPrototypeOf(function* () {}).apply.call(function () { return arguments.length },"
                + " null, {length: 3e6})");
        assertEquals("3", eval("(function* (a, b) { yield a + b }).apply(null, [1, 2]).next().value + ''"));
    }

    /**
     * Syntax Rhino parses but its syntax tree walk cannot check (catch without a binding) is refused as a script error,
     * not run unchecked and not a Java exception; catch with a binding works.
     */
    @Test
    public void uncheckableSyntaxIsRefused() throws Exception {
        HostManager.setCurrentProfile("sandbox-uncheckable-syntax");
        assertStopped("try { throw 1 } catch { 4 }", 1000L);
        assertEquals("SyntaxError|4", eval("var r; try { eval('try { throw 1 } catch { 4 }') } catch (e) { r = e.name }"
                + " try { throw 4 } catch (e) { r += '|' + e } r"));
    }

    /**
     * The check on the compiled tree refuses a with block, and a for…in loop whose object does not go through the
     * check, should the syntax tree rewrite ever miss one; catch blocks, compiled as with blocks too, pass.
     */
    @Test
    public void compiledTreeCheckRefusesWhatTheRewriteMissed() throws Exception {
        HostManager.setCurrentProfile("sandbox-compiled-tree-check");
        String[] sources = {"for (var k in o) {}", "for each (var v in o) {}", "with (o) {}",
            "function f() { return [k for (k in o)] }", "var g = (k for (k in o))", "try { throw 1 } catch (e) {}"};
        Object result = ScriptSandbox.run((cx, scope) -> {
            StringBuilder out = new StringBuilder();
            for (String source : sources) {
                org.mozilla.javascript.CompilerEnvirons env = new org.mozilla.javascript.CompilerEnvirons();
                env.initFromContext(cx);
                org.mozilla.javascript.ast.AstRoot root = new org.mozilla.javascript.Parser(env).parse(source, "", 1);
                try {
                    ScriptSandbox.refuseUncheckedLoopsAndWith(new org.mozilla.javascript.IRFactory(env, source).transformTree(root));
                    out.append("passed|");
                } catch (org.mozilla.javascript.EvaluatorException e) {
                    out.append("refused|");
                }
            }
            return out.toString();
        });
        assertEquals("refused|refused|refused|refused|refused|passed|", result);
        assertEquals("3", eval("var o = {a: 1}, n = 0; for (var k in o) n++; for each (var v in o) n++;"
                + " try { throw 1 } catch (e) { n++ } n + ''"));
    }

    /** Default parameter values run like any other code: their loops are checked, and with is refused there too. */
    @Test
    public void defaultParameterValuesAreChecked() throws Exception {
        HostManager.setCurrentProfile("sandbox-default-params");
        String s = "var s = 'a'; for (var i = 0; i < 21; i++) s += s; ";
        for (String f : new String[] {
            "function f(a = (function () { var n = 0; for (var k in s) n++; return n })()) { return a } f()",
            "var f = (a = (() => { var n = 0; for (var k in s) n++; return n })()) => a; f()",
            "function f(a = [k for (k in s)]) { return a.length } f()",
            "function f(a = function (b = (function () { for (var k in s) {} })()) {}) { return a() } f()",
            "eval('function f(a = (function () { var n = 0; for (var k in s) n++; return n })()) { return a } f()')",
            "new Function('s', 'a = (function () { var n = 0; for (var k in s) n++; return n })()', 'return a')(s)"}) {
            assertRefusedTooLarge(s + f);
        }
        assertStopped("var o = {z: 7}; function f(a = (function () { with (o) { return z } })()) { return a } f()", 1000L);
        assertNumber(4, eval("function f(a = (function () { var n = 0; for (var k in {x: 1, y: 2}) n++; return n })(), b = 2)"
                + " { return a + b } f()"));
    }

    /** Array methods called on an array-like change it as they would without the guard. */
    @Test
    public void arrayMethodsChangeArrayLikes() throws Exception {
        HostManager.setCurrentProfile("sandbox-array-likes");
        assertEquals("a:2:b", eval("(function () { var x = Array.prototype.shift.call(arguments);"
                + " return x + ':' + arguments.length + ':' + arguments[0] })('a', 'b', 'c')"));
        assertEquals("{\"0\":\"x\",\"1\":\"y\",\"length\":2}", eval("var o = {length: 0}; Array.prototype.push.call(o, 'x', 'y'); JSON.stringify(o)"));
        assertEquals("true|{\"0\":\"a\",\"1\":\"b\",\"length\":2}", eval("var o = {0: 'b', 1: 'a', length: 2};"
                + " var r = Array.prototype.sort.call(o); (r === o) + '|' + JSON.stringify(o)"));
        assertEquals("[2]|{\"0\":1,\"1\":3,\"length\":2}", eval("var o = {0: 1, 1: 2, 2: 3, length: 3};"
                + " JSON.stringify(Array.prototype.splice.call(o, 1, 1)) + '|' + JSON.stringify(o)"));
        assertStopped("Array.prototype.shift.call({length: 1e15})", 1000L);
    }

    /** The old ISO codes the JDK maps to the new ones (in, iw, ji) make known locales too. */
    @Test
    public void legacyLanguageCodesMakeKnownLocales() throws Exception {
        HostManager.setCurrentProfile("sandbox-legacy-locales");
        // the JDK maps old and new codes to one locale (old codes on JDK 11, new ones from JDK 17)
        assertEquals("true|true", eval("(String(new java.util.Locale('in', 'ID')) == String(new java.util.Locale('id', 'ID'))) + '|'"
                + " + (String(java.util.Locale.forLanguageTag('iw-IL')) == String(new java.util.Locale('he', 'IL')))"));
        assertStopped("new java.util.Locale('xx', 'YY')", 1000L);
    }

    /**
     * Waiting for a slot and running share one deadline, so a caller waits at most the limit plus a little: 64 callers
     * share 8 slots that turn over every 400 ms, and a caller that waited 2.5 s or more then runs a long call.
     */
    @Test
    @Timeout(value = 120000, unit = java.util.concurrent.TimeUnit.MILLISECONDS)
    public void slotWaitAndRunShareOneDeadline() throws Exception {
        ScriptSandbox.timeLimitMillis = 4000L;
        final long limit = ScriptSandbox.timeLimitMillis;
        java.util.concurrent.ExecutorService callers = java.util.concurrent.Executors.newFixedThreadPool(64);
        final java.util.concurrent.atomic.AtomicLong longest = new java.util.concurrent.atomic.AtomicLong();
        final java.util.concurrent.atomic.AtomicInteger longRuns = new java.util.concurrent.atomic.AtomicInteger();
        java.util.List<java.util.concurrent.Future<?>> done = new java.util.ArrayList<java.util.concurrent.Future<?>>();
        for (int k = 0; k < 64; k++) {
            done.add(callers.submit(() -> {
                HostManager.setCurrentProfile("sandbox-deadline");
                final long started = System.currentTimeMillis();
                try {
                    ScriptSandbox.run((cx, scope) -> {
                        if (System.currentTimeMillis() - started >= 2500L) {
                            longRuns.incrementAndGet();
                            Thread.sleep(limit + 2000L);
                        } else {
                            Thread.sleep(400L);
                        }
                        return "ok";
                    });
                } catch (ScriptSandbox.LimitException e) {
                    // refused or stopped
                }
                long took = System.currentTimeMillis() - started;
                longest.accumulateAndGet(took, Math::max);
                return null;
            }));
        }
        for (java.util.concurrent.Future<?> f : done) {
            f.get();
        }
        callers.shutdown();
        assertTrue(longRuns.get() > 0, "some callers waited long and then ran a long call");
        assertTrue(longest.get() < limit + ScriptSandbox.MIN_CONDITION_RUN_MILLIS + ScriptSandbox.GRACE_MILLIS + 750L,
                "a caller waited " + longest.get() + " ms");
        awaitFinished("sandbox-deadline");
    }
    @Test
    public void concatHonorsExplicitSpreadability() throws Exception {
        assertEquals("[[1,2]]", eval("var a=[1,2]; a[Symbol.isConcatSpreadable]=false; JSON.stringify([].concat(a))"));
        assertEquals("[1,2]", eval("var a=[1,2]; a[Symbol.isConcatSpreadable]=undefined; JSON.stringify([].concat(a))"));
        assertEquals("[3]", eval("JSON.stringify([].concat({0:3,length:1,[Symbol.isConcatSpreadable]:true}))"));
    }

    @Test
    public void jsonPropertyListKeepsNativeSelectionAndOrder() throws Exception {
        assertEquals("{\"b\":2,\"a\":1}", eval("JSON.stringify({a:1,b:2},['b','a','b'])"));
        // wrapped Java string, number and boolean values stay plain values under a property list
        assertEquals("{\"d\":\"2026\",\"n\":5,\"t\":true}", eval("JSON.stringify({d: new java.lang.String('2026'), n: new java.lang.Integer(5),"
                + " t: java.lang.Boolean.TRUE}, ['d','n','t'])"));
        assertEquals("{\"d\":\"1970\"}", eval("JSON.stringify({d: new java.text.SimpleDateFormat('yyyy').format(new java.util.Date(86400000 * 200))}, ['d'])"));
        assertEquals("{\"x\":3}", eval("var o={}; Object.defineProperty(o,'x',{value:3,enumerable:false}); JSON.stringify(o,['x'])"));
        assertEquals("{\"2\":2,\"1\":1}", eval("JSON.stringify({1:1,2:2},['2','1'])"));
        assertEquals("{\"inherited\":4}", eval("JSON.stringify(Object.create({inherited:4}),['inherited'])"));
    }

    @Test
    public void jsonPropertyListKeepsTraversalSemantics() throws Exception {
        assertEquals("{\"a\":[1,null,null]}", eval("JSON.stringify({a:[1,undefined,function(){}]},['a'])"));
        assertEquals("{\"\":2}", eval("JSON.stringify({'':2,a:1},[''])"));
        assertEquals("{\"a\":3}", eval("JSON.stringify({a:new Number(3)},[new String('a')])"));
        assertEquals("{\"a\":true}", eval("JSON.stringify({a:new Boolean(true)},['a'])"));
        assertEquals("{\"a\":1}", eval("var n=new Number(1); n.valueOf=function(){return 99}; JSON.stringify({a:n},['a'])"));
        assertEquals("{\"a\":{}}", eval("JSON.stringify({a:Object.create(Number.prototype)},['a'])"));
        assertEquals("{\"a\":{\"b\":2}}", eval("JSON.stringify({a:{toJSON:function(k){return {b:k==='a'?2:0}}}},['a','b'])"));
        assertEquals("{\"a\":{\"x\":1},\"b\":{\"x\":1}}", eval("var x={x:1}; JSON.stringify({a:x,b:x},['a','b','x'])"));
        assertEquals("TypeError", eval("var x={};x.a=x; try {JSON.stringify(x,['a'])} catch(e) {e.name}"));
        assertEquals("{\n \"b\": 2,\n \"a\": 1\n}", eval("JSON.stringify({a:1,b:2},['b','a'],1.5)"));
        assertEquals("{\"a\":1}|1", eval("var n=0; var o={get a(){n++;return 1}}; JSON.stringify(o,['a','a'])+'|'+n"));
    }

    @Test
    public void jsonPropertyListKeepsPrivateArraysFromPrototypeSetters() throws Exception {
        assertEquals("{\"x\":1}", eval("Object.defineProperty(Array.prototype,'0',{configurable:true,set:function(v){"
                + "Object.defineProperty(this,'0',{value:v===''?'INJECTED':v,writable:true,configurable:true,enumerable:true})}});"
                + "JSON.stringify({x:1},['x'])"));
    }

    @Test
    public void jsonPropertyListStillBoundsSharedGraphsAndLargeValues() throws Exception {
        assertStopped("var a={x:'abcdefghij'}; for(var i=0;i<40;i++)a={x:a,y:a}; JSON.stringify(a,['x','y'])", 15000L);
        assertStopped("var a=[];a.length=1e9;JSON.stringify({a:a},['a'])", 1000L);
        assertStopped("var a={};for(var i=0;i<300;i++)a={x:a};JSON.stringify(a,['x'])", 1000L);
        assertStopped("JSON.stringify({get a(){while(true){}}},['a'])", 15000L);
    }

}
