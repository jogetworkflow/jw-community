package org.joget.apps.app.model;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Verifies that an app name never comes back from getName() as live HTML, however many times
 * the markup was entity-encoded, while ordinary names (with &, <, quotes) are kept.
 */
public class AbstractVersionedObjectNameTest {

    private static String name(String raw) {
        AppDefinition appDef = new AppDefinition();
        appDef.setName(raw);
        return appDef.getName();
    }

    private static void assertNoTag(String raw) {
        String result = name(raw);
        String lower = result != null ? result.toLowerCase() : "";
        Assertions.assertFalse(lower.contains("<img") || lower.contains("<script"), "live tag returned for " + raw + ": " + result);
    }

    @Test
    public void markupIsRemovedAtAnyEncodingDepth() {
        assertNoTag("<img src=x onerror=alert(1)>");
        assertNoTag("&lt;img src=x onerror=alert(1)&gt;");
        assertNoTag("&amp;lt;img src=x onerror=alert(1)&amp;gt;");
        assertNoTag("&amp;amp;lt;img src=x onerror=alert(1)&amp;amp;gt;");
        assertNoTag("&amp;amp;amp;lt;script&amp;amp;amp;gt;alert(1)&amp;amp;amp;lt;/script&amp;amp;amp;gt;");
        assertNoTag("App &#60;img src=x onerror=alert(1)&#62;");
        Assertions.assertEquals("App", name("App &lt;img src=x onerror=alert(1)&gt;").trim());
    }

    @Test
    public void ordinaryNamesAreKept() {
        Assertions.assertEquals("Expenses Claim", name("Expenses Claim"));
        Assertions.assertEquals("R&D Tracker", name("R&D Tracker"));
        Assertions.assertEquals("A < B", name("A < B"));
        Assertions.assertEquals("Tom's \"App\"", name("Tom's \"App\""));
        Assertions.assertEquals("Café", name("Café"));
        Assertions.assertEquals("", name(""));
        Assertions.assertNull(name(null));
    }
}
