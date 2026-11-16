package org.joget.workflow.util;

import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.ServerUtil;

/**
 * Centralizes recovery identity and timing knobs so the activity heartbeat and
 * stuck-activity recovery worker evaluate staleness with the same values.
 */
public class WorkflowRecoveryUtil {

    public static final String RECOVERY_TYPE_STUCK_ACTIVITIES = "stuckActivities";
    public static final String RECOVERY_ENABLED_SYSTEM_PROPERTY = "workflow.recovery.enabled";
    public static final String STALE_TIMEOUT_SYSTEM_PROPERTY = "workflow.recovery.stale.timeout.seconds";
    public static final String HEARTBEAT_INTERVAL_SYSTEM_PROPERTY = "workflow.activity.heartbeat.interval.seconds";
    public static final String RECOVERY_INTERVAL_SYSTEM_PROPERTY = "workflow.recovery.interval.seconds";
    public static final String CLOCK_SAMPLE_INTERVAL_SYSTEM_PROPERTY = "workflow.recovery.clock.sample.interval.seconds";
    public static final long DEFAULT_STALE_TIMEOUT_SECONDS = 900;
    public static final long MIN_STALE_TIMEOUT_SECONDS = 60;
    public static final long DEFAULT_HEARTBEAT_INTERVAL_SECONDS = 60;
    public static final long MIN_HEARTBEAT_INTERVAL_SECONDS = 10;
    public static final long MIN_RECOVERY_INTERVAL_SECONDS = 60;
    public static final long DEFAULT_CLOCK_SAMPLE_INTERVAL_SECONDS = 300;
    /**
     * Minimum number of heartbeats that must fit inside the stale timeout, so a missed tick never
     * makes a running execution or a held lock look abandoned.
     */
    public static final long HEARTBEATS_PER_STALE_TIMEOUT = 3;

    private static final String OWNER_ID = buildOwnerId();

    // Tracks profiles currently running stuck-activity recovery in this JVM, so that an overlapping
    // call for the same profile can skip spawning a recovery thread instead of racing the DB lock.
    private static final Set<String> RECOVERY_IN_PROGRESS = ConcurrentHashMap.newKeySet();

    // System.nanoTime() at which the latest scan that ran to completion in this JVM started, per
    // recovery lock key. Lets a caller that only triggers the asynchronous scan find out whether one
    // has actually covered everything that was stale at a given moment.
    private static final Map<String, Long> LAST_COMPLETED_SCAN_START = new ConcurrentHashMap<String, Long>();

    /**
     * This node's identity for every ownership decision in the recovery mechanism. Computed once per JVM.
     *
     * @return a non-blank id, unique among concurrently running nodes; see {@link #buildOwnerId()}
     */
    public static String getOwnerId() {
        return OWNER_ID;
    }

    /**
     * Whether stuck-activity recovery is switched on. Enabled unless
     * {@code -Dworkflow.recovery.enabled=false} is set, so an upgraded install gets the mechanism
     * without configuration, and an operator can turn the whole thing off in one place if it misbehaves.
     *
     * <p>When disabled, no execution markers are written at all - the marker only exists to inform
     * recovery, and the orphan sweep that would remove rows left by an abrupt shutdown does not run
     * either, so writing markers in this mode would accumulate rows with no way out.
     *
     * @return true when recovery, and therefore marker writing, should happen
     */
    public static boolean isRecoveryEnabled() {
        return !"false".equalsIgnoreCase(System.getProperty(RECOVERY_ENABLED_SYSTEM_PROPERTY));
    }

    /**
     * Reserves in-JVM the right to run a recovery scan for a profile, before the cross-node database
     * lock is taken.
     *
     * <p>Purely a local short-circuit: it stops a second scan for the same tenant in this JVM from
     * spawning a thread only to contend for the database lock. The database lock remains the actual
     * mutual exclusion, since it is the only thing the other nodes can see. Every successful call must
     * be paired with {@link #finishRecovery(String)} in a finally block, or that profile can never scan
     * again until the node restarts.
     *
     * @param profile tenant profile, may be null or blank for the default profile. It must be the
     *                profile current on the calling thread, see {@link #requireCurrentProfile(String)}
     * @return true if this caller may proceed; false if a scan for this profile is already in progress here
     */
    public static boolean tryStartRecovery(String profile) {
        requireCurrentProfile(profile);
        return RECOVERY_IN_PROGRESS.add(getRecoveryLockKey(profile));
    }

