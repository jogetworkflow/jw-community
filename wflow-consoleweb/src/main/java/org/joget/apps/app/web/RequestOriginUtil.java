package org.joget.apps.app.web;

import java.net.URI;
import java.util.Locale;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Same-origin checks for state-changing requests that have known callers which cannot send the
 * CSRF token, such as a plugin page posting with a bare same-origin XHR.
 */
public class RequestOriginUtil {

    private RequestOriginUtil() {
    }

    /**
     * Whether the request was sent by a page of this server's own origin. The Origin header is used
     * when present; only when it is absent is the Referer used instead. A request with neither, an
     * opaque "null" Origin, or an unparsable value is not same-origin.
     *
     * The request's own origin is its scheme, server name and server port as the container reports
     * them. X-Forwarded-* headers are never read here: they are client-controlled unless a proxy
     * valve configured by the administrator has already applied them to the request.
     *
     * @param request the request
     * @return true only if the Origin (or, without one, the Referer) has the same scheme, host and
     *         port as the request
     */
    public static boolean isSameOriginRequest(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        String source = request.getHeader("Origin");
        if (source == null) {
            source = request.getHeader("Referer");
        }
        if (source == null || source.trim().isEmpty()) {
            return false;
        }

        URI uri;
        try {
            uri = new URI(source.trim());
        } catch (Exception e) {
            return false;
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null || uri.getRawUserInfo() != null) {
            return false;
        }
        scheme = scheme.toLowerCase(Locale.ROOT);
        int port = effectivePort(scheme, uri.getPort());

        String requestScheme = request.getScheme();
        String requestHost = request.getServerName();
        if (requestScheme == null || requestHost == null) {
            return false;
        }
        requestScheme = requestScheme.toLowerCase(Locale.ROOT);
        int requestPort = effectivePort(requestScheme, request.getServerPort());

        return port > 0
                && scheme.equals(requestScheme)
                && normalizeHost(host).equals(normalizeHost(requestHost))
                && port == requestPort;
    }

    /**
     * The port, or the scheme's default port when none is given; -1 for an unknown scheme without
     * a port, which never matches.
     */
    private static int effectivePort(String scheme, int port) {
        if (port > 0) {
            return port;
        }
        if ("http".equals(scheme)) {
            return 80;
        }
        if ("https".equals(scheme)) {
            return 443;
        }
        return -1;
    }

    /**
     * Lower-cases a host and drops the square brackets of an IPv6 literal, so "[::1]" and "::1"
     * compare equal.
     */
    private static String normalizeHost(String host) {
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]")) {
            h = h.substring(1, h.length() - 1);
        }
        return h;
    }
}
