package org.joget.workflow.shark;

import bitronix.tm.TransactionManagerServices;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.hibernate.CacheMode;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.ServerUtil;
import org.joget.commons.util.SetupDao;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.shark.model.dao.DeadlineDao;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

/**
 * Runs the real {@link DeadlineChecker} claim, execute and release loop against shared H2 marker and
 * deadline rows. Deadline execution is stubbed: it records the call and marks the deadlines executed, as
 * Shark does.
 */
@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testDeadlineCheckerApplicationContext.xml"})
public class DeadlineCheckerClaimTest {

    private static final String PROFILE = "deadline-checker-test";
    private static final int PROCESSES = 30;
    private static final int BATCH_SIZE = 3;
    private static final int FAILURES_TO_IGNORE = 10;

    @Autowired
    private DeadlineDao deadlineDao;

    @Autowired
    private SessionFactory setupSessionFactory;

    @Autowired
    private SetupDao setupDao;

    @AfterAll
    public static void shutdownTransactionManager() {
        if (TransactionManagerServices.isTransactionManagerRunning()) {
            TransactionManagerServices.getTransactionManager().shutdown();
        }
    }

    @BeforeEach
    public void seed() {
        HostManager.setCurrentProfile(PROFILE);
        exec("delete from SHKDeadlines");
        exec("delete from SHKActivities");
        exec("delete from SHKActivityStates");
        exec("delete from wf_setup where property like '" + DeadlineChecker.DEADLINE_PREFIX + "%'");
        exec("insert into SHKActivityStates (oid, Name) values (1, 'open.running')");
        for (int i = 0; i < PROCESSES; i++) {
            exec("insert into SHKActivities (oid, ProcessId, State) values (" + (100 + i) + ", '" + pid(i) + "', 1)");
            exec("insert into SHKDeadlines (oid, TimeLimit, IsExecuted, Activity) values (" + (1000 + i) + ", " + (10 + i) + ", false, " + (100 + i) + ")");
        }
    }

