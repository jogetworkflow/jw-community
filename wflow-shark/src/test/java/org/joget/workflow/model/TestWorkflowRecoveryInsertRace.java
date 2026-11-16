package org.joget.workflow.model;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import jakarta.persistence.PersistenceException;
import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.hibernate.exception.ConstraintViolationException;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;
import org.joget.workflow.shark.model.dao.SharkWorkflowAssignmentDaoImpl;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

/**
 * Drives the first-insert races in {@link WorkflowAssignmentDao#acquireRecoveryLock} and
 * {@link WorkflowAssignmentDao#claimActivityForRecovery} from many threads at once. See issue #1531.
 *
 * <p>Both methods promise that the primary key decides the race and that a node which loses it receives a
 * clean {@code false}. Two properties therefore have to hold together, and only a concurrent run against a
 * real database can show either: exactly one caller wins and exactly one row exists (safety), and every
 * loser returns rather than throws (the documented contract).
 *
 * <p>The second half is what regressed: catching only {@code org.hibernate.exception.
 * ConstraintViolationException} never matched, because the violation surfaces from {@code flush()} wrapped
 * in a {@link PersistenceException}. 57 of 80 lock acquirers and 70 of 80 claimers threw instead, so every
 * cold cluster start logged N-1 spurious recovery errors during exactly the incident recovery exists for.
 *
 * <p>The Bitronix transaction manager is a JVM-wide singleton that cannot be reconfigured while it runs,
 * so every test class in this module that starts one has to leave it stopped for the next class.
 * {@code @DirtiesContext} after the class does that, by closing the context. Each iteration still cleans
 * up its own rows, because the database outlives the context. See
 * {@link StoppedTransactionManagerContextListener} for the other half, and the surefire configuration in
 * {@code pom.xml} for why {@code TestWorkflowManager} has to run before these classes.
 */
