package org.joget.workflow.shark;

import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.model.service.WorkflowManagerImpl;
import org.joget.workflow.util.WorkflowRecoveryUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.joget.workflow.model.StoppedTransactionManagerContextListener;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.util.Collections;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The follow-up recovery scan only triggers the asynchronous scan worker, so it learns whether a scan
 * actually covered the restart's backlog from what the worker records. These drive the real worker:
 * a scan that holds the lease to the end is recorded, one that never gets the lease is not, and one in
 * which a restart failed is not. See issue #1531.
 *
 * <p>The lease tests use the real database lease but report an empty candidate list, so their outcome
 * does not depend on rows other test classes leave in the shared database.
 */
@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testSharkApplicationContext.xml"})
@TestExecutionListeners(listeners = StoppedTransactionManagerContextListener.class, mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public class TestWorkflowRecoveryScanCompletion {

    private static final long WAIT_MILLIS = 90000;
    private static final String OTHER_NODE = "scanCompletionOtherNode";

    @Autowired
    WorkflowAssignmentDao workflowAssignmentDao;

    /** The shared context's own follow-up must not trigger scans of its own while these run. */
    @BeforeEach
    public void cancelContextFollowUp() {
        SharkDeadlineThreadManager.cancelFollowUpRecoveryScans();
    }

    @AfterEach
    public void tearDown() {
        workflowAssignmentDao.releaseRecoveryLock(lockKey(), OTHER_NODE);
        HostManager.setCurrentProfile(null);
    }

    @Test
    public void testScanThatHoldsTheLeaseToTheEndIsRecorded() throws Exception {
        HostManager.setCurrentProfile(DynamicDataSourceManager.getCurrentProfile());
        String profile = DynamicDataSourceManager.getCurrentProfile();
        long before = System.nanoTime();
        long deadline = System.currentTimeMillis() + WAIT_MILLIS;

        WorkflowManager manager = managerWithoutCandidates();

        // The context's own startup scan may still hold this JVM's reservation, so keep triggering.
        while (!WorkflowRecoveryUtil.hasCompletedScanSince(profile, before) && System.currentTimeMillis() < deadline) {
            manager.internalRecoverStuckToolActivities();
            Thread.sleep(1000);
        }

        Assertions.assertTrue(WorkflowRecoveryUtil.hasCompletedScanSince(profile, before),
                "a scan that ran to completion must be recorded");
    }

    @Test
    public void testScanThatNeverGetsTheLeaseIsNotRecorded() throws Exception {
        HostManager.setCurrentProfile(DynamicDataSourceManager.getCurrentProfile());
        String profile = DynamicDataSourceManager.getCurrentProfile();
        awaitNoScanInProgress(profile);
        Assertions.assertTrue(workflowAssignmentDao.acquireRecoveryLock(lockKey(), OTHER_NODE, WorkflowRecoveryUtil.getStaleTimeoutMillis()),
                "precondition: another node must hold the recovery lease");
        long before = System.nanoTime();

        managerWithoutCandidates().internalRecoverStuckToolActivities();
        boolean reservedByTest = WorkflowRecoveryUtil.tryStartRecovery(profile);
        if (reservedByTest) {
            WorkflowRecoveryUtil.finishRecovery(profile);
        }
        Assertions.assertFalse(reservedByTest, "precondition: the trigger must have reserved a scan in this JVM");
        awaitNoScanInProgress(profile);

        Assertions.assertFalse(WorkflowRecoveryUtil.hasCompletedScanSince(profile, before),
                "a scan skipped because another node holds the lease must not count as completed");
    }

    /**
     * A restart that failed with an error leaves its activity stuck, so the scan must not be recorded as
     * complete; one whose only candidate was legitimately skipped must be. The worker runs for real; only
     * the DAO and the Shark restart are stubbed.
     */
    @Test
    public void testScanWithAFailedRestartIsNotRecorded() throws Exception {
        HostManager.setCurrentProfile(DynamicDataSourceManager.getCurrentProfile());
        String profile = DynamicDataSourceManager.getCurrentProfile();

        Assertions.assertFalse(runStubbedScan(profile, null), "a scan whose restart failed must not count as completed");
        Assertions.assertTrue(runStubbedScan(profile, Boolean.FALSE), "a scan whose candidate was skipped must count as completed");
    }

    private boolean runStubbedScan(String profile, final Boolean restartResult) throws Exception {
        WorkflowAssignmentDao dao = mock(WorkflowAssignmentDao.class);
        when(dao.acquireRecoveryLock(anyString(), anyString(), anyLong())).thenReturn(true);
        when(dao.heartbeatRecoveryLock(anyString(), anyString())).thenReturn(true);
        when(dao.getRecoverableStuckToolsUsingDatabaseTime(anyLong()))
                .thenReturn(Collections.singletonList(new Object[]{"processDef", "process", "scanCompletionActivity"}));
        when(dao.claimActivityForRecoveryIfLockOwned(anyString(), anyString(), anyString(), anyLong()))
                .thenReturn(WorkflowAssignmentDao.RecoveryClaim.CLAIMED);
        WorkflowManagerImpl manager = new WorkflowManagerImpl() {
            @Override
            protected Boolean doRecoverInTransaction(String processDefId, String processId, String activityId, String ownerId, long staleTimeout) {
                return restartResult;
            }
        };
        manager.setWorkflowAssignmentDao(dao);

        awaitNoScanInProgress(profile);
        long before = System.nanoTime();
        manager.internalRecoverStuckToolActivities();
        awaitNoScanInProgress(profile);
        return WorkflowRecoveryUtil.hasCompletedScanSince(profile, before);
    }

    /**
     * Started while its context is still starting, the worker makes no DAO call and keeps the profile's
     * in-progress mark; when that context then closes (a failed start, or a replacement), it gives up and
     * releases the mark instead of waiting forever.
     */
    @Test
    public void testWorkerWaitsForItsContextAndGivesUpWhenItCloses() throws Exception {
        HostManager.setCurrentProfile(DynamicDataSourceManager.getCurrentProfile());
        String profile = DynamicDataSourceManager.getCurrentProfile();
        java.lang.reflect.Field app = org.joget.workflow.util.WorkflowUtil.class.getDeclaredField("appContext");
        java.lang.reflect.Field refreshed = org.joget.workflow.util.WorkflowUtil.class.getDeclaredField("refreshedContext");
        app.setAccessible(true);
        refreshed.setAccessible(true);
        Object savedApp = app.get(null);
        Object savedRefreshed = refreshed.get(null);
        final java.util.concurrent.atomic.AtomicInteger daoCalls = new java.util.concurrent.atomic.AtomicInteger();
        WorkflowAssignmentDao countingDao = (WorkflowAssignmentDao) java.lang.reflect.Proxy.newProxyInstance(
                WorkflowAssignmentDao.class.getClassLoader(), new Class<?>[]{WorkflowAssignmentDao.class},
                (proxy, method, args) -> {
                    daoCalls.incrementAndGet();
                    return null;
                });
        WorkflowManagerImpl manager = new WorkflowManagerImpl();
        manager.setWorkflowAssignmentDao(countingDao);
        // active but never reported as refreshed: it has no WorkflowUtil listener of its own
        org.springframework.context.support.GenericApplicationContext starting =
                new org.springframework.context.support.GenericApplicationContext();
        starting.refresh();
        awaitNoScanInProgress(profile);
        try {
            app.set(null, starting);
            manager.internalRecoverStuckToolActivities();
            Thread.sleep(12000);
            Assertions.assertEquals(0, daoCalls.get(), "no DAO call before the worker's context has started");
            boolean free = WorkflowRecoveryUtil.tryStartRecovery(profile);
            if (free) {
                WorkflowRecoveryUtil.finishRecovery(profile);
            }
            Assertions.assertFalse(free, "the waiting worker holds the profile's mark");

            starting.close();
            long deadline = System.currentTimeMillis() + 20000;
            boolean released = false;
            while (!released && System.currentTimeMillis() < deadline) {
                released = WorkflowRecoveryUtil.tryStartRecovery(profile);
                if (!released) {
                    Thread.sleep(500);
                }
            }
            Assertions.assertTrue(released, "the worker gave up and released the mark once its context closed");
            WorkflowRecoveryUtil.finishRecovery(profile);
            Assertions.assertEquals(0, daoCalls.get(), "no DAO call on a closed context");
        } finally {
            app.set(null, savedApp);
            refreshed.set(null, savedRefreshed);
            if (starting.isActive()) {
                starting.close();
            }
        }
    }

    /**
     * A context that fails and is replaced by a started one before the worker's first poll: the worker belongs
     * to the context it was started in, so it gives up instead of adopting the replacement with the old
     * context's DAO.
     */
    @Test
    public void testWorkerDoesNotAdoptAContextThatReplacedItsOwnBeforeItsFirstPoll() throws Exception {
        HostManager.setCurrentProfile(DynamicDataSourceManager.getCurrentProfile());
        String profile = DynamicDataSourceManager.getCurrentProfile();
        java.lang.reflect.Field app = org.joget.workflow.util.WorkflowUtil.class.getDeclaredField("appContext");
        java.lang.reflect.Field refreshed = org.joget.workflow.util.WorkflowUtil.class.getDeclaredField("refreshedContext");
        app.setAccessible(true);
        refreshed.setAccessible(true);
        Object savedApp = app.get(null);
        Object savedRefreshed = refreshed.get(null);
        final java.util.concurrent.atomic.AtomicInteger daoCalls = new java.util.concurrent.atomic.AtomicInteger();
        WorkflowAssignmentDao countingDao = (WorkflowAssignmentDao) java.lang.reflect.Proxy.newProxyInstance(
                WorkflowAssignmentDao.class.getClassLoader(), new Class<?>[]{WorkflowAssignmentDao.class},
                (proxy, method, args) -> {
                    daoCalls.incrementAndGet();
                    return null;
                });
        WorkflowManagerImpl manager = new WorkflowManagerImpl();
        manager.setWorkflowAssignmentDao(countingDao);
        org.springframework.context.support.GenericApplicationContext failed =
                new org.springframework.context.support.GenericApplicationContext();
        org.springframework.context.support.GenericApplicationContext replacement =
                new org.springframework.context.support.GenericApplicationContext();
        failed.refresh();
        replacement.refresh();
        awaitNoScanInProgress(profile);
        try {
            app.set(null, failed);
            manager.internalRecoverStuckToolActivities();
            // replaced and gone before the worker's first poll (it sleeps 5 s first)
            failed.close();
            app.set(null, replacement);
            refreshed.set(null, replacement);

            long deadline = System.currentTimeMillis() + 20000;
            boolean released = false;
            while (!released && System.currentTimeMillis() < deadline) {
                released = WorkflowRecoveryUtil.tryStartRecovery(profile);
                if (!released) {
                    Thread.sleep(500);
                }
            }
            Assertions.assertTrue(released, "the worker gave up on its replaced context");
            WorkflowRecoveryUtil.finishRecovery(profile);
            Assertions.assertEquals(0, daoCalls.get(), "the worker did not run on the replacement with the failed context's DAO");
        } finally {
            app.set(null, savedApp);
            refreshed.set(null, savedRefreshed);
            replacement.close();
            if (failed.isActive()) {
                failed.close();
            }
        }
    }

    /**
     * A manager whose DAO is the real one, lease and all, except that it finds no candidates and sweeps
     * nothing.
     */
    private WorkflowManager managerWithoutCandidates() {
        final WorkflowAssignmentDao real = workflowAssignmentDao;
        WorkflowAssignmentDao dao = (WorkflowAssignmentDao) java.lang.reflect.Proxy.newProxyInstance(
                WorkflowAssignmentDao.class.getClassLoader(), new Class<?>[]{WorkflowAssignmentDao.class},
                (proxy, method, args) -> {
                    if ("getRecoverableStuckToolsUsingDatabaseTime".equals(method.getName())) {
                        return Collections.emptyList();
                    }
                    if ("cleanupOrphanedActivityRecoveryMarkers".equals(method.getName())) {
                        return 0;
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        WorkflowManagerImpl manager = new WorkflowManagerImpl();
        manager.setWorkflowAssignmentDao(dao);
        return manager;
    }

    private String lockKey() {
        return WorkflowRecoveryUtil.getRecoveryLockKey(DynamicDataSourceManager.getCurrentProfile());
    }

    private void awaitNoScanInProgress(String profile) throws InterruptedException {
        long deadline = System.currentTimeMillis() + WAIT_MILLIS;
        while (!WorkflowRecoveryUtil.tryStartRecovery(profile)) {
            Assertions.assertTrue(System.currentTimeMillis() < deadline, "the scan worker did not finish in time");
            Thread.sleep(500);
        }
        WorkflowRecoveryUtil.finishRecovery(profile);
    }
}
