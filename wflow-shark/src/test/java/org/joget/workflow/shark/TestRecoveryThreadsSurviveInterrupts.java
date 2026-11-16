package org.joget.workflow.shark;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.joget.commons.util.HostManager;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;
import org.joget.workflow.model.service.WorkflowManagerImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;

/**
 * The deadline checker and the recovery lease heartbeat are live threads that any code in the JVM can
 * interrupt. Neither is stopped that way, so an interrupt must not postpone their next run: repeated
 * often enough it would otherwise end deadline checking and periodic recovery, or let the lease of a
 * running scan expire.
 */
public class TestRecoveryThreadsSurviveInterrupts {

    @BeforeEach
    public void setUp() {
        HostManager.setCurrentProfile("interrupt-survival-test");
    }

    @AfterEach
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
            Assertions.assertTrue(runs.get() >= 2,
                    "the check must run although every wait was interrupted, but it ran " + runs.get() + " times");
            long waited = TimeUnit.NANOSECONDS.toMillis(firstRunNanos[0] - started);
            Assertions.assertTrue(waited >= 1000,
                    "an interrupt must not make the check run early either, but it ran after " + waited + " ms");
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
            Assertions.assertTrue(heartbeat.isAlive(), "an interrupt that is not a stop must not end the lease heartbeat");
            Assertions.assertTrue(heartbeats.get() >= 1, "the lease must be refreshed on time although every wait was interrupted");
        } finally {
            running.set(false);
            heartbeat.interrupt();
        }
        heartbeat.join(5000);

        Assertions.assertFalse(heartbeat.isAlive(), "clearing running and interrupting must still stop it");
    }

    private static class ExposedManager extends WorkflowManagerImpl {
        Thread startHeartbeat(String lockKey, String ownerId, long staleTimeout, AtomicBoolean running) {
            return startRecoveryLockHeartbeatThread(lockKey, ownerId, staleTimeout, running);
        }
    }
}
