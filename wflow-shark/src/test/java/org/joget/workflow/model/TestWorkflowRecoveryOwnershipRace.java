package org.joget.workflow.model;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

/**
 * Drives the ownership transitions on rows that already exist - stealing a stale recovery lock, claiming
 * a stale execution marker, and a live executor's heartbeat racing a claim - from many threads at once
 * against a real database. See issue #1531.
 *
 * <p>The connections stay in autocommit under Joget's {@code coordinator_class=jdbc} configuration, so a
 * {@code SELECT ... FOR UPDATE} followed by a write is not serialized against another node doing the same.
 * When these transitions were written that way, 37-73 of 80 concurrent stealers each believed they held
 * one stale lock, and a heartbeat landing between a claimer's read and its write was overwritten - the
 * live tool then lost its marker and could be restarted underneath itself. Each transition is now one
 * conditional statement, and these tests pin the properties that follow from that.
 *
 * <p>{@code @DirtiesContext} after the class; see {@link TestWorkflowRecoveryInsertRace} for why.
 */
@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testSharkApplicationContext.xml"})
@TestExecutionListeners(listeners = StoppedTransactionManagerContextListener.class, mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public class TestWorkflowRecoveryOwnershipRace {

    private static final int THREADS = 16;
    private static final int ITERATIONS = 5;
    private static final int HEARTBEAT_RACE_ITERATIONS = 40;
    private static final long STALE_TIMEOUT = 900000;

    @Autowired
    WorkflowAssignmentDao workflowAssignmentDao;

    @Autowired
    DataSource setupDataSource;

    private String profile;
    private ExecutorService executor;
    private final List<String> rowIds = new ArrayList<String>();

    @BeforeEach
    public void setUp() {
        profile = DynamicDataSourceManager.getCurrentProfile();
        executor = Executors.newFixedThreadPool(THREADS);
    }

    @AfterEach
    public void tearDown() throws Exception {
        executor.shutdownNow();
        executor.awaitTermination(30, TimeUnit.SECONDS);
        JdbcTemplate jdbc = new JdbcTemplate(setupDataSource);
        for (String id : rowIds) {
            jdbc.update("DELETE FROM wf_activity_heartbeat WHERE id = ?", id);
        }
    }

    /**
     * A lock whose owner stopped heartbeating may be taken over - by exactly one node.
     */
    @Test
    public void testConcurrentStaleLockStealElectsExactlyOneOwner() throws Exception {
        for (int iteration = 0; iteration < ITERATIONS; iteration++) {
            final long now = System.currentTimeMillis();
            final String lockKey = "staleRaceLock-" + System.nanoTime();
            rowIds.add(WorkflowActivityHeartbeat.RECOVERY_LOCK_ID_PREFIX + lockKey);
            Assertions.assertTrue(workflowAssignmentDao.acquireRecoveryLock(lockKey, "deadOwner",
                    now - 2 * STALE_TIMEOUT, now - 3 * STALE_TIMEOUT));

            final List<String> winners = runConcurrently(THREADS, new Contender() {
                @Override
                public boolean attempt(String ownerId) {
                    return workflowAssignmentDao.acquireRecoveryLock(lockKey, ownerId, now, now - STALE_TIMEOUT);
                }
            });

            Assertions.assertEquals(1, winners.size(), "exactly one node may steal a stale lock: " + winners);
            Assertions.assertTrue(workflowAssignmentDao.heartbeatRecoveryLock(lockKey, winners.get(0), now + 1),
                    "the winner must actually hold the lock");
            Assertions.assertFalse(workflowAssignmentDao.heartbeatRecoveryLock(lockKey, "deadOwner", now + 1),
                    "the dead owner must not be able to renew a stolen lock");
        }
    }

    /**
     * A marker whose executor stopped heartbeating may be claimed for recovery - by exactly one node.
     */
    @Test
    public void testConcurrentStaleMarkerClaimElectsExactlyOneRecoverer() throws Exception {
        for (int iteration = 0; iteration < ITERATIONS; iteration++) {
            final long now = System.currentTimeMillis();
            final String activityId = "staleRaceActivity-" + System.nanoTime();
            rowIds.add(activityId);
            workflowAssignmentDao.markActivityExecutionStarted("pd", "p", activityId, "ad", "deadExecutor",
                    now - 2 * STALE_TIMEOUT);

            final List<String> winners = runConcurrently(THREADS, new Contender() {
                @Override
                public boolean attempt(String ownerId) {
                    return workflowAssignmentDao.claimActivityForRecovery(activityId, ownerId, now, now - STALE_TIMEOUT);
                }
            });

            Assertions.assertEquals(1, winners.size(), "exactly one node may claim a stale activity: " + winners);
            Assertions.assertEquals(winners.get(0), workflowAssignmentDao.getActivityExecutionOwner(activityId));
            Assertions.assertFalse(workflowAssignmentDao.heartbeatActivityExecution(activityId, "deadExecutor", now + 1),
                    "the dead executor must not be able to heartbeat a claimed activity back");
        }
    }

    /**
     * The interleaving the issue is about. The executor's marker looks stale to every claimer when they
     * start, and the executor heartbeats while they run. Whichever statement the database applies first
     * decides it: either the heartbeat lands first and every claim fails, or a claim lands first and the
     * heartbeat fails, telling the executor it has lost the activity. Both succeeding would mean the live
     * execution kept running while a recoverer also believed it owned the activity.
     */
    @Test
    public void testLiveHeartbeatAndRecoveryClaimNeverBothWin() throws Exception {
        int heartbeatWins = 0;
        int claimWins = 0;
        for (int iteration = 0; iteration < HEARTBEAT_RACE_ITERATIONS; iteration++) {
            final long now = System.currentTimeMillis();
            final String activityId = "heartbeatRaceActivity-" + System.nanoTime();
            rowIds.add(activityId);
            workflowAssignmentDao.markActivityExecutionStarted("pd", "p", activityId, "ad", "liveExecutor",
                    now - STALE_TIMEOUT - 1);

            final AtomicBoolean heartbeatWon = new AtomicBoolean();
            List<String> winners = runConcurrently(THREADS, new Contender() {
                @Override
                public boolean attempt(String ownerId) {
                    if (ownerId.endsWith("-0")) {
                        // One contender is the executor itself, heartbeating with the current time.
                        heartbeatWon.set(workflowAssignmentDao.heartbeatActivityExecution(activityId, "liveExecutor", now));
                        return false;
                    }
                    return workflowAssignmentDao.claimActivityForRecovery(activityId, ownerId, now, now - STALE_TIMEOUT);
                }
            });

            String finalOwner = workflowAssignmentDao.getActivityExecutionOwner(activityId);
            Assertions.assertTrue(winners.size() <= 1, "at most one recoverer may win: " + winners);
            Assertions.assertFalse(heartbeatWon.get() && !winners.isEmpty(), "the live heartbeat and a recovery claim both succeeded (claimed by " + winners
                    + ", marker now owned by " + finalOwner + ")");
            if (heartbeatWon.get()) {
                Assertions.assertEquals("liveExecutor",
                        finalOwner, "a successful heartbeat must leave the executor owning its marker");
                heartbeatWins++;
            } else {
                Assertions.assertEquals(1,
                        winners.size(), "a failed heartbeat means exactly one recoverer took the marker");
                Assertions.assertEquals(winners.get(0), finalOwner);
                claimWins++;
            }
        }
        // Not asserted: which side wins is up to the scheduler. Reported so a run shows both orders occurred.
        System.out.println("[#1531] heartbeat-vs-claim: heartbeat first " + heartbeatWins + ", claim first " + claimWins);
    }

    /**
     * A recovery worker whose lease was stolen while it was paused must not claim new work when it
     * resumes - the renewal inside {@code claimActivityForRecoveryIfLockOwned} has to fail as one
     * statement, not read a lease that is about to change.
     */
    @Test
    public void testWorkerWithStolenLeaseCannotClaim() {
        long now = System.currentTimeMillis();
        String lockKey = "stolenLease-" + System.nanoTime();
        String activityId = "stolenLeaseActivity-" + System.nanoTime();
        rowIds.add(WorkflowActivityHeartbeat.RECOVERY_LOCK_ID_PREFIX + lockKey);
        rowIds.add(activityId);

        Assertions.assertTrue(workflowAssignmentDao.acquireRecoveryLock(lockKey, "pausedWorker", now - 2 * STALE_TIMEOUT, now - 3 * STALE_TIMEOUT));
        workflowAssignmentDao.markActivityExecutionStarted("pd", "p", activityId, "ad", "deadExecutor", now - 2 * STALE_TIMEOUT);
        Assertions.assertTrue(workflowAssignmentDao.acquireRecoveryLock(lockKey, "newWorker", now, now - STALE_TIMEOUT));

        Assertions.assertEquals(WorkflowAssignmentDao.RecoveryClaim.LEASE_LOST,
                workflowAssignmentDao.claimActivityForRecoveryIfLockOwned(lockKey, activityId, "pausedWorker", STALE_TIMEOUT),
                "a worker that lost its lease must not claim, and must be told so");
        Assertions.assertEquals("deadExecutor", workflowAssignmentDao.getActivityExecutionOwner(activityId),
                "the activity must be untouched");
    }

    /**
     * Releasing a recovery claim must not remove a RUNNING marker - the one a restarted tool writes and
     * deliberately leaves behind when its transaction rolls back.
     */
    @Test
    public void testReleasingAClaimLeavesARunningMarkerAlone() {
        long now = System.currentTimeMillis();
        String activityId = "releaseActivity-" + System.nanoTime();
        rowIds.add(activityId);

        workflowAssignmentDao.markActivityExecutionStarted("pd", "p", activityId, "ad", "node1", now);
        Assertions.assertFalse(workflowAssignmentDao.releaseActivityRecoveryClaim(activityId, "node1"),
                "a RUNNING marker is not a recovery claim");
        Assertions.assertEquals("node1", workflowAssignmentDao.getActivityExecutionOwner(activityId));

        Assertions.assertTrue(workflowAssignmentDao.claimActivityForRecovery(activityId, "node2", now + 2 * STALE_TIMEOUT, now + STALE_TIMEOUT));
        Assertions.assertFalse(workflowAssignmentDao.releaseActivityRecoveryClaim(activityId, "node1"),
                "only the claiming node may release its claim");
        Assertions.assertTrue(workflowAssignmentDao.releaseActivityRecoveryClaim(activityId, "node2"));
        Assertions.assertNull(workflowAssignmentDao.getActivityExecutionOwner(activityId));
    }

    private interface Contender {
        boolean attempt(String ownerId);
    }

    /**
     * Releases {@code threads} contenders at once and returns the owner ids whose attempt returned true.
     * Any exception fails the test: losing a race must be reported as {@code false}, not thrown.
     */
    private List<String> runConcurrently(int threads, final Contender contender) throws Exception {
        final CountDownLatch ready = new CountDownLatch(threads);
        final CountDownLatch start = new CountDownLatch(1);
        final List<String> winners = new ArrayList<String>();
        final List<String> errors = new ArrayList<String>();
        final AtomicInteger round = new AtomicInteger();
        List<Future<Void>> futures = new ArrayList<Future<Void>>();
        final String tag = "contender-" + System.nanoTime();

        for (int i = 0; i < threads; i++) {
            final String ownerId = tag + "-" + i;
            futures.add(executor.submit(new Callable<Void>() {
                @Override
                public Void call() throws Exception {
                    HostManager.setCurrentProfile(profile);
                    try {
                        ready.countDown();
                        start.await(30, TimeUnit.SECONDS);
                        if (contender.attempt(ownerId)) {
                            synchronized (winners) {
                                winners.add(ownerId);
                            }
                        }
                        round.incrementAndGet();
                    } catch (Throwable t) {
                        synchronized (errors) {
                            errors.add(t.getClass().getName() + ": " + t.getMessage());
                        }
                    } finally {
                        HostManager.setCurrentProfile(null);
                    }
                    return null;
                }
            }));
        }

        ready.await(30, TimeUnit.SECONDS);
        start.countDown();
        for (Future<Void> f : futures) {
            f.get(120, TimeUnit.SECONDS);
        }
        Assertions.assertTrue(errors.isEmpty(), "contenders must lose cleanly, not throw: " + errors);
        Assertions.assertEquals(threads, round.get());
        return winners;
    }
}
