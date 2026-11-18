package org.joget.commons.util;

import java.io.IOException;
import java.net.URI;
import java.util.Map;
import org.apache.http.Header;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpHead;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpRequestBase;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.util.EntityUtils;

/**
 * Fetches a download URL that must stay within a configured allowlist of trusted base URLs
 * (see {@link SecurityUtil#isTrustedDownloadUrl(String, String)}), following HTTP redirects
 * manually so that every hop is re-validated before it is requested.
 *
 * <p>Letting HttpClient follow redirects itself would allow a trusted host to hand the request
 * (and any credentials attached to it) to an arbitrary host. Here, automatic redirect handling is
 * switched off on every request; for each 3xx response the {@code Location} is resolved against
 * the current URL, validated against the allowlist, and only then requested. The supplied headers
 * (for example a marketplace {@code Authorization}) are therefore only ever sent to URLs that
 * passed validation. An untrusted or unparseable {@code Location}, or more than
 * {@link #MAX_REDIRECTS} redirects, stops the fetch with an {@link UntrustedRedirectException}.
 */
public final class TrustedDownloadUtil {

    /** Maximum number of redirects followed for a single fetch. */
    public static final int MAX_REDIRECTS = 5;

    private static final RequestConfig NO_AUTO_REDIRECTS = RequestConfig.custom()
            .setRedirectsEnabled(false)
            .build();

    private TrustedDownloadUtil() {
    }

    /**
     * Thrown when the initial URL or a redirect target is not trusted, cannot be parsed, or the
     * redirect limit is exceeded. Nothing is requested from the rejected URL.
     */
    public static class UntrustedRedirectException extends IOException {
        private static final long serialVersionUID = 1L;

        public UntrustedRedirectException(String message) {
            super(message);
        }
    }

    /**
     * Executes {@code method} against {@code url}, following up to {@link #MAX_REDIRECTS}
     * redirects, each of which must satisfy
     * {@link SecurityUtil#isTrustedDownloadUrl(String, String)} against {@code trustedUrlsCsv}.
     * The exact {@code url} string that is validated is the one requested.
     *
     * @param client the client to execute with; its own redirect handling is overridden per request
     * @param method "GET", "HEAD" or "POST"
     * @param url the initial URL (already trimmed by the caller)
     * @param trustedUrlsCsv comma-separated trusted base URLs
     * @param headers headers to send on every validated hop; null values are skipped
     * @return the final non-redirect response, which the caller must close
     * @throws UntrustedRedirectException when a URL in the chain is not trusted or too many hops
     */
    public static CloseableHttpResponse execute(CloseableHttpClient client, String method, String url,
            String trustedUrlsCsv, Map<String, String> headers) throws IOException {
        if (!SecurityUtil.isTrustedDownloadUrl(url, trustedUrlsCsv)) {
            throw new UntrustedRedirectException("Untrusted URL");
        }
        String currentUrl = url;
        String currentMethod = method;
        // caller-supplied headers (e.g. marketplace credentials) are only sent to the original host;
        // they are dropped after a redirect to another host or from https to http
        boolean sendHeaders = true;
        for (int redirects = 0; ; redirects++) {
            HttpRequestBase request = newRequest(currentMethod, currentUrl);
            request.setConfig(NO_AUTO_REDIRECTS);
            if (sendHeaders && headers != null) {
                for (Map.Entry<String, String> h : headers.entrySet()) {
                    if (h.getKey() != null && h.getValue() != null) {
                        request.setHeader(h.getKey(), h.getValue());
                    }
                }
            }
            CloseableHttpResponse response = client.execute(request);
            int status = response.getStatusLine().getStatusCode();
            Header location = response.getFirstHeader("Location");
            if (!isRedirect(status) || location == null || location.getValue() == null
                    || location.getValue().trim().isEmpty()) {
                return response;
            }
            closeQuietly(response);
            if (redirects >= MAX_REDIRECTS) {
                throw new UntrustedRedirectException("Too many redirects");
            }
            String nextUrl = resolve(currentUrl, location.getValue().trim());
            if (nextUrl == null || !SecurityUtil.isTrustedDownloadUrl(nextUrl, trustedUrlsCsv)) {
                LogUtil.info(TrustedDownloadUtil.class.getName(), "Refused redirect to untrusted URL: " + location.getValue());
                throw new UntrustedRedirectException("Untrusted redirect");
            }
            if ("POST".equalsIgnoreCase(currentMethod) && (status == 301 || status == 302 || status == 303)) {
                currentMethod = "GET";
            }
            if (!sameOriginOrUpgrade(currentUrl, nextUrl)) {
                sendHeaders = false;
            }
            currentUrl = nextUrl;
        }
    }

    /**
     * True when the redirect target keeps the same host and does not downgrade from https to http.
     */
    static boolean sameOriginOrUpgrade(String fromUrl, String toUrl) {
        try {
            java.net.URI from = new java.net.URI(fromUrl);
            java.net.URI to = new java.net.URI(toUrl);
            if (from.getHost() == null || to.getHost() == null || !from.getHost().equalsIgnoreCase(to.getHost())) {
                return false;
            }
            return !("https".equalsIgnoreCase(from.getScheme()) && !"https".equalsIgnoreCase(to.getScheme()));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Extracts the {@code filename=} value from a {@code Content-Disposition} header, stripping
     * surrounding quotes and any trailing parameters. Returns an empty string when the header is
     * null or has no {@code filename=} token.
     */
    public static String extractContentDispositionFilename(String headerValue) {
        if (headerValue == null) {
            return "";
        }
        int idx = headerValue.indexOf("filename=");
        if (idx < 0) {
            return "";
        }
        String value = headerValue.substring(idx + "filename=".length()).trim();
        if (value.startsWith("\"")) {
            int closingQuote = value.indexOf('"', 1);
            value = (closingQuote >= 0) ? value.substring(1, closingQuote) : value.substring(1);
        } else {
            int semicolon = value.indexOf(';');
            if (semicolon >= 0) {
                value = value.substring(0, semicolon);
            }
        }
        return value.trim();
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    /**
     * Resolves a Location value against the current URL; null when either cannot be parsed.
     */
    private static String resolve(String currentUrl, String location) {
        try {
            URI base = new URI(currentUrl);
            if (base.getRawPath() == null || base.getRawPath().isEmpty()) {
                // URI.resolve against an empty path would glue a relative reference onto the host
                base = base.resolve("/");
            }
            return base.resolve(new URI(location)).toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static HttpRequestBase newRequest(String method, String url) {
        if ("HEAD".equalsIgnoreCase(method)) {
            return new HttpHead(url);
        } else if ("POST".equalsIgnoreCase(method)) {
            return new HttpPost(url);
        }
        return new HttpGet(url);
    }

    private static void closeQuietly(CloseableHttpResponse response) {
        try {
            EntityUtils.consumeQuietly(response.getEntity());
            response.close();
        } catch (IOException e) {
            // ignore
        }
    }
}