    /**
     * Releases the in-JVM reservation taken by {@link #tryStartRecovery(String)}. Must be called even
     * when the scan failed.
     *
     * @param profile the same profile passed to {@link #tryStartRecovery(String)}
     */
    public static void finishRecovery(String profile) {
        requireCurrentProfile(profile);
        RECOVERY_IN_PROGRESS.remove(getRecoveryLockKey(profile));
    }

    /**
     * Records that a scan which started at {@code scanStartNanos} went through its whole candidate
     * list for this profile while holding the recovery lease. A scan that failed or lost the lease
     * part way must not be recorded.
     *
     * @param profile the profile scanned
     * @param scanStartNanos {@link System#nanoTime()} taken after the lease was acquired and before
     *                       the candidate query
     */
    public static void recordCompletedScan(String profile, long scanStartNanos) {
        requireCurrentProfile(profile);
        LAST_COMPLETED_SCAN_START.merge(getRecoveryLockKey(profile), scanStartNanos,
                (previous, latest) -> latest - previous > 0 ? latest : previous);
    }

    /**
     * Refuses a profile other than the one current on the calling thread.
     *
     * <p>The scan bookkeeping is static and this class is visible to plugin code. Every real caller
     * passes the profile it is running under, so accepting any other would only let one tenant hold
     * another tenant's reservation, which stops that tenant's scans until the node restarts, or record
     * a scan for it that never ran.
     *
     * @param profile the profile the caller wants to act on
     * @throws IllegalArgumentException when it is not the current profile
     */
    protected static void requireCurrentProfile(String profile) {
        if (!getRecoveryLockKey(profile).equals(getRecoveryLockKey(DynamicDataSourceManager.getCurrentProfile()))) {
            throw new IllegalArgumentException("Workflow recovery state of profile " + profile
                    + " can only be changed from that profile");
        }
    }

    /**
     * Whether this JVM has completed a scan of the profile that started at or after {@code sinceNanos}.
     *
     * @param profile the profile
     * @param sinceNanos a {@link System#nanoTime()} value
     * @return true when such a scan has been recorded by {@link #recordCompletedScan(String, long)}
     */
    public static boolean hasCompletedScanSince(String profile, long sinceNanos) {
        Long start = LAST_COMPLETED_SCAN_START.get(getRecoveryLockKey(profile));
        return start != null && start - sinceNanos >= 0;
    }

    /**
     * How long an execution marker or recovery lock may go without a heartbeat before it is treated as
     * abandoned. Configurable via {@code -Dworkflow.recovery.stale.timeout.seconds}, floored at
     * {@link #MIN_STALE_TIMEOUT_SECONDS}.
     *
     * <p>This is the mechanism's central safety margin, and it is a trade-off in one number: too low and
     * a live tool that merely paused looks dead, too high and a genuinely dead node's work waits longer
     * to be picked up. Erring high is the safe direction - a delayed recovery is an inconvenience, a
     * recovered live tool is data corruption.
     *
     * @return the stale timeout in milliseconds
     */
    public static long getStaleTimeoutMillis() {
        return getStaleTimeoutSeconds() * 1000;
    }

    /**
     * How often a running execution refreshes its marker. Configurable via
     * {@code -Dworkflow.activity.heartbeat.interval.seconds}, but always clamped to at most
     * {@link #getStaleTimeoutMillis()} / {@link #HEARTBEATS_PER_STALE_TIMEOUT} - a configured value
     * wider than that would silently let one delayed tick expire a live execution, so it is ignored.
     *
     * @return the heartbeat interval in milliseconds, never less than 1 second
     */
    public static long getHeartbeatIntervalMillis() {
        long staleTimeoutSeconds = getStaleTimeoutSeconds();
        long heartbeatIntervalSeconds = getConfiguredSeconds(HEARTBEAT_INTERVAL_SYSTEM_PROPERTY, DEFAULT_HEARTBEAT_INTERVAL_SECONDS, MIN_HEARTBEAT_INTERVAL_SECONDS);
        // Fit at least HEARTBEATS_PER_STALE_TIMEOUT refreshes inside the stale window, so a single
        // delayed tick (GC pause, DB stall, thread starvation) cannot make a LIVE execution look
        // stale. Mirrors the recovery lock heartbeat, which uses the same fraction.
        return Math.max(1, Math.min(heartbeatIntervalSeconds, staleTimeoutSeconds / HEARTBEATS_PER_STALE_TIMEOUT)) * 1000;
    }

