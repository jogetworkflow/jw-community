package org.joget.commons.util;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.Lifecycle;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.support.GenericApplicationContext;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;

/**
 * #2475: background work asks {@link ApplicationContextState#isRefreshed} before it touches the
 * context, so the answer must be false for the whole refresh and true only after it, and once true
 * it must stay true until the context is closed: no lifecycle call may turn it off.
 */
public class TestApplicationContextState {

    /** A context with the platform's listener bean, as in commonsApplicationContext.xml. */
    private static GenericApplicationContext contextWithListener() {
        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean("applicationContextStateListener", ApplicationContextState.RefreshListener.class);
        return context;
    }

    @Test
    public void nullIsNotRefreshed() {
        Assertions.assertFalse(ApplicationContextState.isRefreshed(null));
    }

    @Test
    public void followsTheRefreshAndCloseOfTheContext() {
        GenericApplicationContext context = new GenericApplicationContext();
        Assertions.assertFalse(ApplicationContextState.isRefreshed(context), "before refresh()");
        context.refresh();
        Assertions.assertTrue(ApplicationContextState.isRefreshed(context), "after refresh()");
        context.close();
        Assertions.assertFalse(ApplicationContextState.isRefreshed(context), "after close()");
    }

    /**
     * The case that matters: a bean created during the refresh (where the governance, deadline and
     * settings threads are started) must see "not refreshed".
     */
    @Test
    public void isNotRefreshedWhileBeansAreBeingCreated() {
        final GenericApplicationContext context = contextWithListener();
        final AtomicReference<Boolean> seen = new AtomicReference<Boolean>();
        context.registerBean("probe", InitializingBean.class, () -> new InitializingBean() {
            @Override
            public void afterPropertiesSet() {
                seen.set(ApplicationContextState.isRefreshed(context));
            }
        });
        context.refresh();
        try {
            Assertions.assertEquals(Boolean.FALSE, seen.get(), "value seen by a bean created during refresh()");
            Assertions.assertTrue(ApplicationContextState.isRefreshed(context));
        } finally {
            context.close();
        }
    }

    /**
     * The "lifecycleProcessor" singleton (and the context itself) can be stopped by any holder of the
     * context while it goes on serving beans. That must not close the gate again.
     */
    @Test
    public void staysRefreshedWhenTheLifecycleProcessorIsStopped() {
        GenericApplicationContext context = contextWithListener();
        context.refresh();
        try {
            ((Lifecycle) context.getBean("lifecycleProcessor")).stop();
            Assertions.assertFalse(context.isRunning(), "fixture: Spring's running flag is off");
            Assertions.assertTrue(context.isActive(), "fixture: the context still serves beans");
            Assertions.assertTrue(ApplicationContextState.isRefreshed(context), "stays refreshed after lifecycleProcessor.stop()");

            context.stop();
            Assertions.assertTrue(ApplicationContextState.isRefreshed(context), "stays refreshed after context.stop()");
            context.start();
            Assertions.assertTrue(ApplicationContextState.isRefreshed(context));
        } finally {
            context.close();
        }
        Assertions.assertFalse(ApplicationContextState.isRefreshed(context), "closed");
    }

    /**
     * The listener records the refresh when the context publishes it, so a stop() before anything
     * asked does not matter either. Without the listener, the first look after the refresh latches it,
     * but a context stopped before anyone looked reads as not refreshed (Spring's own flag, as before).
     */
    @Test
    public void theListenerRecordsTheRefreshBeforeAnyoneAsks() {
        GenericApplicationContext withListener = contextWithListener();
        GenericApplicationContext without = new GenericApplicationContext();
        withListener.refresh();
        without.refresh();
        try {
            ((Lifecycle) withListener.getBean("lifecycleProcessor")).stop();
            ((Lifecycle) without.getBean("lifecycleProcessor")).stop();
            Assertions.assertTrue(ApplicationContextState.isRefreshed(withListener), "recorded by the listener at the refresh");
            Assertions.assertFalse(ApplicationContextState.isRefreshed(without), "no listener, stopped before the first look");

            without.start();
            Assertions.assertTrue(ApplicationContextState.isRefreshed(without));
            without.stop();
            Assertions.assertTrue(ApplicationContextState.isRefreshed(without), "latched by the first look");
        } finally {
            withListener.close();
            without.close();
        }
    }

