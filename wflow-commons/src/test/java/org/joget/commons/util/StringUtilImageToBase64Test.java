package org.joget.commons.util;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Coverage for the img2base64 local fetch in {@link StringUtil}.
 *
 * <p>The old code built the fetch URL from {@code request.getServerName()}/{@code getServerPort()} -
 * both derived from the client-controlled Host header - so a request with a forged Host made the
 * server fetch from an attacker host (SSRF). These assertions prove the authority is pinned to
 * this server, only clean paths inside the webapp are eligible, only image responses are inlined,
 * and the original Host is forwarded only as a header.
 */
public class StringUtilImageToBase64Test {

    private static final String CTX = "/jw";
    private static final int LOCAL_PORT = 8080;

    private final List<HttpServer> servers = new ArrayList<HttpServer>();

    @AfterEach
    public void stopServers() {
        for (HttpServer s : servers) {
            s.stop(0);
        }
    }

    // ---- authority is always loopback, never Host-derived ----

    @Test
    public void buildsLoopbackUrlForEligibleSrc() throws Exception {
        String url = StringUtil.buildLocalImageFetchUrl("http", LOCAL_PORT, CTX, "/jw/images/logo.png");
        assertEquals("http://127.0.0.1:8080/jw/images/logo.png", url);
        assertEquals("127.0.0.1", new URI(url).getHost());
        assertEquals(8080, new URI(url).getPort());
    }

    @Test
    public void usesGivenLocalPortNotAnyHostPort() throws Exception {
        String url = StringUtil.buildLocalImageFetchUrl("http", 19999, CTX, "/jw/a.png");
        assertEquals("http://127.0.0.1:19999/jw/a.png", url);
    }

    @Test
    public void httpsStillTargetsLoopback() throws Exception {
        String url = StringUtil.buildLocalImageFetchUrl("https", 8443, CTX, "/jw/a.png");
        assertEquals("127.0.0.1", new URI(url).getHost());
        assertTrue(url.startsWith("https://127.0.0.1:8443/"));
    }

    @Test
    public void rejectsAbsoluteUrlSrc() {
        assertNull(StringUtil.buildLocalImageFetchUrl("http", LOCAL_PORT, CTX, "http://evil/x"));
        assertNull(StringUtil.buildLocalImageFetchUrl("http", LOCAL_PORT, CTX, "https://evil/x"));
    }

    @Test
    public void rejectsProtocolRelativeSrc() {
        assertNull(StringUtil.buildLocalImageFetchUrl("http", LOCAL_PORT, CTX, "//evil/x"));
    }

    @Test
    public void rejectsSrcOutsideContextPath() {
        assertNull(StringUtil.buildLocalImageFetchUrl("http", LOCAL_PORT, CTX, "/other/x.png"));
    }

    @Test
    public void rejectsNonAbsolutePath() {
        assertNull(StringUtil.buildLocalImageFetchUrl("http", LOCAL_PORT, CTX, "jw/x.png"));
    }

    @Test
    public void rejectsEmptyAndNullSrc() {
        assertNull(StringUtil.buildLocalImageFetchUrl("http", LOCAL_PORT, CTX, ""));
        assertNull(StringUtil.buildLocalImageFetchUrl("http", LOCAL_PORT, CTX, null));
    }

    @Test
    public void rejectsNullContextPath() {
        assertNull(StringUtil.buildLocalImageFetchUrl("http", LOCAL_PORT, null, "/jw/a.png"));
    }

    @Test
    public void srcWithEmbeddedColonStaysOnLoopback() throws Exception {
        String url = StringUtil.buildLocalImageFetchUrl("http", LOCAL_PORT, CTX, "/jw/a:b/c.png");
        assertEquals("127.0.0.1", new URI(url).getHost());
    }

    // ---- context-path boundary ----

    @Test
    public void contextPathPrefixMustEndAtSegmentBoundary() {
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jwevil/x"));
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw-other/x"));
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jwx.png"));
        assertTrue(StringUtil.isEligibleLocalImagePath(CTX, "/jw/x.png"));
        assertTrue(StringUtil.isEligibleLocalImagePath(CTX, "/jw"));
    }

