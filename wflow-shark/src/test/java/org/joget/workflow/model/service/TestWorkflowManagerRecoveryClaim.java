package org.joget.workflow.model.service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;
import org.joget.workflow.shark.model.dao.SharkWorkflowAssignmentDaoImpl;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Covers the manager-level guard that decides whether a recovery scan may touch an activity's
 * execution marker, without Shark, a datasource or a recovery thread.
 *
 * The guard matters because clearing a marker the scan never claimed strips a tool that is still
 * executing - possibly on this very node - of its only protection against being restarted underneath
 * itself, which is the defect escalated in issue #1531. Before this test only a two-node load test
 * exercised it.
 */
public class TestWorkflowManagerRecoveryClaim {

    private static final String PROCESS_DEF_ID = "processDef";
    private static final String PROCESS_ID = "process1";
    private static final String ACTIVITY_ID = "activity1";
    private static final String OWNER_ID = "node1";
    private static final String LOCK_KEY = "recoveryLock1";
    private static final long STALE_TIMEOUT = 60000;

    /**
     * The regression that caused the previous QA run's rejected verdict: a scan that failed to claim the
     * activity went on to clear its marker anyway in the finally block, stripping the still-running tool of
     * the protection the marker exists to give. Also asserts no restart was attempted, so a future change
     * cannot make this pass by clearing the marker but skipping the restart.
     */
    @Test
    public void testFailedClaimLeavesTheLiveExecutionMarkerAlone() {
        RecordingDao dao = new RecordingDao(false);
        RecordingWorkflowManager manager = newManager(dao, Boolean.TRUE);

        Assertions.assertFalse(manager.recoverOneStuckActivity(PROCESS_DEF_ID, PROCESS_ID, ACTIVITY_ID, OWNER_ID, STALE_TIMEOUT, LOCK_KEY, new AtomicBoolean(true), new AtomicBoolean()));

        Assertions.assertTrue(dao.cleared.isEmpty(),
                "a scan that did not claim the activity must not clear its execution marker");
        Assertions.assertEquals(0,
                manager.recoveryAttempts, "a scan that did not claim the activity must not try to restart it");
    }

    /**
     * The opposing case, so the guard above cannot be satisfied by never releasing anything: a claim this
     * node did take must be released exactly once, or the activity stays marked {@code RECOVERING} and is
     * skipped by every later scan.
     */
    @Test
    public void testSuccessfulRecoveryReleasesTheClaimItTook() {
        RecordingDao dao = new RecordingDao(true);
        RecordingWorkflowManager manager = newManager(dao, Boolean.TRUE);

        Assertions.assertTrue(manager.recoverOneStuckActivity(PROCESS_DEF_ID, PROCESS_ID, ACTIVITY_ID, OWNER_ID, STALE_TIMEOUT, LOCK_KEY, new AtomicBoolean(true), new AtomicBoolean()));

        Assertions.assertEquals(1, manager.recoveryAttempts);
        Assertions.assertEquals(1,
                dao.cleared.size(), "a claimed activity must have its own claim released exactly once");
        Assertions.assertEquals(ACTIVITY_ID, dao.cleared.get(0));
    }

    /**
     * An activity that was claimed but turned out not to be recoverable still has to give its claim
     * back, otherwise the marker this scan wrote would sit there until the orphan cleanup removes it.
     */
    @Test
    public void testClaimIsReleasedWhenTheActivityWasNotRecovered() {
        RecordingDao dao = new RecordingDao(true);
        RecordingWorkflowManager manager = newManager(dao, Boolean.FALSE);
        AtomicBoolean scanIncomplete = new AtomicBoolean();

        Assertions.assertFalse(manager.recoverOneStuckActivity(PROCESS_DEF_ID, PROCESS_ID, ACTIVITY_ID, OWNER_ID, STALE_TIMEOUT, LOCK_KEY, new AtomicBoolean(true), scanIncomplete));

        Assertions.assertEquals(1, dao.cleared.size());
        Assertions.assertFalse(scanIncomplete.get(), "an activity that is no longer a candidate was handled, not missed");
    }

