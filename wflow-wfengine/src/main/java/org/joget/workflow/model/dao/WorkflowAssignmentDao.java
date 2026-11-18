package org.joget.workflow.model.dao;

import java.util.Collection;
import java.util.Set;
import org.joget.workflow.model.WorkflowActivity;
import org.joget.workflow.model.WorkflowAssignment;
import org.joget.workflow.model.WorkflowProcess;

public interface WorkflowAssignmentDao {

    /**
     * Outcome of {@link #claimActivityForRecoveryIfLockOwned(String, String, String, long)}.
     */
    enum RecoveryClaim {
        /** This node has reserved the activity and may restart it. */
        CLAIMED,
        /** The activity is live, already claimed, or gone; skip it and carry on with the scan. */
        NOT_CLAIMABLE,
        /** This node no longer holds the tenant recovery lease; the whole scan must stop. */
        LEASE_LOST
    }
    
    public Collection<WorkflowProcess> getProcesses(String packageId, String processDefId, String processId, String processName, String version, String recordId, String username, String state, String sort, Boolean desc, Integer start, Integer rows);
    
    public long getProcessesSize(String packageId, String processDefId, String processId, String processName, String version, String recordId, String username, String state);
    
    /**
     * Returns all the id of running process instances by requester
     * @return 
     */
    public Collection<String> getProcessIdsByRequester(String packageId, String processDefId, String username, String state);
    
    public String getRunningActivityIdByRecordId(String id, String processDefId, String activityDefId, String username);
    
    public WorkflowAssignment getAssignmentByRecordId(String id, String processDefId, String activityDefId, String username);
    
    public Set<String> getAssignmentProcessIds(String packageId, String processDefId, String processId, String activityDefId, String username, String state);
    
    public Collection<WorkflowAssignment> getAssignmentsByProcessIds(Collection<String> processIds, String username, String state, String sort, Boolean desc, Integer start, Integer rows);
    
    public Collection<WorkflowAssignment> getAssignments(String packageId, String processDefId, String processId, String activityDefId, String username, String state, String sort, Boolean desc, Integer start, Integer rows);
    
    public Collection<WorkflowActivity> getClosedActivities(String packageId, String processDefId, String processId, String activityDefId, String username, String state, String sort, Boolean desc, Integer start, Integer rows);
    
    public Collection<WorkflowActivity> getArchivedActivities(String packageId, String processDefId, String processId, String actDefId, String username, String state, String sort, Boolean desc, Integer start, Integer rows);

    public int getAssignmentSize(String packageId, String processDefId, String processId, String activityDefId, String username, String state);
    
    public int getClosedActivitiesSize(String packageId, String processDefId, String processId, String activityDefId, String username, String state);
    
    public int getArchivedActivitiesSize(String packageId, String processDefId, String processId, String actDefId, String username, String state);
    
    /**
     * Retrieve stale subflow, tools &amp; route which are safe recovery candidates.
     *
     * <p>"Looks stuck" is all this can establish: open, unassigned, and not touched since
     * {@code staleBefore}. A tool that legitimately runs longer than the stale timeout matches that
     * description exactly, so the result is a list of <em>candidates</em>, never a list of activities
     * that may be restarted. Whether an activity is genuinely abandoned is decided by
     * {@link #claimActivityForRecovery(String, String, long, long)}, which consults the execution
     * markers.
     *
     * @param staleBefore epoch millis; an activity is a candidate only if its last state change is at
     *                    or before this instant. An unknown last state time also qualifies, because it
     *                    cannot mean "recently active" and excluding it would make such rows
     *                    permanently unrecoverable.
     * @return rows of {@code [processDefId, processId, activityId]}, empty when nothing looks stuck
     */
    default Collection<Object[]> getRecoverableStuckTools(long staleBefore) {
        throw new UnsupportedOperationException("getRecoverableStuckTools is not implemented by " + getClass().getName());
    }