    /** Closed as soon as close() begins, while the beans are being destroyed (the context is still active then). */
    @Test
    public void notRefreshedOnceCloseHasBegun() {
        final GenericApplicationContext context = contextWithListener();
        final AtomicReference<Boolean> seenAtDestroy = new AtomicReference<Boolean>();
        final AtomicReference<Boolean> activeAtDestroy = new AtomicReference<Boolean>();
        context.registerBean("probe", DisposableBean.class, () -> new DisposableBean() {
            @Override
            public void destroy() {
                activeAtDestroy.set(context.isActive());
                seenAtDestroy.set(ApplicationContextState.isRefreshed(context));
            }
        });
        context.refresh();
        Assertions.assertTrue(ApplicationContextState.isRefreshed(context));
        context.close();
        Assertions.assertEquals(Boolean.TRUE, activeAtDestroy.get(), "fixture: still active while beans are destroyed");
        Assertions.assertEquals(Boolean.FALSE, seenAtDestroy.get(), "not refreshed during close()");
    }

    /**
     * A child context's ContextRefreshedEvent also reaches its parent's listeners. A child refreshed
     * while the parent is still starting must not open the parent's gate.
     */
    @Test
    public void notOpenedByTheRefreshOfAChildContext() {
        final GenericApplicationContext parent = contextWithListener();
        final AtomicReference<Boolean> parentSeen = new AtomicReference<Boolean>();
        final AtomicReference<Boolean> childSeen = new AtomicReference<Boolean>();
        parent.registerBean("childStarter", InitializingBean.class, () -> new InitializingBean() {
            @Override
            public void afterPropertiesSet() {
                GenericApplicationContext child = new GenericApplicationContext(parent);
                child.refresh();
                try {
                    parentSeen.set(ApplicationContextState.isRefreshed(parent));
                    childSeen.set(ApplicationContextState.isRefreshed(child));
                } finally {
                    child.close();
                }
            }
        });
        parent.refresh();
        try {
            Assertions.assertEquals(Boolean.FALSE, parentSeen.get(), "the child's refresh must not open the parent");
            Assertions.assertEquals(Boolean.TRUE, childSeen.get(), "the child itself has refreshed");
            Assertions.assertTrue(ApplicationContextState.isRefreshed(parent));
        } finally {
            parent.close();
        }
    }

    /** A gate that stays closed long after startup is reported once per consumer and context. */
    @Test
    public void warnsOncePerConsumerWhenStillNotReadyLongAfterStartup() {
        final GenericApplicationContext context = contextWithListener();
        final String state = ApplicationContextState.class.getName();
        final long late = ApplicationContextState.NOT_READY_WARN_AFTER_MS + 1000;
        try (MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            context.registerBean("probe", InitializingBean.class, () -> new InitializingBean() {
                @Override
                public void afterPropertiesSet() {
                    long start = context.getStartupDate();
                    Assertions.assertFalse(ApplicationContextState.isRefreshed(context, "Deadline check", start + 60000));
                    log.verify(() -> LogUtil.warn(anyString(), anyString()), times(0));

                    Assertions.assertFalse(ApplicationContextState.isRefreshed(context, "Deadline check", start + late));
                    Assertions.assertFalse(ApplicationContextState.isRefreshed(context, "Deadline check", start + late + 60000));
                    Assertions.assertFalse(ApplicationContextState.isRefreshed(context, "Setting change check", start + late));
                }
            });
            context.refresh();
            long start = context.getStartupDate();
            Assertions.assertTrue(ApplicationContextState.isRefreshed(context, "Stuck activity recovery", start + late));
            context.close();
            Assertions.assertFalse(ApplicationContextState.isRefreshed(context, "Stuck activity recovery", start + late));
            GenericApplicationContext notStarted = new GenericApplicationContext();
            Assertions.assertFalse(ApplicationContextState.isRefreshed(notStarted, "Stuck activity recovery", start + late));

            log.verify(() -> LogUtil.warn(eq(state), contains("Deadline check is on hold")), times(1));
            log.verify(() -> LogUtil.warn(eq(state), contains("Setting change check is on hold")), times(1));
            log.verify(() -> LogUtil.warn(anyString(), anyString()), times(2));
        }
    }

