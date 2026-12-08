package org.joget.apps.app.controller;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides where the index page ({@code /web/index}, {@code /web/}, {@code /web/home}) sends the browser for the configured Landing Page.
 * <p>
 * The index page redirects to the Landing Page, and the login page redirects logged-in users back to the index page. A Landing Page
 * that points at the index page itself, or (for logged-in users) at the login or mobile page, therefore makes the browser bounce
 * between them until it gives up with too many redirects. Such values are replaced with the default landing page.
 * <p>
 * Values are compared by the path the browser would actually request, so variants such as a trailing slash, a relative path, dot
 * segments, percent-encoding or path parameters are recognised too. A full URL is only recognised when its host is this server's
 * host (the port is ignored); a full URL to any other host is left alone.
 */
final class LandingPageResolver {

    static final String DEFAULT_LANDING_PAGE = "/home";

    // paths inside the webapp, after normalization (see path())
    static final Set<String> SELF_REDIRECTING = Set.of("", "/index.jsp", "/web", "/web/index", "/web/home");
    static final Set<String> LOGGED_IN_REDIRECTING = Set.of("/web/login", "/web/mobile", "/web/mobile/apps");

    static final long WARN_INTERVAL_MS = 24L * 60 * 60 * 1000;
    static final int MAX_TRACKED_KEYS = 1000;

    private static final Pattern SCHEME = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*:");
    private static final Map<String, Long> LAST_WARNED = new ConcurrentHashMap<>();

    private LandingPageResolver() {
    }

    /**
     * Returns the normalized path inside the webapp that the browser requests when redirected to {@code value}, without the context
     * path and without a trailing slash ({@code ""} for the webapp root), or {@code null} when the value is empty, is not a hierarchical
     * URL, is a full URL to a host other than {@code serverName}, or points outside this webapp.
     */
    static String path(String value, String contextPath, String serverName) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        String ctx = contextPath != null ? contextPath : "";

        String v = value.trim();
        int hash = v.indexOf('#');
        if (hash >= 0) {
            v = v.substring(0, hash);
        }
        int query = v.indexOf('?');
        if (query >= 0) {
            v = v.substring(0, query);
        }

        String p;
        Matcher scheme = SCHEME.matcher(v);
        if (scheme.find()) {
            String rest = v.substring(scheme.end());
            if (!rest.startsWith("//")) {
                return null;
            }
            rest = rest.substring(2);
            int end = 0;
            while (end < rest.length() && rest.charAt(end) != '/' && rest.charAt(end) != '\\') {
                end++;
            }
            if (!isServerHost(rest.substring(0, end), serverName)) {
                return null;
            }
            p = end < rest.length() ? rest.substring(end) : "/";
        } else if (v.startsWith("/")) {
            // RedirectView prepends the context path to any URL starting with /
            p = ctx + v;
        } else {
            // the index page is always reached under <ctx>/web/, so the browser resolves a relative value against it
            p = ctx + "/web/" + v;
        }

        p = normalize(p);

        // the container does not decode the context path, so bring it into the same form as the path
        ctx = normalize(ctx);
        while (ctx.endsWith("/")) {
            ctx = ctx.substring(0, ctx.length() - 1);
        }
        if (!ctx.isEmpty()) {
            if (p.equals(ctx)) {
                p = "";
            } else if (p.startsWith(ctx + "/")) {
                p = p.substring(ctx.length());
            } else {
                return null;
            }
        }

        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    /**
     * Returns true when redirecting to {@code value} leads straight back to the index page, for every user.
     */
    static boolean isSelfRedirecting(String value, String contextPath, String serverName) {
        String p = path(value, contextPath, serverName);
        return p != null && SELF_REDIRECTING.contains(p);
    }

    /**
     * Returns the redirect target for the configured Landing Page: the value unchanged when it is safe, otherwise the default landing page.
     */
    static String resolve(String value, String contextPath, String serverName, boolean loggedIn) {
        if (value == null || value.trim().isEmpty()) {
            return DEFAULT_LANDING_PAGE;
        }
        String p = path(value, contextPath, serverName);
        if (p != null) {
            if (SELF_REDIRECTING.contains(p)) {
                return DEFAULT_LANDING_PAGE;
            }
            if (loggedIn && LOGGED_IN_REDIRECTING.contains(p)) {
                return DEFAULT_LANDING_PAGE;
            }
        }
        return value;
    }

    /**
     * Returns true when {@code key} has not warned yet, or last warned at least {@link #WARN_INTERVAL_MS} before {@code now}, and records
     * {@code now} in that case, so a bad setting is logged once a day instead of on every request. The tracked keys are forgotten once
     * there are {@link #MAX_TRACKED_KEYS} of them, which keeps the memory bounded at the cost of warning again early.
     */
    static boolean shouldWarn(String key, long now) {
        if (key == null) {
            return false;
        }
        if (LAST_WARNED.size() >= MAX_TRACKED_KEYS) {
            LAST_WARNED.clear();
        }
        boolean[] warn = {false};
        LAST_WARNED.compute(key, (k, last) -> {
            if (last == null || now - last >= WARN_INTERVAL_MS) {
                warn[0] = true;
                return now;
            }
            return last;
        });
        return warn[0];
    }

    static void resetWarnings() {
        LAST_WARNED.clear();
    }

    /**
     * Returns true when the host in {@code authority} ({@code [user@]host[:port]}) is {@code serverName}, ignoring case and port.
     */
    private static boolean isServerHost(String authority, String serverName) {
        if (serverName == null || serverName.isEmpty()) {
            return false;
        }
        String host = authority.substring(authority.lastIndexOf('@') + 1);
        if (host.startsWith("[")) {
            int close = host.indexOf(']');
            if (close >= 0) {
                host = host.substring(0, close + 1);
            }
        } else {
            int colon = host.indexOf(':');
            if (colon >= 0) {
                host = host.substring(0, colon);
            }
        }
        return stripBrackets(host).equalsIgnoreCase(stripBrackets(serverName));
    }

    private static String stripBrackets(String host) {
        if (host.startsWith("[")) {
            host = host.substring(1);
        }
        if (host.endsWith("]")) {
            host = host.substring(0, host.length() - 1);
        }
        return host;
    }

    /**
     * Brings a path into the form the browser requests: percent-decoded (with {@code +} kept), {@code \} read as {@code /}, without path
     * parameters, repeated slashes or dot segments.
     */
    private static String normalize(String p) {
        try {
            p = URLDecoder.decode(p.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            // malformed escape: compare the path as written
        }
        p = p.replace('\\', '/');
        p = p.replaceAll(";[^/]*", "");
        p = p.replaceAll("/{2,}", "/");
        return removeDotSegments(p);
    }

    private static String removeDotSegments(String p) {
        Deque<String> segments = new ArrayDeque<>();
        for (String segment : p.split("/")) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                // browsers clamp .. at the root
                segments.pollLast();
            } else {
                segments.addLast(segment);
            }
        }
        if (segments.isEmpty()) {
            return "/";
        }
        return "/" + String.join("/", segments);
    }
}