    /**
     * As {@link #getRecoverableStuckTools(long)}, but derives {@code staleBefore} from the database
     * clock so leases written by different cluster nodes share one timebase.
     *
     * @param staleTimeout how long without a heartbeat before an execution counts as abandoned, in millis
     * @return rows of {@code [processDefId, processId, activityId]}
     */
    default Collection<Object[]> getRecoverableStuckToolsUsingDatabaseTime(long staleTimeout) {
        throw new UnsupportedOperationException("getRecoverableStuckToolsUsingDatabaseTime is not implemented by " + getClass().getName());
    }

    /**
     * Only stuck tools having "open.running" status during startup
     *
     * @deprecated Use {@link #getRecoverableStuckTools(long)} for stale-aware recovery. This overload
     *             treats <em>every</em> open unassigned activity as a candidate - including tools that
     *             started a moment ago.
     * @return
     */
    @Deprecated
    public Collection<Object[]> getStuckTools();

    /**
     * Records that this node has begun executing a tool activity, so a recovery scan on any node can
     * tell a live execution from an abandoned one.
     *
     * @param processDefId
     * @param processId
     * @param activityId the activity id, and the marker's primary key
     * @param activityDefId
     * @param ownerId this node's recovery owner id, from
     *                {@link org.joget.workflow.util.WorkflowRecoveryUtil#getOwnerId()}
     * @param now epoch millis to record as the start and first heartbeat
     */
    default void markActivityExecutionStarted(String processDefId, String processId, String activityId, String activityDefId, String ownerId, long now) {
        throw new UnsupportedOperationException("markActivityExecutionStarted is not implemented by " + getClass().getName());
    }

    /**
     * Production entry point that timestamps the marker with the authoritative database clock.
     */
    default void markActivityExecutionStarted(String processDefId, String processId, String activityId, String activityDefId, String ownerId) {
        throw new UnsupportedOperationException("markActivityExecutionStarted is not implemented by " + getClass().getName());
    }

    /**
     * Refreshes a running execution's marker, which is how this node keeps proving the tool is alive.
     *
     * @param activityId
     * @param ownerId the node claiming to own the execution; a blank id owns nothing
     * @param now epoch millis to record as the latest heartbeat
     * @return true if the marker was refreshed; false when it is gone, owned by another node, or no
     *         longer running - all of which mean this node should stop assuming it is protected
     */
    default boolean heartbeatActivityExecution(String activityId, String ownerId, long now) {
        throw new UnsupportedOperationException("heartbeatActivityExecution is not implemented by " + getClass().getName());
    }

    default boolean heartbeatActivityExecution(String activityId, String ownerId) {
        throw new UnsupportedOperationException("heartbeatActivityExecution is not implemented by " + getClass().getName());
    }

    /**
     * The owner id recorded on an activity's recovery marker, or null when the activity has no marker.
     * For diagnostics only, not for ownership decisions.
     *
     * @param activityId
     * @return the owning node's id, or null when no marker exists
     */
    default String getActivityExecutionOwner(String activityId) {
        throw new UnsupportedOperationException("getActivityExecutionOwner is not implemented by " + getClass().getName());
    }

    /**
     * Releases this node's recovery claim on an activity once its restart attempt is over. Only a
     * {@code RECOVERING} marker owned by {@code ownerId} is removed; a {@code RUNNING} marker written by a
     * restarted tool is left for its own completion cleanup or for stale recovery.
     * @param activityId
     * @param ownerId the node that claimed the activity
     * @return true when the claim was removed
     */
    default boolean releaseActivityRecoveryClaim(String activityId, String ownerId) {
        throw new UnsupportedOperationException("releaseActivityRecoveryClaim is not implemented by " + getClass().getName());
    }

    /**
     * Removes an execution marker only after the activity's completed state is visible in a new
     * transaction, so a rollback cannot expose an unfinished activity without its marker.
     *
     * @param activityId
     * @param ownerId
     * @return true when this owner removed the marker
     */
    default boolean clearActivityExecutionIfCompleted(String activityId, String ownerId) {
        throw new UnsupportedOperationException("clearActivityExecutionIfCompleted is not implemented by " + getClass().getName());
    }