    @Test
    public void acceptsDotsInsideFileNamesAndQueries() {
        assertTrue(StringUtil.isEligibleLocalImagePath(CTX, "/jw/web/client/app/a/1/form/download/f/r/scan..v2.png"));
        assertTrue(StringUtil.isEligibleLocalImagePath(CTX, "/jw/images/.hidden.png"));
        assertTrue(StringUtil.isEligibleLocalImagePath(CTX, "/jw/images/v1..2/x.png"));
    }

    @Test
    public void rejectsDotSegmentsAndEncodedDots() {
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw/../manager/html"));
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw/images/../../manager/html"));
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw/images/.."));
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw/images/..?x=1"));
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw/images/..#f"));
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw/./web/x.png"));
        // the fetch sends the whole src as the path, so dot segments after "?" or "#" count too
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw/a?/../../manager/html"));
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw/a#/../../manager/html"));
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw/a?x=/.."));
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw/%2e%2e/x"));
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw/%2E%2E/x"));
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw/a%2fb"));
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw/a%252e%252e/x"));
    }

    @Test
    public void rejectsPathParametersAndSemicolons() {
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw/a;jsessionid=x"));
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw;x/a.png"));
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw/a%3bx"));
    }

    @Test
    public void rejectsDoubleSlashAndBackslash() {
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw//evil"));
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw/a\\..\\b"));
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw\\evil"));
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw/a%5cb"));
    }

    @Test
    public void rejectsControlCharacters() {
        assertFalse(StringUtil.isEligibleLocalImagePath(CTX, "/jw/a\r\nHost: evil"));
    }

    @Test
    public void rootContext() {
        assertNull(StringUtil.buildLocalImageFetchUrl("http", LOCAL_PORT, "", "http://evil/x"));
        assertNull(StringUtil.buildLocalImageFetchUrl("http", LOCAL_PORT, "", "//evil/x"));
        assertNull(StringUtil.buildLocalImageFetchUrl("http", LOCAL_PORT, "", "images/a.png"));
        assertNull(StringUtil.buildLocalImageFetchUrl("http", LOCAL_PORT, "", "/../manager/html"));
        assertNull(StringUtil.buildLocalImageFetchUrl("http", LOCAL_PORT, "", "/a//b"));
        assertEquals("http://127.0.0.1:8080/images/a.png", StringUtil.buildLocalImageFetchUrl("http", LOCAL_PORT, "", "/images/a.png"));
    }

    // ---- scheme/port targets ----

    @Test
    public void defaultTargetsAreLoopbackHttpThenHttps() {
        List<String[]> t = StringUtil.getLocalImageFetchTargets(null, 8080);
        assertEquals(2, t.size());
        assertArrayEquals(new String[]{"http", "127.0.0.1", "8080"}, t.get(0));
        assertArrayEquals(new String[]{"https", "127.0.0.1", "8080"}, t.get(1));
    }

    @Test
    public void configuredLocalUrlIsUsedAlone() {
        List<String[]> t = StringUtil.getLocalImageFetchTargets("https://localhost:9443/", 8009);
        assertEquals(1, t.size());
        assertArrayEquals(new String[]{"https", "localhost", "9443"}, t.get(0));
        t = StringUtil.getLocalImageFetchTargets("http://10.1.2.3", 8009);
        assertArrayEquals(new String[]{"http", "10.1.2.3", "80"}, t.get(0));
    }

    @Test
    public void invalidConfiguredLocalUrlFallsBackToLoopback() {
        List<String[]> t = StringUtil.getLocalImageFetchTargets("ftp://x/", 8080);
        assertEquals(2, t.size());
        assertEquals("127.0.0.1", t.get(0)[1]);
    }

    // ---- Host header ----

