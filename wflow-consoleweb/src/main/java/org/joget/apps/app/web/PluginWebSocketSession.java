package org.joget.apps.app.web;

import jakarta.websocket.CloseReason;
import jakarta.websocket.Extension;
import jakarta.websocket.MessageHandler;
import jakarta.websocket.RemoteEndpoint;
import jakarta.websocket.Session;
import jakarta.websocket.WebSocketContainer;
import java.io.IOException;
import java.net.URI;
import java.security.Principal;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * The websocket session a {@link org.joget.plugin.base.PluginWebSocket} is handed. Every plugin of every profile shares
 * the one {@code /web/socket/plugin/{className}} endpoint, so the container's own {@link Session#getOpenSessions()}
 * returns all their connections, each carrying its user's HttpSession; this view returns only the connections of the
 * same plugin in the same profile, as views too. The scope of each connection is kept here, not in its mutable user
 * properties, so a plugin cannot place its own connection into another profile's scope.
 */
public final class PluginWebSocketSession implements Session {

    private static final Map<Session, String> SCOPES = Collections.synchronizedMap(new WeakHashMap<>());

    // one client container per scope, so a plugin's own client connections neither share another scope's container nor
    // pile up a container per call
    private static final Map<String, WebSocketContainer> CLIENTS = new java.util.concurrent.ConcurrentHashMap<>();

    private final Session delegate;
    private final String scope;

    private PluginWebSocketSession(Session delegate, String scope) {
        this.delegate = delegate;
        this.scope = scope;
    }

    /** Records the connection's scope when it opens and returns its view. */
    static PluginWebSocketSession open(Session session, String className, String profile) {
        String scope = profile + "/" + className;
        SCOPES.put(session, scope);
        return new PluginWebSocketSession(session, scope);
    }

    /** The view of an open connection, or of a connection whose scope was already dropped (still scoped by the caller). */
    static PluginWebSocketSession of(Session session, String className, String profile) {
        return new PluginWebSocketSession(session, profile + "/" + className);
    }

    static void close(Session session) {
        SCOPES.remove(session);
    }

    @Override
    public Set<Session> getOpenSessions() {
        Set<Session> scoped = new HashSet<>();
        for (Session s : delegate.getOpenSessions()) {
            if (scope.equals(SCOPES.get(s))) {
                scoped.add(new PluginWebSocketSession(s, scope));
            }
        }
        return scoped;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof PluginWebSocketSession && ((PluginWebSocketSession) o).delegate.equals(delegate);
    }

    @Override
    public int hashCode() {
        return delegate.hashCode();
    }

    @Override
    public String toString() {
        return "PluginWebSocketSession[" + delegate.getId() + "]";
    }

    /**
     * Not the server container every tenant shares (its endpoint mappings and their per-endpoint configuration reach
     * every other tenant's connections): a client-only view whose connections use a container of their own.
     */
    @Override
    public WebSocketContainer getContainer() {
        return new ClientContainerView(delegate.getContainer(), scope);
    }

    private static final class ClientContainerView implements WebSocketContainer {
        private final WebSocketContainer shared;
        private final String scope;

        ClientContainerView(WebSocketContainer shared, String scope) {
            this.shared = shared;
            this.scope = scope;
        }

        private WebSocketContainer client() {
            return CLIENTS.computeIfAbsent(scope, s -> jakarta.websocket.ContainerProvider.getWebSocketContainer());
        }

        @Override
        public long getDefaultAsyncSendTimeout() {
            return shared.getDefaultAsyncSendTimeout();
        }

        @Override
        public void setAsyncSendTimeout(long timeout) {
            throw new UnsupportedOperationException("The shared websocket container cannot be reconfigured");
        }

        @Override
        public Session connectToServer(Object annotatedEndpointInstance, URI path)
                throws jakarta.websocket.DeploymentException, IOException {
            return client().connectToServer(annotatedEndpointInstance, path);
        }

        @Override
        public Session connectToServer(Class<?> annotatedEndpointClass, URI path)
                throws jakarta.websocket.DeploymentException, IOException {
            return client().connectToServer(annotatedEndpointClass, path);
        }

        @Override
        public Session connectToServer(jakarta.websocket.Endpoint endpointInstance, jakarta.websocket.ClientEndpointConfig cec,
                URI path) throws jakarta.websocket.DeploymentException, IOException {
            return client().connectToServer(endpointInstance, cec, path);
        }

