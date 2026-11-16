package org.joget.commons.spring.web;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public class ParameterizedPathMatcherTest {

    /** The shared request matcher cannot be reconfigured (a plugin reaches it through the handler mapping bean). */
    @Test
    public void testSharedMatcherIsFixed() {
        ParameterizedPathMatcher matcher = new ParameterizedPathMatcher();
        for (Runnable change : new Runnable[] {() -> matcher.setCaseSensitive(false), () -> matcher.setPathSeparator("."),
                () -> matcher.setTrimTokens(true), () -> matcher.setCachePatterns(true)}) {
            try {
                change.run();
                Assertions.fail("the shared matcher must refuse reconfiguration");
            } catch (UnsupportedOperationException expected) {
                // fixed
            }
        }
        Assertions.assertTrue(matcher.match("/web/userview/**", "/web/userview/app/home"));
    }

    /** Each match gets its own parameter map: one request (or a plugin it runs) changing it cannot affect the next. */
    @Test
    public void testNamedParametersAreNotShared() {
        ParameterizedPathMatcher matcher = new ParameterizedPathMatcher();
        String pattern = "/json/plugin/(*:pluginName)/service";
        java.util.Map<String, String> first = matcher.namedParameters(pattern, "/json/plugin/a.B/service");
        Assertions.assertEquals("a.B", first.get("pluginName"));
        first.put("pluginName", "x.Y");
        first.put("injected", "1");
        java.util.Map<String, String> second = matcher.namedParameters(pattern, "/json/plugin/a.B/service");
        Assertions.assertEquals("a.B", second.get("pluginName"));
        Assertions.assertNull(second.get("injected"));
        Assertions.assertNotSame(first, second);
    }
}
