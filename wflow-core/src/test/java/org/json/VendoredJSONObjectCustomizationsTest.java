package org.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Locks the Joget customizations carried by the vendored org.json JSONObject
 * ({@code wflow-core/src/main/java/org/json/JSONObject.java}), which shadows the
 * {@code org.json:json} jar at runtime (it loads from {@code WEB-INF/classes},
 * ahead of {@code WEB-INF/lib/json-*.jar}).
 *
 * <p>These assertions guard against a future org.json version bump silently
 * dropping a customization or re-opening CVE-2026-59171 (#2548). If the vendored
 * file is ever re-derived from a new upstream release, re-apply whatever makes
 * these pass. The defensive null guard in {@code getKeyNameFromMethod}
 * (customization #3) is not asserted here: the null it guards cannot occur
 * through the public API, so there is no meaningful behavioural test for it.
 */
public class VendoredJSONObjectCustomizationsTest {

    /** Customization #1: duplicate keys are tolerated (overwrite, last value wins). */
    @Test
    public void duplicateKeys_tolerated_lastWins() {
        JSONObject o = new JSONObject("{\"a\":1,\"a\":2}");
        assertEquals(1, o.length(), "duplicate keys must collapse to one");
        assertEquals(2, o.getInt("a"), "last value must win");
    }

    /**
     * Customization #1, nested: the exact DX 8 beta artifact (duplicate "__" keys)
     * that caused the regression in #2548 must still parse without throwing.
     */
    @Test
    public void duplicateKeys_tolerated_dx8BetaUserviewArtifact() {
        JSONObject o = new JSONObject("{\"setting\":{\"properties\":{\"__\":\"\",\"__\":\"\",\"id\":\"home\"}}}");
        assertEquals("home", o.getJSONObject("setting").getJSONObject("properties").getString("id"));
    }

    /** Customization #2: getString returns the String form of non-String values. */
    @Test
    public void getString_coercesNonStringValues() {
        JSONObject o = new JSONObject("{\"i\":42,\"b\":true,\"d\":3.5}");
        assertEquals("42", o.getString("i"));
        assertEquals("true", o.getString("b"));
        assertEquals("3.5", o.getString("d"));
    }

    /**
     * CVE-2026-59171: an over-long numeric literal must be kept as a String, not
     * converted to an unbounded BigInteger (the 20260719 default numeric-length
     * cap of 1000 chars). This is the fix; losing it re-opens the DoS.
     */
    @Test
    public void overlongNumericLiteral_keptAsString_notBigInteger() {
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < 2000; i++) {
            digits.append('9');
        }
        Object v = new JSONObject("{\"v\":" + digits + "}").get("v");
        assertTrue(v instanceof String, "a >1000-char numeric literal must stay a String (CVE-2026-59171 cap), was "
                + v.getClass().getName());
    }

    /** The cap must not be over-applied: a normal short number is still a Number. */
    @Test
    public void shortNumericLiteral_stillNumber() {
        Object v = new JSONObject("{\"v\":12345}").get("v");
        assertTrue(v instanceof Number,
                "a short numeric literal must still be a Number, was " + v.getClass().getName());
        assertEquals(12345, new JSONObject("{\"v\":12345}").getInt("v"));
    }
}
