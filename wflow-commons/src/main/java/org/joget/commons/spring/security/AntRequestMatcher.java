package org.joget.commons.spring.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.util.AntPathMatcher;

/**
 * Ant-style {@link RequestMatcher}, replacing Spring Security's {@code AntPathRequestMatcher}
 * which was removed in Spring Security 7.
 *
 * <p>Spring Security 7 only ships {@code PathPatternRequestMatcher} and
 * {@code RegexRequestMatcher}, and {@code MatcherType} no longer accepts {@code ant}.
 * {@code PathPattern} rejects {@code **} anywhere except the start or end of a pattern, so
 * patterns such as {@code /web/app/&#42;&#42;/form/embed} cannot be expressed with it. This
 * matcher keeps the original Ant semantics by delegating to {@link AntPathMatcher}, which is
 * still supplied by spring-core.
 *
 * <p>Defaults mirror the removed {@code AntPathRequestMatcher}: tokens are not trimmed,
 * matching is case-sensitive, and the pattern is applied to {@code servletPath + pathInfo}.
 *
 * <p>Referenced from XML security configuration via
 * {@code <security:intercept-url request-matcher-ref="..."/>}.
 */
public class AntRequestMatcher implements RequestMatcher {

    private final String pattern;
    private final String httpMethod;
    private final boolean matchAll;
    private final AntPathMatcher pathMatcher;

    public AntRequestMatcher(String pattern) {
        this(pattern, null);
    }

    public AntRequestMatcher(String pattern, String httpMethod) {
        this.pattern = pattern;
        this.httpMethod = httpMethod;
        // "/**" and "**" are treated as a universal match, as AntPathRequestMatcher did
        this.matchAll = "/**".equals(pattern) || "**".equals(pattern);
        this.pathMatcher = new AntPathMatcher();
        this.pathMatcher.setTrimTokens(false);
        this.pathMatcher.setCaseSensitive(true);
    }

    @Override
    public boolean matches(HttpServletRequest request) {
        if (this.httpMethod != null && !this.httpMethod.equalsIgnoreCase(request.getMethod())) {
            return false;
        }
        if (this.matchAll) {
            return true;
        }
        return this.pathMatcher.match(this.pattern, getRequestPath(request));
    }

    /**
     * Derive the path to match against, as AntPathRequestMatcher did.
     */
    protected String getRequestPath(HttpServletRequest request) {
        String url = request.getServletPath();
        String pathInfo = request.getPathInfo();
        if (pathInfo != null) {
            url = (url != null && !url.isEmpty()) ? url + pathInfo : pathInfo;
        }
        return (url != null) ? url : "";
    }

    public String getPattern() {
        return this.pattern;
    }

    @Override
    public String toString() {
        return "AntRequestMatcher [pattern='" + this.pattern + "'"
                + ((this.httpMethod != null) ? ", " + this.httpMethod : "") + "]";
    }
}
