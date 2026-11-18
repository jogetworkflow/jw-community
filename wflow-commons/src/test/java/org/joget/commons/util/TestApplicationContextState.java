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
import org.junit.Assert;
import org.junit.Test;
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
        Assert.assertFalse(ApplicationContextState.isRefreshed(null));
    }

    @Test
    public void followsTheRefreshAndCloseOfTheContext() {
        GenericApplicationContext context = new GenericApplicationContext();
        Assert.assertFalse("before refresh()", ApplicationContextState.isRefreshed(context));
        context.refresh();
        Assert.assertTrue("after refresh()", ApplicationContextState.isRefreshed(context));
        context.close();
        Assert.assertFalse("after close()", ApplicationContextState.isRefreshed(context));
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
            Assert.assertEquals("value seen by a bean created during refresh()", Boolean.FALSE, seen.get());
            Assert.assertTrue(ApplicationContextState.isRefreshed(context));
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
            Assert.assertFalse("fixture: Spring's running flag is off", context.isRunning());
            Assert.assertTrue("fixture: the context still serves beans", context.isActive());
            Assert.assertTrue("stays refreshed after lifecycleProcessor.stop()", ApplicationContextState.isRefreshed(context));

            context.stop();
            Assert.assertTrue("stays refreshed after context.stop()", ApplicationContextState.isRefreshed(context));
            context.start();
            Assert.assertTrue(ApplicationContextState.isRefreshed(context));
        } finally {
            context.close();
        }
        Assert.assertFalse("closed", ApplicationContextState.isRefreshed(context));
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
            Assert.assertTrue("recorded by the listener at the refresh", ApplicationContextState.isRefreshed(withListener));
            Assert.assertFalse("no listener, stopped before the first look", ApplicationContextState.isRefreshed(without));

            without.start();
            Assert.assertTrue(ApplicationContextState.isRefreshed(without));
            without.stop();
            Assert.assertTrue("latched by the first look", ApplicationContextState.isRefreshed(without));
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
        Assert.assertTrue(ApplicationContextState.isRefreshed(context));
        context.close();
        Assert.assertEquals("fixture: still active while beans are destroyed", Boolean.TRUE, activeAtDestroy.get());
        Assert.assertEquals("not refreshed during close()", Boolean.FALSE, seenAtDestroy.get());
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
            Assert.assertEquals("the child's refresh must not open the parent", Boolean.FALSE, parentSeen.get());
            Assert.assertEquals("the child itself has refreshed", Boolean.TRUE, childSeen.get());
            Assert.assertTrue(ApplicationContextState.isRefreshed(parent));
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
                    Assert.assertFalse(ApplicationContextState.isRefreshed(context, "Deadline check", start + 60000));
                    log.verify(() -> LogUtil.warn(anyString(), anyString()), times(0));

                    Assert.assertFalse(ApplicationContextState.isRefreshed(context, "Deadline check", start + late));
                    Assert.assertFalse(ApplicationContextState.isRefreshed(context, "Deadline check", start + late + 60000));
                    Assert.assertFalse(ApplicationContextState.isRefreshed(context, "Setting change check", start + late));
                }
            });
            context.refresh();
            long start = context.getStartupDate();
            Assert.assertTrue(ApplicationContextState.isRefreshed(context, "Stuck activity recovery", start + late));
            context.close();
            Assert.assertFalse(ApplicationContextState.isRefreshed(context, "Stuck activity recovery", start + late));
            GenericApplicationContext notStarted = new GenericApplicationContext();
            Assert.assertFalse(ApplicationContextState.isRefreshed(notStarted, "Stuck activity recovery", start + late));

            log.verify(() -> LogUtil.warn(eq(state), contains("Deadline check is on hold")), times(1));
            log.verify(() -> LogUtil.warn(eq(state), contains("Setting change check is on hold")), times(1));
            log.verify(() -> LogUtil.warn(anyString(), anyString()), times(2));
        }
    }

    /**
     * The refresh can still fail after the context has published its refresh event, in a later
     * listener of that event. Spring then marks the context inactive but leaves its lifecycle
     * running: the gate must read "not refreshed" although the event was recorded.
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
            Assert.fail("fixture: the refresh must fail");
        } catch (IllegalStateException expected) {
            // the context's own refresh failure
        }
        Assert.assertEquals("fixture: the event was recorded before the failing listener ran", Boolean.TRUE, seenByTheFailingListener.get());
        Assert.assertTrue("fixture: Spring's running flag stays on", context.isRunning());
        Assert.assertFalse("fixture: the context is inactive", context.isActive());
        Assert.assertFalse("fixture: and not closed", context.isClosed());
        Assert.assertFalse("a context whose refresh failed is not refreshed", ApplicationContextState.isRefreshed(context));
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
            Assert.assertEquals("an event published by a bean during the refresh", Boolean.FALSE, afterPublish.get());
            Assert.assertEquals("an event given to a hand-built listener during the refresh", Boolean.FALSE, afterHandBuiltListener.get());
            Assert.assertTrue("the context's own event at the end of the refresh", ApplicationContextState.isRefreshed(context));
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
            Assert.assertFalse("a child context's event must not count for the parent", ApplicationContextState.isRefreshed(parent));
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
            Assert.assertFalse("not recorded through the listener of another context", ApplicationContextState.isRefreshed(other));
            Assert.assertTrue(ApplicationContextState.isRefreshed(own));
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
                            Assert.assertFalse(ApplicationContextState.isRefreshed(context, "Consumer " + i, start + late));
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
            Assert.assertTrue(ApplicationContextState.isRefreshed(gone));
            Object entry = entryOf(gone);
            Assert.assertNotNull("fixture: the context has an entry", entry);
            // what the garbage collector does once nothing else holds the context
            contextReference(entry).clear();

            Assert.assertTrue(ApplicationContextState.isRefreshed(next));
            Assert.assertNotNull(entryOf(next));
            Assert.assertFalse("the entry of the collected context is dropped", entries().contains(entry));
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
            Assert.assertTrue(ApplicationContextState.isRefreshed(context));
            Object entry = entryOf(context);
            Assert.assertNotNull("fixture: the context is tracked", entry);
            Assert.assertTrue(contextReference(entry) instanceof WeakReference);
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
        Assert.assertNotSame("the context is strongly referenced at " + path, target, from);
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
        Assert.assertTrue(ApplicationContextState.isRefreshed(fake));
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
        Assert.assertFalse(ApplicationContextState.isRefreshed(fake));
        running.set(true);
        Assert.assertTrue(ApplicationContextState.isRefreshed(fake));
        running.set(false);
        Assert.assertFalse(ApplicationContextState.isRefreshed(fake));
    }
}