        @Override
        public Session connectToServer(Class<? extends jakarta.websocket.Endpoint> endpointClass,
                jakarta.websocket.ClientEndpointConfig cec, URI path) throws jakarta.websocket.DeploymentException, IOException {
            return client().connectToServer(endpointClass, cec, path);
        }

        @Override
        public long getDefaultMaxSessionIdleTimeout() {
            return shared.getDefaultMaxSessionIdleTimeout();
        }

        @Override
        public void setDefaultMaxSessionIdleTimeout(long timeout) {
            throw new UnsupportedOperationException("The shared websocket container cannot be reconfigured");
        }

        @Override
        public int getDefaultMaxBinaryMessageBufferSize() {
            return shared.getDefaultMaxBinaryMessageBufferSize();
        }

        @Override
        public void setDefaultMaxBinaryMessageBufferSize(int max) {
            throw new UnsupportedOperationException("The shared websocket container cannot be reconfigured");
        }

        @Override
        public int getDefaultMaxTextMessageBufferSize() {
            return shared.getDefaultMaxTextMessageBufferSize();
        }

        @Override
        public void setDefaultMaxTextMessageBufferSize(int max) {
            throw new UnsupportedOperationException("The shared websocket container cannot be reconfigured");
        }

        @Override
        public Set<Extension> getInstalledExtensions() {
            return shared.getInstalledExtensions();
        }
    }

    @Override
    public void addMessageHandler(MessageHandler handler) throws IllegalStateException {
        delegate.addMessageHandler(handler);
    }

    @Override
    public <T> void addMessageHandler(Class<T> clazz, MessageHandler.Whole<T> handler) {
        delegate.addMessageHandler(clazz, handler);
    }

    @Override
    public <T> void addMessageHandler(Class<T> clazz, MessageHandler.Partial<T> handler) {
        delegate.addMessageHandler(clazz, handler);
    }

    @Override
    public Set<MessageHandler> getMessageHandlers() {
        return delegate.getMessageHandlers();
    }

    @Override
    public void removeMessageHandler(MessageHandler handler) {
        delegate.removeMessageHandler(handler);
    }

    @Override
    public String getProtocolVersion() {
        return delegate.getProtocolVersion();
    }

    @Override
    public String getNegotiatedSubprotocol() {
        return delegate.getNegotiatedSubprotocol();
    }

    @Override
    public List<Extension> getNegotiatedExtensions() {
        return delegate.getNegotiatedExtensions();
    }

    @Override
    public boolean isSecure() {
        return delegate.isSecure();
    }

    @Override
    public boolean isOpen() {
        return delegate.isOpen();
    }

    @Override
    public long getMaxIdleTimeout() {
        return delegate.getMaxIdleTimeout();
    }

    @Override
    public void setMaxIdleTimeout(long milliseconds) {
        delegate.setMaxIdleTimeout(milliseconds);
    }

    @Override
    public void setMaxBinaryMessageBufferSize(int length) {
        delegate.setMaxBinaryMessageBufferSize(length);
    }

    @Override
    public int getMaxBinaryMessageBufferSize() {
        return delegate.getMaxBinaryMessageBufferSize();
    }

    @Override
    public void setMaxTextMessageBufferSize(int length) {
        delegate.setMaxTextMessageBufferSize(length);
    }

    @Override
    public int getMaxTextMessageBufferSize() {
        return delegate.getMaxTextMessageBufferSize();
    }

    @Override
    public RemoteEndpoint.Async getAsyncRemote() {
        return delegate.getAsyncRemote();
    }

    @Override
    public RemoteEndpoint.Basic getBasicRemote() {
        return delegate.getBasicRemote();
    }

    @Override
    public String getId() {
        return delegate.getId();
    }

    @Override
    public void close() throws IOException {
        delegate.close();
    }

    @Override
    public void close(CloseReason closeReason) throws IOException {
        delegate.close(closeReason);
    }

    @Override
    public URI getRequestURI() {
        return delegate.getRequestURI();
    }

    @Override
    public Map<String, List<String>> getRequestParameterMap() {
        return delegate.getRequestParameterMap();
    }

    @Override
    public String getQueryString() {
        return delegate.getQueryString();
    }

    @Override
    public Map<String, String> getPathParameters() {
        return delegate.getPathParameters();
    }

    @Override
    public Map<String, Object> getUserProperties() {
        return delegate.getUserProperties();
    }

    @Override
    public Principal getUserPrincipal() {
        return delegate.getUserPrincipal();
    }
}