    /**
     * Takes the cross-node lock that limits a tenant to one recovery scan at a time.
     *
     * @param lockKey profile-scoped lock key from
     *                {@link org.joget.workflow.util.WorkflowRecoveryUtil#getRecoveryLockKey(String)}
     * @param ownerId this node's recovery owner id
     * @param now epoch millis to record as the start and first heartbeat
     * @param staleBefore epoch millis; a lock last heartbeated at or before this is treated as dead
     * @return true if this node now holds the lock and may scan
     */
    default boolean acquireRecoveryLock(String lockKey, String ownerId, long now, long staleBefore) {
        throw new UnsupportedOperationException("acquireRecoveryLock is not implemented by " + getClass().getName());
    }

    default boolean acquireRecoveryLock(String lockKey, String ownerId, long staleTimeout) {
        throw new UnsupportedOperationException("acquireRecoveryLock is not implemented by " + getClass().getName());
    }

    /**
     * Keeps a held recovery lock alive, so a long scan is not mistaken for a dead one. Only the current
     * owner may refresh.
     *
     * @param lockKey
     * @param ownerId the node claiming to hold the lock
     * @param now epoch millis to record as the latest heartbeat
     * @return true if the lock was refreshed; false when it is gone or now held by another node
     */
    default boolean heartbeatRecoveryLock(String lockKey, String ownerId, long now) {
        throw new UnsupportedOperationException("heartbeatRecoveryLock is not implemented by " + getClass().getName());
    }

    default boolean heartbeatRecoveryLock(String lockKey, String ownerId) {
        throw new UnsupportedOperationException("heartbeatRecoveryLock is not implemented by " + getClass().getName());
    }

    /**
     * Gives up the recovery lock at the end of a scan. A no-op when the lock has already been taken
     * over by another node.
     *
     * @param lockKey
     * @param ownerId the node releasing the lock; only its own lock is removed
     */
    default void releaseRecoveryLock(String lockKey, String ownerId) {
        throw new UnsupportedOperationException("releaseRecoveryLock is not implemented by " + getClass().getName());
    }

    /**
     * Decides whether one candidate activity is genuinely abandoned, and if so reserves it for this node
     * to restart. A marker whose heartbeat is still fresh always wins and the claim is refused -
     * including when the fresh marker belongs to this same node.
     *
     * <p>A caller that gets {@code false} must leave the marker completely alone: deleting it would
     * remove the live executor's protection.
     *
     * @param activityId
     * @param ownerId this node's recovery owner id
     * @param now epoch millis to record on the claim
     * @param staleBefore epoch millis; a marker heartbeated after this is considered alive and wins
     * @return true if this node has reserved the activity and may restart it
     */
    default boolean claimActivityForRecovery(String activityId, String ownerId, long now, long staleBefore) {
        throw new UnsupportedOperationException("claimActivityForRecovery is not implemented by " + getClass().getName());
    }

    /**
     * Renews the tenant recovery lease with a conditional update and claims one activity only if that
     * succeeded, so a node that lost an expired lease cannot resume and claim new work.
     *
     * @param lockKey
     * @param activityId
     * @param ownerId
     * @param staleTimeout
     * @return {@link RecoveryClaim#CLAIMED} if this node has reserved the activity and may restart it,
     *         {@link RecoveryClaim#LEASE_LOST} if the lease renewal failed, otherwise
     *         {@link RecoveryClaim#NOT_CLAIMABLE}
     */
    default RecoveryClaim claimActivityForRecoveryIfLockOwned(String lockKey, String activityId, String ownerId, long staleTimeout) {
        throw new UnsupportedOperationException("claimActivityForRecoveryIfLockOwned is not implemented by " + getClass().getName());
    }

    /**
     * Re-checks, inside the restart transaction, that a claimed activity is still worth restarting.
     *
     * @param processId the owning process, requested first to keep this in step with the engine's lock
     *                  order; may be null only for callers that have no process context
     * @param activityId
     * @param ownerId this node's recovery owner id; the claim must belong to it
     * @param staleBefore epoch millis, the same value used to select the candidate
     * @return true if the restart should go ahead
     */
    default boolean isActivityRecoverableForOwner(String processId, String activityId, String ownerId, long staleBefore) {
        throw new UnsupportedOperationException("isActivityRecoverableForOwner is not implemented by " + getClass().getName());
    }

