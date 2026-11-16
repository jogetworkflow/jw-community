package org.joget.workflow.shark;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.LogUtil;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.util.DeadlineThreadManager;
import org.joget.workflow.util.WorkflowRecoveryUtil;

public class SharkDeadlineThreadManager extends DeadlineThreadManager{

    public static final long INTERVAL_MINIMUM = 10000; // 10 seconds
    /**
     * Added to the stale timeout before the follow-up recovery scan runs, so that heartbeats written
     * just before the restart are past the stale cutoff even with modest clock skew between this JVM
     * and the database.
     */
    public static final long FOLLOW_UP_SCAN_MARGIN = 60000; // 1 minute
    /**
     * How often the follow-up re-triggers the scan until one has run to completion in this JVM, and
     * how many times it tries before giving up.
     */
    public static final long FOLLOW_UP_SCAN_RETRY_INTERVAL = 60000; // 1 minute
    public static final int FOLLOW_UP_SCAN_MAX_ATTEMPTS = 30;
    private static Map<String, DeadlineChecker> threadMap = Collections.synchronizedMap(new HashMap<String, DeadlineChecker>());
    private static Map<String, FollowUpScan> followUpScanMap = Collections.synchronizedMap(new HashMap<String, FollowUpScan>());

    public void init(WorkflowManager workflowManager) {

        // stop and clear all threads
        // Iterate a copy: stopChecker removes the entry it was given, so iterating threadMap's own key
        // set directly risks a ConcurrentModificationException and leaves the remaining threads running.
        for (String profile : new HashSet<String>(threadMap.keySet())) {
            stopChecker(profile);
        }
        threadMap.clear();
        cancelFollowUpRecoveryScans();

        if (HostManager.isVirtualHostEnabled()) {
            // find all profiles and start threads
            Properties profiles = DynamicDataSourceManager.getProfileProperties();
            Set<String> profileSet = new HashSet(profiles.values());
            // Per-profile try/catch/finally, matching GovHealthCheckManager's own constructor --
            // two reasons this matters here, not just style: (1) a single unreachable/not-yet-
            // provisioned tenant database must not abort every OTHER tenant's own deadline-checker
            // start-up (the previous unconditional setCurrentProfile(profile) with no per-iteration
            // reset meant one exception here propagated out of the whole loop, and out of this
            // bean's own construction, since init(..) is called from WorkflowManagerImpl
            // .setSetupManager(..)); (2) now that WorkflowManagerImpl's own bare whitelist entry has
            // been removed (see MultiTenantSecurityManager's own comment on why), a restricted
            // caller's setCurrentProfile(profile) call here is refused with a SecurityException for
            // any profile it isn't entitled to -- that must be caught and skipped per profile, not
            // let to abort every remaining tenant's legitimate initialization too.
            //
            // `switched` guards the finally's own resetProfile() call: HostManager.setCurrentProfile
            // only pushes a restore entry AFTER its own permission check succeeds, so a REFUSED
            // setCurrentProfile leaves nothing on the stack for this iteration at all. Calling
            // resetProfile() unconditionally in that case would pop/restore whatever entry some
            // OUTER, unrelated scope had already pushed -- corrupting that caller's own restore
            // chain instead of doing nothing, exactly the "unpaired reset" shape this whole file's
            // own fix elsewhere in this codebase exists to prevent.
            for (String profile : profileSet) {
                if (profile.contains(",")) {
                    continue;
                }
                boolean switched = false;
                try {
                    HostManager.setCurrentProfile(profile);
                    switched = true;
                    // Scan once now, and once more when everything the previous run left behind
                    // has gone stale; see scheduleFollowUpRecoveryScan.
                    workflowManager.internalRecoverStuckToolActivities();
                    scheduleFollowUpRecoveryScan(workflowManager, profile);
                    workflowManager.internalUpdateDeadlineChecker();
                } catch (Exception e) {
                    LogUtil.error(SharkDeadlineThreadManager.class.getName(), e, "Error initializing deadline checker for " + profile);
                } finally {
                    if (switched) {
                        HostManager.resetProfile();
                    }
                }
            }
        }
        else if (DynamicDataSourceManager.getCurrentProfile() == null) {
            // no datasource profile configured yet (fresh install before /setup): touching the
            // workflow engine now would initialize Shark without a database and leave it broken
            // after the setup wizard rebuilds the application context
            LogUtil.info(SharkDeadlineThreadManager.class.getName(), "No datasource profile configured, deadline checker not started");
        }
        else {
            // start current profile
            workflowManager.internalRecoverStuckToolActivities();
            scheduleFollowUpRecoveryScan(workflowManager, DynamicDataSourceManager.getCurrentProfile());
            workflowManager.internalUpdateDeadlineChecker();
        }
    }