    @Test
    public void concurrentCheckersExecuteEachDueProcessOnce() throws Exception {
        for (int iteration = 0; iteration < 3; iteration++) {
            if (iteration > 0) {
                seed();
            }

            final Map<String, AtomicInteger> executions = new ConcurrentHashMap<String, AtomicInteger>();
            final WorkflowManager workflowManager = workflowManager(new Executor() {
                public boolean execute(String[] pids) throws Exception {
                    for (String pid : pids) {
                        // widen the window between claim and execution
                        Thread.sleep(2);
                        AtomicInteger count = executions.get(pid);
                        if (count == null) {
                            executions.putIfAbsent(pid, new AtomicInteger());
                            count = executions.get(pid);
                        }
                        count.incrementAndGet();
                        markExecuted(pid);
                    }
                    return true;
                }
            });

            final CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(16);
            List<Future<?>> futures = new ArrayList<Future<?>>();
            for (int t = 0; t < 16; t++) {
                futures.add(pool.submit(new Runnable() {
                    public void run() {
                        HostManager.setCurrentProfile(PROFILE);
                        try {
                            start.await();
                            newChecker().checkDeadlines(workflowManager, deadlineDao, System.currentTimeMillis());
                        } catch (InterruptedException e) {
                            throw new RuntimeException(e);
                        }
                    }
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(120, TimeUnit.SECONDS);
            }
            pool.shutdownNow();

            for (Map.Entry<String, AtomicInteger> execution : executions.entrySet()) {
                Assertions.assertEquals(1, execution.getValue().get(), "deadline of " + execution.getKey() + " executed more than once");
            }
            Assertions.assertEquals(PROCESSES, executions.size(), "every due process executed");
            Assertions.assertNull(ownMarkerValue(), "claims released");
        }
    }

    @Test
    public void failingProcessesDoNotBlockOtherDeadlines() {
        assertFailingProcessesDoNotBlockOtherDeadlines(false);
    }

    @Test
    public void failingProcessesThatThrowDoNotBlockOtherDeadlines() {
        // e.g. the transaction advice around internalCheckDeadlines failing to commit a rollback-only transaction
        assertFailingProcessesDoNotBlockOtherDeadlines(true);
    }

    private void assertFailingProcessesDoNotBlockOtherDeadlines(final boolean throwOnFailure) {
        final Set<String> executed = ConcurrentHashMap.newKeySet();
        WorkflowManager workflowManager = workflowManager(new Executor() {
            public boolean execute(String[] pids) {
                // like Shark: stop at the first failing process, the rest of the batch is not checked
                for (String pid : pids) {
                    if (isFailing(pid)) {
                        if (throwOnFailure) {
                            throw new IllegalStateException("simulated deadline failure");
                        }
                        return false;
                    }
                    executed.add(pid);
                    markExecuted(pid);
                }
                return true;
            }
        });

        int[] result = newChecker().checkDeadlines(workflowManager, deadlineDao, System.currentTimeMillis());

        // 12 failing processes, more than FAILURES_TO_IGNORE, each sharing its batch with healthy ones
        Assertions.assertEquals(PROCESSES - 12, executed.size(), "every healthy deadline executed in the same run");
        for (String pid : executed) {
            Assertions.assertFalse(isFailing(pid));
        }
        Assertions.assertEquals(PROCESSES, result[0], "checked");
        Assertions.assertEquals(12, result[1], "failed");
        Assertions.assertNull(ownMarkerValue(), "claims released");
    }

    private static boolean isFailing(String pid) {
        int i = Integer.parseInt(pid.substring(4));
        return i < 24 && i % 2 == 0;
    }

    @Test
    public void ownClaimLeftByEarlierRunIsReclaimedAtOnce() {
        long beforeStart = DeadlineChecker.CHECKER_START_TIME - 1;
        insertMarker("own", ownProperty(), pid(0) + ";" + pid(0) + "|" + beforeStart);

        DeadlineChecker.BatchClaim claim = newChecker().claimDeadlineBatch(deadlineDao, new DeadlineChecker.DeadlineCursor(), System.currentTimeMillis());

        Assertions.assertTrue(claim.processIds.contains(pid(0)), "leftover own claim no longer blocks the process");
        Assertions.assertFalse(ownMarkerValue().contains("|" + beforeStart), "leftover timestamp replaced");
    }

    @Test
    public void activeClaimsStillBlock() {
        long now = System.currentTimeMillis();
        // own claim made by this run, and a claim of another node made before this JVM started
        insertMarker("own", ownProperty(), pid(0) + ";" + pid(0) + "|" + now);
        insertMarker("other", DeadlineChecker.DEADLINE_PREFIX + "deadline-checker-other-node", pid(1) + ";" + pid(1) + "|" + (DeadlineChecker.CHECKER_START_TIME - 5 * 60 * 1000L));

        DeadlineChecker.BatchClaim claim = newChecker().claimDeadlineBatch(deadlineDao, new DeadlineChecker.DeadlineCursor(), System.currentTimeMillis());

        Assertions.assertFalse(claim.processIds.contains(pid(0)), "own claim of this run blocks");
        Assertions.assertFalse(claim.processIds.contains(pid(1)), "other node's claim blocks until the claim timeout");
        Assertions.assertTrue(claim.processIds.contains(pid(2)));
    }

    @Test
    public void failedReleaseIsRetriedOnNextRun() {
        final boolean[] failNextLock = new boolean[]{false};
        DeadlineDao failingReleaseDao = new DeadlineDao() {
            @Override
            public void executeWithDeadlineCheckerLock(SetupDao.SettingLockCallback callback) {
                if (failNextLock[0]) {
                    failNextLock[0] = false;
                    throw new IllegalStateException("simulated release failure");
                }
                deadlineDao.executeWithDeadlineCheckerLock(callback);
            }

            @Override
            public Collection<DeadlineProcess> getDeadlineProcessesWithDeadlines(Long timeLimitBoundary, Collection<String> excludedProcessIds, Integer rows, Long afterTimeLimit, String afterProcessId) {
                return deadlineDao.getDeadlineProcessesWithDeadlines(timeLimitBoundary, excludedProcessIds, rows, afterTimeLimit, afterProcessId);
            }
        };
        WorkflowManager workflowManager = workflowManager(new Executor() {
            public boolean execute(String[] pids) {
                for (String pid : pids) {
                    markExecuted(pid);
                }
                // the release that follows this batch fails
                failNextLock[0] = true;
                return true;
            }
        });

        DeadlineChecker checker = newChecker();
        checker.checkDeadlines(workflowManager, failingReleaseDao, System.currentTimeMillis());
        Assertions.assertTrue(ownMarkerValue().contains(pid(0)), "claims left after the failed release");

        checker.checkDeadlines(workflowManager(new Executor() {
            public boolean execute(String[] pids) {
                for (String pid : pids) {
                    markExecuted(pid);
                }
                return true;
            }
        }), failingReleaseDao, System.currentTimeMillis());
        String marker = ownMarkerValue();
        Assertions.assertTrue(marker == null || !marker.contains(pid(0)), "released on the next run: " + marker);
    }

    @Test
    public void retriedReleaseKeepsNewerClaim() {
        final boolean[] failNextLock = new boolean[]{false};
        DeadlineDao failingReleaseDao = new DeadlineDao() {
            @Override
            public void executeWithDeadlineCheckerLock(SetupDao.SettingLockCallback callback) {
                if (failNextLock[0]) {
                    failNextLock[0] = false;
                    throw new IllegalStateException("simulated release failure");
                }
                deadlineDao.executeWithDeadlineCheckerLock(callback);
            }

            @Override
            public Collection<DeadlineProcess> getDeadlineProcessesWithDeadlines(Long timeLimitBoundary, Collection<String> excludedProcessIds, Integer rows, Long afterTimeLimit, String afterProcessId) {
                return deadlineDao.getDeadlineProcessesWithDeadlines(timeLimitBoundary, excludedProcessIds, rows, afterTimeLimit, afterProcessId);
            }
        };

        DeadlineChecker checker = newChecker();
        checker.checkDeadlines(workflowManager(new Executor() {
            public boolean execute(String[] pids) {
                // not marked executed, so the process stays due; the release that follows fails
                failNextLock[0] = true;
                return true;
            }
        }), failingReleaseDao, System.currentTimeMillis());

        // the failed claim of proc000 is replaced by a newer claim, e.g. from another checker of this profile
        long newerClaim = System.currentTimeMillis() + 1000;
        exec("update wf_setup set value = '" + pid(0) + ";" + pid(0) + "|" + newerClaim + "' where property = '" + ownProperty() + "'");

        checker.checkDeadlines(workflowManager(new Executor() {
            public boolean execute(String[] pids) {
                for (String pid : pids) {
                    markExecuted(pid);
                }
                return true;
            }
        }), failingReleaseDao, System.currentTimeMillis());

        Assertions.assertEquals(pid(0) + ";" + pid(0) + "|" + newerClaim, ownMarkerValue(), "newer claim kept");
    }

    @Test
    public void markerReadsUnderLockBypassQueryCache() {
        final CacheMode[] cacheMode = new CacheMode[1];
        deadlineDao.executeWithDeadlineCheckerLock(new SetupDao.SettingLockCallback() {
            public void execute() {
                cacheMode[0] = setupDao.findSession().getCacheMode();
            }
        });
        Assertions.assertEquals(CacheMode.IGNORE, cacheMode[0]);
    }

    private DeadlineChecker newChecker() {
        // the checker takes its profile from the current thread, which every test and worker sets to PROFILE
        return new DeadlineChecker(new ArrayList(), 1000L, BATCH_SIZE, FAILURES_TO_IGNORE, false);
    }

    private static String pid(int i) {
        return "proc" + String.format("%03d", i);
    }

    private static String ownProperty() {
        return DeadlineChecker.DEADLINE_PREFIX + ServerUtil.getServerName();
    }

    private interface Executor {
        boolean execute(String[] pids) throws Exception;
    }

    private static WorkflowManager workflowManager(final Executor executor) {
        return (WorkflowManager) Proxy.newProxyInstance(WorkflowManager.class.getClassLoader(), new Class[]{WorkflowManager.class}, new InvocationHandler() {
            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                if ("internalCheckDeadlines".equals(method.getName()) && args != null && args.length == 1 && args[0] instanceof String[]) {
                    return executor.execute((String[]) args[0]);
                }
                throw new UnsupportedOperationException(method.getName());
            }
        });
    }

    private void insertMarker(String id, String property, String value) {
        exec("insert into wf_setup (id, property, value) values ('" + id + "', '" + property + "', '" + value + "')");
    }

    private String ownMarkerValue() {
        Session session = setupSessionFactory.openSession();
        try {
            List<?> values = session.createNativeQuery("select value from wf_setup where property = '" + ownProperty() + "'").list();
            return values.isEmpty() ? null : (String) values.get(0);
        } finally {
            session.close();
        }
    }

    private void markExecuted(String pid) {
        exec("update SHKDeadlines set IsExecuted = true where Activity in (select oid from SHKActivities where ProcessId = '" + pid + "')");
    }

    private void exec(String sql) {
        Session session = setupSessionFactory.openSession();
        try {
            session.beginTransaction();
            session.createNativeQuery(sql).executeUpdate();
            session.getTransaction().commit();
        } finally {
            session.close();
        }
    }
}
