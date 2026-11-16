package org.joget.workflow.shark;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.joget.commons.util.HostManager;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.util.WorkflowRecoveryUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Covers the stuck activity recovery tick that the deadline checker carries, without starting the
 * checker thread or touching a datasource.
 */
public class TestDeadlineCheckerRecoveryTick {

    private final AtomicInteger scans = new AtomicInteger();

    /**
     * DeadlineChecker captures the ambient profile in its constructor. Setting one here means it never
     * falls back to the datasource cache, which another test class in the same JVM may have closed.
     */
    @BeforeEach
    public void setUp() {
        HostManager.setCurrentProfile("recovery-tick-test");
    }

    @AfterEach
    public void tearDown() {
        System.clearProperty(WorkflowRecoveryUtil.RECOVERY_INTERVAL_SYSTEM_PROPERTY);
        System.clearProperty(WorkflowRecoveryUtil.RECOVERY_ENABLED_SYSTEM_PROPERTY);
        System.clearProperty(WorkflowRecoveryUtil.STALE_TIMEOUT_SYSTEM_PROPERTY);
        HostManager.setCurrentProfile(null);
    }

    /**
     * The deadline checker wakes far more often than recovery should scan, so most ticks must do nothing.
     * A scan on every tick would put the cross-node lock under constant contention for no benefit.
     */
    @Test
    public void testNoScanBeforeTheRecoveryIntervalHasElapsed() {
        RecordingDeadlineChecker checker = new RecordingDeadlineChecker();

        // Several deadline ticks inside one recovery interval must not trigger several scans.
        checker.recoverStuckActivitiesIfDue();
        checker.recoverStuckActivitiesIfDue();
        checker.recoverStuckActivitiesIfDue();

        Assertions.assertEquals(0, scans.get());
    }

    /**
     * Exactly one scan per elapsed interval, however many ticks arrive in between - and the interval starts
     * again afterwards rather than leaving the scan permanently due.
     */
    @Test
    public void testScanRunsOncePerRecoveryIntervalRegardlessOfTickCount() {
        System.setProperty(WorkflowRecoveryUtil.RECOVERY_INTERVAL_SYSTEM_PROPERTY, "60");
        RecordingDeadlineChecker checker = new RecordingDeadlineChecker();

        checker.lastRecoveryNanos = System.nanoTime() - TimeUnit.SECONDS.toNanos(60);
        checker.recoverStuckActivitiesIfDue();
        Assertions.assertEquals(1, scans.get());

        // The next ticks are back inside the interval, so the scan must not repeat until it lapses.
        checker.recoverStuckActivitiesIfDue();
        checker.recoverStuckActivitiesIfDue();
        Assertions.assertEquals(1, scans.get());

        checker.lastRecoveryNanos = System.nanoTime() - TimeUnit.SECONDS.toNanos(60);
        checker.recoverStuckActivitiesIfDue();
        Assertions.assertEquals(2, scans.get());
    }

    /**
     * The deadline interval is an admin setting and a deadline run can overrun it, so the recovery
     * cadence must depend on elapsed time only - not on how often this checker happens to wake up.
     */
    @Test
    public void testRecoveryCadenceDoesNotDependOnDeadlineInterval() {
        System.setProperty(WorkflowRecoveryUtil.RECOVERY_INTERVAL_SYSTEM_PROPERTY, "60");
        RecordingDeadlineChecker fastChecker = new RecordingDeadlineChecker(10000);
        RecordingDeadlineChecker slowChecker = new RecordingDeadlineChecker(300000);

        long dueSince = System.nanoTime() - TimeUnit.SECONDS.toNanos(60);
        fastChecker.lastRecoveryNanos = dueSince;
        slowChecker.lastRecoveryNanos = dueSince;
        for (int i = 0; i < 5; i++) {
            fastChecker.recoverStuckActivitiesIfDue();
            slowChecker.recoverStuckActivitiesIfDue();
        }

        Assertions.assertEquals(2, scans.get(), "one elapsed recovery interval must mean exactly one scan per checker");
    }

