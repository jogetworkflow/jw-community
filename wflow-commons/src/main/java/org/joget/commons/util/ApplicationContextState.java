package org.joget.commons.util;

import java.lang.ref.WeakReference;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.Lifecycle;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.core.Ordered;

/**
 * Tells whether an application context has finished starting.
 *
 * <p>While a context is refreshing, Spring 6.2 lets threads other than the refreshing one create
 * singleton beans without the singleton lock, and two such creations can register an advised bean
 * without its AOP proxy. Background work must therefore not ask the context for beans before the
 * refresh is over. The context reference held by {@code AppUtil}, {@code WorkflowUtil} and
 * {@link SecurityUtil} is set early in the refresh, so "not null" does not mean "ready".</p>
 *
 * <p>The answer is a one-way fact per context instance: a context counts as refreshed once it has
 * published its own {@link ContextRefreshedEvent} at the end of its refresh (recorded by
 * {@link RefreshListener}, which is defined in the platform's context), and stays so until it is
 * closed or its refresh fails. Spring starts the context's lifecycle just before it publishes that
 * event, so the same event published by anyone else while the refresh is under way is ignored.
 * Spring's own "running" state is not used after that: it is a lifecycle flag that any holder of the
 * context can switch off with {@code stop()} while the context goes on serving beans. A context
 * without the listener counts as refreshed from the first time it is seen running after its
 * refresh.</p>
 *
 * <p>Contexts are tracked by identity and weakly, so a closed context that is no longer used can
 * be garbage collected. Joget rebuilds its context as a new instance (setup wizard, failed start),
 * and each instance answers for itself. A second {@code refresh()} of the same instance, which
 * Joget never does, is not detected: the context keeps counting as refreshed during it.</p>
 */
public final class ApplicationContextState {

    /**
     * How long after a context began its refresh a gated consumer that still finds it not ready
     * logs a warning. A normal start takes about a minute; well past that the context is stuck,
     * failed in a way that left it active, or was stopped before it was ever seen running.
     */
    static final long NOT_READY_WARN_AFTER_MS = 10 * 60 * 1000L;

    /** Bounds the consumers remembered per context for the one-time warning. */
    static final int MAX_WARNED_CONSUMERS = 32;

    private static final CopyOnWriteArrayList<State> STATES = new CopyOnWriteArrayList<State>();

    private ApplicationContextState() {
    }

    /**
     * @param context the context to test, may be null
     * @return true once the context has finished its refresh, until it is closed or its refresh has
     *         failed; false for null. A context that is not a {@link ConfigurableApplicationContext}
     *         (e.g. a test double) answers with {@link Lifecycle#isRunning()} when it is a
     *         {@link Lifecycle}, and counts as refreshed otherwise.
     */
    public static boolean isRefreshed(ApplicationContext context) {
        if (context == null) {
            return false;
        }
        if (!(context instanceof ConfigurableApplicationContext)) {
            return !(context instanceof Lifecycle) || ((Lifecycle) context).isRunning();
        }
        ConfigurableApplicationContext configurable = (ConfigurableApplicationContext) context;
        if (!configurable.isActive() || configurable.isClosed()) {
            // not refreshed yet, refresh failed, or closing/closed: only close() and refresh() change these
            return false;
        }
        State state = find(context);
        if (state != null && state.refreshed) {
            return true;
        }
        if (configurable.isRunning()) {
            // a context without the listener: true from the end of its refresh, latched from here on
            stateOf(context).refreshed = true;
            return true;
        }
        return false;
    }

    /**
     * Same answer as {@link #isRefreshed(ApplicationContext)}, for background work that waits for the
     * context. When the context is active but still not refreshed long after its refresh began, logs
     * one warning for this consumer and context, so that a gate that stays closed is visible.
     * @param context the context to test, may be null
     * @param consumer a short name of the waiting work, used in the warning, e.g. "Deadline check"
     */
    public static boolean isRefreshed(ApplicationContext context, String consumer) {
        return isRefreshed(context, consumer, System.currentTimeMillis());
    }

    static boolean isRefreshed(ApplicationContext context, String consumer, long now) {
        boolean refreshed = isRefreshed(context);
        if (!refreshed && consumer != null && context instanceof ConfigurableApplicationContext) {
            warnIfNotReadyLongAfterStartup((ConfigurableApplicationContext) context, consumer, now);
        }
        return refreshed;
    }

    private static void warnIfNotReadyLongAfterStartup(ConfigurableApplicationContext context, String consumer, long now) {
        if (!context.isActive() || context.isClosed()) {
            // not started, failed or closed: nothing is held up
            return;
        }
        long startupDate = context.getStartupDate();
        if (startupDate <= 0 || now - startupDate < NOT_READY_WARN_AFTER_MS) {
            return;
        }
        Set<String> warned = stateOf(context).warned;
        if (warned.size() < MAX_WARNED_CONSUMERS && warned.add(consumer)) {
            LogUtil.warn(ApplicationContextState.class.getName(), consumer + " is on hold: the application context of this node "
                    + "has still not finished starting " + ((now - startupDate) / 60000) + " minutes after its startup began. "
                    + "Reported once; it runs as soon as the context is ready.");
        }
    }

    /** Records that the context has finished its refresh. One-way: nothing turns it off. */
    private static void markRefreshed(ApplicationContext context) {
        stateOf(context).refreshed = true;
    }

    private static State find(ApplicationContext context) {
        for (State state : STATES) {
            if (state.context.get() == context) {
                return state;
            }
        }
        return null;
    }

    private static State stateOf(ApplicationContext context) {
        State state = find(context);
        if (state != null) {
            return state;
        }
        synchronized (STATES) {
            state = find(context);
            if (state == null) {
                // drop the entries of contexts that have been garbage collected
                STATES.removeIf(s -> s.context.get() == null);
                state = new State(context);
                STATES.add(state);
            }
            return state;
        }
    }

    private static final class State {
        final WeakReference<ApplicationContext> context;
        volatile boolean refreshed;
        final Set<String> warned = ConcurrentHashMap.newKeySet();

        State(ApplicationContext context) {
            this.context = new WeakReference<ApplicationContext>(context);
        }
    }

    /**
     * Marks the context it is defined in as refreshed when that context publishes its own
     * {@link ContextRefreshedEvent} at the end of its refresh, i.e. once the context is running. A
     * child context's event also reaches the listeners of its parents; it is ignored. So is an event
     * published for the context before it is running (by a bean during the refresh, or to a listener
     * built by hand). Runs before the other listeners of the event.
     */
    public static class RefreshListener implements ApplicationListener<ContextRefreshedEvent>, ApplicationContextAware, Ordered {

        private ApplicationContext ownContext;

        @Override
        public void setApplicationContext(ApplicationContext applicationContext) {
            // set once, by Spring
            if (this.ownContext == null) {
                this.ownContext = applicationContext;
            }
        }

        @Override
        public void onApplicationEvent(ContextRefreshedEvent event) {
            if (ownContext != null && event.getApplicationContext() == ownContext && isRunning(ownContext)) {
                markRefreshed(ownContext);
            }
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }

        /** Spring starts the lifecycle of a context right before it publishes the real event. */
        private static boolean isRunning(ApplicationContext context) {
            return !(context instanceof Lifecycle) || ((Lifecycle) context).isRunning();
        }
    }
}
