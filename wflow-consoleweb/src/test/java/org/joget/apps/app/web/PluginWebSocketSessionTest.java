package org.joget.apps.app.web;

import jakarta.websocket.Session;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

public class PluginWebSocketSessionTest {

    /** A plugin sees only its own connections in its own profile, never another profile's (or plugin's) users. */
    @Test
    public void testOpenSessionsScopedToPluginAndProfile() {
        Session mine = Mockito.mock(Session.class);
        Session sameScope = Mockito.mock(Session.class);
        Session otherProfile = Mockito.mock(Session.class);
        Session otherPlugin = Mockito.mock(Session.class);
        Set<Session> all = new HashSet<>();
        all.add(mine);
        all.add(sameScope);
        all.add(otherProfile);
        all.add(otherPlugin);
        for (Session s : all) {
            Mockito.when(s.getOpenSessions()).thenReturn(all);
        }
        PluginWebSocketSession view = PluginWebSocketSession.open(mine, "org.example.Chat", "tenantA");
        PluginWebSocketSession.open(sameScope, "org.example.Chat", "tenantA");
        PluginWebSocketSession.open(otherProfile, "org.example.Chat", "tenantB");
        PluginWebSocketSession.open(otherPlugin, "org.example.Other", "tenantA");

        // a plugin cannot move its own connection into another scope through the mutable user properties
        Mockito.when(mine.getUserProperties()).thenReturn(new java.util.HashMap<>());
        view.getUserProperties().put("scope", "tenantB/org.example.Chat");

        Set<Session> visible = view.getOpenSessions();
        Assertions.assertEquals(2, visible.size());
        Assertions.assertTrue(visible.contains(PluginWebSocketSession.of(mine, "org.example.Chat", "tenantA")));
        Assertions.assertTrue(visible.contains(PluginWebSocketSession.of(sameScope, "org.example.Chat", "tenantA")));
        for (Session s : visible) {
            Assertions.assertTrue(s instanceof PluginWebSocketSession, "only views are handed out");
        }

        PluginWebSocketSession.close(sameScope);
        Assertions.assertEquals(1, view.getOpenSessions().size());

        // the server container every tenant shares is never handed out
        jakarta.websocket.WebSocketContainer server = Mockito.mock(jakarta.websocket.WebSocketContainer.class);
        Mockito.when(mine.getContainer()).thenReturn(server);
        Assertions.assertNotSame(server, view.getContainer());
        try {
            view.getContainer().setDefaultMaxSessionIdleTimeout(1);
            Assertions.fail("the shared container's settings are fixed");
        } catch (UnsupportedOperationException expected) {
            // fixed
        }
    }
}