    /**
     * The refresh can still fail after the context has published its refresh event, in a later
     * listener of that event. Spring then marks the context inactive (Spring 7.1 also stops its
     * lifecycle): the gate must read "not refreshed" although the event was recorded.
     */
    @Test
    public void notRefreshedWhenTheRefreshFailsAfterItsEvent() {
        final GenericApplicationContext context = contextWithListener();
        final AtomicReference<Boolean> seenByTheFailingListener = new AtomicReference<Boolean>();
        context.addApplicationListener((ApplicationListener<ContextRefreshedEvent>) event -> {
            seenByTheFailingListener.set(ApplicationContextState.isRefreshed(context));
            throw new IllegalStateException("test: a later listener of the refresh event fails");
        });
        try {
            context.refresh();
            Assertions.fail("fixture: the refresh must fail");
        } catch (IllegalStateException expected) {
            // the context's own refresh failure
        }
        Assertions.assertEquals(Boolean.TRUE, seenByTheFailingListener.get(), "fixture: the event was recorded before the failing listener ran");
        Assertions.assertFalse(context.isRunning(), "fixture: Spring 7.1 stops the lifecycle of a context whose refresh failed");
        Assertions.assertFalse(context.isActive(), "fixture: the context is inactive");
        Assertions.assertFalse(context.isClosed(), "fixture: and not closed");
        Assertions.assertFalse(ApplicationContextState.isRefreshed(context), "a context whose refresh failed is not refreshed");
    }

    /**
     * Only the event at the end of the refresh counts. The same event published for the context
     * while its refresh is still under way, by a bean or to a listener built by hand, must not open
     * the gate.
     */
    @Test
    public void notOpenedByARefreshEventPublishedDuringTheRefresh() {
        final GenericApplicationContext context = contextWithListener();
        final AtomicReference<Boolean> afterPublish = new AtomicReference<Boolean>();
        final AtomicReference<Boolean> afterHandBuiltListener = new AtomicReference<Boolean>();
        context.registerBean("probe", InitializingBean.class, () -> new InitializingBean() {
            @Override
            public void afterPropertiesSet() {
                context.publishEvent(new ContextRefreshedEvent(context));
                afterPublish.set(ApplicationContextState.isRefreshed(context));

                ApplicationContextState.RefreshListener listener = new ApplicationContextState.RefreshListener();
                listener.setApplicationContext(context);
                listener.onApplicationEvent(new ContextRefreshedEvent(context));
                afterHandBuiltListener.set(ApplicationContextState.isRefreshed(context));
            }
        });
        context.refresh();
        try {
            Assertions.assertEquals(Boolean.FALSE, afterPublish.get(), "an event published by a bean during the refresh");
            Assertions.assertEquals(Boolean.FALSE, afterHandBuiltListener.get(), "an event given to a hand-built listener during the refresh");
            Assertions.assertTrue(ApplicationContextState.isRefreshed(context), "the context's own event at the end of the refresh");
        } finally {
            context.close();
        }
    }

    /**
     * Only the listener's own context's event counts, also once that context is running: a child
     * context's event (which reaches the parent's listeners too) does not mark the parent.
     */
    @Test
    public void aChildContextsEventDoesNotCountForTheParentOnceItIsRunning() {
        GenericApplicationContext parent = new GenericApplicationContext();
        parent.refresh();
        GenericApplicationContext child = new GenericApplicationContext(parent);
        child.refresh();
        try {
            ApplicationContextState.RefreshListener listener = new ApplicationContextState.RefreshListener();
            listener.setApplicationContext(parent);
            listener.onApplicationEvent(new ContextRefreshedEvent(child));
            // nobody asked about the parent yet: stopped now, it reads not refreshed unless the child's event counted
            ((Lifecycle) parent.getBean("lifecycleProcessor")).stop();
            Assertions.assertFalse(ApplicationContextState.isRefreshed(parent), "a child context's event must not count for the parent");
        } finally {
            child.close();
            parent.close();
        }
    }

