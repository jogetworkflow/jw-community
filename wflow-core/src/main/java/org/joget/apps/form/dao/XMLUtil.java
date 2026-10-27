package org.joget.apps.form.dao;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.w3c.dom.Document;
import org.xml.sax.SAXException;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.Transformer;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.dom.DOMSource;
import java.io.IOException;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.StringReader;
import javax.xml.XMLConstants;
import org.joget.commons.util.LogUtil;
import org.xml.sax.EntityResolver;
import org.xml.sax.InputSource;

public class XMLUtil {

    /**
     * Shared entity resolver which refuses to resolve any external entity, to prevent
     * XML External Entity (XXE) attacks. Every entity reference is resolved to an empty
     * document instead of being fetched from the network or the file system.
     */
    public static final EntityResolver EMPTY_ENTITY_RESOLVER = new EntityResolver() {

        public InputSource resolveEntity(String publicId, String systemId) throws SAXException, IOException {
            return new InputSource(new StringReader(""));
        }
    };

    /**
     * Creates a namespace unaware DocumentBuilder with external entity resolution disabled.
     * @return a DocumentBuilder which resolves no external DTD or entity
     * @throws ParserConfigurationException if the parser cannot be created at all
     */
    public static DocumentBuilder newSecureDocumentBuilder() throws ParserConfigurationException {
        return newSecureDocumentBuilder(false);
    }

    /**
     * Creates a DocumentBuilder with external entity resolution disabled (XXE hardening).
     * DOCTYPE declarations are still accepted, since supported formats such as XPDL and
     * XHTML may declare one, but no external DTD, general entity or parameter entity is
     * ever loaded and XInclude processing is off.
     * @param namespaceAware whether the parser is namespace aware
     * @return a DocumentBuilder which resolves no external DTD or entity
     * @throws ParserConfigurationException if the parser cannot be created at all
     */
    public static DocumentBuilder newSecureDocumentBuilder(boolean namespaceAware) throws ParserConfigurationException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(namespaceAware);
        factory.setValidating(false);
        factory.setExpandEntityReferences(false);
        setFeature(factory, XMLConstants.FEATURE_SECURE_PROCESSING, true);
        setFeature(factory, "http://xml.org/sax/features/external-general-entities", false);
        setFeature(factory, "http://xml.org/sax/features/external-parameter-entities", false);
        setFeature(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        try {
            factory.setXIncludeAware(false);
        } catch (UnsupportedOperationException e) {
            LogUtil.warn(XMLUtil.class.getName(), "XInclude configuration not supported by the XML parser");
        }

        DocumentBuilder builder = factory.newDocumentBuilder();
        builder.setEntityResolver(EMPTY_ENTITY_RESOLVER);
        return builder;
    }

    private static void setFeature(DocumentBuilderFactory factory, String feature, boolean value) {
        try {
            factory.setFeature(feature, value);
        } catch (ParserConfigurationException e) {
            //the parser implementation does not support the feature, so the hardening it
            //contributes is not applied. EMPTY_ENTITY_RESOLVER still refuses every external
            //entity, but the degradation is worth seeing at a normal log level.
            LogUtil.warn(XMLUtil.class.getName(), "Unsupported XML parser feature : " + feature);
        }
    }

    public static void removeChildren(Node node) {
        NodeList childNodes = node.getChildNodes();
        int length = childNodes.getLength();
        for (int i = length - 1; i > -1; i--) {
            node.removeChild(childNodes.item(i));
        }
    }

    public static Document loadDocument(String file)
            throws ParserConfigurationException, SAXException, IOException {

        DocumentBuilder builder = newSecureDocumentBuilder();
        return builder.parse(file);
    }

    public static Document loadDocument(InputStream is)
            throws ParserConfigurationException, SAXException, IOException {

        DocumentBuilder builder = newSecureDocumentBuilder();
        return builder.parse(is);
    }

    public static void saveDocument(Document dom, String file)
            throws TransformerException, IOException {

        TransformerFactory tf = TransformerFactory.newInstance();
        Transformer transformer = tf.newTransformer();

        transformer.setOutputProperty(OutputKeys.DOCTYPE_PUBLIC, dom.getDoctype().getPublicId());
        transformer.setOutputProperty(OutputKeys.DOCTYPE_SYSTEM, dom.getDoctype().getSystemId());

        DOMSource source = new DOMSource(dom);
        StreamResult result = new StreamResult();

        FileOutputStream outputStream = null;

        try {
            outputStream = new FileOutputStream(file);
            result.setOutputStream(outputStream);
            transformer.transform(source, result);
            outputStream.flush();
        } finally {
            if (outputStream != null) {
                outputStream.close();
            }
        }
    }
    
    public static InputStream documentToInputStream(Document doc)
            throws TransformerException, IOException {
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        DOMSource xmlSource = new DOMSource(doc);
        StreamResult outputTarget = new StreamResult(outputStream);
        TransformerFactory.newInstance().newTransformer().transform(xmlSource, outputTarget);
        InputStream is = new ByteArrayInputStream(outputStream.toByteArray());
        return is;
    }    
}
