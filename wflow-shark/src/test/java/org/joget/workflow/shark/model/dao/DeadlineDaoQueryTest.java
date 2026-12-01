package org.joget.workflow.shark.model.dao;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.Transaction;
import org.hibernate.cfg.Configuration;
import org.hibernate.query.Query;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.joget.workflow.shark.model.CustomActivityPersistenceObject;
import org.joget.workflow.shark.model.CustomDeadlinePersistenceObject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Runs the {@link DeadlineDao} deadline queries against the real Shark entity mappings on an in-memory H2
 * database.
 * <p>
 * The deadline checker first finds the processes with due deadlines, then loads each process's deadlines.
 * The first query skips deadlines that already fired when they may only be raised once, because
 * CustomWfActivityImpl.checkDeadlines does nothing with them. The second query filters on the deadline's
 * own (indexed) Process column instead of the activity's ProcessId, and must return the same deadlines as
 * the activity-based query it replaces.
 */
public class DeadlineDaoQueryTest {

    private static final long BOUNDARY = 3000L;

    private static final String LEGACY_DEADLINES_CONDITION = "where e.activity.processId = ?1 and e.activity.state.name like ?2";

    private static final List<String> STATEMENTS = new ArrayList<String>();

    private static SessionFactory sessionFactory;

    private static final String[] PROCESS_IDS = {"procA", "procB", "procC", "procD", "procE", "procF", "missing"};

    @BeforeAll
    public static void setUpClass() {
        Configuration cfg = new Configuration();
        cfg.setProperty("hibernate.dialect", "org.hibernate.dialect.H2Dialect");
        cfg.setProperty("hibernate.connection.driver_class", "org.h2.Driver");
        cfg.setProperty("hibernate.connection.url", "jdbc:h2:mem:deadline_dao_query_test;MODE=MySQL;NON_KEYWORDS=VALUE;DB_CLOSE_DELAY=-1");
        cfg.setProperty("hibernate.connection.username", "sa");
        cfg.setProperty("hibernate.connection.password", "");
        cfg.setProperty("hibernate.hbm2ddl.auto", "create-drop");
        cfg.setProperty("hibernate.current_session_context_class", "thread");
        cfg.setProperty("hibernate.show_sql", "false");
        cfg.setStatementInspector(new StatementInspector() {
            @Override
            public String inspect(String sql) {
                synchronized (STATEMENTS) {
                    STATEMENTS.add(sql);
                }
                return sql;
            }
        });
        // Only the entities the queries reach. SharkActivity.hbm.xml maps the same SHKActivities table under
        // another entity name and would clash with hbm2ddl.
        cfg.addResource("org/joget/workflow/shark/model/SharkActivityState.hbm.xml");
        cfg.addResource("org/joget/workflow/shark/migrate/model/MigrateProcess.hbm.xml");
        cfg.addResource("org/joget/workflow/shark/model/ActivityPersistenceObject.hbm.xml");
        cfg.addResource("org/joget/workflow/shark/model/DeadlinePersistenceObject.hbm.xml");
        sessionFactory = cfg.buildSessionFactory();

        seedData();
    }

    @AfterAll
    public static void tearDownClass() {
        if (sessionFactory != null) {
            sessionFactory.close();
        }
    }