    /**
     * Interval between periodic stuck-activity scans, or 0 when only the startup scans should run.
     *
     * <p>Defaults to the stale timeout: an activity cannot become a recovery candidate faster than
     * that anyway, so scanning more often only adds queries, and tuning the stale timeout down
     * shortens the recovery latency without having to set a second property. Set the property to 0
     * (or any non-positive value) to recover only at startup.
     *
     * <p>This is an upper bound on the scan rate, not a schedule of its own. The scans are triggered
     * by the deadline checker (see
     * {@link org.joget.workflow.shark.DeadlineChecker#recoverStuckActivitiesIfDue()}), so they stop
     * when deadline checking is disabled and cannot happen more often than its interval. A stock install
     * has {@code deadlineCheckerInterval} blank, so periodic recovery is inert there and only the
     * startup scan and its follow-up run (see
     * {@code SharkDeadlineThreadManager#scheduleFollowUpRecoveryScan}), whatever this returns.
     *
     * @return the interval in milliseconds, or 0 for startup-only recovery
     */
    public static long getRecoveryIntervalMillis() {
        String value = System.getProperty(RECOVERY_INTERVAL_SYSTEM_PROPERTY);
        if (value != null && !value.trim().isEmpty()) {
            try {
                if (Long.parseLong(value.trim()) <= 0) {
                    return 0;
                }
            } catch (Exception e) {
                // an unparseable value falls through to the default below, same as the other knobs
            }
        }
        return getConfiguredSeconds(RECOVERY_INTERVAL_SYSTEM_PROPERTY, getStaleTimeoutSeconds(), MIN_RECOVERY_INTERVAL_SECONDS) * 1000;
    }

    /**
     * How long a single read of the database clock may be reused before it is read again.
     *
     * <p>Every ownership decision in the recovery mechanism is timestamped from the <em>database</em>
     * clock rather than the local one, because cluster nodes with skewed clocks must still agree on
     * what "abandoned" means. Reading it per call, however, put a round trip in front of every marker
     * write and every heartbeat. Sampling it and advancing the sample with a monotonic local clock
     * keeps the shared timebase while removing those round trips.
     *
     * <p>What a longer interval costs is only <em>rate</em> drift between the two clocks - the offset
     * itself is re-anchored on every refresh. Ordinary hardware drifts under 100 ppm, so even a
     * five-minute sample is tens of milliseconds out against a stale timeout measured in minutes. The
     * value is nevertheless clamped to {@link #getStaleTimeoutMillis()} /
     * {@link #HEARTBEATS_PER_STALE_TIMEOUT}, so a compressed stale timeout automatically tightens the
     * sampling instead of letting drift grow into a meaningful fraction of the window.
     *
     * <p>Set {@code -Dworkflow.recovery.clock.sample.interval.seconds=0} to disable sampling and read
     * the database clock on every call.
     *
     * @return the sample lifetime in milliseconds, or 0 to read the database clock every time
     */
    public static long getClockSampleIntervalMillis() {
        String value = System.getProperty(CLOCK_SAMPLE_INTERVAL_SYSTEM_PROPERTY);
        if (value != null && !value.trim().isEmpty()) {
            try {
                if (Long.parseLong(value.trim()) <= 0) {
                    return 0;
                }
            } catch (Exception e) {
                // an unparseable value falls through to the default below, same as the other knobs
            }
        }
        long staleTimeoutSeconds = getStaleTimeoutSeconds();
        long sampleIntervalSeconds = getConfiguredSeconds(CLOCK_SAMPLE_INTERVAL_SYSTEM_PROPERTY, DEFAULT_CLOCK_SAMPLE_INTERVAL_SECONDS, 1);
        return Math.max(1, Math.min(sampleIntervalSeconds, staleTimeoutSeconds / HEARTBEATS_PER_STALE_TIMEOUT)) * 1000;
    }

