package org.joget.apps.app.web;

import jakarta.websocket.Session;
import java.util.HashSet;
import java.util.Set;
import org.junit.Assert;
import org.junit.Test;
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
        Assert.assertEquals(2, visible.size());
        Assert.assertTrue(visible.contains(PluginWebSocketSession.of(mine, "org.example.Chat", "tenantA")));
        Assert.assertTrue(visible.contains(PluginWebSocketSession.of(sameScope, "org.example.Chat", "tenantA")));
        for (Session s : visible) {
            Assert.assertTrue("only views are handed out", s instanceof PluginWebSocketSession);
        }

        PluginWebSocketSession.close(sameScope);
        Assert.assertEquals(1, view.getOpenSessions().size());

        // the server container every tenant shares is never handed out
        jakarta.websocket.WebSocketContainer server = Mockito.mock(jakarta.websocket.WebSocketContainer.class);
        Mockito.when(mine.getContainer()).thenReturn(server);
        Assert.assertNotSame(server, view.getContainer());
        try {
            view.getContainer().setDefaultMaxSessionIdleTimeout(1);
            Assert.fail("the shared container's settings are fixed");
        } catch (UnsupportedOperationException expected) {
            // fixed
        }
    }
}
