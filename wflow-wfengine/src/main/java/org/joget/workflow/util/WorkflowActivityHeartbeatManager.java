package org.joget.workflow.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.PluginThread;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;

/**
 * Heartbeats in-flight tool activity executions from one shared ticker thread per tenant
 * profile, instead of one dedicated thread per running activity, so heartbeating stays cheap
 * at high tool concurrency (thread count scales with active tenant count, not activity count).
 *
 * Each profile's ticker is a {@link PluginThread}, started from a caller that already has that
 * profile ambient and stopped after the profile has no active executions. The ticker is the only
 * class that ever switches Joget's current-profile ThreadLocal that the dynamic datasource routes
 * on; this class itself never calls {@code HostManager.setCurrentProfile}.
 */
public class WorkflowActivityHeartbeatManager {

    private static final long TICK_MILLIS = 1000;
    private static final long SHUTDOWN_WAIT_MILLIS = 5000;

    /** Private so code outside this class cannot hold the monitor and block every tool start. */
    private static final Object LOCK = new Object();

    private static final Map<String, ProfileTicker> TICKERS = new ConcurrentHashMap<String, ProfileTicker>();

    /** Set by {@link #shutdown()} so a tool finishing during context destruction cannot start a new ticker. */
    private static volatile boolean shutdown = false;

    private WorkflowActivityHeartbeatManager() {
    }

    /**
     * Starts heartbeating an activity that this node has begun executing, so a recovery scan on any node
     * can see the execution is still alive.
     *
     * <p>The caller must already have written the marker row; this only keeps it fresh. The profile's
     * ticker thread is created on the first registration and shuts itself down once the last activity for
     * that profile unregisters, so an idle tenant costs no thread.
     *
     * @param workflowAssignmentDao used by the ticker to issue the heartbeat updates
     * @param activityId the activity being executed, and the marker's key
     * @param ownerId this node's recovery owner id; the heartbeat is rejected if it stops matching
     * @param intervalMillis how often to refresh, from
     *                       {@link WorkflowRecoveryUtil#getHeartbeatIntervalMillis()}
     * @return the handle to pass to {@link #unregister(Registration)}, or null when nothing was
     *         registered because the application is shutting down
     */
    public static Registration register(WorkflowAssignmentDao workflowAssignmentDao, String activityId, String ownerId, long intervalMillis) {
        synchronized (LOCK) {
            if (shutdown) {
                LogUtil.warn(WorkflowActivityHeartbeatManager.class.getName(), "Not heartbeating " + activityId
                        + " because the application is shutting down; its marker will age into stale recovery");
                return null;
            }
            String profile = normalizeProfile(DynamicDataSourceManager.getCurrentProfile());
            ProfileTicker ticker = TICKERS.get(profile);
            boolean startTicker = false;
            if (ticker == null) {
                ticker = new ProfileTicker(profile);
                TICKERS.put(profile, ticker);
                startTicker = true;
            }
            // Monotonic, not wall-clock: a backwards step of the system clock would otherwise postpone every
            // heartbeat by the size of the step, long enough for a live tool's marker to go stale.
            long now = System.nanoTime();
            Entry entry = new Entry(workflowAssignmentDao, ownerId,
                    TimeUnit.MILLISECONDS.toNanos(intervalMillis), now + TimeUnit.MILLISECONDS.toNanos(intervalMillis));
            ticker.entries.put(activityId, entry);
            if (startTicker) {
                // The ticker is shared per tenant and lives as long as that tenant has any running tool, so
                // it must not inherit the request that happened to start the first one: capturing it would
                // pin that one user's HttpSession and request attributes for the ticker's whole life, and
                // under sustained load the ticker never exits. The profile is still captured, so the dynamic
                // datasource routes correctly.
                try {
                    Thread thread = new PluginThread(ticker, false);
                    ticker.thread = thread;
                    thread.setDaemon(true);
                    thread.start();
                } catch (RuntimeException | Error e) {
                    // Without this the map would keep a ticker that never runs, and every later registration
                    // for this profile would join it and silently never heartbeat for the life of the JVM.
                    ticker.thread = null;
                    TICKERS.remove(profile, ticker);
                    throw e;
                }
            }
            return new Registration(ticker, activityId, entry);
        }
    }