    /**
     * The cross-node lock key for one tenant's recovery scans.
     *
     * <p>The profile is part of the key because virtual-host profiles are separate databases: they must
     * not serialize against each other, and a key shared across tenants would let one busy tenant starve
     * the others. A blank profile maps to {@code "default"} so the single-tenant case has a stable key
     * rather than one that varies with how the profile happens to be reported.
     *
     * @param profile tenant profile, may be null or blank
     * @return the lock key, also used to identify the in-JVM reservation
     */
    public static String getRecoveryLockKey(String profile) {
        if (profile == null || profile.trim().isEmpty()) {
            profile = "default";
        }
        return RECOVERY_TYPE_STUCK_ACTIVITIES + ":" + profile;
    }

    /**
     * Reads a seconds-valued system property, falling back to a default and enforcing a floor.
     *
     * <p>An unparseable value is treated as unset rather than fatal - a typo in a JVM flag must not stop
     * the engine from starting. The floor exists because these knobs are compressed by test harnesses,
     * and a value low enough to make heartbeats race the stale window would produce exactly the
     * false-positive recovery this mechanism is meant to prevent.
     *
     * @param systemProperty property name to read
     * @param defaultValue used when unset, blank, or unparseable
     * @param minimumValue floor applied to whichever value is chosen
     * @return the effective value in seconds
     */
    protected static long getConfiguredSeconds(String systemProperty, long defaultValue, long minimumValue) {
        String value = System.getProperty(systemProperty);
        long result = defaultValue;
        if (value != null && !value.trim().isEmpty()) {
            try {
                result = Long.parseLong(value.trim());
            } catch (Exception e) {
                result = defaultValue;
            }
        }
        return Math.max(result, minimumValue);
    }

    /**
     * @return the effective stale timeout in seconds, shared by the marker, the lock and the scan so all
     *         three agree on what "abandoned" means
     */
    protected static long getStaleTimeoutSeconds() {
        return getConfiguredSeconds(STALE_TIMEOUT_SYSTEM_PROPERTY, DEFAULT_STALE_TIMEOUT_SECONDS, MIN_STALE_TIMEOUT_SECONDS);
    }

    /**
     * Builds the id that identifies this node as the owner of a recovery lock or an activity
     * execution marker. It MUST be different on every concurrently running node, otherwise every
     * "only the owner may ..." guard in
     * {@link org.joget.workflow.model.dao.WorkflowAssignmentDao} degrades to "anyone may ...".
     *
     * <p>{@link ServerUtil#getServerName()} is retained as the human-readable prefix when configured,
     * but never used as the complete identity. A rolling replacement, split-brain restart, or duplicate
     * configuration can put two live JVMs behind the same logical node name. A per-JVM UUID therefore
     * fences every process incarnation; old locks expire normally instead of being mistaken for ours.
     *
     * @return a non-blank owner id
     */
    protected static String buildOwnerId() {
        String serverName = ServerUtil.getServerName();
        if (serverName != null && !serverName.trim().isEmpty()) {
            return withIncarnationSuffix(serverName.trim());
        }

        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            host = null;
        }
        if (host == null || host.trim().isEmpty()) {
            host = "node";
        }
        // Host name alone is not enough: two nodes can run on the same host, and in a container the
        // process id is always 1. Combining both plus a random suffix keeps the id unique among
        // concurrent nodes without depending on either being distinctive on its own.
        return withIncarnationSuffix(host.trim() + "-" + getProcessId());
    }

    /** Keeps the owner id inside wf_activity_heartbeat.ownerId VARCHAR(255). */
    protected static String withIncarnationSuffix(String prefix) {
        String suffix = "-" + UUID.randomUUID().toString();
        int maxPrefixLength = 255 - suffix.length();
        if (prefix.length() > maxPrefixLength) {
            prefix = prefix.substring(0, maxPrefixLength);
        }
        return prefix + suffix;
    }

    /**
     * @return this JVM's process id, or {@code "0"} when it cannot be determined - the owner id also
     *         carries a random suffix, so a missing pid does not make two nodes collide
     */
    protected static String getProcessId() {
        try {
            String jvmName = ManagementFactory.getRuntimeMXBean().getName();
            if (jvmName != null && jvmName.contains("@")) {
                return jvmName.substring(0, jvmName.indexOf("@"));
            }
        } catch (Exception e) {
            // fall through to the generic value below
        }
        return "0";
    }
}
