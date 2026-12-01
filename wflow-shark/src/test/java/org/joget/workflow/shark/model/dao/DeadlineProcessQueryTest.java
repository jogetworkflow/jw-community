package org.joget.workflow.shark.model.dao;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.Transaction;
import org.hibernate.cfg.Configuration;
import org.hibernate.query.Query;
import org.joget.workflow.shark.model.dao.DeadlineDao.DeadlineProcess;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Exercises {@link DeadlineDao#getDeadlineProcessesWithDeadlines} against a real Hibernate mapping of the
 * shark deadline/activity/state entities on an in-memory H2 database.
 * <p>
 * The companion {@code DeadlineSettingLockConnectionPoolTest} only covers the setup marker lock, so the
 * rewritten deadline candidate query was previously never executed by a test. This test loads the actual
 * {@code DeadlinePersistenceObject}/{@code ActivityPersistenceObject}/{@code SharkActivityState} mappings so
 * a mistake in the query would fail here instead of only at runtime. It verifies the activity/state join, the
 * {@code IsExecuted = false} filter (only when Deadlines.raiseAsyncDeadlineOnlyOnce is on), the time-limit boundary, the {@code not in} exclusion, the grouped
 * {@code min(timeLimit)} ordering, and the keyset ({@code having}) cursor used for batch paging.
 */
public class DeadlineProcessQueryTest {

    private static final long BOUNDARY = 3000L;

    private static SessionFactory sessionFactory;
    private static DeadlineDao deadlineDao;
    private static DeadlineDao raisedEveryCheckDao;

    @BeforeAll
    public static void setUpClass() {
        Configuration cfg = new Configuration();
        cfg.setProperty("hibernate.dialect", "org.hibernate.dialect.H2Dialect");
        cfg.setProperty("hibernate.connection.driver_class", "org.h2.Driver");
        cfg.setProperty("hibernate.connection.url", "jdbc:h2:mem:deadline_query_test;MODE=MySQL;NON_KEYWORDS=VALUE;DB_CLOSE_DELAY=-1");
        cfg.setProperty("hibernate.connection.username", "sa");
        cfg.setProperty("hibernate.connection.password", "");
        cfg.setProperty("hibernate.hbm2ddl.auto", "create-drop");
        cfg.setProperty("hibernate.current_session_context_class", "thread");
        cfg.setProperty("hibernate.show_sql", "false");
        // Only the entities reachable from the query. SharkActivity.hbm.xml is intentionally omitted because
        // it maps the same SHKActivities table under a different entity name and would clash with hbm2ddl.
        cfg.addResource("org/joget/workflow/shark/model/SharkActivityState.hbm.xml");
        cfg.addResource("org/joget/workflow/shark/model/ActivityPersistenceObject.hbm.xml");
        cfg.addResource("org/joget/workflow/shark/model/DeadlinePersistenceObject.hbm.xml");
        sessionFactory = cfg.buildSessionFactory();

        deadlineDao = dao(true);
        raisedEveryCheckDao = dao(false);

        seedData();
    }

    private static DeadlineDao dao(final boolean raiseAsyncDeadlineOnlyOnce) {
        DeadlineDao dao = new DeadlineDao() {
            @Override
            protected void setCacheable(Query query, String regionName) {
                // The candidates decide which deadlines are claimed, so they must always be read fresh.
                throw new AssertionError("deadline candidate query must not be query-cached");
            }

            @Override
            protected boolean isRaiseAsyncDeadlineOnlyOnce() {
                return raiseAsyncDeadlineOnlyOnce;
            }
        };
        dao.setSessionFactory(sessionFactory);
        return dao;
    }

    @AfterAll
    public static void tearDownClass() {
        if (sessionFactory != null) {
            sessionFactory.close();
        }
    }

    /**
     * Seeds three processes that must be returned and three activities/deadlines that must be filtered out.
     * The {@code activity} and {@code state} associations are mapped {@code insert="false"}, so the foreign
     * key columns are populated directly with native SQL.
     */
    private static void seedData() {
        Session session = sessionFactory.getCurrentSession();
        Transaction tx = session.beginTransaction();
        try {
            insertState(session, 1L, "open.running");
            insertState(session, 2L, "closed.completed");

            insertActivity(session, 10L, "procA", 1L);
            insertActivity(session, 11L, "procA", 1L);
            insertActivity(session, 12L, "procB", 1L);
            insertActivity(session, 13L, "procC", 2L); // closed state
            insertActivity(session, 14L, "procD", 1L);
            insertActivity(session, 15L, "procE", 1L);

            // procA -> earliest deadline 500 (two activities, exercises group by / min)
            insertDeadline(session, 100L, 1000L, false, 10L);
            insertDeadline(session, 101L, 500L, false, 11L);
            // procB -> earliest deadline 2000
            insertDeadline(session, 102L, 2000L, false, 12L);
            // procC -> closed activity state, must be excluded by the state.name filter
            insertDeadline(session, 103L, 300L, false, 13L);
            // procD -> only an executed deadline and one past the boundary, must be excluded
            insertDeadline(session, 104L, 1500L, true, 14L);
            insertDeadline(session, 105L, 5000L, false, 14L);
            // procE -> earliest deadline 2000, ties with procB to exercise the processId tie-break
            insertDeadline(session, 106L, 2000L, false, 15L);

            tx.commit();
        } catch (RuntimeException e) {
            tx.rollback();
            throw e;
        }
    }

    private static void insertState(Session session, long oid, String name) {
        session.createNativeQuery("insert into SHKActivityStates (oid, Name) values (:oid, :name)")
                .setParameter("oid", oid)
                .setParameter("name", name)
                .executeUpdate();
    }

    private static void insertActivity(Session session, long oid, String processId, long stateOid) {
        session.createNativeQuery("insert into SHKActivities (oid, ProcessId, State) values (:oid, :processId, :state)")
                .setParameter("oid", oid)
                .setParameter("processId", processId)
                .setParameter("state", stateOid)
                .executeUpdate();
    }

    private static void insertDeadline(Session session, long oid, long timeLimit, boolean executed, long activityOid) {
        session.createNativeQuery("insert into SHKDeadlines (oid, TimeLimit, IsExecuted, Activity) values (:oid, :timeLimit, :executed, :activity)")
                .setParameter("oid", oid)
                .setParameter("timeLimit", timeLimit)
                .setParameter("executed", executed)
                .setParameter("activity", activityOid)
                .executeUpdate();
    }

    @Test
    public void returnsDueOpenProcessesOrderedByEarliestDeadline() {
        List<DeadlineProcess> result = query(BOUNDARY, null, null, null, null);
        Assertions.assertEquals(Arrays.asList("procA=500", "procB=2000", "procE=2000"), describe(result));
    }

    @Test
    public void keepsFiredDeadlinesWhenRaisedOnEveryCheck() {
        // procD's due deadline already fired; with Deadlines.raiseAsyncDeadlineOnlyOnce=false it fires again.
        List<DeadlineProcess> result = query(raisedEveryCheckDao, BOUNDARY, null, null, null, null);
        Assertions.assertEquals(Arrays.asList("procA=500", "procD=1500", "procB=2000", "procE=2000"), describe(result));
    }

    @Test
    public void excludesAlreadyClaimedProcessIds() {
        List<DeadlineProcess> result = query(BOUNDARY, Arrays.asList("procA", "procB"), null, null, null);
        Assertions.assertEquals(Arrays.asList("procE=2000"), describe(result));
    }

    @Test
    public void limitsRowsWhenRequested() {
        List<DeadlineProcess> result = query(BOUNDARY, null, 2, null, null);
        Assertions.assertEquals(Arrays.asList("procA=500", "procB=2000"), describe(result));
    }

    @Test
    public void resumesAfterKeysetCursor() {
        Assertions.assertEquals(Arrays.asList("procB=2000", "procE=2000"),
                describe(query(BOUNDARY, null, null, 500L, "procA")));

        // Same min deadline as procB, so the cursor must fall back to the processId tie-break.
        Assertions.assertEquals(Arrays.asList("procE=2000"),
                describe(query(BOUNDARY, null, null, 2000L, "procB")));

        Assertions.assertTrue(describe(query(BOUNDARY, null, null, 2000L, "procE")).isEmpty());
    }

    @Test
    public void legacyProcessIdAccessorDelegatesToCandidateQuery() {
        Session session = sessionFactory.getCurrentSession();
        Transaction tx = session.beginTransaction();
        List<String> ids;
        try {
            ids = new ArrayList<String>(deadlineDao.getProcessIdsWithDeadlines(BOUNDARY));
            tx.commit();
        } catch (RuntimeException e) {
            tx.rollback();
            throw e;
        }
        Assertions.assertEquals(Arrays.asList("procA", "procB", "procE"), ids);
    }

    private List<DeadlineProcess> query(Long boundary, Collection<String> excludedProcessIds, Integer rows, Long afterTimeLimit, String afterProcessId) {
        return query(deadlineDao, boundary, excludedProcessIds, rows, afterTimeLimit, afterProcessId);
    }

    private List<DeadlineProcess> query(DeadlineDao dao, Long boundary, Collection<String> excludedProcessIds, Integer rows, Long afterTimeLimit, String afterProcessId) {
        Session session = sessionFactory.getCurrentSession();
        Transaction tx = session.beginTransaction();
        try {
            List<DeadlineProcess> result = new ArrayList<DeadlineProcess>(
                    dao.getDeadlineProcessesWithDeadlines(boundary, excludedProcessIds, rows, afterTimeLimit, afterProcessId));
            tx.commit();
            return result;
        } catch (RuntimeException e) {
            tx.rollback();
            throw e;
        }
    }

    private static List<String> describe(List<DeadlineProcess> processes) {
        List<String> described = new ArrayList<String>();
        for (DeadlineProcess process : processes) {
            described.add(process.getProcessId() + "=" + process.getTimeLimit());
        }
        return described;
    }
}