    /**
     * A restart that failed with an error leaves its activity stuck, so the scan must be reported as
     * incomplete: the follow-up scan after a restart relies on that to try again.
     */
    @Test
    public void testRestartErrorMarksTheScanIncomplete() {
        RecordingDao dao = new RecordingDao(true);
        RecordingWorkflowManager manager = newManager(dao, null);
        AtomicBoolean scanIncomplete = new AtomicBoolean();

        Assertions.assertFalse(manager.recoverOneStuckActivity(PROCESS_DEF_ID, PROCESS_ID, ACTIVITY_ID, OWNER_ID, STALE_TIMEOUT, LOCK_KEY, new AtomicBoolean(true), scanIncomplete));

        Assertions.assertTrue(scanIncomplete.get());
        Assertions.assertEquals(1, dao.cleared.size());
    }

    /**
     * A restart that blows up must not leak the claim either - the activity would then look like it was
     * being recovered by a node that has already given up on it.
     */
    @Test
    public void testClaimIsReleasedWhenTheRestartThrows() {
        RecordingDao dao = new RecordingDao(true);
        RecordingWorkflowManager manager = new RecordingWorkflowManager(null) {
            @Override
            protected Boolean doRecoverInTransaction(String processDefId, String processId, String activityId, String ownerId, long staleTimeout) {
                recoveryAttempts++;
                throw new IllegalStateException("shark is unavailable");
            }
        };
        manager.setWorkflowAssignmentDao(dao);
        AtomicBoolean scanIncomplete = new AtomicBoolean();

        Assertions.assertFalse(manager.recoverOneStuckActivity(PROCESS_DEF_ID, PROCESS_ID, ACTIVITY_ID, OWNER_ID, STALE_TIMEOUT, LOCK_KEY, new AtomicBoolean(true), scanIncomplete));

        Assertions.assertEquals(1, manager.recoveryAttempts);
        Assertions.assertEquals(1, dao.cleared.size(), "a failed restart must still release the claim it took");
        Assertions.assertTrue(scanIncomplete.get(), "a failed restart must mark the scan incomplete");
    }

    /**
     * The skip message must name the node that actually holds the execution, because that node can be
     * the scanning node itself - reporting it as "another node" misleads triage during exactly the
     * incident this recovery exists for. See issue #1531.
     */
    @Test
    public void testSkipReportsTheNodeThatIsStillExecutingTheActivity() {
        RecordingDao dao = new RecordingDao(false);
        dao.executionOwnerId = OWNER_ID;
        RecordingWorkflowManager manager = newManager(dao, Boolean.TRUE);

        Assertions.assertEquals(OWNER_ID,
                manager.getActivityExecutionOwnerQuietly(ACTIVITY_ID), "the scanning node's own id must be reported when it owns the execution");

        dao.executionOwnerId = "node2";
        Assertions.assertEquals("node2", manager.getActivityExecutionOwnerQuietly(ACTIVITY_ID));
    }

    /**
     * The owner lookup is diagnostics only, so a missing marker, a blank owner id or a broken read must
     * degrade to "no owner to name" rather than aborting the scan of the remaining candidates.
     */
    @Test
    public void testExecutionOwnerLookupNeverBreaksTheScan() {
        RecordingDao dao = new RecordingDao(false);
        RecordingWorkflowManager manager = newManager(dao, Boolean.TRUE);

        dao.executionOwnerId = null;
        Assertions.assertNull(manager.getActivityExecutionOwnerQuietly(ACTIVITY_ID));

        dao.executionOwnerId = "   ";
        Assertions.assertNull(manager.getActivityExecutionOwnerQuietly(ACTIVITY_ID), "a blank owner id names no node");

        dao.failExecutionOwnerLookup = true;
        Assertions.assertNull(manager.getActivityExecutionOwnerQuietly(ACTIVITY_ID));

        // The scan itself must survive the same failure.
        Assertions.assertFalse(manager.recoverOneStuckActivity(PROCESS_DEF_ID, PROCESS_ID, ACTIVITY_ID, OWNER_ID, STALE_TIMEOUT, LOCK_KEY, new AtomicBoolean(true), new AtomicBoolean()));
        Assertions.assertTrue(dao.cleared.isEmpty());
    }

    /**
     * A lost lease must stop the scan, not read as one unclaimable activity: the flag the scan loop checks
     * is cleared, nothing is restarted, and no marker is touched.
     */
    @Test
    public void testLostLeaseStopsTheScanWithoutTouchingTheActivity() {
        RecordingDao dao = new RecordingDao(true);
        dao.leaseLost = true;
        RecordingWorkflowManager manager = newManager(dao, Boolean.TRUE);
        AtomicBoolean recoveryLeaseOwned = new AtomicBoolean(true);

        Assertions.assertFalse(manager.recoverOneStuckActivity(PROCESS_DEF_ID, PROCESS_ID, ACTIVITY_ID, OWNER_ID, STALE_TIMEOUT, LOCK_KEY, recoveryLeaseOwned, new AtomicBoolean()));

        Assertions.assertFalse(recoveryLeaseOwned.get(), "a lost lease must be reported to the scan loop");
        Assertions.assertEquals(0, manager.recoveryAttempts);
        Assertions.assertTrue(dao.cleared.isEmpty());
    }