@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testSharkApplicationContext.xml"})
@TestExecutionListeners(listeners = StoppedTransactionManagerContextListener.class, mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public class TestWorkflowRecoveryInsertRace {

    private static final int THREADS = 16;
    private static final int ITERATIONS = 5;
    private static final long STALE_TIMEOUT = 900000;

    @Autowired
    WorkflowAssignmentDao workflowAssignmentDao;

    @Autowired
    DataSource setupDataSource;

    @Test
    public void testConcurrentRecoveryLockAcquisitionElectsExactlyOneOwner() throws Exception {
        final String profile = DynamicDataSourceManager.getCurrentProfile();
        JdbcTemplate jdbc = new JdbcTemplate(setupDataSource);
        ExecutorService executor = Executors.newFixedThreadPool(THREADS);
        int totalWinners = 0;
        int totalFalse = 0;
        List<String> failures = new ArrayList<String>();

        try {
            for (int iteration = 0; iteration < ITERATIONS; iteration++) {
                final String lockKey = "raceLock-" + System.nanoTime();
                final String lockRowId = WorkflowActivityHeartbeat.RECOVERY_LOCK_ID_PREFIX + lockKey;
                final long now = System.currentTimeMillis();
                final CountDownLatch start = new CountDownLatch(1);
                final AtomicInteger winners = new AtomicInteger();
                final AtomicInteger losers = new AtomicInteger();
                final List<String> errors = new ArrayList<String>();
                List<Future<Void>> futures = new ArrayList<Future<Void>>();

                for (int i = 0; i < THREADS; i++) {
                    final String ownerId = "raceOwner-" + iteration + "-" + i;
                    futures.add(executor.submit(new Callable<Void>() {
                        @Override
                        public Void call() throws Exception {
                            HostManager.setCurrentProfile(profile);
                            try {
                                start.await(30, TimeUnit.SECONDS);
                                if (workflowAssignmentDao.acquireRecoveryLock(lockKey, ownerId, now,
                                        now - STALE_TIMEOUT)) {
                                    winners.incrementAndGet();
                                } else {
                                    losers.incrementAndGet();
                                }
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

                start.countDown();
                for (Future<Void> f : futures) {
                    f.get(120, TimeUnit.SECONDS);
                }

                Integer rows = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM wf_activity_heartbeat WHERE id = ?", Integer.class, lockRowId);
                totalWinners += winners.get();
                totalFalse += losers.get();
                synchronized (errors) {
                    failures.addAll(errors);
                }

                jdbc.update("DELETE FROM wf_activity_heartbeat WHERE id = ?", lockRowId);

                Assertions.assertEquals(Integer.valueOf(1),
                        rows, "exactly one lock row must exist for " + lockKey);
            }
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(30, TimeUnit.SECONDS);
        }

        Assertions.assertEquals(ITERATIONS,
                totalWinners, "exactly one node per iteration may believe it holds the recovery lock");
        Assertions.assertTrue(failures.isEmpty(), "a node that lost the insert race must get a clean false, not an exception: "
                + failures);
        Assertions.assertEquals((THREADS * ITERATIONS) - ITERATIONS,
                totalFalse, "every other caller must have been told false");
    }

    @Test
    public void testConcurrentActivityClaimElectsExactlyOneRecoverer() throws Exception {
        final String profile = DynamicDataSourceManager.getCurrentProfile();
        JdbcTemplate jdbc = new JdbcTemplate(setupDataSource);
        ExecutorService executor = Executors.newFixedThreadPool(THREADS);
        int totalWinners = 0;
        List<String> failures = new ArrayList<String>();

        // A recovery claim on an activity with no marker row inserts one. Seeding a matching open
        // SHKActivities row is what drives claimActivityForRecovery to its insert path, and that row
        // needs a valid Process: SHKActivities.Process is a foreign key to SHKProcesses, which is in
        // turn a foreign key to SHKProcessDefinitions. The test seeds that chain itself; borrowing a
        // Process key from an existing activity instead made it skip on every freshly created schema.
        Number openStateId = queryFirst(jdbc,
                "SELECT oid FROM SHKActivityStates WHERE Name LIKE 'open%'", Number.class);
        Assumptions.assumeTrue(openStateId != null, "needs the Shark activity states to be populated");
        final long seedOid = -(System.currentTimeMillis() % 1000000000L) - 1000000000L;
        final long processFk = seedOid - 1;
        final long processDefinitionFk = seedOid - 2;

        try {
            long seedTime = System.currentTimeMillis() - 3600000;
            jdbc.update("INSERT INTO SHKProcessDefinitions (Name, PackageId, ProcessDefinitionId, ProcessDefinitionCreated, ProcessDefinitionVersion, State, oid, version) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    "raceProcessDef-" + seedOid, "package", "raceProcessDef", seedTime, "1", 0, processDefinitionFk, 0);
            jdbc.update("INSERT INTO SHKProcesses (SyncVersion, Id, ProcessDefinition, PDefName, ResourceRequesterId, State, Created, CreatedTZO, Started, StartedTZO, LastStateTime, LastStateTimeTZO, LimitTime, LimitTimeTZO, oid, version) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    0, "raceProcess-" + seedOid, processDefinitionFk, "raceProcessDef", "admin", 1000000L, seedTime, 0, seedTime, 0, seedTime, 0, 0, 0, processFk, 0);

            for (int iteration = 0; iteration < ITERATIONS; iteration++) {
                final String activityId = "raceActivity-" + System.nanoTime();
                final String processId = "raceProcess-" + activityId;
                final long now = System.currentTimeMillis();
                final long oid = seedOid - 3 - iteration;
                try {
                    jdbc.update("INSERT INTO SHKActivities (oid, version, Id, ActivityDefinitionId, Process, "
                            + "PDefName, ProcessId, State, Activated, ActivatedTZO, LastStateTime, "
                            + "LastStateTimeTZO, LimitTime, LimitTimeTZO) "
                            + "VALUES (?, 1, ?, ?, ?, ?, ?, ?, ?, 0, ?, 0, 0, 0)",
                            oid, activityId, "raceActivityDef", processFk, "raceProcessDef", processId,
                            openStateId, now - 3600000, now - 3600000);

                    final CountDownLatch start = new CountDownLatch(1);
                    final AtomicInteger winners = new AtomicInteger();
                    final List<String> errors = new ArrayList<String>();
                    List<Future<Void>> futures = new ArrayList<Future<Void>>();

                    for (int i = 0; i < THREADS; i++) {
                        final String ownerId = "claimOwner-" + iteration + "-" + i;
                        futures.add(executor.submit(new Callable<Void>() {
                            @Override
                            public Void call() throws Exception {
                                HostManager.setCurrentProfile(profile);
                                try {
                                    start.await(30, TimeUnit.SECONDS);
                                    if (workflowAssignmentDao.claimActivityForRecovery(activityId, ownerId,
                                            now, now - STALE_TIMEOUT)) {
                                        winners.incrementAndGet();
                                    }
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

                    start.countDown();
                    for (Future<Void> f : futures) {
                        f.get(120, TimeUnit.SECONDS);
                    }

                    Integer rows = jdbc.queryForObject(
                            "SELECT COUNT(*) FROM wf_activity_heartbeat WHERE id = ?", Integer.class, activityId);
                    totalWinners += winners.get();
                    synchronized (errors) {
                        failures.addAll(errors);
                    }

                    Assertions.assertEquals(Integer.valueOf(1),
                            rows, "exactly one recovery marker must exist for " + activityId);
                } finally {
                    jdbc.update("DELETE FROM wf_activity_heartbeat WHERE id = ?", activityId);
                    jdbc.update("DELETE FROM SHKActivities WHERE Id = ?", activityId);
                }
            }
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(30, TimeUnit.SECONDS);
            jdbc.update("DELETE FROM SHKProcesses WHERE oid = ?", processFk);
            jdbc.update("DELETE FROM SHKProcessDefinitions WHERE oid = ?", processDefinitionFk);
        }

        Assertions.assertEquals(ITERATIONS,
                totalWinners, "exactly one node per iteration may believe it claimed the activity");
        Assertions.assertTrue(failures.isEmpty(), "a node that lost the claim race must get a clean false, not an exception: "
                + failures);
    }

    /**
     * The widened catch must not turn every insert failure into "another node won the race". A lock wait
     * timeout or a missing table has to propagate, or a node would silently skip recovery believing
     * someone else had taken it - which is the original defect wearing different clothes.
     */
    @Test
    public void testOnlyConstraintViolationsAreTreatedAsALostRace() {
        UnwrapProbe dao = new UnwrapProbe();

        Assertions.assertTrue(dao.check(new PersistenceException(
                        new ConstraintViolationException("duplicate", null, "PRIMARY"))),
                "Hibernate reports a flush-time violation wrapped in a PersistenceException");
        Assertions.assertTrue(dao.check(new ConstraintViolationException("duplicate", null, "PRIMARY")),
                "a violation thrown outside a flush arrives as the native Hibernate type");
        Assertions.assertTrue(dao.check(new org.springframework.dao.DataIntegrityViolationException("duplicate")),
                "Spring's translator wraps it again");

        Assertions.assertFalse(dao.check(new PersistenceException(new org.hibernate.exception.LockTimeoutException(
                        "lock wait timeout", null))),
                "a lock wait timeout is not a lost race");
        Assertions.assertFalse(dao.check(new PersistenceException(new org.hibernate.exception.SQLGrammarException(
                        "table wf_activity_heartbeat does not exist", null))),
                "a missing table is not a lost race");
        Assertions.assertFalse(dao.check(new IllegalStateException("something else")),
                "an unrelated runtime failure is not a lost race");
        Assertions.assertFalse(dao.check(null), "null is not a lost race");
    }

    /** Exposes the DAO's protected unwrap helper; instantiated directly because it touches no session. */
    private static class UnwrapProbe extends SharkWorkflowAssignmentDaoImpl {
        boolean check(Throwable t) {
            return isConstraintViolation(t);
        }
    }

    /**
     * First column of the first row, or null when there is none - written without LIMIT/TOP/ROWNUM.
     * This test seeds rows on whichever database the build points at, and MySQL, PostgreSQL, SQL Server
     * and Oracle all spell row limiting differently: a raw {@code LIMIT 1} here errored out the whole
     * test on SQL Server and Oracle, and silently turned the Assume below into a skip.
     */
    private <T> T queryFirst(JdbcTemplate jdbc, String sql, final Class<T> type) {
        return jdbc.query(sql, new ResultSetExtractor<T>() {
            @Override
            public T extractData(ResultSet rs) throws SQLException {
                return rs.next() ? type.cast(rs.getObject(1)) : null;
            }
        });
    }

}