    /** The listener belongs to the context Spring set it up in: it cannot be pointed at another context afterwards. */
    @Test
    public void theListenerCannotBeMovedToAnotherContext() {
        GenericApplicationContext own = contextWithListener();
        GenericApplicationContext other = new GenericApplicationContext();
        own.refresh();
        other.refresh();
        try {
            ApplicationContextState.RefreshListener listener = own.getBean(ApplicationContextState.RefreshListener.class);
            listener.setApplicationContext(other);
            listener.onApplicationEvent(new ContextRefreshedEvent(other));
            // other has no listener of its own and nobody asked about it yet: stopped now, it reads not refreshed
            ((Lifecycle) other.getBean("lifecycleProcessor")).stop();
            Assertions.assertFalse(ApplicationContextState.isRefreshed(other), "not recorded through the listener of another context");
            Assertions.assertTrue(ApplicationContextState.isRefreshed(own));
        } finally {
            own.close();
            other.close();
        }
    }

    /** The one-time warning remembers a bounded number of consumers per context. */
    @Test
    public void warnsForABoundedNumberOfConsumersPerContext() {
        final GenericApplicationContext context = contextWithListener();
        final long late = ApplicationContextState.NOT_READY_WARN_AFTER_MS + 1000;
        final int consumers = ApplicationContextState.MAX_WARNED_CONSUMERS + 8;
        try (MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            context.registerBean("probe", InitializingBean.class, () -> new InitializingBean() {
                @Override
                public void afterPropertiesSet() {
                    long start = context.getStartupDate();
                    for (int round = 0; round < 2; round++) {
                        for (int i = 0; i < consumers; i++) {
                            Assertions.assertFalse(ApplicationContextState.isRefreshed(context, "Consumer " + i, start + late));
                        }
                    }
                }
            });
            context.refresh();
            context.close();
            log.verify(() -> LogUtil.warn(eq(ApplicationContextState.class.getName()), contains(" is on hold")),
                    times(ApplicationContextState.MAX_WARNED_CONSUMERS));
        }
    }

    /** The entry of a context that has been garbage collected is dropped when the next context is added. */
    @Test
    public void dropsTheEntriesOfCollectedContexts() throws Exception {
        GenericApplicationContext gone = new GenericApplicationContext();
        GenericApplicationContext next = new GenericApplicationContext();
        gone.refresh();
        next.refresh();
        try {
            Assertions.assertTrue(ApplicationContextState.isRefreshed(gone));
            Object entry = entryOf(gone);
            Assertions.assertNotNull(entry, "fixture: the context has an entry");
            // what the garbage collector does once nothing else holds the context
            contextReference(entry).clear();

            Assertions.assertTrue(ApplicationContextState.isRefreshed(next));
            Assertions.assertNotNull(entryOf(next));
            Assertions.assertFalse(entries().contains(entry), "the entry of the collected context is dropped");
        } finally {
            gone.close();
            next.close();
        }
    }

