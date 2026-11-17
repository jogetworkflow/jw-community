package org.joget.workflow.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.hibernate.SessionFactory;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.LogUtil;
import org.joget.workflow.shark.model.SharkActivity;
import org.joget.workflow.shark.model.SharkProcess;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;
import org.joget.workflow.shark.model.dao.SharkWorkflowAssignmentDaoImpl;
import org.joget.workflow.util.WorkflowActivityHeartbeatService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.Rollback;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;

/**
 * Covers the database side of stuck activity recovery: the cross-node lock, the per-activity execution
 * markers, and the queries that decide which activities are recovery candidates. See issue #1531.
 *
 * <p>These run against a real database rather than a stub, deliberately. Everything here is about how
 * concurrent nodes interact through the {@code wf_activity_heartbeat} row - the row locking, the primary
 * key deciding an insert race, and the collation of the table itself. None of that exists in a mock.
 *
 * <p>Most tests are {@code @Transactional} and {@code @Rollback} so they leave nothing behind. The two
 * that manipulate DDL cannot be, because ALTER TABLE implicitly commits on MySQL; they clean up and
 * restore the original schema in a finally block instead, and are skipped via {@link Assume} on other
 * databases.
 */
@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testSharkApplicationContext.xml"})
@TestExecutionListeners(listeners = StoppedTransactionManagerContextListener.class, mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public class TestWorkflowRecoveryDao {

    /** Id prefixes of the open activities these tests seed through {@link #createOpenActivity}. */
    private static final String[] SEEDED_ACTIVITY_PREFIXES = {"testCommittedCleanup-", "testLeaseClaim-",
        "testActivity-", "testCrashLeft-", "testUnmarkedActivity-", "testClosedActivity-",
        "testCollationActivity-", "testNullLastStateTime-", "testProcessLockOrder-", "testStaleCachedState-"};

    /** 2000-01-01T00:00:00Z: stale against any clock the database or this JVM could report. */
    private static final long STALE_EPOCH_MILLIS = 946684800000L;

    @Autowired
    WorkflowAssignmentDao workflowAssignmentDao;

    @Autowired
    DataSource setupDataSource;

    @Autowired
    WorkflowActivityHeartbeatService workflowActivityHeartbeatService;

    @Autowired
    TransactionTemplate transactionTemplate;

    @Autowired
    SessionFactory workflowSessionFactory;

    /**
     * {@link #createOpenActivity} writes through {@code setupDataSource}, which is not enlisted in the
     * test transaction on every database (PostgreSQL and Oracle commit it), so {@code @Rollback} does not
     * remove those rows there. Left behind they are stale open activities - recovery candidates that fail
     * to restart in every later scan of the shared test database - so they are deleted before and after
     * each test.
     */
    @BeforeEach
    @AfterEach
    public void deleteSeededActivities() {
        JdbcTemplate jdbc = new JdbcTemplate(setupDataSource);
        for (String prefix : SEEDED_ACTIVITY_PREFIXES) {
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT a.Id, a.Process, p.ProcessDefinition "
                    + "FROM SHKActivities a JOIN SHKProcesses p ON p.oid = a.Process WHERE a.Id LIKE ?", prefix + "%");
            for (Map<String, Object> row : rows) {
                try {
                    jdbc.update("DELETE FROM wf_activity_heartbeat WHERE id = ?", row.get("Id"));
                    jdbc.update("DELETE FROM SHKActivities WHERE Id = ?", row.get("Id"));
                    jdbc.update("DELETE FROM SHKProcesses WHERE oid = ?", row.get("Process"));
                    jdbc.update("DELETE FROM SHKProcessDefinitions WHERE oid = ?", row.get("ProcessDefinition"));
                } catch (Exception e) {
                    // A row something else still references must not fail every test in the class.
                    LogUtil.warn(TestWorkflowRecoveryDao.class.getName(), "Could not delete seeded activity " + row.get("Id") + ": " + e);
                }
            }
        }
    }

    /**
     * The marker transaction must commit independently of the surrounding workflow transaction. A second
     * thread/connection standing in for another node must see it before that outer transaction completes.
     */
    @Test
    public void testExecutionMarkerIsVisibleBeforeOuterWorkflowTransactionCompletes() throws Exception {
        final String activityId = "testVisibleMarker-" + System.currentTimeMillis();
        final String owner = "owner-visible";
        final String profile = DynamicDataSourceManager.getCurrentProfile();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            transactionTemplate.executeWithoutResult(status -> {
                workflowActivityHeartbeatService.markActivityExecutionStarted(profile, "processDef",
                        "process-" + activityId, activityId, "activityDef", owner);
                try {
                    Future<Integer> visible = executor.submit(() -> {
                        HostManager.setCurrentProfile(profile);
                        try {
                            return new JdbcTemplate(setupDataSource).queryForObject(
                                    "SELECT COUNT(*) FROM wf_activity_heartbeat WHERE id = ?",
                                    Integer.class, activityId);
                        } finally {
                            HostManager.setCurrentProfile(null);
                        }
                    });
                    Assertions.assertEquals(Integer.valueOf(1),
                            visible.get(10, TimeUnit.SECONDS), "another node must see the marker while the outer transaction is open");
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                status.setRollbackOnly();
            });
        } finally {
            workflowActivityHeartbeatService.clearActivityExecutionIfCompleted(profile, activityId, owner);
            executor.shutdownNow();
            executor.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    /** Marker cleanup must wait until a committed database state says the activity is no longer open. */
    @Test
    public void testCommittedCleanupRefusesOpenActivity() {
        String activityId = "testCommittedCleanup-" + System.currentTimeMillis();
        String processId = "process-" + activityId;
        String owner = "owner-cleanup";
        String profile = DynamicDataSourceManager.getCurrentProfile();
        long now = System.currentTimeMillis();
        try {
            createOpenActivity(activityId, processId, "processDef", "activityDef", now - 1000000);
            workflowActivityHeartbeatService.markActivityExecutionStarted(profile, "processDef",
                    processId, activityId, "activityDef", owner);

            Assertions.assertFalse(workflowActivityHeartbeatService.clearActivityExecutionIfCompleted(profile, activityId, owner),
                    "an open activity must retain its execution marker");
            new JdbcTemplate(setupDataSource).update(
                    "UPDATE SHKActivities SET State = ? WHERE Id = ?", 1000007L, activityId);
            Assertions.assertTrue(workflowActivityHeartbeatService.clearActivityExecutionIfCompleted(profile, activityId, owner),
                    "the owner may clear only after the closed state commits");
        } finally {
            new JdbcTemplate(setupDataSource).update(
                    "DELETE FROM wf_activity_heartbeat WHERE id = ?", activityId);
            deleteActivity(activityId, processId);
        }
    }

    /**
     * Shark closes an activity outside Hibernate, so a session that loaded the activity while it was
     * open keeps showing it open. Cleanup deciding from that cached entity would leave the marker of
     * every completed tool behind, to be swept only once it had gone stale.
     */
    @Test
    public void testCommittedCleanupSeesAStateClosedBehindTheSessionCache() {
        final String activityId = "testStaleCachedState-" + System.currentTimeMillis();
        final String processId = "process-" + activityId;
        final String owner = "owner-stale-cache";
        final long now = System.currentTimeMillis();
        final JdbcTemplate jdbcTemplate = new JdbcTemplate(setupDataSource);
        final CachedStateReadingDao dao = new CachedStateReadingDao();
        dao.setSessionFactory(workflowSessionFactory);
        try {
            createOpenActivity(activityId, processId, "processDef", "activityDef", now - 1000000);
            transactionTemplate.executeWithoutResult(status -> {
                dao.markActivityExecutionStarted("processDef", processId, activityId, "activityDef", owner, now);
                Assertions.assertEquals("open.not_running.not_started", dao.cachedStateName(activityId));

                jdbcTemplate.update("UPDATE SHKActivities SET State = ? WHERE Id = ?", 1000007L, activityId);
                Assertions.assertEquals("open.not_running.not_started", dao.cachedStateName(activityId), "the session must still hold the open state, or this test is not"
                        + " exercising a stale cache");

                Assertions.assertTrue(dao.clearActivityExecutionIfCompleted(activityId, owner),
                        "the closed state in the database must win over the cached open one");
            });
        } finally {
            jdbcTemplate.update("DELETE FROM wf_activity_heartbeat WHERE id = ?", activityId);
            deleteActivity(activityId, processId);
        }
    }

    /** A worker that no longer owns the tenant lease cannot claim even an otherwise stale activity. */
    @Test
    @Transactional
    @Rollback
    public void testActivityClaimRequiresCurrentRecoveryLease() {
        String activityId = "testLeaseClaim-" + System.currentTimeMillis();
        String processId = "process-" + activityId;
        String lockKey = "testLeaseClaimLock-" + System.currentTimeMillis();
        long now = System.currentTimeMillis();
        createOpenActivity(activityId, processId, "processDef", "activityDef", now - 1000000);

        Assertions.assertTrue(workflowAssignmentDao.acquireRecoveryLock(lockKey, "owner1", now, now - 900000));
        Assertions.assertEquals(WorkflowAssignmentDao.RecoveryClaim.LEASE_LOST, workflowAssignmentDao.claimActivityForRecoveryIfLockOwned(
                lockKey, activityId, "owner2", 900000));
        Assertions.assertEquals(WorkflowAssignmentDao.RecoveryClaim.CLAIMED, workflowAssignmentDao.claimActivityForRecoveryIfLockOwned(
                lockKey, activityId, "owner1", 900000));
        workflowAssignmentDao.releaseActivityRecoveryClaim(activityId, "owner1");
        workflowAssignmentDao.releaseRecoveryLock(lockKey, "owner1");
    }

    /**
     * The core lock contract, in three steps: a free lock is granted, a live lock is refused another node,
     * and a lock whose heartbeat has aged past the stale threshold is stealable. The third step is what
     * lets recovery continue after the node holding the lock was killed - without it a single pod kill
     * would disable recovery for that tenant until someone deleted the row by hand.
     */
    @Test
    @Transactional
    @Rollback
    public void testRecoveryLockPreventsConcurrentOwnersUntilStale() {
        String lockKey = "testRecoveryLock-" + System.currentTimeMillis();
        String owner1 = "owner1";
        String owner2 = "owner2";
        long now = System.currentTimeMillis();

        Assertions.assertTrue(workflowAssignmentDao.acquireRecoveryLock(lockKey, owner1, now, now - 900000));
        Assertions.assertFalse(workflowAssignmentDao.acquireRecoveryLock(lockKey, owner2, now + 1000, now - 900000));
        Assertions.assertTrue(workflowAssignmentDao.acquireRecoveryLock(lockKey, owner2, now + 2000, now + 1));

        workflowAssignmentDao.releaseRecoveryLock(lockKey, owner2);
    }

    /**
     * A freshly heartbeated execution marker must defeat a recovery claim - the whole point of the marker.
     *
     * <p>Note that the claim is refused for {@code owner1} too, the very node running the tool. "My own JVM
     * is executing this right now" is precisely the case a scan must not act on, and treating the same
     * owner as a special case is the mistake that produced the earlier rejected QA verdict.
     *
     * <p>The last two steps show the marker surviving the failed claims intact, and only then becoming
     * claimable once the stale threshold is moved past its latest heartbeat.
     */
    @Test
    @Transactional
    @Rollback
    public void testActivityRecoveryClaimPreventsFreshExecutionTakeoverUntilStale() {
        String activityId = "testActivity-" + System.currentTimeMillis();
        String processId = "process-" + activityId;
        String owner1 = "owner1";
        String owner2 = "owner2";
        long now = System.currentTimeMillis();
        createOpenActivity(activityId, processId, "processDef", "activityDef", now - 1000000);

        workflowAssignmentDao.markActivityExecutionStarted("processDef", processId, activityId, "activityDef", owner1, now);
        Assertions.assertFalse(workflowAssignmentDao.claimActivityForRecovery(activityId, owner1, now + 500, now - 900000));
        Assertions.assertFalse(workflowAssignmentDao.claimActivityForRecovery(activityId, owner2, now + 1000, now - 900000));
        Assertions.assertTrue(workflowAssignmentDao.heartbeatActivityExecution(activityId, owner1, now + 1500),
                "a failed recovery claim must leave the live execution marker intact");
        Assertions.assertTrue(workflowAssignmentDao.claimActivityForRecovery(activityId, owner2, now + 3000, now + 1600));

        workflowAssignmentDao.releaseActivityRecoveryClaim(activityId, owner2);
    }

    /**
     * What a crash followed by a quick restart leaves behind: an activity whose last state change and
     * RUNNING marker are both recent, the marker owned by the previous JVM, which the new one cannot tell
     * apart from a live node. The startup scan at S must skip it, and the follow-up scan one stale timeout
     * later must find it and win the claim - the only reason that follow-up scan exists.
     */
    @Test
    @Transactional
    @Rollback
    public void testCrashLeftActivityIsSkippedAtStartupAndRecoveredOneStaleTimeoutLater() {
        String activityId = "testCrashLeft-" + System.currentTimeMillis();
        String processId = "processCrashLeft-" + activityId;
        long staleTimeout = 900000;
        long crash = System.currentTimeMillis();
        long startupScan = crash + 180000;
        long followUpScan = startupScan + staleTimeout + 60000;
        createOpenActivity(activityId, processId, "processDef", "activityDef", crash - 600000);
        workflowAssignmentDao.markActivityExecutionStarted("processDef", processId, activityId, "activityDef",
                "previousJvm", crash - 30000);

        Assertions.assertFalse(containsActivity(workflowAssignmentDao.getRecoverableStuckTools(startupScan - staleTimeout), activityId),
                "too young to be a candidate at startup");
        Assertions.assertFalse(workflowAssignmentDao.claimActivityForRecovery(activityId, "restartedJvm", startupScan, startupScan - staleTimeout),
                "the previous JVM's heartbeat is still fresh at startup");

        Assertions.assertTrue(containsActivity(workflowAssignmentDao.getRecoverableStuckTools(followUpScan - staleTimeout), activityId),
                "a candidate one stale timeout after startup");
        Assertions.assertTrue(workflowAssignmentDao.claimActivityForRecovery(activityId, "restartedJvm", followUpScan, followUpScan - staleTimeout),
                "the follow-up scan must win the claim");
        Assertions.assertEquals("restartedJvm", workflowAssignmentDao.getActivityExecutionOwner(activityId));

        workflowAssignmentDao.releaseActivityRecoveryClaim(activityId, "restartedJvm");
    }

    /**
     * An activity with no marker at all must still be claimable, by inserting one. That is the common case
     * in the incident this feature addresses: a node killed before it could write a marker, and activities
     * stuck for reasons that have nothing to do with tool execution. A claim path that only ever updated an
     * existing row would recover none of them.
     */
    @Test
    @Transactional
    @Rollback
    public void testRecoveryClaimSurvivesActivityWithoutHeartbeatRow() {
        String activityId = "testUnmarkedActivity-" + System.currentTimeMillis();
        String processId = "processUnmarked-" + activityId;
        String owner = "owner1";
        long now = System.currentTimeMillis();
        createOpenActivity(activityId, processId, "processDef", "activityDef", now - 1000000);

        // No tool ever heartbeated this activity, so the claim inserts a fresh row.
        Assertions.assertTrue(workflowAssignmentDao.claimActivityForRecovery(activityId, owner, now, now - 900000));
        Assertions.assertTrue(workflowAssignmentDao.isActivityRecoverableForOwner(processId, activityId, owner, now - 900000));

        workflowAssignmentDao.releaseActivityRecoveryClaim(activityId, owner);
        Assertions.assertFalse(workflowAssignmentDao.isActivityRecoverableForOwner(processId, activityId, owner, now - 900000));
    }

    /**
     * A marker whose activity has since closed is an orphan and must be swept. State {@code 1000007} is a
     * closed Shark state, so this simulates the tool having completed while its marker was left behind by
     * an abrupt shutdown. Without the sweep those rows accumulate for the life of the install and every
     * later claim decision has to reason about stale metadata.
     */
    @Test
    @Transactional
    @Rollback
    public void testCleanupRemovesOrphanedActivityRecoveryMarkers() {
        String activityId = "testClosedActivity-" + System.currentTimeMillis();
        String processId = "processCleanup-" + activityId;
        String owner1 = "owner1";
        // The sweep only removes markers that have gone stale. A fixed date far in the past is stale by any
        // clock: the sweep's cutoff comes from the database clock, which need not agree with this JVM's.
        long now = STALE_EPOCH_MILLIS;
        createOpenActivity(activityId, processId, "processDef", "activityDef", now - 1000000);

        workflowAssignmentDao.markActivityExecutionStarted("processDef", processId, activityId, "activityDef", owner1, now);
        Assertions.assertTrue(workflowAssignmentDao.heartbeatActivityExecution(activityId, owner1, now + 1000));

        new JdbcTemplate(setupDataSource).update("UPDATE SHKActivities SET State = ? WHERE Id = ?", 1000007L, activityId);
        int cleaned = workflowAssignmentDao.cleanupOrphanedActivityRecoveryMarkers();
        Assertions.assertTrue(cleaned >= 1);

        Assertions.assertFalse(workflowAssignmentDao.heartbeatActivityExecution(activityId, owner1, now + 2000));
    }

    /**
     * A tool's marker is committed in its own transaction before the engine transaction that created
     * the activity row commits, so for a moment a live execution's marker has no visible open activity.
     * The sweep must leave such a fresh marker alone; deleting it would leave the running tool
     * unprotected and recoverable underneath itself once its activity row went stale. See issue #1531.
     */
    @Test
    @Transactional
    @Rollback
    public void testCleanupKeepsAFreshMarkerWhoseActivityIsNotVisibleYet() {
        String activityId = "testUncommittedActivity-" + System.currentTimeMillis();
        String owner = "owner1";
        long now = System.currentTimeMillis();

        workflowAssignmentDao.markActivityExecutionStarted("processDef", "process-" + activityId, activityId, "activityDef", owner, now);
        workflowAssignmentDao.cleanupOrphanedActivityRecoveryMarkers();

        Assertions.assertEquals(owner, workflowAssignmentDao.getActivityExecutionOwner(activityId),
                "a fresh marker must survive the sweep");
        Assertions.assertTrue(workflowAssignmentDao.heartbeatActivityExecution(activityId, owner, now + 1000));
        workflowAssignmentDao.clearActivityExecutionIfCompleted(activityId, owner);
    }

    /**
     * Only the lock owner may refresh the lock. Without this a second node keeps alive a lock it does
     * not hold, so the real owner never sees the lock expire and both nodes believe they may recover.
     * See issue #1531.
     */
    @Test
    @Transactional
    @Rollback
    public void testRecoveryLockHeartbeatRejectedFromAnotherNode() {
        String lockKey = "testLockHeartbeat-" + System.currentTimeMillis();
        String owner1 = "owner1";
        String owner2 = "owner2";
        long now = System.currentTimeMillis();

        Assertions.assertTrue(workflowAssignmentDao.acquireRecoveryLock(lockKey, owner1, now, now - 900000));
        Assertions.assertFalse(workflowAssignmentDao.heartbeatRecoveryLock(lockKey, owner2, now + 1000),
                "only the lock owner may refresh the recovery lock");

        workflowAssignmentDao.releaseRecoveryLock(lockKey, owner1);
    }

    /**
     * A running tool's execution marker belongs to the node executing it. A different node must not be
     * able to delete it - that would remove the very protection this issue added, leaving the activity
     * an unguarded recovery candidate while it is still executing elsewhere. See issue #1531.
     */
    @Test
    @Transactional
    @Rollback
    public void testRunningExecutionMarkerIsNotDeletableByAnotherNode() {
        String activityId = "testOwnedActivity-" + System.currentTimeMillis();
        String owner1 = "owner1";
        String owner2 = "owner2";
        long now = System.currentTimeMillis();

        workflowAssignmentDao.markActivityExecutionStarted("processDef", "process-" + activityId, activityId, "activityDef", owner1, now);
        // owner2 finishes an unrelated tool and clears "its" marker.
        workflowAssignmentDao.clearActivityExecutionIfCompleted(activityId, owner2);

        Assertions.assertTrue(workflowAssignmentDao.heartbeatActivityExecution(activityId, owner1, now + 1000),
                "a second node must not be able to clear another node's execution marker");

        workflowAssignmentDao.clearActivityExecutionIfCompleted(activityId, owner1);
    }

    /**
     * Defence in depth for markers written by an older release, or by any caller passing a blank owner
     * id: blank must never satisfy an ownership check, because every unnamed node would then match it.
     * See issue #1531 - recovery ownership used to be {@code ServerUtil.getServerName()}, which is the
     * empty string whenever the optional {@code wflow.name} property is unset.
     */
    @Test
    @Transactional
    @Rollback
    public void testBlankOwnerIdOwnsNothing() {
        String activityId = "testBlankOwner-" + System.currentTimeMillis();
        String owner1 = "owner1";
        long now = System.currentTimeMillis();

        workflowAssignmentDao.markActivityExecutionStarted("processDef", "process-" + activityId, activityId, "activityDef", owner1, now);

        Assertions.assertFalse(workflowAssignmentDao.heartbeatActivityExecution(activityId, "", now + 1000),
                "a blank owner id must not refresh a marker it does not own");
        workflowAssignmentDao.clearActivityExecutionIfCompleted(activityId, "");
        Assertions.assertTrue(workflowAssignmentDao.heartbeatActivityExecution(activityId, owner1, now + 2000),
                "a blank owner id must not clear a marker it does not own");

        workflowAssignmentDao.clearActivityExecutionIfCompleted(activityId, owner1);
    }

    /**
     * On an upgraded install wf_activity_heartbeat is created by {@code hbm2ddl.auto=update} with no
     * explicit collation, so it inherits the database default (utf8mb4_0900_ai_ci on MySQL 8) while
     * every shipped Joget table is pinned to utf8mb4_unicode_ci. Comparing the two id columns to each
     * other in SQL then fails with "Illegal mix of collations" at every startup, permanently
     * disabling the orphan-marker safety net. See issue #1531.
     *
     * <p>Not transactional: ALTER TABLE implicitly commits on MySQL, so this test restores the
     * original collation and removes its own rows instead.
     */
    @Test
    public void testCleanupWorksWhenHeartbeatTableCollationDiffersFromActivityTable() {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(setupDataSource);
        Assumptions.assumeTrue(isMySql(jdbcTemplate), "collation mismatch is a MySQL/MariaDB specific condition");

        String originalCollation = jdbcTemplate.queryForObject(
                "SELECT TABLE_COLLATION FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wf_activity_heartbeat'",
                String.class);
        // restored with the table's own character set: a database created as utf8 has utf8mb3
        // tables, whose collations utf8mb4 refuses. Read from a column, which every server names
        // in full (MariaDB lists its uca1400 collations without a character set)
        String originalCharset = jdbcTemplate.queryForObject(
                "SELECT CHARACTER_SET_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wf_activity_heartbeat' AND COLUMN_NAME = 'id'",
                String.class);
        Assumptions.assumeTrue(originalCharset != null, "could not read the heartbeat table's character set");
        String mismatchedCollation = findDifferentCollation(jdbcTemplate, originalCollation);
        Assumptions.assumeTrue((mismatchedCollation) != null, "no second utf8mb4 collation available to create the mismatch");

        String activityId = "testCollationActivity-" + System.currentTimeMillis();
        String processId = "processCollation-" + activityId;
        String owner = "owner1";
        // Stale, because the sweep only removes markers that have stopped heartbeating.
        long now = STALE_EPOCH_MILLIS;

        try {
            jdbcTemplate.execute("ALTER TABLE wf_activity_heartbeat CONVERT TO CHARACTER SET utf8mb4 COLLATE " + mismatchedCollation);

            createOpenActivity(activityId, processId, "processDef", "activityDef", now - 1000000);
            workflowAssignmentDao.markActivityExecutionStarted("processDef", processId, activityId, "activityDef", owner, now);
            // Close the activity so its marker becomes an orphan.
            jdbcTemplate.update("UPDATE SHKActivities SET State = ? WHERE Id = ?", 1000007L, activityId);

            int cleaned = workflowAssignmentDao.cleanupOrphanedActivityRecoveryMarkers();

            Assertions.assertTrue(cleaned >= 1, "orphaned marker must be cleaned up despite the collation mismatch");
            Assertions.assertEquals(Integer.valueOf(0), jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM wf_activity_heartbeat WHERE id = ?", Integer.class, activityId));
        } finally {
            try {
                jdbcTemplate.update("DELETE FROM wf_activity_heartbeat WHERE id = ?", activityId);
            } catch (Exception e) {
                // marker already removed by the cleanup under test
            }
            jdbcTemplate.execute("ALTER TABLE wf_activity_heartbeat CONVERT TO CHARACTER SET " + originalCharset + " COLLATE " + originalCollation);
            deleteActivity(activityId, processId);
        }
    }

    /**
     * SHKActivities.LastStateTime is NOT NULL on MySQL and PostgreSQL but nullable on Oracle and MSSQL.
     * A bare {@code lastStateTime <= ?} comparison is UNKNOWN for a NULL, so on those databases an
     * activity with no recorded state time would silently stop being a recovery candidate for good -
     * permanently unrecoverable, which is the failure mode issue #1531 exists to remove. A NULL cannot
     * mean "recently active", so it has to stay eligible. Emulate the nullability on MySQL to pin it.
     *
     * <p>Not transactional: ALTER TABLE implicitly commits on MySQL, so this test removes its own rows
     * and restores the original column definition instead.
     */
    @Test
    public void testActivityWithNullLastStateTimeIsStillARecoveryCandidate() {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(setupDataSource);
        Assumptions.assumeTrue(isMySql(jdbcTemplate), "emulating a nullable LastStateTime needs MySQL/MariaDB DDL");

        String columnType = getColumnType(jdbcTemplate, "SHKActivities", "LastStateTime");
        Assumptions.assumeTrue((columnType) != null, "could not read the LastStateTime column definition");

        String activityId = "testNullLastStateTime-" + System.currentTimeMillis();
        String processId = "processNullLastStateTime-" + activityId;
        String owner = "owner1";
        long now = System.currentTimeMillis();
        long staleBefore = now - 900000;
        boolean columnRelaxed = false;

        try {
            jdbcTemplate.execute("ALTER TABLE SHKActivities MODIFY LastStateTime " + columnType + " NULL");
            columnRelaxed = true;

            createOpenActivity(activityId, processId, "processDef", "activityDef", now - 1000000);
            jdbcTemplate.update("UPDATE SHKActivities SET LastStateTime = NULL WHERE Id = ?", activityId);

            Assertions.assertTrue(containsActivity(workflowAssignmentDao.getRecoverableStuckTools(staleBefore), activityId),
                    "an activity with no recorded LastStateTime must stay a recovery candidate");

            Assertions.assertTrue(workflowAssignmentDao.claimActivityForRecovery(activityId, owner, now, staleBefore));
            Assertions.assertTrue(workflowAssignmentDao.isActivityRecoverableForOwner(processId, activityId, owner, staleBefore),
                    "the in-transaction recheck must agree with the candidate scan, or a claimed activity is never restarted");

            workflowAssignmentDao.releaseActivityRecoveryClaim(activityId, owner);
        } finally {
            try {
                jdbcTemplate.update("DELETE FROM wf_activity_heartbeat WHERE id = ?", activityId);
            } catch (Exception e) {
                // marker already released above
            }
            deleteActivity(activityId, processId);
            if (columnRelaxed) {
                // The column was NOT NULL on entry, so the only rows that can hold a NULL now are ones
                // this test created. Clear any that survived a failed cleanup above, because a single
                // leftover NULL makes the ALTER below fail and would leave the shipped schema relaxed.
                jdbcTemplate.update("UPDATE SHKActivities SET LastStateTime = 0 WHERE LastStateTime IS NULL");
                jdbcTemplate.execute("ALTER TABLE SHKActivities MODIFY LastStateTime " + columnType + " NOT NULL");
            }
        }
    }

    /**
     * The eligibility recheck must take the owning process row <em>before</em> the activity row.
     *
     * <p>Shark takes them in that order - {@code CustomWfActivityWrapper} loads the process, then the
     * activity - so a recovery scan that reached for the activity row first would contend with normal
     * engine traffic in the opposite direction, and the transaction InnoDB kills to break the cycle can be
     * the user's rather than the background scan's. The ordering is the whole fix, and nothing else in the
     * suite would notice it being swapped back, so it is asserted directly here by recording the order in
     * which the two row-locking helpers are called on a real database.
     *
     * <p>Asserting the acquisition order rather than the lock's effect is deliberate. The workflow session
     * factory is configured with {@code hibernate.transaction.coordinator_class=jdbc} while transactions
     * are driven by the JTA transaction manager, so its connections run in autocommit and a
     * {@code SELECT ... FOR UPDATE} releases its row immediately - a second connection can be shown to
     * take the same row straight away. That makes the lock's effect unobservable here (and today makes
     * both the deadlock and the mutual exclusion moot), but the order still has to be right for whenever
     * that configuration is corrected. See issue #1531.
     *
     * <p>Not transactional at the test level: the recheck runs in its own explicit transaction, and the
     * seeded rows are removed afterwards.
     */
    @Test
    public void testRecoveryEligibilityCheckLocksTheProcessRowBeforeTheActivityRow() {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(setupDataSource);
        final String activityId = "testProcessLockOrder-" + System.currentTimeMillis();
        final String processId = "processLockOrder-" + activityId;
        final String owner = "ownerLockOrder";
        final long now = System.currentTimeMillis();
        final long staleBefore = now - 900000;

        final List<String> lockOrder = new ArrayList<String>();
        LockOrderRecordingDao dao = new LockOrderRecordingDao(lockOrder);
        dao.setSessionFactory(workflowSessionFactory);

        try {
            createOpenActivity(activityId, processId, "processDef", "activityDef", now - 1000000);
            Assertions.assertTrue(workflowAssignmentDao.claimActivityForRecovery(activityId, owner, now, staleBefore));

            transactionTemplate.executeWithoutResult(status ->
                    Assertions.assertTrue(dao.isActivityRecoverableForOwner(processId, activityId, owner, staleBefore),
                            "the claimed activity must still be recoverable, or this test is"
                            + " asserting the lock order of a path that returned early"));

            Assertions.assertEquals(Arrays.asList("process", "activity"), lockOrder, "recovery must lock the process row and then the activity row, matching the"
                    + " order Shark takes them in");
        } finally {
            jdbcTemplate.update("DELETE FROM wf_activity_heartbeat WHERE id = ?", activityId);
            deleteActivity(activityId, processId);
        }
    }

    /**
     * Every node must read the same database clock whatever zone its JVM runs in. A reading taken as a
     * timestamp passes through the driver's zone conversion, so nodes in different zones disagreed by
     * hours and one of them took over tools that were still running.
     */
    @Test
    public void testDatabaseClockDoesNotDependOnTheJvmTimeZone() {
        final ClockReadingDao dao = new ClockReadingDao();
        dao.setSessionFactory(workflowSessionFactory);
        TimeZone original = TimeZone.getDefault();
        try {
            Long firstOffset = null;
            for (String zone : new String[]{"UTC", "Asia/Kolkata", "America/New_York", "Pacific/Auckland"}) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone));
                long offset = transactionTemplate.execute(status -> dao.read() - System.currentTimeMillis());

                Assertions.assertTrue(Math.abs(offset) < TimeUnit.MINUTES.toMillis(10),
                        "with the JVM in " + zone + " the database clock must be a true epoch value,"
                        + " but it is " + (offset / 1000) + "s from this JVM's clock");
                if (firstOffset == null) {
                    firstOffset = offset;
                }
                Assertions.assertTrue(Math.abs(offset - firstOffset) < TimeUnit.SECONDS.toMillis(5), "the reading moved by " + ((offset - firstOffset) / 1000) + "s when the JVM"
                        + " zone changed to " + zone);
            }
        } finally {
            TimeZone.setDefault(original);
        }
    }

    /** Exposes the raw database clock read. */
    private static class ClockReadingDao extends SharkWorkflowAssignmentDaoImpl {
        long read() {
            return readDatabaseCurrentTimeMillis();
        }
    }

    /** Exposes the activity state as the current session has it cached. */
    private static class CachedStateReadingDao extends SharkWorkflowAssignmentDaoImpl {
        String cachedStateName(String activityId) {
            SharkActivity activity = getActivity(activityId);
            return activity != null && activity.getState() != null ? activity.getState().getName() : null;
        }
    }

    /** Records which row-locking helper the eligibility recheck reaches first, then delegates to it. */
    private static class LockOrderRecordingDao extends SharkWorkflowAssignmentDaoImpl {
        private final List<String> lockOrder;

        LockOrderRecordingDao(List<String> lockOrder) {
            this.lockOrder = lockOrder;
        }

        @Override
        protected SharkProcess getProcessForUpdate(String processId) {
            lockOrder.add("process");
            return super.getProcessForUpdate(processId);
        }

        @Override
        protected SharkActivity getActivityForUpdate(String activityId) {
            lockOrder.add("activity");
            return super.getActivityForUpdate(activityId);
        }
    }

    protected boolean containsActivity(Collection<Object[]> candidates, String activityId) {
        if (candidates == null) {
            return false;
        }
        for (Object[] candidate : candidates) {
            if (candidate[2] != null && activityId.equals(candidate[2].toString())) {
                return true;
            }
        }
        return false;
    }

    protected String getColumnType(JdbcTemplate jdbcTemplate, String tableName, String columnName) {
        try {
            return jdbcTemplate.queryForObject(
                    "SELECT COLUMN_TYPE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?",
                    String.class, tableName, columnName);
        } catch (Exception e) {
            return null;
        }
    }

    protected boolean isMySql(JdbcTemplate jdbcTemplate) {
        try {
            String product = jdbcTemplate.execute(new ConnectionCallback<String>() {
                @Override
                public String doInConnection(Connection connection) throws SQLException {
                    return connection.getMetaData().getDatabaseProductName();
                }
            });
            return product != null && (product.toLowerCase().contains("mysql") || product.toLowerCase().contains("mariadb"));
        } catch (Exception e) {
            return false;
        }
    }

    protected String findDifferentCollation(JdbcTemplate jdbcTemplate, String currentCollation) {
        for (String candidate : new String[]{"utf8mb4_0900_ai_ci", "utf8mb4_general_ci", "utf8mb4_unicode_ci", "utf8mb4_bin"}) {
            if (candidate.equals(currentCollation)) {
                continue;
            }
            Integer available = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.COLLATIONS WHERE COLLATION_NAME = ?", Integer.class, candidate);
            if (available != null && available > 0) {
                return candidate;
            }
        }
        return null;
    }

    protected void deleteActivity(String activityId, String processId) {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(setupDataSource);
        try {
            jdbcTemplate.update("DELETE FROM SHKActivities WHERE Id = ?", activityId);
            jdbcTemplate.update("DELETE FROM SHKProcesses WHERE Id = ?", processId);
            jdbcTemplate.update("DELETE FROM SHKProcessDefinitions WHERE Name = ?", "processDef-" + activityId);
        } catch (Exception e) {
            LogUtil.error(getClass().getName(), e, "Could not clean up test activity " + activityId);
        }
    }

    protected void createOpenActivity(String activityId, String processId, String processDefId, String activityDefId, long lastStateTime) {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(setupDataSource);
        long oid = System.currentTimeMillis();
        long processDefinitionOid = oid + 1;
        long processOid = oid + 2;
        long activityOid = oid + 3;
        String processDefinitionName = processDefId + "-" + activityId;

        jdbcTemplate.update("INSERT INTO SHKProcessDefinitions (Name, PackageId, ProcessDefinitionId, ProcessDefinitionCreated, ProcessDefinitionVersion, State, oid, version) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                processDefinitionName, "package", processDefId, lastStateTime, "1", 0, processDefinitionOid, 0);
        jdbcTemplate.update("INSERT INTO SHKProcesses (SyncVersion, Id, ProcessDefinition, PDefName, ResourceRequesterId, State, Created, CreatedTZO, Started, StartedTZO, LastStateTime, LastStateTimeTZO, LimitTime, LimitTimeTZO, oid, version) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                0, processId, processDefinitionOid, processDefId, "admin", 1000000L, lastStateTime, 0, lastStateTime, 0, lastStateTime, 0, 0, 0, processOid, 0);
        jdbcTemplate.update("INSERT INTO SHKActivities (Id, ActivityDefinitionId, Process, PDefName, ProcessId, State, Activated, ActivatedTZO, LastStateTime, LastStateTimeTZO, LimitTime, LimitTimeTZO, oid, version) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                activityId, activityDefId, processOid, processDefId, processId, 1000003L, lastStateTime, 0, lastStateTime, 0, 0, 0, activityOid, 0);
    }
}
