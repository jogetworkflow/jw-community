package org.joget.plugin.base;

import jakarta.websocket.Session;

/**
 * Interface for text based Web Socket Plugin. The {@link Session} passed to each callback is scoped to this plugin:
 * its {@code getOpenSessions()} returns only this plugin's connections in the current profile (e.g. to broadcast).
 */
public interface PluginWebSocket {

    default void onOpen(Session session) {
    }

    void onMessage(String message, Session session);

    default void onClose(Session session) {
    }
    
    default void onError(Session session, Throwable throwable) {
    }
}