    /**
     * Contexts are held weakly, so a closed context that nothing uses any more can be collected:
     * apart from its weak reference, nothing reachable from this class's static state refers to the
     * context. Checked by walking that state, not by waiting for the garbage collector.
     */
    @Test
    public void holdsContextsOnlyWeakly() throws Exception {
        final GenericApplicationContext context = contextWithListener();
        try (MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            context.registerBean("probe", InitializingBean.class, () -> new InitializingBean() {
                @Override
                public void afterPropertiesSet() {
                    // a remembered warning for the context as well
                    ApplicationContextState.isRefreshed(context, "Deadline check",
                            context.getStartupDate() + ApplicationContextState.NOT_READY_WARN_AFTER_MS + 1000);
                }
            });
            context.refresh();
        }
        try {
            Assertions.assertTrue(ApplicationContextState.isRefreshed(context));
            Object entry = entryOf(context);
            Assertions.assertNotNull(entry, "fixture: the context is tracked");
            Assertions.assertTrue(contextReference(entry) instanceof WeakReference);
            Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
            for (Field f : ApplicationContextState.class.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()) {
                    f.setAccessible(true);
                    assertNoStrongReference(f.get(null), context, seen, f.getName());
                }
            }
        } finally {
            context.close();
        }
    }

    /** Fails when the target is reachable from the object other than through a java.lang.ref.Reference. */
    private static void assertNoStrongReference(Object from, Object target, Set<Object> seen, String path) throws IllegalAccessException {
        if (from == null || from instanceof String || from instanceof Number || from instanceof Boolean || from instanceof Class) {
            return;
        }
        Assertions.assertNotSame(target, from, "the context is strongly referenced at " + path);
        if (from instanceof Reference || !seen.add(from)) {
            return;
        }
        if (from instanceof Iterable) {
            int i = 0;
            for (Object element : (Iterable<?>) from) {
                assertNoStrongReference(element, target, seen, path + "[" + i++ + "]");
            }
        } else if (from instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) from).entrySet()) {
                assertNoStrongReference(e.getKey(), target, seen, path + ".key");
                assertNoStrongReference(e.getValue(), target, seen, path + "[" + e.getKey() + "]");
            }
        } else if (from instanceof Object[]) {
            Object[] array = (Object[]) from;
            for (int i = 0; i < array.length; i++) {
                assertNoStrongReference(array[i], target, seen, path + "[" + i + "]");
            }
        } else if (from.getClass().getName().startsWith(ApplicationContextState.class.getName())) {
            // the class's own nested types (its entries): every instance field
            for (Class<?> c = from.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (!Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()) {
                        f.setAccessible(true);
                        assertNoStrongReference(f.get(from), target, seen, path + "." + f.getName());
                    }
                }
            }
        }
    }

    private static List<?> entries() throws Exception {
        Field f = ApplicationContextState.class.getDeclaredField("STATES");
        f.setAccessible(true);
        return (List<?>) f.get(null);
    }

    private static Reference<?> contextReference(Object entry) throws Exception {
        Field f = entry.getClass().getDeclaredField("context");
        f.setAccessible(true);
        return (Reference<?>) f.get(entry);
    }

    private static Object entryOf(ApplicationContext context) throws Exception {
        for (Object entry : entries()) {
            if (contextReference(entry).get() == context) {
                return entry;
            }
        }
        return null;
    }

    @Test
    public void contextWithoutLifecycleCountsAsRefreshed() {
        ApplicationContext fake = (ApplicationContext) Proxy.newProxyInstance(
                ApplicationContext.class.getClassLoader(), new Class[]{ApplicationContext.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        throw new UnsupportedOperationException(method.getName());
                    }
                });
        Assertions.assertTrue(ApplicationContextState.isRefreshed(fake));
    }

    /** A context that is a Lifecycle but not a ConfigurableApplicationContext follows isRunning(), as before. */
    @Test
    public void lifecycleContextThatIsNotConfigurableFollowsIsRunning() {
        final AtomicBoolean running = new AtomicBoolean(false);
        ApplicationContext fake = (ApplicationContext) Proxy.newProxyInstance(
                ApplicationContext.class.getClassLoader(), new Class[]{ApplicationContext.class, Lifecycle.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        if ("isRunning".equals(method.getName())) {
                            return running.get();
                        }
                        throw new UnsupportedOperationException(method.getName());
                    }
                });
        Assertions.assertFalse(ApplicationContextState.isRefreshed(fake));
        running.set(true);
        Assertions.assertTrue(ApplicationContextState.isRefreshed(fake));
        running.set(false);
        Assertions.assertFalse(ApplicationContextState.isRefreshed(fake));
    }
}
