package org.joget.apps.app.web;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import jakarta.websocket.Session;
import org.joget.commons.util.HostManager;
import org.joget.plugin.base.PluginWebSocket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class WebSocketPluginEndpointTest {

    private Session session;

    @BeforeEach
    public void setUp() {
        HostManager.setCurrentProfile(null);
        session = stubSession();
    }

    @AfterEach
    public void tearDown() {
        HostManager.setCurrentProfile(null);
    }

    /**
     * On an abrupt disconnect the container dispatches onError and then onClose. The plugin's onClose is where it
     * releases the session, so it must still be called after onError.
     */
    @Test
    public void onErrorThenOnCloseDispatchesPluginOnClose() throws Exception {
        RecordingPlugin plugin = new RecordingPlugin();
        WebSocketPluginEndpoint endpoint = endpointWithPlugin(plugin);

        endpoint.onError(session, new IOException("Connection reset by peer"));
        endpoint.onClose(session);

        assertEquals(1, plugin.errorCount.get());
        assertEquals(1, plugin.closeCount.get());
    }

    /**
     * The plugin's own write in onError can fail on the closing connection, and the container then dispatches onError
     * and onClose again from inside that write, before the outer onError returns.
     */
    @Test
    public void onCloseNestedInsidePluginOnErrorDispatchesPluginOnClose() throws Exception {
        final AtomicReference<WebSocketPluginEndpoint> endpoint = new AtomicReference<WebSocketPluginEndpoint>();
        final AtomicBoolean nested = new AtomicBoolean();
        RecordingPlugin plugin = new RecordingPlugin() {
            @Override
            public void onError(Session session, Throwable throwable) {
                super.onError(session, throwable);
                if (nested.compareAndSet(false, true)) {
                    endpoint.get().onError(session, new IOException("Broken pipe"));
                    try {
                        endpoint.get().onClose(session);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }
            }
        };
        endpoint.set(endpointWithPlugin(plugin));

        endpoint.get().onError(session, new IOException("Connection reset by peer"));

        assertEquals(2, plugin.errorCount.get());
        assertEquals(1, plugin.closeCount.get());
    }

    @Test
    public void onCloseDispatchesPluginOnCloseOnlyOnce() throws Exception {
        RecordingPlugin plugin = new RecordingPlugin();
        WebSocketPluginEndpoint endpoint = endpointWithPlugin(plugin);

        endpoint.onClose(session);
        endpoint.onClose(session);

        assertEquals(1, plugin.closeCount.get());
    }

    @Test
    public void onMessageAfterOnCloseIsNotDispatched() throws Exception {
        RecordingPlugin plugin = new RecordingPlugin();
        WebSocketPluginEndpoint endpoint = endpointWithPlugin(plugin);

        endpoint.onMessage("before", session);
        endpoint.onClose(session);
        endpoint.onMessage("after", session);

        assertEquals(1, plugin.messageCount.get());
    }

    /**
     * onOpen throws before the plugin is set when the plugin cannot be loaded, and the container still dispatches
     * onError/onClose on that endpoint instance.
     */
    @Test
    public void callbacksWithoutPluginDoNotThrow() throws Exception {
        WebSocketPluginEndpoint endpoint = new WebSocketPluginEndpoint();

        endpoint.onMessage("message", session);
        endpoint.onError(session, new IOException("Error loading plugin"));
        endpoint.onClose(session);
    }

    /**
     * The container's onError can race an onClose dispatched on a plugin thread whose blocking write failed.
     */
    @Test
    public void concurrentOnErrorAndOnCloseDispatchesPluginOnCloseExactlyOnce() throws Exception {
        final int threads = 8;
        final int iterations = 100;
        final IOException error = new IOException("Connection reset by peer");
        error.setStackTrace(new StackTraceElement[0]);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            for (int i = 0; i < iterations; i++) {
                RecordingPlugin plugin = new RecordingPlugin();
                final WebSocketPluginEndpoint endpoint = endpointWithPlugin(plugin);
                final CountDownLatch start = new CountDownLatch(1);

                List<Future<Void>> futures = new ArrayList<Future<Void>>();
                for (int t = 0; t < threads; t++) {
                    final boolean close = t % 2 == 0;
                    futures.add(executor.submit(new Callable<Void>() {
                        @Override
                        public Void call() throws Exception {
                            start.await();
                            if (close) {
                                endpoint.onClose(session);
                            } else {
                                endpoint.onError(session, error);
                            }
                            return null;
                        }
                    }));
                }
                start.countDown();
                for (Future<Void> future : futures) {
                    future.get(10, TimeUnit.SECONDS);
                }

                assertEquals(1, plugin.closeCount.get(), "iteration " + i);
            }
        } finally {
            executor.shutdownNow();
        }
        assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
    }

    @SuppressWarnings("unchecked")
    private WebSocketPluginEndpoint endpointWithPlugin(PluginWebSocket plugin) throws Exception {
        //onOpen needs a Spring ApplicationContext and PluginManager to resolve the plugin, so set it directly
        WebSocketPluginEndpoint endpoint = new WebSocketPluginEndpoint();
        Field field = WebSocketPluginEndpoint.class.getDeclaredField("plugin");
        field.setAccessible(true);
        ((AtomicReference<PluginWebSocket>) field.get(endpoint)).set(plugin);
        return endpoint;
    }

    private Session stubSession() {
        final HashMap<String, Object> userProperties = new HashMap<String, Object>();
        return (Session) Proxy.newProxyInstance(Session.class.getClassLoader(), new Class<?>[]{Session.class}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getId":
                    return "test-session";
                case "getUserProperties":
                    return userProperties;
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                case "toString":
                    return "StubSession";
                default:
                    throw new UnsupportedOperationException(method.getName());
            }
        });
    }

    private static class RecordingPlugin implements PluginWebSocket {

        private final AtomicInteger messageCount = new AtomicInteger();
        private final AtomicInteger closeCount = new AtomicInteger();
        private final AtomicInteger errorCount = new AtomicInteger();

        @Override
        public void onMessage(String message, Session session) {
            messageCount.incrementAndGet();
        }

        @Override
        public void onClose(Session session) {
            closeCount.incrementAndGet();
        }

        @Override
        public void onError(Session session, Throwable throwable) {
            errorCount.incrementAndGet();
        }
    }
}