    /**
     * A zero interval means startup-only recovery, so no periodic scan may run even when one is overdue.
     * This is the documented way to keep recovery to the startup scans only.
     */
    @Test
    public void testNoScanWhenPeriodicRecoveryIsSwitchedOff() {
        System.setProperty(WorkflowRecoveryUtil.RECOVERY_INTERVAL_SYSTEM_PROPERTY, "0");
        RecordingDeadlineChecker checker = new RecordingDeadlineChecker();

        checker.lastRecoveryNanos = System.nanoTime() - TimeUnit.DAYS.toNanos(1);
        checker.recoverStuckActivitiesIfDue();

        Assertions.assertEquals(0, scans.get());
    }

    /**
     * The master switch wins over the interval: with recovery disabled, an overdue scan must still not run.
     * Checked here as well as in the manager because this is the caller an operator's setting reaches first.
     */
    @Test
    public void testNoScanWhenRecoveryIsDisabled() {
        System.setProperty(WorkflowRecoveryUtil.RECOVERY_ENABLED_SYSTEM_PROPERTY, "false");
        RecordingDeadlineChecker checker = new RecordingDeadlineChecker();

        checker.lastRecoveryNanos = System.nanoTime() - TimeUnit.DAYS.toNanos(1);
        checker.recoverStuckActivitiesIfDue();

        Assertions.assertEquals(0, scans.get());
    }

    /**
     * The tick switches to the checker's own profile to scan, and must put the caller's profile back
     * afterwards. Otherwise each scan leaves one more entry on this long-lived thread's profile stack,
     * and a later unpaired reset on it restores a stale profile.
     */
    @Test
    public void testRecoveryTickRestoresTheCallersProfile() {
        System.setProperty(WorkflowRecoveryUtil.RECOVERY_INTERVAL_SYSTEM_PROPERTY, "60");
        RecordingDeadlineChecker checker = new RecordingDeadlineChecker(); // captures "recovery-tick-test"

        HostManager.setCurrentProfile("caller-profile");
        checker.lastRecoveryNanos = System.nanoTime() - TimeUnit.SECONDS.toNanos(60);
        checker.recoverStuckActivitiesIfDue();

        Assertions.assertEquals(1, scans.get());
        Assertions.assertEquals("caller-profile",
                HostManager.getCurrentProfile(), "the recovery tick must put the caller's profile back");
    }

    /** The profile is restored even when the scan itself throws. */
    @Test
    public void testRecoveryTickRestoresTheCallersProfileWhenTheScanFails() {
        System.setProperty(WorkflowRecoveryUtil.RECOVERY_INTERVAL_SYSTEM_PROPERTY, "60");
        RecordingDeadlineChecker checker = new RecordingDeadlineChecker();
        checker.failScan = true;

        HostManager.setCurrentProfile("caller-profile");
        checker.lastRecoveryNanos = System.nanoTime() - TimeUnit.SECONDS.toNanos(60);
        checker.recoverStuckActivitiesIfDue();

        Assertions.assertEquals(1, scans.get());
        Assertions.assertEquals("caller-profile", HostManager.getCurrentProfile());
    }

    private class RecordingDeadlineChecker extends DeadlineChecker {

        boolean failScan = false;

        RecordingDeadlineChecker() {
            this(10000);
        }

        RecordingDeadlineChecker(long delay) {
            super(null, delay, 10, 10, false);
        }

        @Override
        protected WorkflowManager getWorkflowManager() {
            return (WorkflowManager) Proxy.newProxyInstance(WorkflowManager.class.getClassLoader(),
                    new Class[]{WorkflowManager.class}, new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    if ("internalRecoverStuckToolActivities".equals(method.getName())) {
                        scans.incrementAndGet();
                        Assertions.assertEquals("recovery-tick-test",
                                HostManager.getCurrentProfile(), "the scan must run under the checker's own profile");
                        if (failScan) {
                            throw new IllegalStateException("scan failed");
                        }
                    }
                    return null;
                }
            });
        }
    }
}