    @Test
    public void hostHeaderKeepsOriginalServerNameAndNonDefaultPort() {
        assertEquals("tenant1.example.com", StringUtil.buildLocalImageHostHeader("tenant1.example.com", 443, "https"));
        assertEquals("tenant1.example.com", StringUtil.buildLocalImageHostHeader("tenant1.example.com", 80, "http"));
        assertEquals("tenant1.example.com:8080", StringUtil.buildLocalImageHostHeader("tenant1.example.com", 8080, "http"));
        assertEquals("[::1]:8080", StringUtil.buildLocalImageHostHeader("::1", 8080, "http"));
        assertNull(StringUtil.buildLocalImageHostHeader("evil\r\nX: y", 80, "http"));
        assertNull(StringUtil.buildLocalImageHostHeader(null, 80, "http"));
    }

    // ---- only image responses are inlined ----

    @Test
    public void inlinesOkImageResponse() throws Exception {
        byte[] png = new byte[]{(byte) 0x89, 'P', 'N', 'G'};
        String uri = StringUtil.toInlineImageDataUri(200, "image/png", png.length, new ByteArrayInputStream(png), 100);
        assertEquals("data:image/png;base64,iVBORw==", uri);
        // parameters are dropped from the data URI media type
        assertEquals("data:image/svg+xml;base64,iVBORw==", StringUtil.toInlineImageDataUri(200, "image/svg+xml; charset=UTF-8", -1, new ByteArrayInputStream(png), 100));
    }

    @Test
    public void doesNotInlineNonImageOrNonOkResponses() throws Exception {
        byte[] body = "{\"secret\":1}".getBytes(StandardCharsets.UTF_8);
        assertNull(StringUtil.toInlineImageDataUri(200, "application/json", body.length, new ByteArrayInputStream(body), 100));
        assertNull(StringUtil.toInlineImageDataUri(200, "text/html", body.length, new ByteArrayInputStream(body), 100));
        assertNull(StringUtil.toInlineImageDataUri(200, null, body.length, new ByteArrayInputStream(body), 100));
        assertNull(StringUtil.toInlineImageDataUri(200, "image/png\" onerror=\"x", body.length, new ByteArrayInputStream(body), 100));
        assertNull(StringUtil.toInlineImageDataUri(302, "image/png", body.length, new ByteArrayInputStream(body), 100));
        assertNull(StringUtil.toInlineImageDataUri(401, "image/png", body.length, new ByteArrayInputStream(body), 100));
        assertNull(StringUtil.toInlineImageDataUri(404, "image/png", body.length, new ByteArrayInputStream(body), 100));
    }

    @Test
    public void doesNotInlineOversizedBody() throws Exception {
        byte[] big = new byte[101];
        // declared length over the cap
        assertNull(StringUtil.toInlineImageDataUri(200, "image/png", 101, new ByteArrayInputStream(big), 100));
        // a declared oversized body is refused without relying on the body actually being that long
        assertNull(StringUtil.toInlineImageDataUri(200, "image/png", 101, new ByteArrayInputStream(new byte[10]), 100));
        // unknown length (chunked): the bounded read stops at the cap
        assertNull(StringUtil.toInlineImageDataUri(200, "image/png", -1, new ByteArrayInputStream(big), 100));
        // exactly at the cap is fine
        assertNotNull(StringUtil.toInlineImageDataUri(200, "image/png", -1, new ByteArrayInputStream(new byte[100]), 100));
    }

    // ---- end-to-end against a loopback server ----

