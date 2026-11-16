package org.joget.workflow.shark;

import java.util.concurrent.atomic.AtomicReference;
import org.joget.workflow.util.WorkflowActivityHeartbeatService;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.joget.workflow.model.StoppedTransactionManagerContextListener;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Pins the rule that marker removal follows transaction completion, never the tool handler finally. */
@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testSharkApplicationContext.xml"})
@TestExecutionListeners(listeners = StoppedTransactionManagerContextListener.class, mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public class TestWorkflowToolActivityHeartbeatCompletion {

    @Autowired
    PlatformTransactionManager transactionManager;

    @Test
    public void testCommittedWorkflowTransactionTriggersCleanup() {
        WorkflowToolActivityHandler handler = new WorkflowToolActivityHandler();
        RecordingHeartbeatService service = new RecordingHeartbeatService();
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                Assertions.assertTrue(handler.registerCompletionCleanup(
                        service, "default", "activity-commit", "owner", new AtomicReference<>())));
        Assertions.assertEquals(1, service.clearAttempts);
    }

    @Test
    public void testRolledBackWorkflowTransactionLeavesMarker() {
        WorkflowToolActivityHandler handler = new WorkflowToolActivityHandler();
        RecordingHeartbeatService service = new RecordingHeartbeatService();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            Assertions.assertTrue(handler.registerCompletionCleanup(
                    service, "default", "activity-rollback", "owner", new AtomicReference<>()));
            status.setRollbackOnly();
        });
        Assertions.assertEquals(0, service.clearAttempts, "rollback must leave the marker for stale recovery");
    }

    private static class RecordingHeartbeatService extends WorkflowActivityHeartbeatService {
        int clearAttempts;

        @Override
        public boolean clearActivityExecutionIfCompleted(String profile, String activityId, String ownerId) {
            clearAttempts++;
            return true;
        }
    }
}
