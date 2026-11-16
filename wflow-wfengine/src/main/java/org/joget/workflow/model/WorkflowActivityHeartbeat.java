package org.joget.workflow.model;

/**
 * A row in wf_activity_heartbeat, the dedicated table that tracks liveness for the stuck
 * activity recovery mechanism. Two kinds of rows share the table:
 *
 * <ul>
 *   <li>{@link #TYPE_ACTIVITY} - one row per in-flight tool activity execution, keyed by the
 *       Shark activity id, refreshed by the activity heartbeat and deleted when the tool ends.</li>
 *   <li>{@link #TYPE_RECOVERY_LOCK} - one row per tenant recovery worker, keyed by
 *       {@link #RECOVERY_LOCK_ID_PREFIX} + lock key, so only one cluster node scans for stuck
 *       activities at a time.</li>
 * </ul>
 *
 * <p>Keeping this state out of SHKActivities and wf_setup means recovery bookkeeping never writes to
 * the Shark engine tables and never competes with configuration reads.
 *
 * <p>A plain Hibernate entity on purpose: not {@code Serializable}, and in no cache or Ignite
 * configuration. All cross-node coordination happens in the database, because a node can be partitioned
 * from the cluster while still reaching the database - and a cached view of who owns what is exactly the
 * thing that must not be allowed to go stale here.
 */
public class WorkflowActivityHeartbeat {

    /** An in-flight tool activity execution. Keyed by the Shark activity id. */
    public static final String TYPE_ACTIVITY = "activity";
    /** A tenant's recovery scan lock. Keyed by {@link #RECOVERY_LOCK_ID_PREFIX} + lock key. */
    public static final String TYPE_RECOVERY_LOCK = "recoveryLock";

    /** The owning node is executing this activity now, and is refreshing the row. Protects the tool. */
    public static final String STATUS_RUNNING = "RUNNING";
    /**
     * A recovery scan has taken the activity over to restart it. Reached only from a marker whose
     * heartbeat had already gone stale, or by inserting a fresh row for an activity that had none. The
     * previous executor can no longer heartbeat a row in this state, so ownership cannot flip back.
     */
    public static final String STATUS_RECOVERING = "RECOVERING";
    /** Held by a {@link #TYPE_RECOVERY_LOCK} row while its owner scans. */
    public static final String STATUS_LOCKED = "LOCKED";

    /**
     * Prefixes recovery lock ids so they can never collide with a Shark activity id in the shared
     * primary key.
     */
    public static final String RECOVERY_LOCK_ID_PREFIX = "recoveryLock:";

    /** Shark activity id, or a prefixed lock key. The primary key, so it also decides insert races. */
    private String id;
    /** {@link #TYPE_ACTIVITY} or {@link #TYPE_RECOVERY_LOCK}. */
    private String type;
    private String processDefId;
    private String processId;
    private String activityDefId;
    /**
     * The node that owns this row, from {@link org.joget.workflow.util.WorkflowRecoveryUtil#getOwnerId()}.
     * Every "only the owner may ..." guard turns on this value, so a blank one owns nothing.
     */
    private String ownerId;
    /** One of the {@code STATUS_*} constants. */
    private String status;
    /** Epoch millis the execution first began; preserved across a recovery restart of the same activity. */
    private Long startedTime;
    /**
     * Epoch millis of the last refresh. The whole mechanism turns on this one value: an owner that stops
     * updating it is, after the stale timeout, treated as dead.
     */
    private Long lastHeartbeatTime;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getProcessDefId() {
        return processDefId;
    }

    public void setProcessDefId(String processDefId) {
        this.processDefId = processDefId;
    }

    public String getProcessId() {
        return processId;
    }

    public void setProcessId(String processId) {
        this.processId = processId;
    }

    public String getActivityDefId() {
        return activityDefId;
    }

    public void setActivityDefId(String activityDefId) {
        this.activityDefId = activityDefId;
    }

    public String getOwnerId() {
        return ownerId;
    }

    public void setOwnerId(String ownerId) {
        this.ownerId = ownerId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Long getStartedTime() {
        return startedTime;
    }

    public void setStartedTime(Long startedTime) {
        this.startedTime = startedTime;
    }

    public Long getLastHeartbeatTime() {
        return lastHeartbeatTime;
    }

    public void setLastHeartbeatTime(Long lastHeartbeatTime) {
        this.lastHeartbeatTime = lastHeartbeatTime;
    }
}
