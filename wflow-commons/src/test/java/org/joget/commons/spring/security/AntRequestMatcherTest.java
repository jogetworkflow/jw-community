package org.joget.commons.spring.security;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.util.AntPathMatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the behaviour {@link AntRequestMatcher} inherits from Spring Security's removed
 * {@code AntPathRequestMatcher}.
 *
 * <p>These rules gate ROLE_ANONYMOUS access in applicationContext.xml, so a matcher that
 * matches too little silently drops anonymous access to embedded forms and downloads, and one
 * that matches too much grants it across every app endpoint. The negative cases below are the
 * ones that would catch the latter.
 */
class AntRequestMatcherTest {

    private static HttpServletRequest get(String servletPath) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", servletPath);
        request.setServletPath(servletPath);
        return request;
    }

    /**
     * The eight patterns that had to move to request-matcher-ref because PathPattern rejects
     * "**" outside the start or end of a pattern. Joget app URLs are
     * /app/{appId}/{optional version}/..., which is what the "**" spans here.
     */
    @ParameterizedTest(name = "[{index}] {0} vs {1} -> {2}")
    @CsvSource({
        // pattern, url, expected
        "/web/app/**/form/embed,                     /web/app/myapp/1/form/embed,                   true",
        "/web/app/**/form/embed,                     /web/app/myapp/form/embed,                     true",
        "/web/app/**/form/embed,                     /web/app/myapp/1/form/submit,                   false",
        "/web/app/**/form/embed,                     /web/app/myapp/1/form/embed/extra,             false",
        "/web/app/**/datalist/embed,                 /web/app/myapp/1/datalist/embed,               true",
        "/web/app/**/datalist/embed,                 /web/app/myapp/1/datalist/view,                false",
        "/web/json/app/**/form/options,              /web/json/app/myapp/1/form/options,            true",
        "/web/json/app/**/form/options,              /web/json/app/myapp/1/form/optionsX,           false",
        "/web/app/**/resources/**,                   /web/app/myapp/1/resources/img/a.png,          true",
        "/web/app/**/resources/**,                   /web/app/myapp/1/resources,                    true",
        "/web/app/**/resources/**,                   /web/app/myapp/1/userview/home,                false",
        "/web/client/app/**/form/download/**,        /web/client/app/a/1/form/download/f/1/x.pdf,   true",
        "/web/client/app/**/form/download/**,        /web/client/app/a/1/form/upload/x,             false",
        "/web/client/app/**/**/form/download/**,     /web/client/app/a/b/form/download/f/1/x.pdf,   true",
        "/web/json/plugin/**/service,                /web/json/plugin/org.x.Y/service,              true",
        "/web/json/plugin/**/service,                /web/json/plugin/list,                         false",
        "/web/json/plugin/**/service,                /web/console/app/import/submit,                false",
        "/web/json/app/**/plugin/**/service,         /web/json/app/a/1/plugin/org.x.Y/service,      true",
    })
    void matchesProductionPatterns(String pattern, String url, boolean expected) {
        assertEquals(expected, new AntRequestMatcher(pattern.trim()).matches(get(url.trim())),
                () -> "pattern '" + pattern.trim() + "' vs '" + url.trim() + "'");
    }

    /**
     * The removed AntPathRequestMatcher short-circuited these to a universal match rather than
     * delegating to AntPathMatcher.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/**", "**"})
    void treatsCatchAllPatternsAsUniversalMatch(String pattern) {
        AntRequestMatcher matcher = new AntRequestMatcher(pattern);
        assertTrue(matcher.matches(get("/web/anything/at/all")));
        assertTrue(matcher.matches(get("/")));
    }

    @Test
    void matchesAgainstServletPathPlusPathInfo() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/web/app/myapp/1/form/embed");
        request.setServletPath("/web");
        request.setPathInfo("/app/myapp/1/form/embed");
        assertTrue(new AntRequestMatcher("/web/app/**/form/embed").matches(request),
                "pattern must be applied to servletPath + pathInfo");
    }

    @Test
    void toleratesMissingServletPathAndPathInfo() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
        request.setServletPath(null);
        request.setPathInfo(null);
        assertFalse(new AntRequestMatcher("/web/**").matches(request));
    }

    @Test
    void isCaseSensitive() {
        assertFalse(new AntRequestMatcher("/web/app/**/form/embed").matches(get("/WEB/app/a/form/EMBED")),
                "AntPathRequestMatcher matched case-sensitively; loosening this would widen the rule");
    }

    /**
     * trimTokens=false, as AntPathRequestMatcher had it. With trimming enabled a whitespace-padded
     * segment is normalised into a match, which would let "/web/console/ home " satisfy a rule
     * written for "/web/console/home".
     */
    @Test
    void doesNotTrimTokens() {
        String pattern = "/web/console/home";
        String paddedPath = "/web/console/ home ";

        AntPathMatcher trimming = new AntPathMatcher();
        trimming.setTrimTokens(true);
        assertTrue(trimming.match(pattern, paddedPath),
                "precondition: trimTokens=true is what makes this path match");

        assertFalse(new AntRequestMatcher(pattern).matches(get(paddedPath)),
                "AntRequestMatcher must keep trimTokens=false so padded segments do not match");
    }

    @Test
    void honoursHttpMethodWhenGiven() {
        AntRequestMatcher postOnly = new AntRequestMatcher("/web/app/**/form/embed", "POST");
        assertFalse(postOnly.matches(get("/web/app/myapp/1/form/embed")), "GET must not match a POST-only matcher");

        MockHttpServletRequest post = new MockHttpServletRequest("POST", "/web/app/myapp/1/form/embed");
        post.setServletPath("/web/app/myapp/1/form/embed");
        assertTrue(postOnly.matches(post));
    }

    @Test
    void ignoresHttpMethodWhenNotGiven() {
        AntRequestMatcher any = new AntRequestMatcher("/web/app/**/form/embed");
        MockHttpServletRequest delete = new MockHttpServletRequest("DELETE", "/web/app/myapp/1/form/embed");
        delete.setServletPath("/web/app/myapp/1/form/embed");
        assertTrue(any.matches(delete));
    }

    /**
     * Guards the delegation itself: for every pattern above the matcher must agree with a raw
     * AntPathMatcher configured the way AntPathRequestMatcher configured it. If someone
     * "simplifies" the class (drops setTrimTokens, switches to getRequestURI, ...) this fails.
     */
    @Test
    void agreesWithAntPathMatcherDefaults() {
        AntPathMatcher reference = new AntPathMatcher();
        reference.setTrimTokens(false);
        reference.setCaseSensitive(true);

        String[][] cases = {
            {"/web/app/**/form/embed", "/web/app/myapp/1/form/embed"},
            {"/web/app/**/resources/**", "/web/app/myapp/1/resources/img/a.png"},
            {"/web/json/plugin/**/service", "/web/json/plugin/org.x.Y/service"},
            {"/web/app/**/resources/**", "/web/app/myapp/1/userview/home"},
            {"/web/json/plugin/**/service", "/web/json/plugin/list"},
        };
        for (String[] c : cases) {
            assertEquals(reference.match(c[0], c[1]), new AntRequestMatcher(c[0]).matches(get(c[1])),
                    () -> "diverged from AntPathMatcher for '" + c[0] + "' vs '" + c[1] + "'");
        }
    }
}
