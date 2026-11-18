package org.joget.workflow.model.dao;

import java.util.Collection;
import java.util.Set;
import org.joget.workflow.model.WorkflowActivity;
import org.joget.workflow.model.WorkflowAssignment;
import org.joget.workflow.model.WorkflowProcess;

public interface WorkflowAssignmentDao {
    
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
     * Only stuck tools having "open.running" status during startup
     * @return 
     */
    public Collection<Object[]> getStuckTools();
    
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
