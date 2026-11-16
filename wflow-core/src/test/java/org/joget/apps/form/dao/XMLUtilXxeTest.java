package org.joget.apps.form.dao;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import javax.xml.parsers.DocumentBuilder;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Verifies that the XML parsing helpers never resolve external entities.
 */
public class XMLUtilXxeTest {

    private static final String SECRET = "TOP_SECRET_XXE_PAYLOAD";

    private File createSecretFile() throws Exception {
        File secret = File.createTempFile("xxe-secret", ".txt");
        secret.deleteOnExit();
        Files.write(secret.toPath(), SECRET.getBytes(StandardCharsets.UTF_8));
        return secret;
    }

    private String xxeXml(File secret) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<!DOCTYPE data [ <!ENTITY xxe SYSTEM \"" + secret.toURI().toString() + "\"> ]>"
                + "<data>&xxe;</data>";
    }

    private String textContent(Document doc) {
        return doc.getDocumentElement().getTextContent();
    }

    @Test
    public void loadDocumentFromFileDoesNotResolveExternalEntity() throws Exception {
        File secret = createSecretFile();
        File xml = File.createTempFile("xxe-payload", ".xml");
        xml.deleteOnExit();
        Files.write(xml.toPath(), xxeXml(secret).getBytes(StandardCharsets.UTF_8));

        Document doc = XMLUtil.loadDocument(xml.getAbsolutePath());
        assertNotNull(doc);
        assertEquals("", textContent(doc), "External entity was resolved");
    }

    @Test
    public void loadDocumentFromStreamDoesNotResolveExternalEntity() throws Exception {
        File secret = createSecretFile();
        Document doc = XMLUtil.loadDocument(new ByteArrayInputStream(xxeXml(secret).getBytes(StandardCharsets.UTF_8)));
        assertNotNull(doc);
        assertEquals("", textContent(doc), "External entity was resolved");
    }

    /**
     * The XPDL merge parses with a namespace aware builder.
     */
    @Test
    public void namespaceAwareSecureBuilderDoesNotResolveExternalEntity() throws Exception {
        File secret = createSecretFile();
        DocumentBuilder builder = XMLUtil.newSecureDocumentBuilder(true);
        Document doc = builder.parse(new ByteArrayInputStream(xxeXml(secret).getBytes(StandardCharsets.UTF_8)));
        assertEquals("", textContent(doc), "External entity was resolved");
    }

    /**
     * An external DTD subset can declare entities of its own, so the document must parse
     * with that declaration never read: the entity stays unresolved instead of being
     * replaced by whatever the external subset says.
     */
    @Test
    public void secureBuilderDoesNotLoadExternalDtd() throws Exception {
        File dtd = File.createTempFile("xxe-external", ".dtd");
        dtd.deleteOnExit();
        Files.write(dtd.toPath(), ("<!ENTITY inj \"" + SECRET + "\">").getBytes(StandardCharsets.UTF_8));

        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<!DOCTYPE data SYSTEM \"" + dtd.toURI().toString() + "\">"
                + "<data>&inj;</data>";

        DocumentBuilder builder = XMLUtil.newSecureDocumentBuilder();
        Document doc = builder.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        assertEquals("", textContent(doc), "External DTD was loaded");
    }

    /**
     * The PDF generation path feeds XHTML with an HTML5 doctype into the secure builder,
     * so DOCTYPE declarations must remain parseable.
     */
    @Test
    public void secureBuilderParsesHtml5Doctype() throws Exception {
        String xhtml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<!DOCTYPE html>"
                + "<html><head></head><body>content</body></html>";

        DocumentBuilder builder = XMLUtil.newSecureDocumentBuilder();
        Document doc = builder.parse(new ByteArrayInputStream(xhtml.getBytes(StandardCharsets.UTF_8)));
        assertEquals("content", textContent(doc));
        //XMLUtil.saveDocument dereferences getDoctype() without a null check
        assertNotNull(doc.getDoctype(), "DOCTYPE node was dropped");
    }
}
