package org.joget.apps.app.security;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.springframework.web.util.pattern.PathPatternParser;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Guards the Spring Security 7 request-matcher configuration in applicationContext.xml.
 *
 * <p>Spring Security 7 removed {@code MatcherType.ant}, and the surviving {@code path} matcher
 * cannot be named explicitly because the Spring Security 7.2 schema (spring-security.xsd) still
 * enumerates only [mvc, ant, regex, ciRegex]. The attribute is therefore omitted so the default PathPattern
 * matcher applies. PathPattern rejects {@code **} outside the start or end of a pattern, so the
 * handful of patterns that need mid-pattern {@code **} are routed through
 * {@code request-matcher-ref} to an {@code AntRequestMatcher} bean.
 *
 * <p>Each assertion here corresponds to a way that arrangement can be broken and only fail at
 * application startup.
 */
class SecurityConfigMatcherTest {

    private static final String CONFIG = "/applicationContext.xml";
    private static final String ANT_MATCHER_CLASS = "org.joget.commons.spring.security.AntRequestMatcher";

    private static Document document;

    @BeforeAll
    static void loadConfig() throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        // parse as plain XML: no schema fetch, no bean instantiation
        try (InputStream in = SecurityConfigMatcherTest.class.getResourceAsStream(CONFIG)) {
            assertNotNull(in, CONFIG + " must be on the test classpath");
            document = factory.newDocumentBuilder().parse(in);
        }
    }

    private static List<Element> elements(String localName) {
        NodeList nodes = document.getElementsByTagNameNS("*", localName);
        List<Element> found = new ArrayList<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            found.add((Element) nodes.item(i));
        }
        return found;
    }

    /**
     * request-matcher="ant" throws "No enum constant ...MatcherType.ant" and
     * request-matcher="path" fails XSD validation, so the attribute must be absent entirely.
     */
    @Test
    void httpElementDeclaresNoRequestMatcherAttribute() {
        List<Element> http = elements("http");
        assertFalse(http.isEmpty(), "expected a <security:http> element");
        for (Element element : http) {
            String declared = element.getAttribute("request-matcher");
            assertTrue(declared.isEmpty(),
                    "<security:http> must not declare request-matcher (found '" + declared
                            + "'). 'ant' is not a MatcherType in Spring Security 7 and 'path' is "
                            + "not in spring-security.xsd; omit it to get the PathPattern default.");
        }
    }

    @Test
    void everyInterceptUrlDeclaresExactlyOneMatcher() {
        for (Element rule : elements("intercept-url")) {
            boolean hasPattern = !rule.getAttribute("pattern").isEmpty();
            boolean hasRef = !rule.getAttribute("request-matcher-ref").isEmpty();
            assertTrue(hasPattern ^ hasRef,
                    "each <intercept-url> needs exactly one of pattern / request-matcher-ref, but "
                            + describe(rule) + " has pattern=" + hasPattern + " ref=" + hasRef);
        }
    }

    /**
     * The regression that breaks startup: adding a pattern with a mid-pattern "**" while still
     * using pattern= instead of request-matcher-ref.
     */
    @Test
    void everyInlinePatternIsParseableByPathPattern() {
        PathPatternParser parser = new PathPatternParser();
        List<String> rejected = new ArrayList<>();
        for (Element rule : elements("intercept-url")) {
            String pattern = rule.getAttribute("pattern");
            if (pattern.isEmpty()) {
                continue;
            }
            try {
                parser.parse(pattern);
            } catch (RuntimeException e) {
                rejected.add(pattern + "  (" + e.getMessage() + ")");
            }
        }
        if (!rejected.isEmpty()) {
            fail("PathPattern cannot express these intercept-url patterns, so they must move to a "
                    + "request-matcher-ref pointing at an AntRequestMatcher bean:\n  "
                    + String.join("\n  ", rejected));
        }
    }

    /** Also guard the chain-level pattern on <security:http> itself. */
    @Test
    void httpChainPatternIsParseableByPathPattern() {
        PathPatternParser parser = new PathPatternParser();
        for (Element element : elements("http")) {
            String pattern = element.getAttribute("pattern");
            if (!pattern.isEmpty()) {
                parser.parse(pattern);
            }
        }
    }

    @Test
    void everyMatcherRefResolvesToAnAntRequestMatcherBean() {
        Set<String> declared = antMatcherBeanIds();
        for (Element rule : elements("intercept-url")) {
            String ref = rule.getAttribute("request-matcher-ref");
            if (!ref.isEmpty()) {
                assertTrue(declared.contains(ref),
                        "request-matcher-ref '" + ref + "' on " + describe(rule)
                                + " does not resolve to a declared " + ANT_MATCHER_CLASS + " bean");
            }
        }
    }

    /** An unreferenced matcher bean means a rule lost its ref and silently fell through. */
    @Test
    void everyAntRequestMatcherBeanIsReferenced() {
        Set<String> referenced = new LinkedHashSet<>();
        for (Element rule : elements("intercept-url")) {
            String ref = rule.getAttribute("request-matcher-ref");
            if (!ref.isEmpty()) {
                referenced.add(ref);
            }
        }
        assertEquals(antMatcherBeanIds(), referenced,
                "every AntRequestMatcher bean must back an intercept-url, and vice versa");
    }

    /**
     * An AntRequestMatcher is only justified where PathPattern genuinely cannot express the
     * pattern. Anything else belongs on pattern= so it uses the standard matcher.
     */
    @Test
    void antRequestMatcherBeansOnlyCarryPatternsPathPatternRejects() {
        PathPatternParser parser = new PathPatternParser();
        for (Element bean : elements("bean")) {
            if (!ANT_MATCHER_CLASS.equals(bean.getAttribute("class"))) {
                continue;
            }
            String pattern = constructorArgValue(bean);
            assertNotNull(pattern, "AntRequestMatcher bean '" + bean.getAttribute("id")
                    + "' must declare its pattern as a constructor-arg value");
            boolean pathPatternAccepts;
            try {
                parser.parse(pattern);
                pathPatternAccepts = true;
            } catch (RuntimeException e) {
                pathPatternAccepts = false;
            }
            assertFalse(pathPatternAccepts,
                    "PathPattern accepts '" + pattern + "', so bean '" + bean.getAttribute("id")
                            + "' is unnecessary - use pattern= on the intercept-url instead");
        }
    }

    /**
     * The security schema location must be one that a spring.schemas file on the classpath maps to
     * a schema in the jar; any other is fetched over the network at every startup. It must also be
     * the unversioned spring-security.xsd: Spring Security refuses a versioned schema of an older
     * minor version at startup (7.2 refuses spring-security-7.1.xsd).
     */
    @Test
    void securitySchemaLocationResolvesFromTheJarNotTheNetwork() throws Exception {
        String schemaLocation = document.getDocumentElement()
                .getAttributeNS("http://www.w3.org/2001/XMLSchema-instance", "schemaLocation");
        assertFalse(schemaLocation.isEmpty(), "expected an xsi:schemaLocation on <beans>");
        String[] pairs = schemaLocation.trim().split("\\s+");
        String securityLocation = null;
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            if ("http://www.springframework.org/schema/security".equals(pairs[i])) {
                securityLocation = pairs[i + 1];
            }
        }
        assertNotNull(securityLocation, "expected the security namespace in xsi:schemaLocation");
        assertTrue(securityLocation.endsWith("/spring-security.xsd"),
                "use the unversioned spring-security.xsd, found " + securityLocation);

        Set<String> mapped = new LinkedHashSet<>();
        java.util.Enumeration<java.net.URL> files = SecurityConfigMatcherTest.class.getClassLoader()
                .getResources("META-INF/spring.schemas");
        while (files.hasMoreElements()) {
            try (InputStream in = files.nextElement().openStream()) {
                java.util.Properties schemas = new java.util.Properties();
                schemas.load(in);
                mapped.addAll(schemas.stringPropertyNames());
            }
        }
        assertTrue(mapped.contains(securityLocation),
                securityLocation + " is not in any spring.schemas, so startup would fetch it over the network");
    }

    private static Set<String> antMatcherBeanIds() {
        Set<String> ids = new LinkedHashSet<>();
        for (Element bean : elements("bean")) {
            if (ANT_MATCHER_CLASS.equals(bean.getAttribute("class"))) {
                ids.add(bean.getAttribute("id"));
            }
        }
        return ids;
    }

    private static String constructorArgValue(Element bean) {
        NodeList args = bean.getElementsByTagNameNS("*", "constructor-arg");
        for (int i = 0; i < args.getLength(); i++) {
            String value = ((Element) args.item(i)).getAttribute("value");
            if (!value.isEmpty()) {
                return value;
            }
        }
        return null;
    }

    private static String describe(Element rule) {
        String pattern = rule.getAttribute("pattern");
        String ref = rule.getAttribute("request-matcher-ref");
        return "<intercept-url " + (pattern.isEmpty() ? "request-matcher-ref='" + ref : "pattern='" + pattern) + "'>";
    }
}
