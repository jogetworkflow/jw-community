package org.joget.apps.app.web;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class RequestOriginUtilTest {

    private static MockHttpServletRequest request(String scheme, String host, int port) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/jw/web/json/apps/install");
        request.setScheme(scheme);
        request.setServerName(host);
        request.setServerPort(port);
        return request;
    }

    private static boolean sameOrigin(MockHttpServletRequest request, String origin, String referer) {
        if (origin != null) {
            request.addHeader("Origin", origin);
        }
        if (referer != null) {
            request.addHeader("Referer", referer);
        }
        return RequestOriginUtil.isSameOriginRequest(request);
    }

    @Test
    public void matchingOrigin() {
        assertTrue(sameOrigin(request("http", "joget.example.com", 8080), "http://joget.example.com:8080", null));
    }

    @Test
    public void defaultPortsMatchAnOriginWithoutPort() {
        assertTrue(sameOrigin(request("https", "joget.example.com", 443), "https://joget.example.com", null));
        assertTrue(sameOrigin(request("http", "joget.example.com", 80), "http://joget.example.com", null));
        assertTrue(sameOrigin(request("https", "joget.example.com", 443), "https://joget.example.com:443", null));
        assertFalse(sameOrigin(request("https", "joget.example.com", 8443), "https://joget.example.com", null));
    }

    @Test
    public void caseInsensitive() {
        assertTrue(sameOrigin(request("http", "joget.example.com", 8080), "HTTP://Joget.EXAMPLE.com:8080", null));
        assertTrue(sameOrigin(request("HTTP", "JOGET.example.com", 8080), "http://joget.example.com:8080", null));
    }

    @Test
    public void ipv6Hosts() {
        assertTrue(sameOrigin(request("http", "[::1]", 8080), "http://[::1]:8080", null));
        assertTrue(sameOrigin(request("http", "::1", 8080), "http://[::1]:8080", null));
        assertTrue(sameOrigin(request("http", "[::1]", 8080), null, "http://[::1]:8080/jw/web/console"));
        assertFalse(sameOrigin(request("http", "[::1]", 8080), "http://[::2]:8080", null));
        assertFalse(sameOrigin(request("http", "[::1]", 8080), "http://[::1]:8081", null));
    }

    @Test
    public void schemeMismatch() {
        assertFalse(sameOrigin(request("http", "joget.example.com", 80), "https://joget.example.com:80", null));
    }

    @Test
    public void lookalikeAndUserinfoHosts() {
        assertFalse(sameOrigin(request("https", "marketplace.joget.org", 443), "https://marketplace.joget.org.evil", null));
        assertFalse(sameOrigin(request("https", "marketplace.joget.org", 443), "https://evil.marketplace.joget.org", null));
        assertFalse(sameOrigin(request("https", "marketplace.joget.org", 443), null, "https://marketplace.joget.org@evil.example/x"));
        assertFalse(sameOrigin(request("https", "marketplace.joget.org", 443), null, "https://marketplace.joget.org.evil/x"));
    }

    @Test
    public void refererOnlyWhenOriginAbsent() {
        assertTrue(sameOrigin(request("http", "joget.example.com", 8080), null, "http://joget.example.com:8080/jw/web/x?y=1"));
        assertFalse(sameOrigin(request("http", "joget.example.com", 8080), "http://evil.example", "http://joget.example.com:8080/jw/web/x"));
        assertFalse(sameOrigin(request("http", "joget.example.com", 8080), "null", "http://joget.example.com:8080/jw/web/x"));
    }

    @Test
    public void missingOrMalformed() {
        assertFalse(sameOrigin(request("http", "joget.example.com", 8080), null, null));
        assertFalse(sameOrigin(request("http", "joget.example.com", 8080), "", null));
        assertFalse(sameOrigin(request("http", "joget.example.com", 8080), "not a url", null));
        assertFalse(sameOrigin(request("http", "joget.example.com", 8080), null, "/jw/web/x"));
        assertFalse(sameOrigin(request("http", "joget.example.com", 8080), "file://joget.example.com", null));
        assertFalse(RequestOriginUtil.isSameOriginRequest(null));
    }

    @Test
    public void forwardedHeadersAreIgnored() {
        MockHttpServletRequest request = request("http", "joget.example.com", 8080);
        request.addHeader("X-Forwarded-Host", "evil.example");
        request.addHeader("X-Forwarded-Proto", "https");
        request.addHeader("X-Forwarded-Port", "443");
        assertFalse(sameOrigin(request, "https://evil.example", null));
    }
}