    /** An activity that merely cannot be claimed must leave the lease, and so the rest of the scan, alone. */
    @Test
    public void testUnclaimableActivityKeepsTheLease() {
        RecordingDao dao = new RecordingDao(false);
        RecordingWorkflowManager manager = newManager(dao, Boolean.TRUE);
        AtomicBoolean recoveryLeaseOwned = new AtomicBoolean(true);
        AtomicBoolean scanIncomplete = new AtomicBoolean();

        Assertions.assertFalse(manager.recoverOneStuckActivity(PROCESS_DEF_ID, PROCESS_ID, ACTIVITY_ID, OWNER_ID, STALE_TIMEOUT, LOCK_KEY, recoveryLeaseOwned, scanIncomplete));

        Assertions.assertTrue(recoveryLeaseOwned.get());
        Assertions.assertFalse(scanIncomplete.get(), "an activity live elsewhere was handled, not missed");
    }

    /**
     * The real restart reports an error as null, not FALSE: FALSE means "no longer a candidate" and lets
     * the scan count as complete, while an error must leave it incomplete so the follow-up retries.
     */
    @Test
    public void testRestartErrorIsReportedAsNullNotSkipped() {
        WorkflowAssignmentDao dao = mock(WorkflowAssignmentDao.class);
        when(dao.isActivityRecoverableForOwnerUsingDatabaseTime(anyString(), anyString(), anyString(), anyLong()))
                .thenThrow(new IllegalStateException("database is unavailable"));
        WorkflowManagerImpl manager = new WorkflowManagerImpl();
        manager.setWorkflowAssignmentDao(dao);
        manager.transactionTemplate = new TransactionTemplate() {
            @Override
            public <T> T execute(TransactionCallback<T> action) throws TransactionException {
                return action.doInTransaction(null);
            }
        };

        Assertions.assertNull(manager.doRecoverInTransaction(PROCESS_DEF_ID, PROCESS_ID, ACTIVITY_ID, OWNER_ID, STALE_TIMEOUT));
    }

    protected RecordingWorkflowManager newManager(WorkflowAssignmentDao dao, Boolean recoveryResult) {
        RecordingWorkflowManager manager = new RecordingWorkflowManager(recoveryResult);
        manager.setWorkflowAssignmentDao(dao);
        return manager;
    }

    /**
     * Stands in for the Shark restart, which is the only part of recoverOneStuckActivity that needs a
     * live engine.
     */
    private static class RecordingWorkflowManager extends WorkflowManagerImpl {

        private final Boolean recoveryResult;
        protected int recoveryAttempts = 0;

        RecordingWorkflowManager(Boolean recoveryResult) {
            this.recoveryResult = recoveryResult;
        }

        @Override
        protected Boolean doRecoverInTransaction(String processDefId, String processId, String activityId, String ownerId, long staleTimeout) {
            recoveryAttempts++;
            return recoveryResult;
        }
    }

    private static class RecordingDao extends SharkWorkflowAssignmentDaoImpl {

        private final boolean claimSucceeds;
        protected final List<String> cleared = new ArrayList<String>();
        protected String executionOwnerId = null;
        protected boolean failExecutionOwnerLookup = false;
        protected boolean leaseLost = false;

        RecordingDao(boolean claimSucceeds) {
            this.claimSucceeds = claimSucceeds;
        }

        @Override
        public RecoveryClaim claimActivityForRecoveryIfLockOwned(String lockKey, String activityId,
                String ownerId, long staleTimeout) {
            if (leaseLost) {
                return RecoveryClaim.LEASE_LOST;
            }
            return claimSucceeds ? RecoveryClaim.CLAIMED : RecoveryClaim.NOT_CLAIMABLE;
        }

        @Override
        public String getActivityExecutionOwner(String activityId) {
            if (failExecutionOwnerLookup) {
                throw new IllegalStateException("no session available");
            }
            return executionOwnerId;
        }

        @Override
        public boolean releaseActivityRecoveryClaim(String activityId, String ownerId) {
            cleared.add(activityId);
            return true;
        }
    }
}
