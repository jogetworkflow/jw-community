package org.joget.apps.app.web;

import java.io.IOException;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.joget.apps.app.service.AppUtil;

/**
 * Redirects requests for the bundled TinyMCE to the Tiny Cloud CDN when a Tiny Cloud api key is
 * configured in System Settings. With no key configured every request falls through untouched and
 * the bundled MIT licensed copy is served, which is the default.
 *
 * The whole TinyMCE folder is redirected rather than only the main script, so that anything which
 * pins tinymce.baseURL to the local path still ends up on the configured cloud version instead of
 * a mix of the two.
 *
 * A page that has seen Tiny Cloud fail asks for the bundled copy under a second folder, which is
 * served from the real one and never redirected. Since TinyMCE keeps the folder of the main script
 * as the base of everything it loads afterwards, asking once is enough for the whole editor.
 */
public class TinyMceRedirectFilter implements Filter {

    public void init(FilterConfig filterConfig) throws ServletException {

    }

    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
        if ((request instanceof HttpServletRequest) && (response instanceof HttpServletResponse)) {
            HttpServletRequest httpRequest = (HttpServletRequest) request;
            HttpServletResponse httpResponse = (HttpServletResponse) response;

            String bundledPath = getBundledPath(httpRequest.getRequestURI());
            if (bundledPath != null) {
                httpResponse.addDateHeader("Expires", System.currentTimeMillis() + ExpireFilter.expires);
                httpResponse.addHeader("Cache-Control", "private, max-age=" + ExpireFilter.expires / 1000);
                httpRequest.getRequestDispatcher(bundledPath).forward(request, response);
                return;
            }

            String assetPath = getAssetPath(httpRequest.getRequestURI());
            if (assetPath != null) {
                String cloudUrl = AppUtil.getTinymceCloudAssetUrl(assetPath);
                if (cloudUrl != null) {
                    httpResponse.setHeader("Cache-Control", "no-store");
                    httpResponse.sendRedirect(cloudUrl);
                    return;
                }
            }
        }

        chain.doFilter(request, response);
    }

    public void destroy() {

    }

    /**
     * Gets where the bundled asset a bypass request is after actually lives, relative to the
     * context path, or null when the request is not a bypass request. The forward this feeds is a
     * FORWARD dispatch, which this filter is not mapped to, so it cannot arrive back here.
     * @param url
     * @return
     */
    protected String getBundledPath(String url) {
        if (url == null) {
            return null;
        }

        int index = url.indexOf(AppUtil.TINYMCE_BYPASS_PREFIX);
        if (index < 0) {
            return null;
        }

        String assetPath = url.substring(index + AppUtil.TINYMCE_BYPASS_PREFIX.length());
        if (assetPath.isEmpty() || assetPath.contains("..")) {
            return null;
        }
        return AppUtil.TINYMCE_LOCAL_PREFIX + assetPath;
    }

    /**
     * Gets the requested asset path relative to the TinyMCE folder, or null when the request is
     * not for something inside that folder.
     * @param url
     * @return
     */
    protected String getAssetPath(String url) {
        if (url == null) {
            return null;
        }

        int index = url.indexOf(AppUtil.TINYMCE_LOCAL_PREFIX);
        if (index < 0) {
            return null;
        }
        return url.substring(index + AppUtil.TINYMCE_LOCAL_PREFIX.length());
    }
}
