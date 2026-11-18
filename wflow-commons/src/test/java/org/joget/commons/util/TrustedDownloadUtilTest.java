package org.joget.commons.util;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.util.EntityUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Coverage for {@link TrustedDownloadUtil#execute}, the manual redirect loop that re-validates every
 * hop against the trusted-URL allowlist. Two in-process servers on 127.0.0.1 stand in for a trusted
 * host (listed in the allowlist) and an untrusted one (a different port, so not listed).
 */
public class TrustedDownloadUtilTest {

    private static final String AUTH = "Basic dGVzdDp0ZXN0";

    private HttpServer trusted;
    private HttpServer untrusted;
    private String trustedBase;
    private String untrustedBase;
    private String csv;
    /** "server path authorization" per request received, in order. */
    private final List<String> received = new CopyOnWriteArrayList<String>();

    @BeforeEach
    public void setUp() throws IOException {
        trusted = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        untrusted = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        trustedBase = "http://127.0.0.1:" + trusted.getAddress().getPort();
        untrustedBase = "http://127.0.0.1:" + untrusted.getAddress().getPort();
        csv = "https://marketplace.joget.org," + trustedBase;

        trusted.createContext("/", (HttpExchange ex) -> {
            record("trusted", ex);
            String p = ex.getRequestURI().getPath();
            if (p.equals("/file.jar")) {
                ex.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"file.jar\"");
                send(ex, 200, "PAYLOAD");
            } else if (p.equals("/to-file")) {
                redirect(ex, 302, "/file.jar"); // relative Location
            } else if (p.equals("/to-file-absolute")) {
                redirect(ex, 307, trustedBase + "/file.jar");
            } else if (p.equals("/to-untrusted")) {
                redirect(ex, 302, untrustedBase + "/steal");
            } else if (p.equals("/to-garbage")) {
                redirect(ex, 302, "http://bad host/x");
            } else if (p.startsWith("/chain/")) {
                // /chain/N redirects to /chain/N-1; /chain/0 serves the payload
                int n = Integer.parseInt(p.substring("/chain/".length()));
                if (n == 0) {
                    send(ex, 200, "PAYLOAD");
                } else {
                    redirect(ex, 302, "/chain/" + (n - 1));
                }
            } else if (p.equals("/no-location")) {
                send(ex, 302, "");
            } else {
                send(ex, 404, "");
            }
        });
        untrusted.createContext("/", (HttpExchange ex) -> {
            record("untrusted", ex);
            send(ex, 200, "EVIL");
        });
        trusted.start();
        untrusted.start();
    }

    @AfterEach
    public void tearDown() {
        trusted.stop(0);
        untrusted.stop(0);
    }

    private void record(String server, HttpExchange ex) {
        received.add(server + " " + ex.getRequestMethod() + " " + ex.getRequestURI().getPath() + " "
                + ex.getRequestHeaders().getFirst("Authorization"));
    }

    private static void redirect(HttpExchange ex, int status, String location) throws IOException {
        ex.getResponseHeaders().add("Location", location);
        send(ex, status, "");
    }

    private static void send(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        }
        ex.close();
    }

    private String fetch(String method, String url, Map<String, String> headers) throws IOException {
        // a default client follows redirects on its own; the helper must override that per request
        try (CloseableHttpClient client = HttpClients.createDefault();
                CloseableHttpResponse resp = TrustedDownloadUtil.execute(client, method, url, csv, headers)) {
            return resp.getStatusLine().getStatusCode() + ":"
                    + (resp.getEntity() == null ? "" : EntityUtils.toString(resp.getEntity()));
        }
    }

    @Test
    public void followsTrustedToTrustedRedirect() throws IOException {
        assertEquals("200:PAYLOAD", fetch("GET", trustedBase + "/to-file", null));
        assertEquals("200:PAYLOAD", fetch("GET", trustedBase + "/to-file-absolute", null));
    }

    @Test
    public void stopsAtUntrustedRedirectWithoutContactingIt() throws IOException {
        try {
            fetch("GET", trustedBase + "/to-untrusted", Collections.singletonMap("Authorization", AUTH));
            fail("redirect to an untrusted host must be refused");
        } catch (TrustedDownloadUtil.UntrustedRedirectException expected) {
            // expected
        }
        for (String r : received) {
            assertTrue(r.startsWith("trusted "), "untrusted host was contacted: " + received);
        }
    }

    @Test
    public void stopsAtUnparseableRedirect() throws IOException {
        try {
            fetch("GET", trustedBase + "/to-garbage", null);
            fail("unparseable Location must be refused");
        } catch (TrustedDownloadUtil.UntrustedRedirectException expected) {
            // expected
        }
    }

    @Test
    public void refusesUntrustedInitialUrlWithoutRequest() throws IOException {
        try {
            fetch("GET", untrustedBase + "/x", null);
            fail("untrusted initial URL must be refused");
        } catch (TrustedDownloadUtil.UntrustedRedirectException expected) {
            // expected
        }
        assertTrue(received.isEmpty());
    }

    @Test
    public void followsUpToFiveRedirects() throws IOException {
        assertEquals("200:PAYLOAD", fetch("GET", trustedBase + "/chain/" + TrustedDownloadUtil.MAX_REDIRECTS, null));
    }

    @Test
    public void stopsAfterFiveRedirects() throws IOException {
        try {
            fetch("GET", trustedBase + "/chain/" + (TrustedDownloadUtil.MAX_REDIRECTS + 1), null);
            fail("more than " + TrustedDownloadUtil.MAX_REDIRECTS + " redirects must be refused");
        } catch (TrustedDownloadUtil.UntrustedRedirectException expected) {
            // expected
        }
        // the initial request plus five followed redirects, never the sixth target
        assertEquals(TrustedDownloadUtil.MAX_REDIRECTS + 1, received.size());
    }

    @Test
    public void authSentOnEveryTrustedHopAndNeverToUntrusted() throws IOException {
        Map<String, String> headers = Collections.singletonMap("Authorization", AUTH);
        assertEquals("200:PAYLOAD", fetch("GET", trustedBase + "/to-file", headers));
        assertEquals(2, received.size());
        assertEquals("trusted GET /to-file " + AUTH, received.get(0));
        assertEquals("trusted GET /file.jar " + AUTH, received.get(1));

        received.clear();
        try {
            fetch("GET", trustedBase + "/to-untrusted", headers);
            fail();
        } catch (TrustedDownloadUtil.UntrustedRedirectException expected) {
            // expected
        }
        assertEquals(Collections.singletonList("trusted GET /to-untrusted " + AUTH), received);
    }

    @Test
    public void redirectWithoutLocationIsReturnedAsFinalResponse() throws IOException {
        assertEquals("302:", fetch("HEAD", trustedBase + "/no-location", null));
    }

    @Test
    public void postBecomesGetAfter302() throws IOException {
        assertEquals("200:PAYLOAD", fetch("POST", trustedBase + "/to-file", null));
        assertEquals("trusted POST /to-file null", received.get(0));
        assertEquals("trusted GET /file.jar null", received.get(1));
    }

    @Test
    public void contentDispositionFilenameParsing() {
        assertEquals("file.jar", TrustedDownloadUtil.extractContentDispositionFilename("attachment; filename=\"file.jar\""));
        assertEquals("file.jar", TrustedDownloadUtil.extractContentDispositionFilename("attachment; filename=file.jar; size=3"));
        assertEquals("", TrustedDownloadUtil.extractContentDispositionFilename("inline"));
        assertEquals("", TrustedDownloadUtil.extractContentDispositionFilename(null));
    }

    @Test
    public void credentialsOnlyKeptForSameHostWithoutDowngrade() {
        org.junit.jupiter.api.Assertions.assertTrue(TrustedDownloadUtil.sameOriginOrUpgrade("https://a.example/x", "https://a.example/y"));
        org.junit.jupiter.api.Assertions.assertTrue(TrustedDownloadUtil.sameOriginOrUpgrade("http://a.example/x", "https://a.example/y"));
        org.junit.jupiter.api.Assertions.assertFalse(TrustedDownloadUtil.sameOriginOrUpgrade("https://a.example/x", "http://a.example/y"));
        org.junit.jupiter.api.Assertions.assertFalse(TrustedDownloadUtil.sameOriginOrUpgrade("https://a.example/x", "https://b.example/y"));
        org.junit.jupiter.api.Assertions.assertFalse(TrustedDownloadUtil.sameOriginOrUpgrade("https://a.example/x", "not a url"));
    }

    @Test
    public void credentialsAreNotForwardedToAnotherTrustedHost() throws Exception {
        // the second server is trusted too, but reached under a different host name
        String otherHostBase = "http://localhost:" + untrusted.getAddress().getPort();
        csv = csv + "," + otherHostBase;
        trusted.createContext("/to-other-host", (HttpExchange ex) -> {
            record("trusted", ex);
            redirect(ex, 302, otherHostBase + "/other");
        });
        Map<String, String> headers = new java.util.HashMap<String, String>();
        headers.put("Authorization", AUTH);
        String result = fetch("GET", trustedBase + "/to-other-host", headers);
        org.junit.jupiter.api.Assertions.assertEquals("200:EVIL", result);
        org.junit.jupiter.api.Assertions.assertTrue(received.contains("trusted GET /to-other-host " + AUTH), received.toString());
        org.junit.jupiter.api.Assertions.assertTrue(received.contains("untrusted GET /other null"), received.toString());
    }
}
