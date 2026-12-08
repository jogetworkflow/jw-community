package org.joget.apps.app.controller;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public class LandingPageResolverTest {

    private static final String CTX = "/jw";
    private static final String HOST = "h";
    private static final String HOME = LandingPageResolver.DEFAULT_LANDING_PAGE;

    private static final String[] SELF_REDIRECTING = {
        "/", "/index.jsp", "/web/", "/web", "/web/index", "/web/home", "/web/index/", "/web/home/", "/web/index#top", "/web/index?x=1",
        " /web/index ", "http://h/jw/web/index", "https://h:8443/jw/", "HTTP://h/jw/index.jsp", "http://h/jw", "index", "./index",
        "../index.jsp", ".", "..", "/web/./index", "/web/x/../index", "/web//index", "/web/%69ndex", "/web/index;jsessionid=1",
        "/../jw/web/index", "HTTP://H:8080/jw/web/index", "http://user:pw@h/jw/", "http://h\\jw\\web\\index", "/web\\index"
    };

    private static final String[] LOGGED_IN_REDIRECTING = {
        "/web/login", "/web/login/", "/web/login?x=1", "/web/login#a", "http://h/jw/web/login", "login", "/web/mobile", "/web/mobile/",
        "/web/mobile/apps", "/web/mobile/apps/", "https://h:443/jw/web/login"
    };

    private static final String[] NORMAL = {
        "/home", "/home/", "/web/desktop", "/web/userview/appcenter/home/_/home", "web/login", "/web/Login", "/jw/web/login",
        "/web/login.do", "/web/index.jsp", "/web/indexx", "http://h/other/web/login", "http://h/web/login", "//h/jw/web/login",
        "mailto:a@b.c", "javascript:alert(1)"
    };

    private static final String[] OTHER_HOST = {
        "http://example.com/jw/", "http://example.com/jw/web/index", "http://example.com/jw/web/login"
    };

    private static final String[] OTHER_HOST_ROOT = {
        "https://www.example.com/", "https://intranet.example.com", "https://intranet.example.com/index.jsp"
    };

    @Test
    public void selfRedirectingValuesFallBackForEveryone() {
        for (String value : SELF_REDIRECTING) {
            assertTrue(value, LandingPageResolver.isSelfRedirecting(value, CTX, HOST));
            assertEquals(value, HOME, LandingPageResolver.resolve(value, CTX, HOST, true));
            assertEquals(value, HOME, LandingPageResolver.resolve(value, CTX, HOST, false));
        }
    }

    @Test
    public void loggedInRedirectingValuesFallBackForLoggedInUsersOnly() {
        for (String value : LOGGED_IN_REDIRECTING) {
            assertFalse(value, LandingPageResolver.isSelfRedirecting(value, CTX, HOST));
            assertEquals(value, HOME, LandingPageResolver.resolve(value, CTX, HOST, true));
            assertEquals(value, value, LandingPageResolver.resolve(value, CTX, HOST, false));
        }
    }

    @Test
    public void normalValuesAreKeptUnchanged() {
        for (String value : NORMAL) {
            assertNormal(value, CTX, HOST);
        }
    }

    @Test
    public void fullUrlsToOtherHostsAreLeftAlone() {
        for (String value : OTHER_HOST) {
            assertNormal(value, CTX, HOST);
        }
        for (String value : OTHER_HOST_ROOT) {
            assertNormal(value, "", HOST);
        }
    }

    @Test
    public void ipv6ServerNameMatchesWithOrWithoutBrackets() {
        for (String serverName : new String[] {"[::1]", "::1"}) {
            assertTrue(serverName, LandingPageResolver.isSelfRedirecting("http://[::1]:8080/jw/web/index", CTX, serverName));
            assertEquals(serverName, HOME, LandingPageResolver.resolve("http://[::1]:8080/jw/web/index", CTX, serverName, false));
        }
    }

    @Test
    public void fullUrlsNeedAServerName() {
        for (String serverName : new String[] {null, ""}) {
            assertNormal("http://h/jw/web/index", CTX, serverName);
            assertTrue(LandingPageResolver.isSelfRedirecting("/web/index", CTX, serverName));
            assertEquals(HOME, LandingPageResolver.resolve("/web/index", CTX, serverName, false));
        }
    }

    @Test
    public void contextPathIsNormalized() {
        for (String ctx : new String[] {"/%6Aw", "/a%20b", "/jw;x=1", "/jw/"}) {
            assertTrue(ctx, LandingPageResolver.isSelfRedirecting("/web/index", ctx, HOST));
            assertEquals(ctx, HOME, LandingPageResolver.resolve("/web/index", ctx, HOST, false));
        }
        assertTrue(LandingPageResolver.isSelfRedirecting("http://h/jw/web/index", "/%6Aw", HOST));
    }

    @Test
    public void plusIsKeptLiteral() {
        assertEquals("/a+b", LandingPageResolver.path("/a+b", "", HOST));
    }

    @Test
    public void rootContext() {
        for (String value : new String[] {"/", "/web/index", "http://h/", "http://h"}) {
            assertTrue(value, LandingPageResolver.isSelfRedirecting(value, "", HOST));
            assertEquals(value, HOME, LandingPageResolver.resolve(value, "", HOST, false));
        }

        assertFalse(LandingPageResolver.isSelfRedirecting("/web/login", "", HOST));
        assertEquals(HOME, LandingPageResolver.resolve("/web/login", "", HOST, true));
        assertEquals("/web/login", LandingPageResolver.resolve("/web/login", "", HOST, false));

        assertNormal("/jw/web/login", "", HOST);
    }

    @Test
    public void emptyValuesUseTheDefault() {
        for (String value : new String[] {null, "", "  "}) {
            assertEquals(HOME, LandingPageResolver.resolve(value, CTX, HOST, true));
            assertEquals(HOME, LandingPageResolver.resolve(value, CTX, HOST, false));
            assertFalse(LandingPageResolver.isSelfRedirecting(value, CTX, HOST));
        }
        assertNull(LandingPageResolver.path(null, CTX, HOST));
    }

    @Test
    public void nullContextPathBehavesAsRoot() {
        for (String value : new String[] {"/", "/web/index", "/web/login", "/jw/web/login", "http://h/", "index"}) {
            assertEquals(value, LandingPageResolver.path(value, "", HOST), LandingPageResolver.path(value, null, HOST));
            assertEquals(value, LandingPageResolver.isSelfRedirecting(value, "", HOST), LandingPageResolver.isSelfRedirecting(value, null, HOST));
            assertEquals(value, LandingPageResolver.resolve(value, "", HOST, true), LandingPageResolver.resolve(value, null, HOST, true));
        }
    }

    @Test
    public void shouldWarnOncePerKeyAndInterval() {
        LandingPageResolver.resetWarnings();
        long now = 1_000_000L;
        long day = LandingPageResolver.WARN_INTERVAL_MS;
        assertEquals(24L * 60 * 60 * 1000, day);

        assertTrue(LandingPageResolver.shouldWarn("x", now));
        assertFalse(LandingPageResolver.shouldWarn("x", now));
        assertFalse(LandingPageResolver.shouldWarn("x", now + day - 1));
        assertTrue(LandingPageResolver.shouldWarn("x", now + day));
        assertTrue(LandingPageResolver.shouldWarn("y", now));
        assertFalse(LandingPageResolver.shouldWarn(null, now));
    }

    @Test
    public void shouldWarnForgetsTheKeysWhenFull() {
        LandingPageResolver.resetWarnings();
        long now = 1_000_000L;
        for (int i = 0; i < LandingPageResolver.MAX_TRACKED_KEYS; i++) {
            assertTrue("k" + i, LandingPageResolver.shouldWarn("k" + i, now));
        }
        assertEquals(1000, LandingPageResolver.MAX_TRACKED_KEYS);

        assertTrue(LandingPageResolver.shouldWarn("new", now));
        assertTrue(LandingPageResolver.shouldWarn("k0", now));
    }

    private static void assertNormal(String value, String ctx, String serverName) {
        assertFalse(value, LandingPageResolver.isSelfRedirecting(value, ctx, serverName));
        assertEquals(value, value, LandingPageResolver.resolve(value, ctx, serverName, true));
        assertEquals(value, value, LandingPageResolver.resolve(value, ctx, serverName, false));
    }
}