    /**
     * Stops heartbeating an activity, because its execution has ended. Safe to call with null, which is
     * what lets the caller unregister unconditionally in a finally block.
     *
     * <p>Takes the handle {@link #register} returned instead of a profile and an activity id. Those are
     * values any caller can supply, and this class is visible to plugin code, so with them one tenant
     * could stop the heartbeat of another tenant's running tool. A handle only reaches the code that
     * registered the activity. It also removes exactly the entry it was issued for, so a late call
     * cannot remove a newer registration of the same activity.
     *
     * <p>Removing the entry does not remove the marker row; the caller is responsible for that, so that a
     * finished execution stops being protected and a genuinely stuck activity can still be recovered later.
     *
     * @param registration the handle from {@link #register}, may be null
     */
    public static void unregister(Registration registration) {
        if (registration != null) {
            registration.ticker.entries.remove(registration.activityId, registration.entry);
        }
    }

    /** Identifies one registered activity execution to {@link #unregister(Registration)}. */
    public static final class Registration {
        private final ProfileTicker ticker;
        private final String activityId;
        private final Entry entry;

        private Registration(ProfileTicker ticker, String activityId, Entry entry) {
            this.ticker = ticker;
            this.activityId = activityId;
            this.entry = entry;
        }
    }

    /**
     * Stops every profile ticker before the application context is destroyed.
     *
     * <p>An active tool keeps an entry registered until its workflow transaction completes, which can be
     * later than servlet-context destruction during a redeploy. Waiting for normal unregister in that
     * case leaves the daemon thread holding its DAO and the old web-application classloader. Clear the
     * entries and interrupt the sleepers first, then wait a bounded time outside the manager lock so each
     * ticker can run its cleanup block without deadlocking against this method.
     */
    public static void shutdown() {
        List<Thread> threads = new ArrayList<Thread>();
        synchronized (LOCK) {
            shutdown = true;
            for (ProfileTicker ticker : TICKERS.values()) {
                Thread thread = ticker.stop();
                if (thread != null) {
                    threads.add(thread);
                }
            }
            TICKERS.clear();
        }

        boolean interrupted = false;
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SHUTDOWN_WAIT_MILLIS);
        for (Thread thread : threads) {
            while (thread.isAlive()) {
                long remainingNanos = deadline - System.nanoTime();
                if (remainingNanos <= 0) {
                    LogUtil.warn(WorkflowActivityHeartbeatManager.class.getName(),
                            "Workflow activity heartbeat ticker did not stop during shutdown: " + thread.getName());
                    break;
                }
                try {
                    TimeUnit.NANOSECONDS.timedJoin(thread, remainingNanos);
                } catch (InterruptedException e) {
                    interrupted = true;
                    break;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Re-enables registration after {@link #shutdown()}. Only for tests, which share one JVM across
     * cases; a real shutdown is followed by a new web application classloader and a fresh class.
     */
    static void resetAfterShutdown() {
        synchronized (LOCK) {
            shutdown = false;
        }
    }

    protected static String normalizeProfile(String profile) {
        return (profile == null || profile.trim().isEmpty())
                ? DynamicDataSourceManager.DEFAULT_PROFILE : profile;
    }

    /**
     * The single heartbeat thread for one tenant profile. One thread per profile rather than per activity
     * keeps the thread count proportional to active tenants instead of to concurrent tool executions.
     */
    private static class ProfileTicker implements Runnable {
        final String profile;
        /** Keyed by activity id. Concurrent because register/unregister run on request threads. */
        final Map<String, Entry> entries = new ConcurrentHashMap<String, Entry>();
        volatile Thread thread;
        /** Set only by {@link #stop()}; an interrupt without it is not a request to stop. */
        volatile boolean stopped;

        ProfileTicker(String profile) {
            this.profile = profile;
        }

        Thread stop() {
            stopped = true;
            entries.clear();
            Thread current = thread;
            if (current != null) {
                current.interrupt();
            }
            return current;
        }

        /**
         * Wakes every {@link #TICK_MILLIS} and heartbeats whichever registered activities are due.
         *
         * <p>The tick is deliberately far shorter than any activity's heartbeat interval: the thread is
         * shared, so it has to wake often enough to serve the earliest due entry rather than sleeping for
         * one activity's interval and making the others late.
         *
         * <p>Exits once no activities remain, under the manager lock so the check cannot race a concurrent
         * {@link #register} that has just decided a ticker already exists. Removal is conditional on
         * {@code this} for the same reason - a newer ticker for the profile must not be evicted.
         *
         * <p>An exceptional heartbeat failure is logged and retried on the next due tick without affecting
         * the profile's other activities. A normal {@code false} result is different: it means this entry
         * lost ownership or its row disappeared, so that entry is removed and no longer presented as live.
         */
        @Override
        public void run() {
            try {
                while (true) {
                    try {
                        Thread.sleep(TICK_MILLIS);
                    } catch (InterruptedException e) {
                        if (stopped) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                        // Not from stop(): any code holding this Thread can interrupt it, and ending
                        // here would silently stop the heartbeat of every tool this profile is running.
                    }
                    synchronized (LOCK) {
                        if (entries.isEmpty()) {
                            TICKERS.remove(profile, this);
                            break;
                        }
                    }
                    long now = System.nanoTime();
                    for (Map.Entry<String, Entry> e : entries.entrySet()) {
                        Entry entry = e.getValue();
                        if (now - entry.nextHeartbeatAt.get() >= 0) {
                            entry.nextHeartbeatAt.set(now + entry.intervalNanos);
                            try {
                                if (!entry.workflowAssignmentDao.heartbeatActivityExecution(e.getKey(), entry.ownerId)) {
                                    // Ownership was transferred to recovery or the row disappeared. Stop
                                    // treating this execution as protected; retaining it would hide lease
                                    // loss and keep issuing useless database writes forever.
                                    entries.remove(e.getKey(), entry);
                                    LogUtil.warn(WorkflowActivityHeartbeatManager.class.getName(),
                                            "Workflow activity execution lease was lost for " + e.getKey());
                                }
                            } catch (Exception ex) {
                                LogUtil.error(WorkflowActivityHeartbeatManager.class.getName(), ex, "Could not update workflow activity execution heartbeat for " + e.getKey());
                            }
                        }
                    }
                }
            } finally {
                // Under the lock, and out of the map first: a registration that lands while this ticker
                // is dying must start a new ticker, not add an entry to one that will never heartbeat it.
                synchronized (LOCK) {
                    TICKERS.remove(profile, this);
                    entries.clear();
                    thread = null;
                }
            }
        }
    }

    /** One in-flight activity execution: who to heartbeat as, how often, and when it is next due. */
    private static class Entry {
        final WorkflowAssignmentDao workflowAssignmentDao;
        final String ownerId;
        final long intervalNanos;
        /** {@link System#nanoTime()} of the next due heartbeat; atomic because the ticker updates it in place. */
        final AtomicLong nextHeartbeatAt;

        Entry(WorkflowAssignmentDao workflowAssignmentDao, String ownerId, long intervalNanos, long nextHeartbeatAt) {
            this.workflowAssignmentDao = workflowAssignmentDao;
            this.ownerId = ownerId;
            this.intervalNanos = intervalNanos;
            this.nextHeartbeatAt = new AtomicLong(nextHeartbeatAt);
        }
    }
}