    /**
     * Schedules one more recovery scan for the current profile, one stale timeout (plus
     * {@link #FOLLOW_UP_SCAN_MARGIN}) from now.
     *
     * <p>The startup scan only recovers an activity whose last state change and last heartbeat are both
     * older than the stale timeout. After a crash followed by a quick restart neither is yet, and the new
     * JVM has a new owner id, so it cannot tell its predecessor's heartbeat from a tool still running on
     * another node. Everything the previous run left behind is older than this moment, so all of it is
     * stale one stale timeout from now; a single scan then picks it up whether or not the deadline
     * checker (the only periodic trigger) is enabled. The scan goes through the same JVM guard,
     * database lock and conditional claim as any other, so it never takes over a live execution.
     *
     * <p>The scan itself runs asynchronously and is skipped while this JVM is already scanning the
     * profile or another node holds the recovery lease, and neither of those scans necessarily started
     * late enough to cover this run's backlog. So the follow-up keeps triggering it every
     * {@link #FOLLOW_UP_SCAN_RETRY_INTERVAL} until a scan that started after the backlog went stale
     * has run to completion here, up to {@link #FOLLOW_UP_SCAN_MAX_ATTEMPTS} times. A scan in which a
     * restart failed with an error does not count, so an activity that fails on every restart is
     * retried, and logged, on each of those attempts.
     *
     * <p>The follow-up is a plain daemon thread, not a PluginThread: PluginThreads are waited on for up
     * to a minute each at server shutdown, and this one spends nearly its whole life asleep. It never
     * switches profile itself; it inherits the current profile from this thread, and each scan it
     * triggers runs in a PluginThread of its own that captures that profile.
     *
     * <p>Called only from {@link #init(WorkflowManager)}, never from the periodic tick, so each start
     * schedules exactly one follow-up. Only a later init or {@link #shutdown()} cancels it; an interrupt
     * from anywhere else does not.
     *
     * @param workflowManager
     * @param profile the profile current on this thread, used as the cancellation key
     * @throws IllegalArgumentException when it is not the current profile, see {@link #requireCurrentProfile(String)}
     */
    protected void scheduleFollowUpRecoveryScan(final WorkflowManager workflowManager, final String profile) {
        requireCurrentProfile(profile);
        if (!WorkflowRecoveryUtil.isRecoveryEnabled()) {
            return;
        }
        final long delay = getFollowUpScanDelayMillis();
        final long retryInterval = getFollowUpScanRetryIntervalMillis();
        final int maxAttempts = getFollowUpScanMaxAttempts();
        final String key = String.valueOf(profile);
        final FollowUpScan scan = new FollowUpScan();
        Thread followUp = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (!scan.sleep(delay)) {
                        return;
                    }
                    long staleFrom = System.nanoTime();
                    for (int attempt = 1; attempt <= maxAttempts; attempt++) {
                        try {
                            workflowManager.internalRecoverStuckToolActivities();
                        } catch (Exception e) {
                            LogUtil.error(SharkDeadlineThreadManager.class.getName(), e, "Error running the follow-up stuck activity recovery scan");
                        }
                        if (!scan.sleep(retryInterval)) {
                            return;
                        }
                        if (WorkflowRecoveryUtil.hasCompletedScanSince(profile, staleFrom)) {
                            return;
                        }
                    }
                    LogUtil.warn(SharkDeadlineThreadManager.class.getName(), "No stuck activity recovery scan completed for profile "
                            + profile + " after " + maxAttempts + " follow-up attempts; activities left by a crash just before this start are recovered by the next scan that runs");
                } finally {
                    followUpScanMap.remove(key, scan);
                }
            }
        });
        followUp.setName("StuckActivityRecoveryFollowUp-" + profile);
        followUp.setDaemon(true);
        scan.thread = followUp;
        FollowUpScan previous = followUpScanMap.put(key, scan);
        if (previous != null) {
            previous.cancel();
        }
        followUp.start();
    }

    protected long getFollowUpScanDelayMillis() {
        return WorkflowRecoveryUtil.getStaleTimeoutMillis() + FOLLOW_UP_SCAN_MARGIN;
    }

    protected long getFollowUpScanRetryIntervalMillis() {
        return FOLLOW_UP_SCAN_RETRY_INTERVAL;
    }

    protected int getFollowUpScanMaxAttempts() {
        return FOLLOW_UP_SCAN_MAX_ATTEMPTS;
    }

    /**
     * Cancels the pending follow-up scans when the application context closes, so a sleeping
     * follow-up neither keeps the webapp's class loader alive nor wakes up to scan through a closed
     * context after an undeploy.
     */
    public void shutdown() {
        cancelFollowUpRecoveryScans();
    }

    protected static void cancelFollowUpRecoveryScans() {
        synchronized (followUpScanMap) {
            for (FollowUpScan scan : followUpScanMap.values()) {
                scan.cancel();
            }
            followUpScanMap.clear();
        }
    }

    /**
     * A pending follow-up scan and the only way to cancel it. Any code holding the thread can
     * interrupt it, so an interrupt alone does not end the wait; ending it there would leave the
     * profile's crash-left activities unrecovered until the next start.
     */
    private static final class FollowUpScan {
        private volatile boolean cancelled;
        private volatile Thread thread;

        void cancel() {
            cancelled = true;
            Thread current = thread;
            if (current != null) {
                current.interrupt();
            }
        }

        /**
         * Waits out the whole period unless the scan is cancelled.
         *
         * @return false when the scan was cancelled
         */
        boolean sleep(long millis) {
            // capped so that adding it to nanoTime cannot overflow
            long deadline = System.nanoTime() + Math.min(TimeUnit.MILLISECONDS.toNanos(millis), Long.MAX_VALUE / 2);
            while (!cancelled) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return true;
                }
                try {
                    // nanosecond precision: whole milliseconds alone would end the wait up to 1 ms early
                    TimeUnit.NANOSECONDS.sleep(remaining);
                } catch (InterruptedException e) {
                    // not a cancellation unless cancel() set the flag; keep waiting
                }
            }
            return false;
        }
    }

    public void start(long interval) {
        String profile = DynamicDataSourceManager.getCurrentProfile();
        if (interval <= 0) {
            stopThread(profile);
        } else {
            if (interval < INTERVAL_MINIMUM) {
                interval = INTERVAL_MINIMUM;
            }
            DeadlineChecker thread = getThread(profile);
            if (thread == null) {
                // DeadlineChecker captures the ambient profile itself (we are on that profile's thread);
                // the map is still keyed by the same captured value.
                thread = new DeadlineChecker(
                    null,
                    interval,
                    10,
                    10,
                    true);
                threadMap.put(profile, thread);
            }
            else {
                if (interval != thread.getDelay()){
                    LogUtil.info(DeadlineThreadManager.class.getName(), "Deadline checking time initialized to " + interval + " ms. Deadline times: " + thread.getLimitStructs() + ". Checking " + thread.getInstancesPerTransaction() + " instances per transaction, ignoring " + thread.getFailuresToIgnore() + " failures for profile " + thread.getProfile());
                }
                thread.setDelay(interval);
                if (thread.isStopped()) {
                    LogUtil.info(DeadlineThreadManager.class.getName(), "Starting DeadlineChecker for profile " + profile);
                    thread.startChecker();
                }
            }
        }
    }
    
    public boolean isCheckerRunning() {
        String profile = DynamicDataSourceManager.getCurrentProfile();
        DeadlineChecker thread = getThread(profile);
        if (thread != null && !thread.isStopped()) {
            return true;
        }
        return false;
    }

    protected static DeadlineChecker getThread(String profile) {
        requireCurrentProfile(profile);
        DeadlineChecker thread = (DeadlineChecker)threadMap.get(profile);
        return thread;
    }

    protected static void stopThread(String profile) {
        requireCurrentProfile(profile);
        stopChecker(profile);
    }

    /**
     * Refuses a profile other than the one current on the calling thread.
     *
     * <p>The deadline checkers and follow-up scans of every profile are kept in static maps keyed by
     * profile, and the methods taking a profile are open to subclasses. Every real caller passes the
     * profile it is running under; accepting any other would let code running as one profile stop
     * another profile's deadline checker or replace its pending follow-up scan.
     *
     * @param profile the profile the caller wants to act on
     * @throws IllegalArgumentException when it is not the current profile
     */
    private static void requireCurrentProfile(String profile) {
        if (!WorkflowRecoveryUtil.getRecoveryLockKey(profile).equals(
                WorkflowRecoveryUtil.getRecoveryLockKey(DynamicDataSourceManager.getCurrentProfile()))) {
            throw new IllegalArgumentException("Deadline checker and follow-up scan of profile " + profile
                    + " can only be changed from that profile");
        }
    }

    /** Stops a profile's deadline checker whatever the current profile is; only init stops them all. */
    private static void stopChecker(String profile) {
        DeadlineChecker thread = (DeadlineChecker)threadMap.get(profile);
        if (thread != null) {
            LogUtil.info(DeadlineThreadManager.class.getName(), "Stopping DeadlineChecker for profile " + profile);
            thread.stopChecker();
            threadMap.remove(profile);
        }
    }

}
