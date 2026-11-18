package org.joget.web.presence;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Presence debug logs refer to sessions by a short hash, never by the session id itself.
 */
public class PresenceManagerSessionRefTest {

    @Test
    public void sessionIdNotExposed() {
        String sessionId = "9CFA7C1D6D05E659BF22BA4BD8E3AA84";
        String ref = PresenceManager.sessionRef(sessionId);
        Assertions.assertEquals(8, ref.length());
        Assertions.assertFalse(sessionId.contains(ref));
        Assertions.assertFalse(ref.contains(sessionId));
        // stable, so log lines for the same session can still be correlated
        Assertions.assertEquals(ref, PresenceManager.sessionRef(sessionId));
        Assertions.assertNotEquals(ref, PresenceManager.sessionRef("0000000000000000000000000000000A"));
    }

    @Test
    public void nullSession() {
        Assertions.assertEquals("null", PresenceManager.sessionRef(null));
    }
}
