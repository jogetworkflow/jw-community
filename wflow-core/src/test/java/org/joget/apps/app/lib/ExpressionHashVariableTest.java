package org.joget.apps.app.lib;

import org.junit.Test;
import static org.junit.Assert.*;

public class ExpressionHashVariableTest {

    @Test
    public void testMathematicalOperators() {
        ExpressionHashVariable ehv = new ExpressionHashVariable();
        assertEquals("2", ehv.processHashVariable("1 + 1"));
        assertEquals("20", ehv.processHashVariable("10 * 2"));
        assertEquals("5", ehv.processHashVariable("10 / 2"));
        assertEquals("1", ehv.processHashVariable("10 % 3"));
    }

    @Test
    public void testLogicalOperators() {
        ExpressionHashVariable ehv = new ExpressionHashVariable();
        assertEquals("false", ehv.processHashVariable("true and false"));
        assertEquals("true", ehv.processHashVariable("true or false"));
        assertEquals("false", ehv.processHashVariable("!true"));
    }

    @Test
    public void testRelationalOperators() {
        ExpressionHashVariable ehv = new ExpressionHashVariable();
        assertEquals("true", ehv.processHashVariable("1 < 2"));
        assertEquals("true", ehv.processHashVariable("10 == 10"));
        assertEquals("false", ehv.processHashVariable("10 != 10"));
        assertEquals("true", ehv.processHashVariable("5 >= 5"));
    }

    @Test
    public void testTernaryOperator() {
        ExpressionHashVariable ehv = new ExpressionHashVariable();
        assertEquals("yes", ehv.processHashVariable("true ? 'yes' : 'no'"));
        assertEquals("no", ehv.processHashVariable("false ? 'yes' : 'no'"));
    }

    @Test
    public void testStringMethods() {
        ExpressionHashVariable ehv = new ExpressionHashVariable();
        // Test simple property
        assertEquals("5", ehv.processHashVariable("'hello'.length"));

        // Test method invocation
        assertEquals("HELLO", ehv.processHashVariable("'hello'.toUpperCase()"));
        assertEquals("ell", ehv.processHashVariable("'hello'.substring(1, 4)"));
        assertEquals("true", ehv.processHashVariable("'hello'.contains('ell')"));
    }

    @Test
    public void testIsParsedFunction() {
        ExpressionHashVariable ehv = new ExpressionHashVariable();
        // Assuming test inputs for isParsed logic.
        // The implementation checks if input starts/ends with # or { }
        assertEquals("true", ehv.processHashVariable("#isParsed('normalString')"));
        assertEquals("false", ehv.processHashVariable("#isParsed('#hashvar#')"));
    }

    @Test
    public void testMathFunctions() {
        ExpressionHashVariable ehv = new ExpressionHashVariable();
        // Syntax requires $ for functions as per code regex replacement
        String result = ehv.processHashVariable("$max(10, 20)");
        // SpEL might return 20.0 (double) or 20 (int) depending on Method match order.
        // Accepting both.
        assertTrue("Expected 20 or 20.0 but got " + result, "20".equals(result) || "20.0".equals(result));
        assertEquals("100.0", ehv.processHashVariable("$pow(10, 2)"));
    }

    @Test
    public void testRceAttempts() {
        ExpressionHashVariable ehv = new ExpressionHashVariable();

        // 1. T(...) access
        assertNull("T(Runtime) should be blocked", ehv.processHashVariable("T(java.lang.Runtime).getRuntime()"));

        // 2. new Object access
        assertNull("new Object should be blocked", ehv.processHashVariable("new java.lang.String('test')"));

        // 3. getClass() access
        assertNull("getClass() should be blocked", ehv.processHashVariable("\"\".getClass().getName()"));
        assertNull("RCE via getClass() should be blocked",
                ehv.processHashVariable("\"\".getClass().forName('java.lang.Runtime')"));
    }

    @Test
    public void testSecurityHardening() {
        ExpressionHashVariable ehv = new ExpressionHashVariable();

        // 1. Bean Access
        assertNull("Bean access should be blocked", ehv.processHashVariable("@someBean"));

        // 2. Constructor Access (redundant with NoTypeLocator but verifying)
        assertNull("Constructor access should be blocked", ehv.processHashVariable("new java.lang.String('test')"));

        // 3. getClassLoader Access
        assertNull("classLoader property access should be blocked", ehv.processHashVariable("''.class.classLoader"));
        assertNull("getClassLoader() method access should be blocked",
                ehv.processHashVariable("''.getClass().getClassLoader()"));
    }

