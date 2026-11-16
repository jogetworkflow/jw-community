package org.joget.workflow.shark;

import org.joget.commons.util.LogUtil;
import org.enhydra.shark.StandardToolActivityHandler;
import org.enhydra.shark.api.client.wfmc.wapi.WMSessionHandle;
import org.enhydra.shark.api.internal.toolagent.ToolAgentGeneralException;
import org.enhydra.shark.api.internal.working.WfActivityInternal;
import org.springframework.context.ApplicationContext;
import org.joget.workflow.model.WorkflowAssignment;
import org.joget.workflow.model.WorkflowVariable;
import org.joget.workflow.util.WorkflowUtil;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Map;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.workflow.model.dao.WorkflowHelper;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;
import org.joget.workflow.util.WorkflowActivityHeartbeatManager;
import org.joget.workflow.util.WorkflowActivityHeartbeatService;
import org.joget.workflow.util.WorkflowRecoveryUtil;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public class WorkflowToolActivityHandler extends StandardToolActivityHandler {

    public WorkflowToolActivityHandler() {
        super();
    }

    /**
     * Runs a tool activity's plugin, bracketed by the recovery bookkeeping that tells a recovery scan on
     * any node that this execution is alive.
     *
     * <p>The ordering matters and is the subject of issue #1531. The marker is written before the tool
     * body, because a tool that runs longer than the stale timeout is indistinguishable from an abandoned
     * one and would otherwise be restarted mid-flight. Its heartbeat continues after the tool body
     * returns and the marker is removed only from the surrounding transaction's after-completion
     * callback, after a commit makes Shark's completed activity state visible. A rollback leaves the
     * marker to age into stale recovery.
     *
     * <p>Marker handling is nonetheless best effort, and deliberately cannot fail this method: see the
     * inner try/catch below for why a bookkeeping error must degrade to running unprotected rather than
     * skipping the tool. It is retried once first, and an execution that ends up with no marker is
     * reported to the log and the audit trail by {@link #reportUnprotectedExecution}, because such a tool
     * really can be restarted by a recovery scan while it is still running.
     *
     * @param shandle
     * @param act the tool activity to execute
     * @throws Exception
     * @throws ToolAgentGeneralException
     */
    @Override
    public void executeActivity(WMSessionHandle shandle, WfActivityInternal act) throws Exception, ToolAgentGeneralException {

        ApplicationContext appContext = WorkflowUtil.getApplicationContext();
        WorkflowHelper workflowMapper = (WorkflowHelper) appContext.getBean("workflowHelper");
        WorkflowAssignment workflowAssignment = null;
        String executionActivityId = null;
        String executionProfile = null;
        String executionOwnerId = WorkflowRecoveryUtil.getOwnerId();
        boolean completionCleanupRegistered = false;
        // Filled once the heartbeat is registered; the completion callback is registered before that.
        final AtomicReference<WorkflowActivityHeartbeatManager.Registration> heartbeat = new AtomicReference<WorkflowActivityHeartbeatManager.Registration>();
        
        try {
            String processId = act.container(shandle).manager(shandle).name(shandle);
            String activityId = act.activity_definition_id(shandle);
            String version = act.container(shandle).manager(shandle).version(shandle);
            
            // retrieve assignment
            workflowAssignment = new WorkflowAssignment();
            workflowAssignment.setProcessId(act.process_id(shandle));
            workflowAssignment.setProcessDefId(processId);
            workflowAssignment.setProcessName(act.container(shandle).name(shandle));
            workflowAssignment.setProcessVersion(version);
            workflowAssignment.setProcessRequesterId((String) shandle.getVendorData());
            workflowAssignment.setDescription(act.description(shandle));
            workflowAssignment.setActivityDefId(activityId);
            workflowAssignment.setActivityId(act.key(shandle));
            workflowAssignment.setActivityName(act.name(shandle));
            workflowAssignment.setAssigneeId(act.getPerformerId(shandle));
            // Skip the marker entirely when recovery is disabled: nothing reads the markers in that
            // mode, and the orphan cleanup that would remove rows left behind by an abrupt shutdown
            // never runs either, so the rows would accumulate with no way out.
            if (WorkflowRecoveryUtil.isRecoveryEnabled()) {
                // Recovery bookkeeping is best-effort and must never be able to stop the tool from
                // running. Without its own catch, a failure here (missing wf_activity_heartbeat on an
                // upgraded database, a lock wait timeout, any other DB error) would fall into the outer
                // catch below and skip the tool body while the activity still completes and the process
                // advances - silently losing the tool's work. Degrade to running the tool with no
                // marker instead: the tool is then unprotected from recovery, which is strictly better
                // than not running at all.
                try {
                    WorkflowAssignmentDao workflowAssignmentDao = (WorkflowAssignmentDao) appContext.getBean("workflowAssignmentDao");
                    final WorkflowActivityHeartbeatService heartbeatService = (WorkflowActivityHeartbeatService) appContext.getBean("workflowActivityHeartbeatService");
                    executionProfile = DynamicDataSourceManager.getCurrentProfile();
                    // REQUIRES_NEW makes the marker visible to other nodes while the surrounding Shark
                    // transaction remains open for the duration of the tool.
                    markActivityExecutionStartedWithRetry(heartbeatService, executionProfile,
                            workflowAssignment, executionOwnerId);
                    executionActivityId = workflowAssignment.getActivityId();

                    // Keep heartbeating until the surrounding workflow transaction finishes. Clearing in
                    // this method's finally block is too early: Shark commits the completed activity state
                    // only after executeActivity returns.
                    completionCleanupRegistered = registerCompletionCleanup(heartbeatService,
                            executionProfile, executionActivityId, executionOwnerId, heartbeat);
                    heartbeat.set(WorkflowActivityHeartbeatManager.register(workflowAssignmentDao, workflowAssignment.getActivityId(), executionOwnerId, WorkflowRecoveryUtil.getHeartbeatIntervalMillis()));
                } catch (Exception e) {
                    reportUnprotectedExecution(workflowMapper, workflowAssignment, e);
                }
            }
            
            //call this just to set process link for subflow
            WorkflowManager workflowManager = (WorkflowManager) appContext.getBean("workflowManager");
            workflowManager.getProcessDefIdByInstanceId(workflowAssignment.getProcessId());

            // retrieve workflow variables
            List<WorkflowVariable> processVariableList = new ArrayList();
            Map variableMap = act.process_context(shandle);
            Iterator it = variableMap.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, String> pairs = (Map.Entry) it.next();
                WorkflowVariable var = new WorkflowVariable();
                var.setId(pairs.getKey());
                var.setVal(pairs.getValue());
                processVariableList.add(var);
            }
            workflowAssignment.setProcessVariableList(processVariableList);
            
            // execute tool
            WorkflowUtil.addAuditTrail(this.getClass().getName(), "executeTool", workflowAssignment.getActivityId(), new Class[]{WorkflowAssignment.class}, new Object[]{workflowAssignment}, null);
            if(!workflowMapper.executeTool(workflowAssignment)){
                WorkflowUtil.addAuditTrail(this.getClass().getName(), "executeActivity", "Could not execute tool [processId=" + act.container(shandle).manager(shandle).name(shandle) + ", version=" + act.container(shandle).manager(shandle).version(shandle) + ", activityId=" + act.activity_definition_id(shandle) + "]", new Class[]{WorkflowAssignment.class}, new Object[]{workflowAssignment}, null);
            }else{
                WorkflowUtil.addAuditTrail(this.getClass().getName(), "executeToolCompleted", workflowAssignment.getActivityId(), new Class[]{WorkflowAssignment.class}, new Object[]{workflowAssignment}, null);
            }

        } catch (Exception ex) {
            workflowMapper.addAuditTrail(this.getClass().getName(), "executeActivity", "Could not execute tool [processId=" + act.container(shandle).manager(shandle).name(shandle) + ", version=" + act.container(shandle).manager(shandle).version(shandle) + ", activityId=" + act.activity_definition_id(shandle) + "]", new Class[]{WorkflowAssignment.class}, new Object[]{workflowAssignment}, null);
            LogUtil.error(getClass().getName(), ex, "Could not execute tool [processId=" + act.container(shandle).manager(shandle).name(shandle) + ", version=" + act.container(shandle).manager(shandle).version(shandle) + ", activityId=" + act.activity_definition_id(shandle) + "]");
        } finally {
            if (executionActivityId != null && !completionCleanupRegistered) {
                // With no transaction synchronization there is no reliable completed-state commit to
                // observe. Stop the ticker but deliberately leave the marker to age into recovery rather
                // than clearing an activity that may still roll back.
                WorkflowActivityHeartbeatManager.unregister(heartbeat.get());
            }
        }
    }

    /**
     * Writes the execution marker, retrying once before giving up.
     *
     * <p>The dominant expected failure is a lock wait timeout on a row that is only ever contended by a
     * recovery scan, so a second immediate attempt usually finds the contention gone. The retry is
     * deliberately immediate and single: this runs before the tool body on the engine thread, so it must
     * not add a sleep or an unbounded number of attempts to every tool execution. A structural failure -
     * a missing {@code wf_activity_heartbeat} table on an upgraded database - fails both attempts fast and
     * falls through to {@link #reportUnprotectedExecution}.
     *
     * @throws Exception the second attempt's failure, so the caller reports the lost protection
     */
    protected void markActivityExecutionStartedWithRetry(WorkflowActivityHeartbeatService heartbeatService,
            String profile, WorkflowAssignment workflowAssignment, String ownerId) throws Exception {
        try {
            heartbeatService.markActivityExecutionStarted(profile, workflowAssignment.getProcessDefId(),
                    workflowAssignment.getProcessId(), workflowAssignment.getActivityId(),
                    workflowAssignment.getActivityDefId(), ownerId);
        } catch (Exception first) {
            LogUtil.warn(getClass().getName(), "Retrying the recovery marker write for "
                    + workflowAssignment.getActivityId() + " after: " + first.getMessage());
            heartbeatService.markActivityExecutionStarted(profile, workflowAssignment.getProcessDefId(),
                    workflowAssignment.getProcessId(), workflowAssignment.getActivityId(),
                    workflowAssignment.getActivityDefId(), ownerId);
        }
    }

    /**
     * Records that this tool is about to run with no recovery marker, and what that costs.
     *
     * <p>Running unprotected is the right trade - it is strictly better than skipping the tool - but it
     * silently reinstates the defect of issue #1531 for this one activity: with no marker, a recovery
     * scan on any node sees an open, unassigned activity older than the stale timeout, claims it by
     * inserting a marker of its own, and restarts the tool underneath itself. That exposure has to be
     * diagnosable after the fact, not merely visible in a log line whose wording gives no hint of the
     * consequence, so it also goes to the audit trail.
     */
    protected void reportUnprotectedExecution(WorkflowHelper workflowMapper,
            WorkflowAssignment workflowAssignment, Exception e) {
        String activityId = workflowAssignment.getActivityId();
        long staleSeconds = WorkflowRecoveryUtil.getStaleTimeoutMillis() / 1000;
        LogUtil.error(getClass().getName(), e, "Could not mark workflow activity execution for "
                + activityId + "; the tool will run WITHOUT recovery protection and may be restarted by a"
                + " recovery scan after " + staleSeconds + "s if it is still running");
        try {
            workflowMapper.addAuditTrail(this.getClass().getName(), "executeActivity",
                    "Tool activity running without a recovery marker and may be restarted by a recovery"
                    + " scan after " + staleSeconds + "s [activityId=" + activityId + "]",
                    new Class[]{WorkflowAssignment.class}, new Object[]{workflowAssignment}, null);
        } catch (Exception auditFailure) {
            // The audit trail is the diagnostic, not the protection. Never let it stop the tool.
            LogUtil.debug(getClass().getName(), "Could not audit the unprotected execution of "
                    + activityId + ": " + auditFailure.getMessage());
        }
    }

    /**
     * Defers marker removal until Shark's completed activity state has committed. A rollback only stops
     * the heartbeat; it leaves the marker behind so the still-open activity becomes recoverable after the
     * stale timeout.
     */
    protected boolean registerCompletionCleanup(final WorkflowActivityHeartbeatService heartbeatService,
            final String profile, final String activityId, final String ownerId,
            final AtomicReference<WorkflowActivityHeartbeatManager.Registration> heartbeat) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            LogUtil.warn(getClass().getName(), "No workflow transaction synchronization is active for "
                    + activityId + "; its execution marker will be left for stale recovery");
            return false;
        }

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                WorkflowActivityHeartbeatManager.unregister(heartbeat.get());
                if (status == TransactionSynchronization.STATUS_COMMITTED) {
                    try {
                        heartbeatService.clearActivityExecutionIfCompleted(profile, activityId, ownerId);
                    } catch (Exception e) {
                        LogUtil.error(WorkflowToolActivityHandler.class.getName(), e,
                                "Could not clear committed workflow activity execution marker for " + activityId);
                    }
                }
            }
        });
        return true;
    }
}