    private HttpServer startServer(final int status, final String contentType, final byte[] body,
            final AtomicReference<String> seenHost, final AtomicReference<String> seenCookie, final AtomicReference<String> seenPath) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/", exchange -> {
            if (seenHost != null) {
                seenHost.set(exchange.getRequestHeaders().getFirst("Host"));
            }
            if (seenCookie != null) {
                seenCookie.set(exchange.getRequestHeaders().getFirst("Cookie"));
            }
            if (seenPath != null) {
                seenPath.set(exchange.getRequestURI().getRawPath());
            }
            if (contentType != null) {
                exchange.getResponseHeaders().set("Content-Type", contentType);
            }
            exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
            if (body.length > 0) {
                OutputStream os = exchange.getResponseBody();
                os.write(body);
                os.close();
            }
            exchange.close();
        });
        server.start();
        servers.add(server);
        return server;
    }

    private static List<String[]> target(HttpServer s) {
        return Collections.singletonList(new String[]{"http", "127.0.0.1", Integer.toString(s.getAddress().getPort())});
    }

    @Test
    public void fetchSendsOriginalHostHeaderAndSessionToLoopback() throws Exception {
        AtomicReference<String> host = new AtomicReference<String>();
        AtomicReference<String> cookie = new AtomicReference<String>();
        AtomicReference<String> path = new AtomicReference<String>();
        HttpServer s = startServer(200, "image/png", new byte[]{1, 2, 3}, host, cookie, path);

        String uri = StringUtil.fetchLocalImageAsDataUri(target(s), CTX, "/jw/images/a.png", "tenant1.example.com", "SESSION123");

        assertEquals("data:image/png;base64,AQID", uri);
        assertEquals("tenant1.example.com", host.get());
        assertEquals("JSESSIONID=SESSION123", cookie.get());
        assertEquals("/jw/images/a.png", path.get());
    }

    @Test
    public void fetchWithoutHostHeaderIsSkipped() throws Exception {
        AtomicReference<String> host = new AtomicReference<String>();
        HttpServer s = startServer(200, "image/png", new byte[]{1}, host, null, null);
        assertNull(StringUtil.fetchLocalImageAsDataUri(target(s), CTX, "/jw/a.png", null, "S"));
        assertNull(host.get(), "no request may be sent without the viewer's host");
    }

    @Test
    public void fetchLeavesNonImageResponseAsUrl() throws Exception {
        HttpServer s = startServer(200, "application/json", "{\"k\":1}".getBytes(StandardCharsets.UTF_8), null, null, null);
        assertNull(StringUtil.fetchLocalImageAsDataUri(target(s), CTX, "/jw/web/json/x", "h", "S"));
    }

    @Test
    public void fetchDoesNotFollowRedirects() throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        final AtomicReference<String> second = new AtomicReference<String>();
        s.createContext("/", exchange -> {
            if (exchange.getRequestURI().getPath().endsWith("/img.png")) {
                second.set("hit");
                exchange.getResponseHeaders().set("Content-Type", "image/png");
                exchange.sendResponseHeaders(200, 1);
                exchange.getResponseBody().write(1);
            } else {
                exchange.getResponseHeaders().set("Location", "/jw/img.png");
                exchange.sendResponseHeaders(302, -1);
            }
            exchange.close();
        });
        s.start();
        servers.add(s);
        assertNull(StringUtil.fetchLocalImageAsDataUri(target(s), CTX, "/jw/redirect", "h", null));
        assertNull(second.get());
    }

    @Test
    public void badRequestMovesToNextTargetOtherwiseFinal() throws Exception {
        HttpServer bad = startServer(400, "text/plain", "requires TLS".getBytes(StandardCharsets.UTF_8), null, null, null);
        HttpServer good = startServer(200, "image/gif", new byte[]{7}, null, null, null);
        List<String[]> targets = Arrays.asList(
                new String[]{"http", "127.0.0.1", Integer.toString(bad.getAddress().getPort())},
                new String[]{"http", "127.0.0.1", Integer.toString(good.getAddress().getPort())});
        assertEquals("data:image/gif;base64,Bw==", StringUtil.fetchLocalImageAsDataUri(targets, CTX, "/jw/a.gif", "h", null));

        HttpServer forbidden = startServer(403, "image/png", new byte[]{1}, null, null, null);
        targets = Arrays.asList(
                new String[]{"http", "127.0.0.1", Integer.toString(forbidden.getAddress().getPort())},
                new String[]{"http", "127.0.0.1", Integer.toString(good.getAddress().getPort())});
        assertNull(StringUtil.fetchLocalImageAsDataUri(targets, CTX, "/jw/a.gif", "h", null));
    }

    @Test
    public void protocolFailureMovesToNextTarget() throws Exception {
        // a server that accepts and closes without an HTTP response (eg. an AJP port)
        final ServerSocket raw = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(() -> {
            try {
                while (!raw.isClosed()) {
                    raw.accept().close();
                }
            } catch (Exception e) {
                // closed
            }
        });
        t.setDaemon(true);
        t.start();
        try {
            HttpServer good = startServer(200, "image/png", new byte[]{1}, null, null, null);
            List<String[]> targets = Arrays.asList(
                    new String[]{"http", "127.0.0.1", Integer.toString(raw.getLocalPort())},
                    new String[]{"http", "127.0.0.1", Integer.toString(good.getAddress().getPort())});
            assertNotNull(StringUtil.fetchLocalImageAsDataUri(targets, CTX, "/jw/a.png", "h", null));
            // only the non-HTTP port: the image is left as a URL
            assertNull(StringUtil.fetchLocalImageAsDataUri(targets.subList(0, 1), CTX, "/jw/a.png", "h", null));
        } finally {
            raw.close();
        }
    }

    @Test
    public void ineligibleSrcMakesNoRequest() throws Exception {
        AtomicReference<String> path = new AtomicReference<String>();
        HttpServer s = startServer(200, "image/png", new byte[]{1}, null, null, path);
        assertNull(StringUtil.fetchLocalImageAsDataUri(target(s), CTX, "/jw/../manager/html", "h", null));
        assertNull(StringUtil.fetchLocalImageAsDataUri(target(s), CTX, "/jwevil/x", "h", null));
        assertNull(path.get());
    }

    @Test
    public void imageToBase64InlinesLocalImageWithOriginalHost() throws Exception {
        AtomicReference<String> host = new AtomicReference<String>();
        AtomicReference<String> cookie = new AtomicReference<String>();
        HttpServer s = startServer(200, "image/png", new byte[]{1, 2, 3}, host, cookie, null);
        jakarta.servlet.http.HttpServletRequest req = org.mockito.Mockito.mock(jakarta.servlet.http.HttpServletRequest.class);
        org.mockito.Mockito.when(req.getContextPath()).thenReturn(CTX);
        org.mockito.Mockito.when(req.getLocalPort()).thenReturn(s.getAddress().getPort());
        org.mockito.Mockito.when(req.getServerName()).thenReturn("tenant1.example.com");
        org.mockito.Mockito.when(req.getServerPort()).thenReturn(443);
        org.mockito.Mockito.when(req.getScheme()).thenReturn("https");
        org.mockito.Mockito.when(req.getCookies()).thenReturn(new jakarta.servlet.http.Cookie[]{new jakarta.servlet.http.Cookie("JSESSIONID", "S1")});
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(new org.springframework.web.context.request.ServletRequestAttributes(req));
        try {
            String out = StringUtil.imageToBase64("<img src=\"/jw/a.png\"><img src=\"/jwevil/b.png\"><img src=\"/jw/../manager/html\">");
            assertEquals("<img src=\"data:image/png;base64,AQID\"><img src=\"/jwevil/b.png\"><img src=\"/jw/../manager/html\">", out);
            assertEquals("tenant1.example.com", host.get());
            assertEquals("JSESSIONID=S1", cookie.get());
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    public void imageToBase64WithUnusableRequestLeavesContent() {
        jakarta.servlet.http.HttpServletRequest req = org.mockito.Mockito.mock(jakarta.servlet.http.HttpServletRequest.class);
        org.mockito.Mockito.when(req.getContextPath()).thenReturn(CTX);
        org.mockito.Mockito.when(req.getLocalPort()).thenThrow(new IllegalStateException("recycled"));
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(new org.springframework.web.context.request.ServletRequestAttributes(req));
        try {
            String c = "<img src=\"/jw/a.png\">";
            assertEquals(c, StringUtil.imageToBase64(c));
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    public void imageToBase64WithoutRequestLeavesContent() {
        String c = "<p><img src=\"/jw/a.png\"></p>";
        assertEquals(c, StringUtil.imageToBase64(c));
        assertNull(StringUtil.imageToBase64(null));
    }
}
