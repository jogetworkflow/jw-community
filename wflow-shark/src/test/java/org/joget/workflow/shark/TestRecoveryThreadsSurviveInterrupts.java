package org.joget.workflow.shark;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.joget.commons.util.HostManager;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;
import org.joget.workflow.model.service.WorkflowManagerImpl;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;

/**
 * The deadline checker and the recovery lease heartbeat are live threads that any code in the JVM can
 * interrupt. Neither is stopped that way, so an interrupt must not postpone their next run: repeated
 * often enough it would otherwise end deadline checking and periodic recovery, or let the lease of a
 * running scan expire.
 */
public class TestRecoveryThreadsSurviveInterrupts {

    @Before
    public void setUp() {
        HostManager.setCurrentProfile("interrupt-survival-test");
    }

    @After
    public void tearDown() {
        HostManager.setCurrentProfile(null);
    }

    @Test
    public void testDeadlineCheckerStillRunsWhileInterruptedMoreOftenThanItsDelay() throws Exception {
        final AtomicInteger runs = new AtomicInteger();
        final long[] firstRunNanos = new long[1];
        DeadlineChecker checker = new DeadlineChecker(null, 1000, 10, 10, false) {
            @Override
            protected void runMe() {
                if (runs.getAndIncrement() == 0) {
                    firstRunNanos[0] = System.nanoTime();
                }
            }

            @Override
            protected void recoverStuckActivitiesIfDue() {
            }
        };

        long started = System.nanoTime();
        checker.startChecker();
        try {
            for (int i = 0; i < 30; i++) {
                Thread.sleep(100);
                checker.interrupt();
            }
            Assert.assertTrue("the check must run although every wait was interrupted, but it ran " + runs.get() + " times",
                    runs.get() >= 2);
            long waited = TimeUnit.NANOSECONDS.toMillis(firstRunNanos[0] - started);
            Assert.assertTrue("an interrupt must not make the check run early either, but it ran after " + waited + " ms",
                    waited >= 1000);
        } finally {
            checker.stopChecker();
            checker.setDelay(TimeUnit.DAYS.toMillis(1));
        }
    }

    /** The lease heartbeat's shortest interval is ten seconds, used here, which sets how long this takes. */
    @Test
    public void testRecoveryLeaseHeartbeatSurvivesInterruptsUntilItIsStopped() throws Exception {
        final AtomicInteger heartbeats = new AtomicInteger();
        WorkflowAssignmentDao dao = mock(WorkflowAssignmentDao.class);
        org.mockito.Mockito.when(dao.heartbeatRecoveryLock(anyString(), anyString())).thenAnswer(invocation -> {
            heartbeats.incrementAndGet();
            return true;
        });
        ExposedManager manager = new ExposedManager();
        manager.setWorkflowAssignmentDao(dao);
        AtomicBoolean running = new AtomicBoolean(true);

        Thread heartbeat = manager.startHeartbeat("interrupt-survival-lock", "interrupt-survival-owner", 1000, running);
        try {
            for (int i = 0; i < 26; i++) {
                Thread.sleep(500);
                heartbeat.interrupt();
            }
            Assert.assertTrue("an interrupt that is not a stop must not end the lease heartbeat", heartbeat.isAlive());
            Assert.assertTrue("the lease must be refreshed on time although every wait was interrupted", heartbeats.get() >= 1);
        } finally {
            running.set(false);
            heartbeat.interrupt();
        }
        heartbeat.join(5000);

        Assert.assertFalse("clearing running and interrupting must still stop it", heartbeat.isAlive());
    }

    private static class ExposedManager extends WorkflowManagerImpl {
        Thread startHeartbeat(String lockKey, String ownerId, long staleTimeout, AtomicBoolean running) {
            return startRecoveryLockHeartbeatThread(lockKey, ownerId, staleTimeout, running);
        }
    }
}