    @Test
    public void testClassAndStaticMethodAccessIsBlockedByEverySpelling() {
        ExpressionHashVariable ehv = new ExpressionHashVariable();
        String[] payloads = {
            "(1).TYPE.forName('java.lang.System').getProperty('java.version')",   // static field TYPE on a boxed primitive
            "''.getClass.forName('java.lang.System').getProperty('os.name')",       // getClass as a property
            "(1).TYPE.forName('java.lang.Runtime').getName()",
            "$max.getDeclaringClass().forName('java.lang.System')",                // Method of a registered function
            "#max.getDeclaringClass()",
            "'x'.getClass()",
            "(1).getInteger('java.version')",                                     // static method called on an instance
            "true.getBoolean('java.version')",
            "'x'.format('%s', 1)",
            "'x'.getBytes()",
            "{1}.getClass()",
            "#max",                                                               // a Method as the result
        };
        for (String payload : payloads) {
            assertNull("must be refused: " + payload, ehv.processHashVariable(payload));
        }
    }

    @Test
    public void testEvaluationIsBounded() {
        ExpressionHashVariable ehv = new ExpressionHashVariable();
        long start = System.nanoTime();
        // selection over a large collection, and a string built past the limit
        assertNull(ehv.processHashVariable("'x'.repeat(12000000).toCharArray().?[true].length"));
        assertNull(ehv.processHashVariable("'x'.repeat(20000).toCharArray().?[true].length"));
        assertNull(ehv.processHashVariable("'xx'.repeat(2000000)"));
        assertNull(ehv.processHashVariable("'x'.repeat(1000).replace('x', 'yyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyyy').repeat(100)"));
        // nesting an iteration in an iteration, and assigning a variable to iterate inside the expression
        assertNull(ehv.processHashVariable("'abc'.toCharArray().?['abc'.toCharArray().?[true].length > 0]"));
        assertNull(ehv.processHashVariable("#a = 'abc'.toCharArray()"));
        // chained projections that double the value each time: 2^40 elements from a one-element list
        StringBuilder doubling = new StringBuilder("{1}");
        for (int i = 0; i < 40; i++) {
            doubling.append(".![{#this,#this}]");
        }
        assertNull(ehv.processHashVariable(doubling.toString()));
        assertNull(ehv.processHashVariable("{1}.![{#this,#this}].![{#this,#this}].![{#this,#this}].![{#this,#this}].length"));
        // many large strings kept at once, and an array built by a constructor
        StringBuilder big = new StringBuilder("{");
        for (int i = 0; i < 50; i++) {
            big.append(i == 0 ? "" : ",").append("'x'.repeat(100000)");
        }
        assertNull(ehv.processHashVariable(big + "}.size()"));
        assertNull(ehv.processHashVariable("new long[262143].length"));
        // expression too long, or nested too deeply
        StringBuilder tooLong = new StringBuilder("1");
        StringBuilder open = new StringBuilder();
        StringBuilder close = new StringBuilder();
        for (int i = 0; i < 20000; i++) {
            tooLong.append(" + 1");
        }
        for (int i = 0; i < 5000; i++) {
            open.append('(');
            close.append(')');
        }
        assertNull(ehv.processHashVariable(tooLong.toString()));
        assertNull(ehv.processHashVariable(open + "1" + close));
        long millis = (System.nanoTime() - start) / 1000000;
        assertTrue("each refusal must be quick, took " + millis + " ms", millis < 5000);
    }

    @Test
    public void testPowerOnBigNumbersIsRefused() throws Exception {
        org.springframework.expression.OperatorOverloader overloader = new ExpressionHashVariable.NoBigNumberPower();
        assertTrue(overloader.overridesOperation(org.springframework.expression.Operation.POWER,
                java.math.BigInteger.valueOf(7), 20000000));
        assertFalse(overloader.overridesOperation(org.springframework.expression.Operation.POWER, 7, 2));
        assertFalse(overloader.overridesOperation(org.springframework.expression.Operation.ADD, java.math.BigInteger.ONE, 1));
        try {
            overloader.operate(org.springframework.expression.Operation.POWER, java.math.BigInteger.valueOf(7), 20000000);
            fail("the power operator must be refused on big numbers");
        } catch (org.springframework.expression.EvaluationException expected) {
            // refused
        }
        assertEquals("49", new ExpressionHashVariable().processHashVariable("(7)^2").replace(".0", ""));
    }

