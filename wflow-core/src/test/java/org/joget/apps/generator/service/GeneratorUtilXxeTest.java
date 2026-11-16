package org.joget.apps.generator.service;

import com.sun.net.httpserver.HttpServer;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Guards the XPDL merge after the XML parsers were hardened against external entity
 * resolution: the merge still combines its inputs, and a fragment that carries a DOCTYPE
 * is refused before the parser goes and gets anything it points at. Rejecting the DOCTYPE
 * outright is by design (issue #2261): a legitimate XPDL fragment carries none, the same
 * policy as the XPDL package upload.
 */
public class GeneratorUtilXxeTest {

    private static final String SECRET = "TOP_SECRET_XXE_PAYLOAD";
    private static final String XPDL = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Package Id=\"test\"><PackageHeader/></Package>";
    private static final String LOOPBACK = "127.0.0.1";

    /**
     * The merge reports a refusal only as a RuntimeException without a cause, so a fetch is
     * detected out of band: every external reference points at this loopback server, which
     * counts the requests it gets.
     */
    private HttpServer server;
    private final AtomicInteger fetches = new AtomicInteger();

    @BeforeEach
    public void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName(LOOPBACK), 0), 0);
        server.createContext("/", exchange -> {
            fetches.incrementAndGet();
            byte[] body = SECRET.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
    }

    @AfterEach
    public void stopServer() {
        server.stop(0);
    }

    private String url(String path) {
        return "http://" + LOOPBACK + ":" + server.getAddress().getPort() + path;
    }

    private void assertMergeRefused(String processXml) {
        try {
            GeneratorUtil.addParticipantsAndProcessXmlToXpdl(null, processXml, XPDL);
            fail("A process fragment carrying a DOCTYPE was merged");
        } catch (RuntimeException expected) {
            // refused, as intended
        }
    }

    /**
     * Proves the fetch counter is live, so a count of zero means nothing was fetched rather
     * than that the server could not be reached.
     */
    private void assertServerReachable(String path) throws Exception {
        try (InputStream in = new URL(url(path)).openStream()) {
            in.readAllBytes();
        }
        assertEquals(1, fetches.get());
    }

    @Test
    public void mergeStillCombinesParticipantsAndProcess() throws Exception {
        String participantsXml = "<Participants><Participant Id=\"user\"/></Participants>";
        String processXml = "<WorkflowProcess Id=\"p1\"><ProcessHeader/></WorkflowProcess>";

        String merged = GeneratorUtil.addParticipantsAndProcessXmlToXpdl(participantsXml, processXml, XPDL);
        assertTrue(merged.contains("Participant Id=\"user\""));
        assertTrue(merged.contains("WorkflowProcesses"));
        assertTrue(merged.contains("WorkflowProcess Id=\"p1\""));
    }

    /**
     * A fragment that references an external DTD subset is refused, and the subset is never
     * requested.
     */
    @Test
    public void mergeDoesNotLoadExternalDtd() throws Exception {
        String processXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<!DOCTYPE xpdlFragment SYSTEM \"" + url("/external.dtd") + "\">"
                + "<WorkflowProcess Id=\"p1\"><ProcessHeader/></WorkflowProcess>";

        assertMergeRefused(processXml);
        assertEquals(0, fetches.get(), "External DTD was fetched");
        assertServerReachable("/external.dtd");
    }

    /**
     * A fragment that declares an external general entity is refused, and the entity's URL
     * is never requested. The fetch itself is the exposure at this entry point (out of band
     * file read / SSRF), whether or not the content would reach the merged XPDL.
     */
    @Test
    public void mergeDoesNotFetchExternalGeneralEntity() throws Exception {
        String processXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<!DOCTYPE xpdlFragment [ <!ENTITY xxe SYSTEM \"" + url("/entity.txt") + "\"> ]>"
                + "<WorkflowProcess Id=\"p1\"><ProcessHeader>&xxe;</ProcessHeader></WorkflowProcess>";

        assertMergeRefused(processXml);
        assertEquals(0, fetches.get(), "External entity was fetched");
        assertServerReachable("/entity.txt");
    }
}