    default boolean isActivityRecoverableForOwnerUsingDatabaseTime(String processId, String activityId, String ownerId, long staleTimeout) {
        throw new UnsupportedOperationException("isActivityRecoverableForOwnerUsingDatabaseTime is not implemented by " + getClass().getName());
    }

    /**
     * Removes activity heartbeat rows whose activity is gone or no longer open, so markers left by a
     * node killed mid-execution cannot accumulate. The recovery lock row is never swept here.
     *
     * @return number of heartbeat rows removed
     */
    default int cleanupOrphanedActivityRecoveryMarkers() {
        throw new UnsupportedOperationException("cleanupOrphanedActivityRecoveryMarkers is not implemented by " + getClass().getName());
    }

    public Collection<String> getPackageDefIds(String packageId);
    
    /**
     * Migrate the process instance from one version to another version
     * @param packageId 
     * @return  
     */
    public Collection<String> getMigrateProcessInstances(String packageId);
    
    public Set<String> getUsedVersion(String packageId);
    
    /**
     * Migrate the process instance from one version to another version
     * @param processId
     * @param newVersion
     * @return true only when the instance runs on the new version. A false result does not say
     *      whether the instance cannot be migrated or whether an error prevented the attempt;
     *      callers that need to tell those apart, such as one deciding whether to abort the
     *      instance, must use {@link #migrateProcessInstanceWithResult(String, String)} instead.
     */
    public boolean migrateProcessInstance(String processId, String newVersion);

    /**
     * Migrate the process instance from one version to another version, reporting why the
     * migration did not happen when it does not.
     * <p>
     * Only an {@link ProcessMigrationResult#isAbortable() abortable} outcome means the instance
     * genuinely cannot exist in the new version. {@link ProcessMigrationResult#ERROR} covers
     * transient conditions, such as the Hibernate session being closed by a server shutdown, so
     * the instance must be left on its current version and retried rather than aborted.
     * </p>
     * <p>
     * Defaulted so that an implementation outside the platform keeps compiling; such an
     * implementation reports only migrated or not, and therefore cannot distinguish a transient
     * failure. Every implementation shipped with the platform overrides this.
     * </p>
     *
     * @param processId
     * @param newVersion
     * @return the outcome of the migration attempt
     */
    default ProcessMigrationResult migrateProcessInstanceWithResult(String processId, String newVersion) {
        return migrateProcessInstance(processId, newVersion) ? ProcessMigrationResult.MIGRATED : ProcessMigrationResult.MISSING_ACTIVITY;
    }

    /**
     * Whether any process definition of the given package version is deployed in the workflow
     * engine. A migration checks this before touching any instance: if the target version is not
     * deployed, every instance would otherwise come back MISSING_PROCESS_DEFINITION and be aborted.
     * <p>
     * A failure to check must propagate rather than return false, so a caller can tell "not
     * deployed" from "could not check".
     * </p>
     * <p>
     * Defaulted to true so that an implementation outside the platform keeps compiling and its
     * migrations are not blocked by a check it cannot answer. Every implementation shipped with
     * the platform overrides this.
     * </p>
     *
     * @param packageId
     * @param version
     * @return true when at least one process definition of that package version exists
     */
    default boolean isProcessVersionDeployed(String packageId, String version) {
        return true;
    }
    
    /**
     * Used to check is there any completed process in shark table
     */
    public boolean hasNonHistoryCompletedProcess();
    
    public Collection<WorkflowProcess> getProcessHistories(String packageId, String processDefId, String processId, String processName, String version, String recordId, String username, String sort, Boolean desc, Integer start, Integer rows);
    
    public long getProcessHistoriesSize(String packageId, String processDefId, String processId, String processName, String version, String recordId, String username);
    
    public Collection<WorkflowActivity> getActivityHistories(String processId, String actDefId, String username, String sort, Boolean desc, Integer start, Integer rows);
    
    public long getActivityHistoriesSize(String processId, String actDefId, String username);
    
    public WorkflowProcess getProcessHistoryById(String processId);
    
    public WorkflowActivity getActivityHistoryById(String activityId);
    
    public void deleteProcessHistory(String processId);
}
