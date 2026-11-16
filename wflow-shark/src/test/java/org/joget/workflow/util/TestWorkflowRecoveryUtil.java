package org.joget.workflow.util;

import java.lang.reflect.Field;
import java.util.Map;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.ServerUtil;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;
import org.joget.workflow.shark.model.dao.SharkWorkflowAssignmentDaoImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Covers the recovery identity and timing knobs, which is where a misconfiguration turns into either a
 * live tool being recovered or a dead one never being recovered.
 *
 * <p>Two properties get most of the attention here: the heartbeat interval must always stay comfortably
 * inside the stale timeout, whatever an operator configures, and the owner id must differ between
 * concurrently running nodes, because every ownership guard in the DAO degrades to "anyone may" if it
 * does not. See issue #1531.
 *
 * <p>These tests mutate system properties, so {@link #tearDown()} must clear every one they touch -
 * a leaked property silently retunes whichever test runs next.
 */
public class TestWorkflowRecoveryUtil {

    @AfterEach
    public void tearDown() {
        WorkflowActivityHeartbeatManager.shutdown();
        WorkflowActivityHeartbeatManager.resetAfterShutdown();
        System.clearProperty(WorkflowRecoveryUtil.STALE_TIMEOUT_SYSTEM_PROPERTY);
        System.clearProperty(WorkflowRecoveryUtil.HEARTBEAT_INTERVAL_SYSTEM_PROPERTY);
        System.clearProperty(WorkflowRecoveryUtil.RECOVERY_INTERVAL_SYSTEM_PROPERTY);
        System.clearProperty(WorkflowRecoveryUtil.RECOVERY_ENABLED_SYSTEM_PROPERTY);
        System.clearProperty(ServerUtil.SYSTEM_PROPERTY_NODE_NAME);
        HostManager.setCurrentProfile(null);
        resetServerNameCache();
    }

    /**
     * The follow-up scan asks whether a scan that started after a given moment has completed. An older
     * completed scan recorded later must not move the answer backwards, and profiles are independent.
     */
    @Test
    public void testCompletedScanTracksTheLatestStartPerProfile() {
        long t0 = System.nanoTime();
        HostManager.setCurrentProfile("scanTrackA");
        WorkflowRecoveryUtil.recordCompletedScan("scanTrackA", t0 + 1000);
        WorkflowRecoveryUtil.recordCompletedScan("scanTrackA", t0 + 10);

        Assertions.assertTrue(WorkflowRecoveryUtil.hasCompletedScanSince("scanTrackA", t0 + 1000));
        Assertions.assertFalse(WorkflowRecoveryUtil.hasCompletedScanSince("scanTrackA", t0 + 1001));
        Assertions.assertFalse(WorkflowRecoveryUtil.hasCompletedScanSince("scanTrackB", t0),
                "profiles must not share completion state");
    }

    /**
     * Pins the shipped defaults: 15 minutes stale, 1 minute heartbeat. These are what an upgraded install
     * runs with when nobody configures anything, so a change to either is a change in production
     * behaviour and should have to be made deliberately here first.
     */
    @Test
    public void testDefaultRecoveryTiming() {
        Assertions.assertEquals(900000L, WorkflowRecoveryUtil.getStaleTimeoutMillis());
        Assertions.assertEquals(60000L, WorkflowRecoveryUtil.getHeartbeatIntervalMillis());
    }

    /** A configured pair well inside the clamp is taken as given. */
    @Test
    public void testConfiguredRecoveryTiming() {
        System.setProperty(WorkflowRecoveryUtil.STALE_TIMEOUT_SYSTEM_PROPERTY, "300");
        System.setProperty(WorkflowRecoveryUtil.HEARTBEAT_INTERVAL_SYSTEM_PROPERTY, "30");

        Assertions.assertEquals(300000L, WorkflowRecoveryUtil.getStaleTimeoutMillis());
        Assertions.assertEquals(30000L, WorkflowRecoveryUtil.getHeartbeatIntervalMillis());
    }

    /**
     * A heartbeat configured equal to the stale timeout would refresh the marker exactly as it expired,
     * so the first tick to arrive even slightly late would condemn a running tool. Clamped to
     * staleTimeout / {@link WorkflowRecoveryUtil#HEARTBEATS_PER_STALE_TIMEOUT} instead.
     */
    @Test
    public void testHeartbeatIntervalIsClampedBelowStaleTimeout() {
        System.setProperty(WorkflowRecoveryUtil.STALE_TIMEOUT_SYSTEM_PROPERTY, "120");
        System.setProperty(WorkflowRecoveryUtil.HEARTBEAT_INTERVAL_SYSTEM_PROPERTY, "120");

        Assertions.assertEquals(120000L, WorkflowRecoveryUtil.getStaleTimeoutMillis());
        Assertions.assertEquals(40000L, WorkflowRecoveryUtil.getHeartbeatIntervalMillis());
    }

    /**
     * Same clamp, for the worse misconfiguration: a heartbeat longer than the stale timeout would mean a
     * live tool is condemned before it ever gets to refresh its marker even once.
     */
    @Test
    public void testHeartbeatIntervalAboveStaleTimeoutIsClampedBelowStaleTimeout() {
        System.setProperty(WorkflowRecoveryUtil.STALE_TIMEOUT_SYSTEM_PROPERTY, "120");
        System.setProperty(WorkflowRecoveryUtil.HEARTBEAT_INTERVAL_SYSTEM_PROPERTY, "300");

        Assertions.assertEquals(120000L, WorkflowRecoveryUtil.getStaleTimeoutMillis());
        Assertions.assertEquals(40000L, WorkflowRecoveryUtil.getHeartbeatIntervalMillis());
    }

    /**
     * A single missed heartbeat tick must never be enough to make a live execution look stale, at
     * any supported stale timeout - including the minimum, where the old (staleTimeout - 1) clamp
     * left only one second of margin.
     */
    @Test
    public void testHeartbeatIntervalAlwaysFitsSeveralTimesInsideStaleTimeout() {
        for (String staleTimeout : new String[]{"60", "120", "300", "900", "3600"}) {
            System.setProperty(WorkflowRecoveryUtil.STALE_TIMEOUT_SYSTEM_PROPERTY, staleTimeout);
            System.setProperty(WorkflowRecoveryUtil.HEARTBEAT_INTERVAL_SYSTEM_PROPERTY, staleTimeout);

            long interval = WorkflowRecoveryUtil.getHeartbeatIntervalMillis();
            Assertions.assertTrue(interval * WorkflowRecoveryUtil.HEARTBEATS_PER_STALE_TIMEOUT <= WorkflowRecoveryUtil.getStaleTimeoutMillis(),
                    "heartbeat interval " + interval + "ms leaves too little margin inside a "
                    + staleTimeout + "s stale window");
        }
    }

    /**
     * The recovery scan cannot find anything that is not already older than the stale timeout, so
     * the scan interval tracks that timeout instead of needing to be tuned alongside it.
     */
    @Test
    public void testDefaultRecoveryIntervalFollowsStaleTimeout() {
        Assertions.assertEquals(900000L, WorkflowRecoveryUtil.getRecoveryIntervalMillis());

        System.setProperty(WorkflowRecoveryUtil.STALE_TIMEOUT_SYSTEM_PROPERTY, "300");
        Assertions.assertEquals(300000L, WorkflowRecoveryUtil.getRecoveryIntervalMillis());
    }

    /**
     * The scan interval defaults to the stale timeout but is not tied to it: scanning more often than a
     * candidate can appear is allowed, so an operator can trade queries for recovery latency.
     */
    @Test
    public void testConfiguredRecoveryIntervalIsIndependentOfStaleTimeout() {
        System.setProperty(WorkflowRecoveryUtil.STALE_TIMEOUT_SYSTEM_PROPERTY, "900");
        System.setProperty(WorkflowRecoveryUtil.RECOVERY_INTERVAL_SYSTEM_PROPERTY, "120");

        Assertions.assertEquals(120000L, WorkflowRecoveryUtil.getRecoveryIntervalMillis());
    }

    /** A very short interval is floored, so a stray configuration cannot turn recovery into a hot loop. */
    @Test
    public void testRecoveryIntervalIsClampedToMinimum() {
        System.setProperty(WorkflowRecoveryUtil.RECOVERY_INTERVAL_SYSTEM_PROPERTY, "5");

        Assertions.assertEquals(WorkflowRecoveryUtil.MIN_RECOVERY_INTERVAL_SECONDS * 1000, WorkflowRecoveryUtil.getRecoveryIntervalMillis());
    }

    /**
     * A typo in a JVM flag must leave recovery running on its default, not disable it and not crash the
     * engine on startup - the operator would have no signal either way.
     */
    @Test
    public void testUnparseableRecoveryIntervalFallsBackToDefault() {
        System.setProperty(WorkflowRecoveryUtil.RECOVERY_INTERVAL_SYSTEM_PROPERTY, "not-a-number");

        Assertions.assertEquals(900000L, WorkflowRecoveryUtil.getRecoveryIntervalMillis());
    }

    /**
     * A non-positive interval must fall back to the startup-only behaviour, not to no recovery at
     * all - disabling recovery entirely is what RECOVERY_ENABLED_SYSTEM_PROPERTY is for.
     */
    @Test
    public void testPeriodicRecoveryCanBeSwitchedOff() {
        System.setProperty(WorkflowRecoveryUtil.RECOVERY_INTERVAL_SYSTEM_PROPERTY, "0");
        Assertions.assertEquals(0L, WorkflowRecoveryUtil.getRecoveryIntervalMillis());

        System.setProperty(WorkflowRecoveryUtil.RECOVERY_INTERVAL_SYSTEM_PROPERTY, "-1");
        Assertions.assertEquals(0L, WorkflowRecoveryUtil.getRecoveryIntervalMillis());
    }

    /** A configured node name remains visible, but every JVM incarnation gets a fencing suffix. */
    @Test
    public void testBuildOwnerIdUsesServerName() {
        System.setProperty(ServerUtil.SYSTEM_PROPERTY_NODE_NAME, "node-a");
        resetServerNameCache();

        String first = WorkflowRecoveryUtil.buildOwnerId();
        String second = WorkflowRecoveryUtil.buildOwnerId();
        Assertions.assertTrue(first.startsWith("node-a-"));
        Assertions.assertTrue(second.startsWith("node-a-"));
        Assertions.assertNotEquals(first,
                second, "two live JVM incarnations must not share a configured owner id");
    }

    /**
     * wflow.name is optional, and ServerUtil returns an empty string when it is unset - the default
     * for the stock container images and the K8s deployment. The owner id must still be non-blank
     * and distinct per node, otherwise every ownership guard in WorkflowAssignmentDao matches every
     * node. See issue #1531.
     */
    @Test
    public void testBuildOwnerIdIsNeverBlankWithoutServerName() {
        System.clearProperty(ServerUtil.SYSTEM_PROPERTY_NODE_NAME);
        resetServerNameCache();
        Assertions.assertEquals("", ServerUtil.getServerName());

        String ownerId = WorkflowRecoveryUtil.buildOwnerId();
        Assertions.assertNotNull(ownerId);
        Assertions.assertFalse(ownerId.trim().isEmpty(), "owner id must not be blank when wflow.name is unset");
    }

    /**
     * Non-blank is not sufficient - two unnamed nodes must also differ. Host name alone would not do it
     * (two nodes can share a host) and neither would the pid (it is always 1 in a container), which is
     * why the fallback combines both with a random suffix.
     */
    @Test
    public void testBuildOwnerIdIsDistinctPerNodeWithoutServerName() {
        System.clearProperty(ServerUtil.SYSTEM_PROPERTY_NODE_NAME);
        resetServerNameCache();

        Assertions.assertNotEquals(WorkflowRecoveryUtil.buildOwnerId(),
                WorkflowRecoveryUtil.buildOwnerId(), "two unnamed nodes must not share a recovery owner id");
    }

    /**
     * The counterpart to the test above: distinct per node, but stable within one node. If the id changed
     * between calls, this JVM would stop recognising its own markers and could recover its own live tools.
     */
    @Test
    public void testGetOwnerIdIsStableWithinThisJvm() {
        Assertions.assertEquals(WorkflowRecoveryUtil.getOwnerId(), WorkflowRecoveryUtil.getOwnerId());
        Assertions.assertFalse(WorkflowRecoveryUtil.getOwnerId().trim().isEmpty());
        Assertions.assertTrue(WorkflowRecoveryUtil.getOwnerId().length() <= 255,
                "owner id must fit the database column");
    }

    /**
     * {@code getStuckTools()} is a public DAO method that out-of-tree plugins may call, so it is kept as a
     * deprecated shim rather than renamed. Checked reflectively because nothing in this repo calls it any
     * more, which means an ordinary compile would not notice its removal.
     */
    @Test
    public void testLegacyGetStuckToolsMethodRemainsAvailable() throws Exception {
        Assertions.assertNotNull(WorkflowAssignmentDao.class.getMethod("getStuckTools"));
    }

    /**
     * The heartbeat ticker is one shared thread per tenant profile, so it must be evicted once its last
     * activity finishes. Otherwise a multi-tenant install accumulates one idle thread per profile that
     * has ever run a tool, for the lifetime of the JVM.
     */
    @Test
    public void testHeartbeatTickerStopsAfterLastActivityUnregisters() throws Exception {
        String profile = "heartbeat-test-" + System.nanoTime();
        String activityId = "activity-" + System.nanoTime();
        HostManager.setCurrentProfile(profile);

        WorkflowActivityHeartbeatManager.Registration registration = WorkflowActivityHeartbeatManager.register(
                new SharkWorkflowAssignmentDaoImpl(), activityId, "owner", 60000);
        Map<?, ?> tickers = getHeartbeatTickers();
        Assertions.assertTrue(tickers.containsKey(profile));

        WorkflowActivityHeartbeatManager.unregister(registration);
        long timeout = System.currentTimeMillis() + 3000;
        while (tickers.containsKey(profile) && System.currentTimeMillis() < timeout) {
            Thread.sleep(50);
        }

        Assertions.assertFalse(tickers.containsKey(profile), "Ticker should stop and be evicted after its last activity unregisters");
    }

    /**
     * Application shutdown must not wait for an active tool's normal unregister callback. The ticker has
     * to stop immediately and release the DAO entry that would otherwise retain the old application
     * context and classloader across a WAR redeploy.
     */
    @Test
    public void testHeartbeatTickerStopsAndReleasesEntriesOnShutdown() throws Exception {
        String profile = "heartbeat-shutdown-test-" + System.nanoTime();
        String activityId = "activity-" + System.nanoTime();
        HostManager.setCurrentProfile(profile);

        WorkflowActivityHeartbeatManager.register(new SharkWorkflowAssignmentDaoImpl(), activityId, "owner", 60000);
        Map<?, ?> tickers = getHeartbeatTickers();
        Object ticker = tickers.get(profile);
        Assertions.assertNotNull(ticker);

        Thread tickerThread = (Thread) getField(ticker, "thread");
        Map<?, ?> entries = (Map<?, ?>) getField(ticker, "entries");
        Assertions.assertTrue(entries.containsKey(activityId));

        WorkflowActivityHeartbeatManager.shutdown();

        Assertions.assertFalse(tickers.containsKey(profile), "Shutdown should evict every profile ticker");
        Assertions.assertTrue(entries.isEmpty(), "Shutdown should release retained DAO/activity entries");
        Assertions.assertFalse(tickerThread.isAlive(), "Shutdown should interrupt and join the ticker thread");
    }

    /**
     * A tool that finishes while the context is being destroyed must not start a fresh ticker thread,
     * which would outlive the shutdown and pin the old web application classloader.
     */
    @Test
    public void testRegisterAfterShutdownStartsNoTicker() {
        String profile = "heartbeat-after-shutdown-test-" + System.nanoTime();
        HostManager.setCurrentProfile(profile);
        WorkflowActivityHeartbeatManager.shutdown();

        WorkflowActivityHeartbeatManager.register(new SharkWorkflowAssignmentDaoImpl(), "activity-" + System.nanoTime(), "owner", 60000);

        Assertions.assertFalse(getHeartbeatTickers().containsKey(profile), "no ticker may be created after shutdown");
    }

    /**
     * Only the manager stops a ticker. The ticker is an ordinary thread that other code can reach and
     * interrupt, and it heartbeats every tool its profile is running, so a stray interrupt must not
     * end it: those tools would look abandoned one stale timeout later while still running.
     */
    @Test
    public void testHeartbeatTickerSurvivesAnInterruptThatIsNotAStop() throws Exception {
        String profile = "heartbeat-interrupt-test-" + System.nanoTime();
        String activityId = "activity-" + System.nanoTime();
        HostManager.setCurrentProfile(profile);
        final java.util.concurrent.atomic.AtomicInteger heartbeats = new java.util.concurrent.atomic.AtomicInteger();
        SharkWorkflowAssignmentDaoImpl dao = new SharkWorkflowAssignmentDaoImpl() {
            @Override
            public boolean heartbeatActivityExecution(String id, String ownerId) {
                heartbeats.incrementAndGet();
                return true;
            }
        };

        WorkflowActivityHeartbeatManager.Registration registration =
                WorkflowActivityHeartbeatManager.register(dao, activityId, "owner", 100);
        Object ticker = getHeartbeatTickers().get(profile);
        Thread tickerThread = (Thread) getField(ticker, "thread");
        tickerThread.interrupt();
        Thread.sleep(300);
        int afterInterrupt = heartbeats.get();

        long timeout = System.currentTimeMillis() + 5000;
        while (heartbeats.get() <= afterInterrupt && System.currentTimeMillis() < timeout) {
            Thread.sleep(50);
        }
        Assertions.assertTrue(tickerThread.isAlive(), "the ticker must still be running");
        Assertions.assertTrue(heartbeats.get() > afterInterrupt,
                "the activity must still be heartbeated after the interrupt");
        Assertions.assertSame(ticker, getHeartbeatTickers().get(profile));

        WorkflowActivityHeartbeatManager.unregister(registration);
    }

    /**
     * An execution is unregistered with the handle its own registration returned. A handle from an
     * earlier registration of the same activity must not stop the heartbeat of the current one, and
     * null, which is what a caller holds when registration never happened, is ignored.
     */
    @Test
    public void testUnregisterRemovesOnlyTheRegistrationItWasIssuedFor() throws Exception {
        String profile = "heartbeat-handle-test-" + System.nanoTime();
        String activityId = "activity-" + System.nanoTime();
        HostManager.setCurrentProfile(profile);

        WorkflowActivityHeartbeatManager.Registration first = WorkflowActivityHeartbeatManager.register(
                new SharkWorkflowAssignmentDaoImpl(), activityId, "owner", 60000);
        WorkflowActivityHeartbeatManager.Registration second = WorkflowActivityHeartbeatManager.register(
                new SharkWorkflowAssignmentDaoImpl(), activityId, "owner", 60000);
        Map<?, ?> entries = (Map<?, ?>) getField(getHeartbeatTickers().get(profile), "entries");

        WorkflowActivityHeartbeatManager.unregister(null);
        WorkflowActivityHeartbeatManager.unregister(first);
        Assertions.assertTrue(entries.containsKey(activityId),
                "an earlier registration's handle must not stop the current heartbeat");

        WorkflowActivityHeartbeatManager.unregister(second);
        Assertions.assertFalse(entries.containsKey(activityId));
    }

    /**
     * The scan bookkeeping is static and reachable from plugin code. A caller may only change the state
     * of the profile it is running under, or one tenant could block or fake another tenant's scans.
     */
    @Test
    public void testRecoveryStateOfAnotherProfileIsRefused() {
        HostManager.setCurrentProfile("recoveryStateCaller");

        try {
            WorkflowRecoveryUtil.tryStartRecovery("recoveryStateVictim");
            Assertions.fail("another profile's scan reservation must not be taken");
        } catch (IllegalArgumentException expected) {
            // refused
        }
        try {
            WorkflowRecoveryUtil.finishRecovery("recoveryStateVictim");
            Assertions.fail("another profile's scan reservation must not be released");
        } catch (IllegalArgumentException expected) {
            // refused
        }
        try {
            WorkflowRecoveryUtil.recordCompletedScan("recoveryStateVictim", System.nanoTime());
            Assertions.fail("a completed scan must not be recorded for another profile");
        } catch (IllegalArgumentException expected) {
            // refused
        }
        Assertions.assertFalse(WorkflowRecoveryUtil.hasCompletedScanSince("recoveryStateVictim", 0));

        HostManager.setCurrentProfile("recoveryStateVictim");
        Assertions.assertTrue(WorkflowRecoveryUtil.tryStartRecovery("recoveryStateVictim"),
                "the refused calls must have left the profile's reservation free");
        WorkflowRecoveryUtil.finishRecovery("recoveryStateVictim");
    }

    private Map<?, ?> getHeartbeatTickers() {
        try {
            Field field = WorkflowActivityHeartbeatManager.class.getDeclaredField("TICKERS");
            field.setAccessible(true);
            return (Map<?, ?>) field.get(null);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private Object getField(Object target, String name) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void resetServerNameCache() {
        try {
            Field field = ServerUtil.class.getDeclaredField("serverName");
            field.setAccessible(true);
            field.set(null, null);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
