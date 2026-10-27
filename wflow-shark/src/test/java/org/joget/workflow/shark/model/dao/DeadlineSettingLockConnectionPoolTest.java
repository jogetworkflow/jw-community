package org.joget.workflow.shark.model.dao;

import bitronix.tm.TransactionManagerServices;
import java.util.Collection;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.tomcat.jdbc.pool.DataSource;
import org.hibernate.Session;
import org.joget.commons.spring.model.Setting;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.SetupDao;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit4.SpringJUnit4ClassRunner;

@RunWith(SpringJUnit4ClassRunner.class)
@ContextConfiguration(locations = {"classpath:testDeadlineSettingLockApplicationContext.xml"})
public class DeadlineSettingLockConnectionPoolTest {

    private static final String TEST_PROFILE = "deadline-lock-test";
    private static final String MARKER_PROPERTY = "deadlinecheker_pool_test";

    @Autowired
    private DeadlineDao deadlineDao;

    @Autowired
    private SetupDao setupDao;

    @Autowired
    private DataSource setupDataSource;

    @AfterClass
    public static void shutdownBitronixTransactionManager() {
        if (TransactionManagerServices.isTransactionManagerRunning()) {
            TransactionManagerServices.getTransactionManager().shutdown();
        }
    }

    @Before
    public void setUp() throws Exception {
        HostManager.setCurrentProfile(TEST_PROFILE);
        cleanupMarkerRows();
        warmDeadlineLockRowCache();
        assertActiveConnectionsReturnToZero();
    }

    @After
    public void tearDown() throws Exception {
        HostManager.setCurrentProfile(TEST_PROFILE);
        cleanupMarkerRows();
        assertActiveConnectionsReturnToZero();
        HostManager.setCurrentProfile(null);
    }

    @Test
    public void deadlineMarkerClaimReleaseUsesOnlyLockSessionConnectionUnderContention() throws Exception {
        final CountDownLatch firstThreadInsideLock = new CountDownLatch(1);
        final CountDownLatch secondThreadStarted = new CountDownLatch(1);
        final AtomicInteger callbacksInsideLock = new AtomicInteger(0);
        final AtomicInteger maxActiveConnections = new AtomicInteger(0);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        try {
            Future<?> first = executor.submit(new Runnable() {
                public void run() {
                    HostManager.setCurrentProfile(TEST_PROFILE);
                    deadlineDao.executeWithDeadlineCheckerLock(new SetupDao.SettingLockCallback() {
                        public void execute() throws Exception {
                            enterCallback(callbacksInsideLock);
                            try {
                                firstThreadInsideLock.countDown();
                                Assert.assertTrue("second lock contender did not start",
                                        secondThreadStarted.await(5, TimeUnit.SECONDS));
                                awaitActiveConnections(2, maxActiveConnections);

                                claimAndReleaseMarker("first-process", maxActiveConnections);
                            } finally {
                                callbacksInsideLock.decrementAndGet();
                            }
                        }
                    });
                }
            });

            Assert.assertTrue("first thread did not enter the lock callback",
                    firstThreadInsideLock.await(5, TimeUnit.SECONDS));

            Future<?> second = executor.submit(new Runnable() {
                public void run() {
                    HostManager.setCurrentProfile(TEST_PROFILE);
                    secondThreadStarted.countDown();
                    deadlineDao.executeWithDeadlineCheckerLock(new SetupDao.SettingLockCallback() {
                        public void execute() throws Exception {
                            enterCallback(callbacksInsideLock);
                            try {
                                claimAndReleaseMarker("second-process", maxActiveConnections);
                            } finally {
                                callbacksInsideLock.decrementAndGet();
                            }
                        }
                    });
                }
            });

            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);

            Assert.assertEquals("the contention check should use both pooled connections", 2, maxActiveConnections.get());
            assertActiveConnectionsReturnToZero();
        } finally {
            executor.shutdownNow();
        }
    }

    private void claimAndReleaseMarker(String processId, AtomicInteger maxActiveConnections) {
        assertLockSessionStillOpen();
        assertActiveConnectionLimit(maxActiveConnections);

        Collection<Setting> existing = setupDao.find("WHERE property = ?", new String[]{MARKER_PROPERTY}, null, null, null, null);
        Setting marker = existing.isEmpty() ? new Setting() : existing.iterator().next();
        marker.setProperty(MARKER_PROPERTY);
        marker.setValue(processId + ";" + processId + "|" + System.currentTimeMillis());
        setupDao.saveOrUpdate(marker);

        assertLockSessionStillOpen();
        assertActiveConnectionLimit(maxActiveConnections);

        Collection<Setting> claimed = setupDao.find("WHERE property = ?", new String[]{MARKER_PROPERTY}, null, null, null, null);
        Assert.assertEquals("claim marker should be visible inside the manual lock transaction", 1, claimed.size());
        setupDao.delete(claimed.iterator().next());

        assertLockSessionStillOpen();
        assertActiveConnectionLimit(maxActiveConnections);
    }

    private void enterCallback(AtomicInteger callbacksInsideLock) {
        int inside = callbacksInsideLock.incrementAndGet();
        Assert.assertEquals("deadline lock callback should be serialized by the row lock", 1, inside);
    }

    private void assertLockSessionStillOpen() {
        Session session = setupDao.findSession();
        Assert.assertTrue("manual lock session should remain open across proxied DAO calls", session.isOpen());
        Assert.assertTrue("manual lock transaction should remain active across proxied DAO calls",
                session.getTransaction().isActive());
    }

    private void assertActiveConnectionLimit(AtomicInteger maxActiveConnections) {
        int active = setupDataSource.getNumActive();
        updateMax(maxActiveConnections, active);
        Assert.assertTrue("setup pool should not exceed the lock holder plus one blocked contender, active=" + active,
                active <= 2);
    }

    private void awaitActiveConnections(int expected, AtomicInteger maxActiveConnections) throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        int active = setupDataSource.getNumActive();
        while (System.currentTimeMillis() < deadline) {
            active = setupDataSource.getNumActive();
            updateMax(maxActiveConnections, active);
            if (active == expected) {
                return;
            }
            Thread.sleep(10);
        }
        Assert.fail("timed out waiting for " + expected + " active setup connections; active=" + active);
    }

    private void assertActiveConnectionsReturnToZero() throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        int active = setupDataSource.getNumActive();
        while (System.currentTimeMillis() < deadline) {
            active = setupDataSource.getNumActive();
            if (active == 0) {
                return;
            }
            Thread.sleep(10);
        }
        Assert.fail("setup pool leaked active connections; active=" + active);
    }

    private void cleanupMarkerRows() {
        Collection<Setting> settings = setupDao.find("WHERE property like ?", new String[]{MARKER_PROPERTY + "%"}, null, null, null, null);
        for (Setting setting : settings) {
            setupDao.delete(setting);
        }
    }

    private void warmDeadlineLockRowCache() {
        deadlineDao.executeWithDeadlineCheckerLock(new SetupDao.SettingLockCallback() {
            public void execute() {
            }
        });
    }

    private void updateMax(AtomicInteger maxActiveConnections, int active) {
        int previous;
        do {
            previous = maxActiveConnections.get();
            if (active <= previous) {
                return;
            }
        } while (!maxActiveConnections.compareAndSet(previous, active));
    }
}