    @Test
    public void testOrdinaryExpressionsStillWork() {
        ExpressionHashVariable ehv = new ExpressionHashVariable();
        assertEquals("3", ehv.processHashVariable("{1,2,3}.size()"));
        assertEquals("2", ehv.processHashVariable("{1,2,3}[1]"));
        assertEquals("3", ehv.processHashVariable("{1,2,3}.size"));
        assertEquals("a", ehv.processHashVariable("{'k':'a'}['k']"));
        assertEquals("2", ehv.processHashVariable("{1,2,3}.?[#this > 1].size()"));
        assertEquals("xxx", ehv.processHashVariable("'x'.repeat(3)"));
        assertEquals("b-b", ehv.processHashVariable("'a-a'.replace('a', 'b')"));
        assertEquals("true", ehv.processHashVariable("'Abc'.toLowerCase().equals('abc')"));
        assertEquals("3", ehv.processHashVariable("'abc'.toCharArray().length"));
        assertEquals("yes", ehv.processHashVariable("'abc'.length() > 2 ? 'yes' : 'no'"));
        assertEquals("2", ehv.processHashVariable("(2.7).intValue()"));
        assertEquals("", ehv.processHashVariable("null"));
        assertEquals("b", ehv.processHashVariable("'a,b,c'.split(',')[1]"));
        assertEquals("3", ehv.processHashVariable("'a,b,c'.split(',').length"));
        assertEquals("a-b", ehv.processHashVariable("'a b'.replaceAll(' ', '-')"));
        assertEquals("true", ehv.processHashVariable("'abc123'.matches('[a-z]+[0-9]+')"));
    }

    @Test
    public void testRegularExpressionsCannotRunAway() {
        ExpressionHashVariable ehv = new ExpressionHashVariable();
        long start = System.nanoTime();
        // a pattern with nested repeats on a short value, through the guarded matcher
        assertEquals("false", ehv.processHashVariable("'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa!'.matches('(a+)+$')"));
        // split / replace with a real pattern are refused (no time limit on them)
        assertNull(ehv.processHashVariable("'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa!'.split('(a+)+$')"));
        assertNull(ehv.processHashVariable("'aaaa'.replaceAll('(a+)+$', 'b')"));
        long millis = (System.nanoTime() - start) / 1000000;
        assertTrue("each refusal must be quick, took " + millis + " ms", millis < 5000);
    }

    @Test
    public void testQuotedRepeatCountIsCheckedLikeANumber() {
        ExpressionHashVariable ehv = new ExpressionHashVariable();
        assertNull(ehv.processHashVariable("'x'.repeat('100000000')"));
        assertNull(ehv.processHashVariable("'x'.repeat(' 100000000 ')"));
        assertNull(ehv.processHashVariable("'x'.repeat('0x7FFFFFFF')"));
        assertNull(ehv.processHashVariable("'x'.repeat({100000000})"));
        assertNull(ehv.processHashVariable("''.repeat('99999999999')"));
        assertEquals("xxx", ehv.processHashVariable("'x'.repeat('3')"));
        assertEquals("xxx", ehv.processHashVariable("'x'.repeat('0x3')"));
        assertEquals("xxx", ehv.processHashVariable("'x'.repeat('0003')"));
        assertEquals("xxx", ehv.processHashVariable("'x'.repeat(' 3 ')"));
    }

    @Test
    public void testMatchesOperatorIsRefused() {
        ExpressionHashVariable ehv = new ExpressionHashVariable();
        long start = System.nanoTime();
        assertNull(ehv.processHashVariable("'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa!' matches '(a+)+$'"));
        assertNull(ehv.processHashVariable("'abc' matches 'a.c'"));
        assertNull(ehv.processHashVariable("{'a'}.?[#this matches 'a']"));
        assertTrue((System.nanoTime() - start) / 1000000 < 2000);
        assertEquals("true", ehv.processHashVariable("'abc'.matches('a.c')"));
    }
}
