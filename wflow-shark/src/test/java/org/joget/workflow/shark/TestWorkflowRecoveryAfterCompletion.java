package org.joget.workflow.shark;

import java.util.concurrent.atomic.AtomicReference;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.workflow.util.WorkflowActivityHeartbeatService;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.joget.workflow.model.StoppedTransactionManagerContextListener;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.junit4.SpringJUnit4ClassRunner;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;

/**
 * QA-authored (issue #1531): the shipped
 * {@code TestWorkflowToolActivityHeartbeatCompletion} stubs the heartbeat service, so it proves the
 * synchronization fires but never that the marker actually leaves the database.
 *
 * <p>Marker removal now runs from a JTA transaction's {@code afterCompletion} callback and opens its own
 * PROPAGATION_REQUIRES_NEW transaction there. Whether Spring/Bitronix still permit a new transaction at
 * that point - the outer transaction has already completed and its resources are being unbound - is a
 * runtime property that cannot be established by reading the code. This drives the real service through
 * the real handler against the real database and checks the row.
 */
@RunWith(SpringJUnit4ClassRunner.class)
@ContextConfiguration(locations = {"classpath:testSharkApplicationContext.xml"})
@TestExecutionListeners(listeners = StoppedTransactionManagerContextListener.class, mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public class TestWorkflowRecoveryAfterCompletion {

    @Autowired
    WorkflowActivityHeartbeatService workflowActivityHeartbeatService;

    @Autowired
    TransactionTemplate transactionTemplate;

    @Autowired
    DataSource setupDataSource;

    /**
     * A committed workflow transaction must leave no marker behind for an activity whose committed Shark
     * state is closed. If the after-completion transaction cannot run, the row survives and the activity
     * stays "protected" until the next scan's orphan sweep.
     */
    @Test
    public void testMarkerIsActuallyDeletedFromTheDatabaseAfterCommit() {
        final String profile = DynamicDataSourceManager.getCurrentProfile();
        JdbcTemplate jdbc = new JdbcTemplate(setupDataSource);
        HostManager.setCurrentProfile(profile);
        long oid = System.currentTimeMillis();
        final String activityId = "testAfterCompletion-" + oid;
        final String ownerId = "afterCompletionOwner";
        try {
            createClosedActivity(jdbc, activityId, oid);

            // Marker for a committed-closed activity: exactly the state a finished tool leaves behind.
            workflowActivityHeartbeatService.markActivityExecutionStarted(profile, "processDef",
                    "process-" + activityId, activityId, "activityDef", ownerId);
            Assert.assertEquals("precondition: the marker must exist before the workflow transaction commits",
                    Integer.valueOf(1),
                    jdbc.queryForObject("SELECT COUNT(*) FROM wf_activity_heartbeat WHERE id = ?",
                            Integer.class, activityId));

            final WorkflowToolActivityHandler handler = new WorkflowToolActivityHandler();
            transactionTemplate.executeWithoutResult(status ->
                    Assert.assertTrue("a workflow transaction must offer synchronization to hook into",
                            handler.registerCompletionCleanup(workflowActivityHeartbeatService, profile,
                                    activityId, ownerId, new AtomicReference<>())));

            Integer remaining = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM wf_activity_heartbeat WHERE id = ?", Integer.class, activityId);
            System.out.println("[QA #1531 afterCompletion] marker rows remaining after commit = " + remaining);
            Assert.assertEquals("the after-completion transaction must really delete the marker row",
                    Integer.valueOf(0), remaining);
        } finally {
            jdbc.update("DELETE FROM wf_activity_heartbeat WHERE ownerId = ?", "afterCompletionOwner");
            jdbc.update("DELETE FROM SHKActivities WHERE oid = ?", oid + 3);
            jdbc.update("DELETE FROM SHKProcesses WHERE oid = ?", oid + 2);
            jdbc.update("DELETE FROM SHKProcessDefinitions WHERE oid = ?", oid + 1);
            HostManager.setCurrentProfile(null);
        }
    }

    /**
     * Seeds a committed activity in a closed Shark state ({@code 1000007}). The test used to look for an
     * existing closed activity instead, and on a database with none it was silently skipped.
     */
    private void createClosedActivity(JdbcTemplate jdbc, String activityId, long oid) {
        String processDefId = "processDef";
        String processId = "process-" + activityId;
        jdbc.update("INSERT INTO SHKProcessDefinitions (Name, PackageId, ProcessDefinitionId, ProcessDefinitionCreated, ProcessDefinitionVersion, State, oid, version) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                processDefId + "-" + activityId, "package", processDefId, oid, "1", 0, oid + 1, 0);
        jdbc.update("INSERT INTO SHKProcesses (SyncVersion, Id, ProcessDefinition, PDefName, ResourceRequesterId, State, Created, CreatedTZO, Started, StartedTZO, LastStateTime, LastStateTimeTZO, LimitTime, LimitTimeTZO, oid, version) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                0, processId, oid + 1, processDefId, "admin", 1000000L, oid, 0, oid, 0, oid, 0, 0, 0, oid + 2, 0);
        jdbc.update("INSERT INTO SHKActivities (Id, ActivityDefinitionId, Process, PDefName, ProcessId, State, Activated, ActivatedTZO, LastStateTime, LastStateTimeTZO, LimitTime, LimitTimeTZO, oid, version) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                activityId, "activityDef", oid + 2, processDefId, processId, 1000007L, oid, 0, oid, 0, 0, 0, oid + 3, 0);
    }

}
