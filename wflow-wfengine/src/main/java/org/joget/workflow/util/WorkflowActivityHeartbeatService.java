package org.joget.workflow.util;

import java.util.Objects;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.LogUtil;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Persists activity execution markers in transactions that are independent of the workflow engine
 * transaction. A marker must be committed before a tool starts so another node can see it while the
 * surrounding workflow transaction remains open. Marker removal likewise runs after, and separately
 * from, the workflow transaction that commits the tool's completed activity state.
 */
public class WorkflowActivityHeartbeatService {

    private WorkflowAssignmentDao workflowAssignmentDao;
    private TransactionTemplate transactionTemplateRequiresNew;

    public void setWorkflowAssignmentDao(WorkflowAssignmentDao workflowAssignmentDao) {
        this.workflowAssignmentDao = workflowAssignmentDao;
    }

    public void setTransactionTemplateRequiresNew(TransactionTemplate transactionTemplateRequiresNew) {
        this.transactionTemplateRequiresNew = transactionTemplateRequiresNew;
    }

    /**
     * Writes and commits the execution marker before the tool body is allowed to run.
     *
     * @param profile the tenant profile the caller captured for this execution; must be the profile
     *                that is current on this thread
     * @throws IllegalStateException when {@code profile} is not the current profile, so the caller runs
     *         the tool unprotected and says so rather than writing the marker into the wrong tenant
     */
    public void markActivityExecutionStarted(final String profile, final String processDefId,
            final String processId, final String activityId, final String activityDefId,
            final String ownerId) {
        if (!isCurrentProfile(profile)) {
            throw new IllegalStateException("Refusing to write the recovery marker for " + activityId
                    + ": captured profile " + profile + " is not the current profile "
                    + DynamicDataSourceManager.getCurrentProfile());
        }
        transactionTemplateRequiresNew.executeWithoutResult(status ->
                workflowAssignmentDao.markActivityExecutionStarted(processDefId, processId,
                        activityId, activityDefId, ownerId));
    }

    /**
     * Removes this execution's marker only when the committed Shark state says the activity completed.
     * An open activity, a rollback, or an ownership change deliberately leaves the marker for stale
     * recovery instead of making an unfinished tool look safe to restart immediately.
     *
     * @param profile the tenant profile captured when the marker was written
     * @return true only when this owner removed the marker; false, leaving the marker for stale
     *         recovery, when {@code profile} is no longer the current profile
     */
    public boolean clearActivityExecutionIfCompleted(final String profile, final String activityId,
            final String ownerId) {
        if (!isCurrentProfile(profile)) {
            LogUtil.warn(WorkflowActivityHeartbeatService.class.getName(), "Leaving the recovery marker for "
                    + activityId + " to stale recovery: captured profile " + profile
                    + " is not the current profile " + DynamicDataSourceManager.getCurrentProfile());
            return false;
        }
        Boolean result = transactionTemplateRequiresNew.execute(status ->
                workflowAssignmentDao.clearActivityExecutionIfCompleted(activityId, ownerId));
        return Boolean.TRUE.equals(result);
    }

    /**
     * Whether {@code profile} is the profile this thread already resolves to, by the same lookup the
     * tool handler used to capture it.
     *
     * <p>Marker writes run on the engine thread that executes the tool, and transaction completion runs
     * on that same thread, so the captured profile is always the current one. This class therefore never
     * switches profile itself. A switch here would need a security manager exemption for a public bean
     * that takes the target profile as an argument, which any code able to reach the bean could use to
     * act inside another tenant; refusing a mismatch costs nothing on the real path and leaves a stray
     * marker to the stale timeout at worst.
     */
    private static boolean isCurrentProfile(String profile) {
        return Objects.equals(profile, DynamicDataSourceManager.getCurrentProfile());
    }
}