    /**
     * Deadline rows carry both the activity oid and the process oid, as Shark writes them. The associations
     * are mapped insert="false", so the rows are written with native SQL.
     */
    private static void seedData() {
        Session session = sessionFactory.getCurrentSession();
        Transaction tx = session.beginTransaction();
        try {
            insertState(session, 1L, "open.running");
            insertState(session, 2L, "closed.completed");

            insertProcess(session, 1001L, "procA");
            insertProcess(session, 1002L, "procB");
            insertProcess(session, 1003L, "procC");
            insertProcess(session, 1004L, "procD");
            insertProcess(session, 1005L, "procE");
            insertProcess(session, 1006L, "procF");

            insertActivity(session, 10L, "procA", 1L);
            insertActivity(session, 11L, "procA", 1L);
            insertActivity(session, 12L, "procA", 2L);
            insertActivity(session, 13L, "procB", 1L);
            insertActivity(session, 14L, "procC", 2L);
            insertActivity(session, 15L, "procD", 1L);
            insertActivity(session, 16L, "procE", 1L);
            insertActivity(session, 17L, "procF", 1L);

            // procA: due deadlines on two open activities, one on a closed activity, one not yet due
            insertDeadline(session, 100L, 1000L, false, 10L, 1001L);
            insertDeadline(session, 101L, 500L, true, 11L, 1001L);
            insertDeadline(session, 102L, 200L, false, 12L, 1001L);
            insertDeadline(session, 103L, 9000L, false, 11L, 1001L);
            // procB: due, not fired
            insertDeadline(session, 104L, 2000L, false, 13L, 1002L);
            // procC: due, but its activity is closed
            insertDeadline(session, 105L, 300L, false, 14L, 1003L);
            // procD: its only due deadline already fired, the other is not due yet
            insertDeadline(session, 106L, 1500L, true, 15L, 1004L);
            insertDeadline(session, 107L, 5000L, false, 15L, 1004L);
            // procE: every due deadline already fired
            insertDeadline(session, 108L, 100L, true, 16L, 1005L);
            insertDeadline(session, 109L, 2500L, true, 16L, 1005L);
            // procF: no deadline due
            insertDeadline(session, 110L, 7000L, false, 17L, 1006L);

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

    private static void insertProcess(Session session, long oid, String processId) {
        session.createNativeQuery("insert into SHKProcesses (Id, oid) values (:id, :oid)")
                .setParameter("id", processId)
                .setParameter("oid", oid)
                .executeUpdate();
    }

    private static void insertActivity(Session session, long oid, String processId, long stateOid) {
        // Every column mapped to a primitive is set, since the deadline query loads the activity entity.
        session.createNativeQuery("insert into SHKActivities (oid, Id, ProcessId, State, IsPerformerAsynchronous, Priority, Activated, Accepted, LastStateTime, LimitTime)"
                + " values (:oid, :id, :processId, :state, :async, 3, 0, 0, 0, 0)")
                .setParameter("oid", oid)
                .setParameter("id", "act" + oid)
                .setParameter("async", false)
                .setParameter("processId", processId)
                .setParameter("state", stateOid)
                .executeUpdate();
    }

    private static void insertDeadline(Session session, long oid, long timeLimit, boolean executed, long activityOid, long processOid) {
        session.createNativeQuery("insert into SHKDeadlines (oid, CNT, TimeLimit, IsSynchronous, IsExecuted, Activity, Process)"
                + " values (:oid, :oid, :timeLimit, :synchronous, :executed, :activity, :process)")
                .setParameter("oid", oid)
                .setParameter("timeLimit", timeLimit)
                .setParameter("synchronous", false)
                .setParameter("executed", executed)
                .setParameter("activity", activityOid)
                .setParameter("process", processOid)
                .executeUpdate();
    }

    private static DeadlineDao dao(final boolean raiseAsyncDeadlineOnlyOnce, final boolean allowQueryCache) {
        DeadlineDao dao = new DeadlineDao() {
            @Override
            protected boolean isRaiseAsyncDeadlineOnlyOnce() {
                return raiseAsyncDeadlineOnlyOnce;
            }

            @Override
            protected void setCacheable(Query query, String regionName) {
                if (!allowQueryCache) {
                    throw new AssertionError("the due-process query must not be query-cached");
                }
            }
        };
        dao.setSessionFactory(sessionFactory);
        return dao;
    }

    @Test
    public void skipsProcessesWhoseDueDeadlinesAllFiredWhenRaisedOnlyOnce() {
        Assertions.assertEquals(set("procA", "procB"), processIds(dao(true, false), BOUNDARY));
    }

    @Test
    public void keepsProcessesWithFiredDeadlinesWhenRaisedEveryCheck() {
        Assertions.assertEquals(set("procA", "procB", "procD", "procE"), processIds(dao(false, false), BOUNDARY));
    }

    @Test
    public void appliesBoundaryAndFiredFilterTogether() {
        // Only procA's fired deadline 101 (500) and procE's fired 108 (100) are due by 600.
        Assertions.assertEquals(set(), processIds(dao(true, false), 600L));
        Assertions.assertEquals(set("procA", "procE"), processIds(dao(false, false), 600L));
    }

    @Test
    public void withoutBoundaryReturnsEveryOpenProcessWithAnUnfiredDeadline() {
        Assertions.assertEquals(set("procA", "procB", "procD", "procF"), processIds(dao(true, false), null));
        Assertions.assertEquals(set("procA", "procB", "procD", "procE", "procF"), processIds(dao(false, false), null));
    }

    /**
     * The real setting reader: true is both the setting's default and the value when Shark is not configured.
     */
    @Test
    public void realSettingReaderDefaultsToSkippingFiredDeadlines() {
        DeadlineDao dao = new DeadlineDao();
        Assertions.assertTrue(dao.isRaiseAsyncDeadlineOnlyOnce());
    }

    @Test
    public void processDeadlinesMatchTheActivityBasedQuery() {
        DeadlineDao dao = dao(true, true);
        for (String processId : PROCESS_IDS) {
            for (Long boundary : new Long[]{null, BOUNDARY, 600L}) {
                Assertions.assertEquals(legacyDeadlines(processId, boundary), describe(deadlines(dao, processId, boundary)),
                        processId + " boundary " + boundary);
            }
        }
    }

    @Test
    public void processDeadlinesAreGroupedByOpenActivity() {
        Map<String, TreeSet<Long>> result = describe(deadlines(dao(true, true), "procA", null));
        Map<String, TreeSet<Long>> expected = new TreeMap<String, TreeSet<Long>>();
        expected.put("10", oids(100L));
        expected.put("11", oids(101L, 103L));
        Assertions.assertEquals(expected, result);
        Assertions.assertTrue(describe(deadlines(dao(true, true), "procC", null)).isEmpty());
        Assertions.assertTrue(describe(deadlines(dao(true, true), "missing", null)).isEmpty());
    }

    @Test
    public void processDeadlinesFilterOnTheDeadlineProcessColumn() {
        synchronized (STATEMENTS) {
            STATEMENTS.clear();
        }
        deadlines(dao(true, true), "procA", BOUNDARY);
        // The deadlines query comes first; the activities it references are then loaded by primary key.
        String sql;
        synchronized (STATEMENTS) {
            sql = STATEMENTS.get(0).toLowerCase();
        }
        // SHKActivities.ProcessId has no index; the lookup must go through SHKDeadlines.Process.
        Assertions.assertTrue(sql.contains(" from shkdeadlines "), sql);
        String where = sql.substring(sql.indexOf(" where "));
        Assertions.assertFalse(where.contains("processid"), sql);
        Assertions.assertTrue(where.contains("shkprocesses"), sql);
        Assertions.assertTrue(where.matches("(?s) where \\w+\\.process\\s*=\\s*\\(select.*"), sql);
    }

    private static Collection<String> processIds(DeadlineDao dao, Long boundary) {
        Session session = sessionFactory.getCurrentSession();
        Transaction tx = session.beginTransaction();
        try {
            Collection<String> ids = new TreeSet<String>(dao.getProcessIdsWithDeadlines(boundary));
            tx.commit();
            return ids;
        } catch (RuntimeException e) {
            tx.rollback();
            throw e;
        }
    }

    private static Map<CustomActivityPersistenceObject, Collection<CustomDeadlinePersistenceObject>> deadlines(DeadlineDao dao, String processId, Long boundary) {
        Session session = sessionFactory.getCurrentSession();
        Transaction tx = session.beginTransaction();
        try {
            Map<CustomActivityPersistenceObject, Collection<CustomDeadlinePersistenceObject>> result = dao.getDeadlines(processId, boundary);
            tx.commit();
            return result;
        } catch (RuntimeException e) {
            tx.rollback();
            throw e;
        }
    }

    /** The activity-based form of the lookup, which getDeadlines must match. */
    private static Map<String, TreeSet<Long>> legacyDeadlines(String processId, Long boundary) {
        Session session = sessionFactory.getCurrentSession();
        Transaction tx = session.beginTransaction();
        try {
            String hql = "SELECT e FROM " + DeadlineDao.ENTITY_NAME + " e " + LEGACY_DEADLINES_CONDITION;
            if (boundary != null) {
                hql += " and e.timeLimit <= ?3";
            }
            Query<CustomDeadlinePersistenceObject> q = session.createQuery(hql, CustomDeadlinePersistenceObject.class);
            q.setParameter(1, processId);
            q.setParameter(2, "open.%");
            if (boundary != null) {
                q.setParameter(3, boundary);
            }
            Map<String, TreeSet<Long>> result = new TreeMap<String, TreeSet<Long>>();
            for (CustomDeadlinePersistenceObject d : q.list()) {
                add(result, d);
            }
            tx.commit();
            return result;
        } catch (RuntimeException e) {
            tx.rollback();
            throw e;
        }
    }

    private static Map<String, TreeSet<Long>> describe(Map<CustomActivityPersistenceObject, Collection<CustomDeadlinePersistenceObject>> deadlines) {
        Map<String, TreeSet<Long>> result = new TreeMap<String, TreeSet<Long>>();
        for (Map.Entry<CustomActivityPersistenceObject, Collection<CustomDeadlinePersistenceObject>> entry : deadlines.entrySet()) {
            for (CustomDeadlinePersistenceObject d : entry.getValue()) {
                Assertions.assertSame(entry.getKey(), d.getActivity());
                add(result, d);
            }
        }
        return result;
    }

    private static void add(Map<String, TreeSet<Long>> result, CustomDeadlinePersistenceObject d) {
        String key = Long.toString(d.getActivity().getOid());
        TreeSet<Long> oids = result.get(key);
        if (oids == null) {
            oids = new TreeSet<Long>();
            result.put(key, oids);
        }
        oids.add(d.getOid());
    }

    private static TreeSet<String> set(String... values) {
        TreeSet<String> set = new TreeSet<String>();
        for (String value : values) {
            set.add(value);
        }
        return set;
    }

    private static TreeSet<Long> oids(Long... values) {
        TreeSet<Long> set = new TreeSet<Long>();
        for (Long value : values) {
            set.add(value);
        }
        return set;
    }
}
