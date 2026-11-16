package org.joget.workflow.shark;

import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.util.WorkflowRecoveryUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

public class SharkDeadlineThreadManagerTest {

    @AfterEach
    public void tearDown() {
        SharkDeadlineThreadManager.cancelFollowUpRecoveryScans();
        System.clearProperty(WorkflowRecoveryUtil.RECOVERY_ENABLED_SYSTEM_PROPERTY);
        HostManager.setCurrentProfile(null);
    }

    /**
     * Fresh install before /setup has no datasource profile. workflowManager is created eagerly
     * at startup, so init must not touch the workflow engine then: Shark would initialize without
     * a database and stay broken after the setup wizard rebuilds the application context.
     */
    @Test
    public void testInitSkipsWorkflowEngineWhenNoProfileConfigured() {
        WorkflowManager workflowManager = mock(WorkflowManager.class);
        RecordingManager manager = new RecordingManager();

        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class)) {
            host.when(HostManager::isVirtualHostEnabled).thenReturn(false);
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn(null);

            manager.init(workflowManager);
        }

        verifyNoInteractions(workflowManager);
        Assertions.assertTrue(manager.followUps.isEmpty());
    }

    @Test
    public void testInitStartsDeadlineCheckerWhenProfileConfigured() {
        WorkflowManager workflowManager = mock(WorkflowManager.class);
        RecordingManager manager = new RecordingManager();

        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class)) {
            host.when(HostManager::isVirtualHostEnabled).thenReturn(false);
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn("default");

            manager.init(workflowManager);
        }

        verify(workflowManager).internalRecoverStuckToolActivities();
        verify(workflowManager).internalUpdateDeadlineChecker();
    }

    /**
     * After a crash and a quick restart, the startup scan finds nothing it may recover yet, so each start
     * must schedule exactly one follow-up scan. The periodic tick calls the workflow manager directly and
     * never goes through init, so it schedules none.
     */
    @Test
    public void testInitSchedulesExactlyOneFollowUpScanPerProfile() {
        WorkflowManager workflowManager = mock(WorkflowManager.class);
        RecordingManager manager = new RecordingManager();

        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class)) {
            host.when(HostManager::isVirtualHostEnabled).thenReturn(false);
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn("default");

            manager.init(workflowManager);
        }

        Assertions.assertEquals(List.of("default"), manager.followUps);
    }

    @Test
    public void testInitSchedulesOneFollowUpScanForEachTenantProfile() {
        WorkflowManager workflowManager = mock(WorkflowManager.class);
        RecordingManager manager = new RecordingManager();
        Properties profiles = new Properties();
        profiles.setProperty("a.example.com", "tenantA");
        profiles.setProperty("b.example.com", "tenantB");
        profiles.setProperty("c.example.com", "tenantA,tenantB");

        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class)) {
            host.when(HostManager::isVirtualHostEnabled).thenReturn(true);
            ds.when(DynamicDataSourceManager::getProfileProperties).thenReturn(profiles);

            manager.init(workflowManager);
        }

        manager.followUps.sort(null);
        Assertions.assertEquals(List.of("tenantA", "tenantB"), manager.followUps);
    }

    /** A later init cancels the follow-up an earlier one scheduled, so a restart never stacks them. */
    @Test
    public void testFollowUpScanIsCancelledWithoutScanning() throws Exception {
        WorkflowManager workflowManager = mock(WorkflowManager.class);
        HostManager.setCurrentProfile("follow-up-test");

        new SharkDeadlineThreadManager().scheduleFollowUpRecoveryScan(workflowManager, "follow-up-test");
        Thread followUp = findFollowUpThread("follow-up-test");
        Assertions.assertNotNull(followUp, "a follow-up scan thread must be waiting");

        SharkDeadlineThreadManager.cancelFollowUpRecoveryScans();
        followUp.join(10000);

        Assertions.assertFalse(followUp.isAlive());
        verifyNoInteractions(workflowManager);
    }

    /**
     * The scan is asynchronous and is skipped while another scan of the profile is running here or on
     * another node, so a single trigger can do nothing. The follow-up keeps triggering until a scan that
     * started after the backlog went stale has completed in this JVM; an older completed scan does not
     * count.
     */
    @Test
    public void testFollowUpScanRetriesUntilAScanCompletes() throws Exception {
        final String profile = "follow-up-retry-test";
        HostManager.setCurrentProfile(profile);
        WorkflowRecoveryUtil.recordCompletedScan(profile, System.nanoTime());
        CountingManager workflowManager = new CountingManager(profile, 3);

        new FastFollowUpManager(10).scheduleFollowUpRecoveryScan(workflowManager.proxy(), profile);
        HostManager.setCurrentProfile(null);
        Thread followUp = findFollowUpThread(profile);
        Assertions.assertNotNull(followUp);
        Assertions.assertFalse(followUp instanceof org.joget.commons.util.PluginThread,
                "server shutdown waits up to a minute for every live PluginThread, so the sleeping follow-up must not be one");
        followUp.join(10000);

        Assertions.assertFalse(followUp.isAlive());
        Assertions.assertEquals(3, workflowManager.calls, "must stop as soon as a scan has completed, and not before");
        Assertions.assertEquals(List.of(profile, profile, profile),
                workflowManager.profiles, "every scan must be triggered under the profile that scheduled the follow-up");
    }

    /** A follow-up that never sees a completed scan gives up after its attempt budget. */
    @Test
    public void testFollowUpScanGivesUpAfterMaxAttempts() throws Exception {
        final String profile = "follow-up-give-up-test";
        HostManager.setCurrentProfile(profile);
        CountingManager workflowManager = new CountingManager(profile, Integer.MAX_VALUE);

        new FastFollowUpManager(4).scheduleFollowUpRecoveryScan(workflowManager.proxy(), profile);
        Thread followUp = findFollowUpThread(profile);
        Assertions.assertNotNull(followUp);
        followUp.join(10000);

        Assertions.assertFalse(followUp.isAlive());
        Assertions.assertEquals(4, workflowManager.calls);
    }

    /**
     * Any code holding the follow-up thread can interrupt it. Only a later init or a shutdown cancels the
     * scan, so an interrupt from elsewhere must neither end the wait nor cut it short.
     */
    @Test
    public void testFollowUpScanSurvivesAnInterruptThatIsNotACancel() throws Exception {
        final String profile = "follow-up-interrupt-test";
        HostManager.setCurrentProfile(profile);
        CountingManager workflowManager = new CountingManager(profile, 1);
        SharkDeadlineThreadManager manager = new SharkDeadlineThreadManager() {
            @Override
            protected long getFollowUpScanDelayMillis() {
                return 1500;
            }

            @Override
            protected long getFollowUpScanRetryIntervalMillis() {
                return 50;
            }
        };

        long scheduled = System.nanoTime();
        manager.scheduleFollowUpRecoveryScan(workflowManager.proxy(), profile);
        Thread followUp = findFollowUpThread(profile);
        Assertions.assertNotNull(followUp);
        followUp.interrupt();
        followUp.join(10000);

        Assertions.assertFalse(followUp.isAlive());
        Assertions.assertEquals(1, workflowManager.calls, "the interrupted follow-up must still run its scan");
        long waited = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(workflowManager.firstCallNanos - scheduled);
        Assertions.assertTrue(waited >= 1500, "an interrupt must not make the scan run before the backlog is stale, but it ran after "
                + waited + " ms");
    }

    /**
     * Scheduling replaces the pending follow-up kept under the given profile, and the method is open to
     * subclasses. Code running as one profile must not be able to replace, and so cancel, another's.
     */
    @Test
    public void testFollowUpScanCannotBeReplacedFromAnotherProfile() throws Exception {
        WorkflowManager workflowManager = mock(WorkflowManager.class);
        SharkDeadlineThreadManager manager = new SharkDeadlineThreadManager();
        HostManager.setCurrentProfile("follow-up-owner-test");
        manager.scheduleFollowUpRecoveryScan(workflowManager, "follow-up-owner-test");
        Thread followUp = findFollowUpThread("follow-up-owner-test");
        Assertions.assertNotNull(followUp);

        HostManager.setCurrentProfile("follow-up-other-test");
        try {
            manager.scheduleFollowUpRecoveryScan(workflowManager, "follow-up-owner-test");
            Assertions.fail("another profile must not replace this profile's follow-up scan");
        } catch (IllegalArgumentException expected) {
            // refused
        }
        followUp.join(300);

        Assertions.assertTrue(followUp.isAlive(), "the owner's follow-up scan must still be pending");
    }

    /** The deadline checkers are kept per profile in a static map that subclasses can reach. */
    @Test
    public void testDeadlineCheckerOfAnotherProfileIsOutOfReach() {
        HostManager.setCurrentProfile("checker-other-test");

        try {
            ProfileReachingManager.stop("checker-owner-test");
            Assertions.fail("another profile must not stop this profile's deadline checker");
        } catch (IllegalArgumentException expected) {
            // refused
        }
        try {
            ProfileReachingManager.get("checker-owner-test");
            Assertions.fail("another profile must not get hold of this profile's deadline checker");
        } catch (IllegalArgumentException expected) {
            // refused
        }
        Assertions.assertNull(ProfileReachingManager.get("checker-other-test"), "a profile may still look up its own");
        ProfileReachingManager.stop("checker-other-test");
    }

    /** Closing the application context cancels a sleeping follow-up, so an undeploy leaves no thread. */
    @Test
    public void testShutdownCancelsFollowUpScan() throws Exception {
        WorkflowManager workflowManager = mock(WorkflowManager.class);
        HostManager.setCurrentProfile("follow-up-shutdown-test");
        SharkDeadlineThreadManager manager = new SharkDeadlineThreadManager();

        manager.scheduleFollowUpRecoveryScan(workflowManager, "follow-up-shutdown-test");
        Thread followUp = findFollowUpThread("follow-up-shutdown-test");
        Assertions.assertNotNull(followUp);

        manager.shutdown();
        followUp.join(10000);

        Assertions.assertFalse(followUp.isAlive());
        verifyNoInteractions(workflowManager);
    }

    @Test
    public void testNoFollowUpScanWhenRecoveryIsDisabled() {
        System.setProperty(WorkflowRecoveryUtil.RECOVERY_ENABLED_SYSTEM_PROPERTY, "false");
        HostManager.setCurrentProfile("follow-up-test");

        new SharkDeadlineThreadManager().scheduleFollowUpRecoveryScan(mock(WorkflowManager.class), "follow-up-test");

        Assertions.assertNull(findFollowUpThread("follow-up-test"));
    }

    private static Thread findFollowUpThread(String profile) {
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.isAlive() && ("StuckActivityRecoveryFollowUp-" + profile).equals(t.getName())) {
                return t;
            }
        }
        return null;
    }

    /** Reaches the protected static per-profile methods the way a subclass can. */
    private static class ProfileReachingManager extends SharkDeadlineThreadManager {
        static void stop(String profile) {
            stopThread(profile);
        }

        static DeadlineChecker get(String profile) {
            return getThread(profile);
        }
    }

    /** Shrinks the follow-up's delay and retry interval to milliseconds. */
    private static class FastFollowUpManager extends SharkDeadlineThreadManager {
        final int maxAttempts;

        FastFollowUpManager(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        @Override
        protected long getFollowUpScanDelayMillis() {
            return 10;
        }

        @Override
        protected long getFollowUpScanRetryIntervalMillis() {
            return 50;
        }

        @Override
        protected int getFollowUpScanMaxAttempts() {
            return maxAttempts;
        }
    }

    /**
     * Counts scan triggers; the trigger numbered completeOnCall records a completed scan under the
     * profile current on the calling thread, as the real worker does.
     */
    private static class CountingManager {
        final String profile;
        final int completeOnCall;
        final List<String> profiles = new java.util.concurrent.CopyOnWriteArrayList<String>();
        volatile int calls;
        volatile long firstCallNanos;

        CountingManager(String profile, int completeOnCall) {
            this.profile = profile;
            this.completeOnCall = completeOnCall;
        }

        WorkflowManager proxy() {
            WorkflowManager workflowManager = mock(WorkflowManager.class);
            org.mockito.Mockito.doAnswer(invocation -> {
                if (calls++ == 0) {
                    firstCallNanos = System.nanoTime();
                }
                String current = DynamicDataSourceManager.getCurrentProfile();
                profiles.add(current);
                if (calls == completeOnCall) {
                    WorkflowRecoveryUtil.recordCompletedScan(current, System.nanoTime());
                }
                return null;
            }).when(workflowManager).internalRecoverStuckToolActivities();
            return workflowManager;
        }
    }

    private static class RecordingManager extends SharkDeadlineThreadManager {
        final List<String> followUps = new ArrayList<String>();

        @Override
        protected void scheduleFollowUpRecoveryScan(WorkflowManager workflowManager, String profile) {
            followUps.add(profile);
        }
    }
}
