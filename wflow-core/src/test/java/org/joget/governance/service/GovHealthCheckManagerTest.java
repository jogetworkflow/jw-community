package org.joget.governance.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.joget.apps.app.service.AppUtil;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.SetupManager;
import org.joget.governance.model.GovHealthCheckTask;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.context.ApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class GovHealthCheckManagerTest {

    /**
     * Fresh install before /setup has no datasource profile. The bean is created eagerly at
     * startup, so its constructor must not read settings then: SetupManager would look up the
     * setup cache with a null profile and throw, failing the whole /jw context.
     */
    @Test
    public void testConstructorSkipsCheckerWhenNoProfileConfigured() {
        SetupManager setupManager = mock(SetupManager.class);
        when(setupManager.getSettingValue(anyString())).thenThrow(new NullPointerException());

        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class)) {
            host.when(HostManager::isVirtualHostEnabled).thenReturn(false);
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn(null);

            new GovHealthCheckManager(new ThreadPoolTaskScheduler(), setupManager);
        }

        verify(setupManager, never()).getSettingValue(GovHealthCheckManager.SETTING);
    }

    @Test
    public void testConstructorReadsIntervalWhenProfileConfigured() {
        SetupManager setupManager = mock(SetupManager.class);

        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class)) {
            host.when(HostManager::isVirtualHostEnabled).thenReturn(false);
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn("default");

            new GovHealthCheckManager(new ThreadPoolTaskScheduler(), setupManager);
        }

        verify(setupManager).getSettingValue(GovHealthCheckManager.SETTING);
    }

    // #2475: while the application context is starting, health check tasks are created (each
    // capturing its tenant) but handed to the scheduler only from afterSingletonsInstantiated().

    private static SetupManager setupManagerWithInterval(String interval) {
        SetupManager setupManager = mock(SetupManager.class);
        when(setupManager.getSettingValue(GovHealthCheckManager.SETTING)).thenReturn(interval);
        return setupManager;
    }

    private static void verifyNothingScheduled(ThreadPoolTaskScheduler scheduler) {
        verify(scheduler, never()).scheduleAtFixedRate(any(Runnable.class), any(Date.class), anyLong());
        verify(scheduler, never()).scheduleAtFixedRate(any(Runnable.class), anyLong());
    }

    @Test
    public void testTasksAreParkedWhileTheContextIsStarting() {
        ThreadPoolTaskScheduler scheduler = mock(ThreadPoolTaskScheduler.class);
        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class);
                MockedStatic<AppUtil> app = mockStatic(AppUtil.class);
                MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            host.when(HostManager::isVirtualHostEnabled).thenReturn(false);
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn("default");
            app.when(AppUtil::getApplicationContext).thenReturn(null);

            GovHealthCheckManager manager = new GovHealthCheckManager(scheduler, setupManagerWithInterval("300"));

            verifyNothingScheduled(scheduler);
            Assertions.assertNotNull(manager.getTask(), "the task is created (and captures its tenant) in the constructor");
            log.verify(() -> LogUtil.info(GovHealthCheckManager.class.getName(), "Gov Health Checker scheduled to start after startup"), times(1));
            log.verify(() -> LogUtil.info(GovHealthCheckManager.class.getName(), "Gov Health Checker started"), never());

            // the same interval again while starting: nothing changes, the task stays parked once
            manager.startChecker("300", GovHealthCheckManager.STARTUP_DELAY);
            verifyNothingScheduled(scheduler);
            log.verify(() -> LogUtil.info(GovHealthCheckManager.class.getName(), "Gov Health Checker scheduled to start after startup"), times(1));
        }
    }

    @Test
    public void testParkedTasksAreScheduledOnceByTheCallback() {
        ThreadPoolTaskScheduler scheduler = mock(ThreadPoolTaskScheduler.class);
        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class);
                MockedStatic<AppUtil> app = mockStatic(AppUtil.class);
                MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            host.when(HostManager::isVirtualHostEnabled).thenReturn(false);
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn("default");
            app.when(AppUtil::getApplicationContext).thenReturn(null);

            GovHealthCheckManager manager = new GovHealthCheckManager(scheduler, setupManagerWithInterval("300"));
            GovHealthCheckTask task = manager.getTask();
            verifyNothingScheduled(scheduler);

            long before = System.currentTimeMillis();
            manager.afterSingletonsInstantiated();
            long after = System.currentTimeMillis();

            ArgumentCaptor<Date> start = ArgumentCaptor.forClass(Date.class);
            verify(scheduler, times(1)).scheduleAtFixedRate(eq(task), start.capture(), eq(300000L));
            Assertions.assertTrue(start.getValue().getTime() >= before + GovHealthCheckManager.STARTUP_DELAY
                    && start.getValue().getTime() <= after + GovHealthCheckManager.STARTUP_DELAY, "first run about 30 s after the callback: " + start.getValue());
            log.verify(() -> LogUtil.info(GovHealthCheckManager.class.getName(),
                    "Gov Health Checker: 1 check of this node (all profiles) scheduled, its first run in 30 s"), times(1));

            manager.afterSingletonsInstantiated();
            verify(scheduler, times(1)).scheduleAtFixedRate(any(Runnable.class), any(Date.class), anyLong());
            verify(scheduler, never()).scheduleAtFixedRate(any(Runnable.class), anyLong());
        }
    }

    @Test
    public void testStoppingAParkedTaskKeepsItFromBeingScheduled() {
        ThreadPoolTaskScheduler scheduler = mock(ThreadPoolTaskScheduler.class);
        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class);
                MockedStatic<AppUtil> app = mockStatic(AppUtil.class)) {
            host.when(HostManager::isVirtualHostEnabled).thenReturn(false);
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn("default");
            app.when(AppUtil::getApplicationContext).thenReturn(null);

            GovHealthCheckManager manager = new GovHealthCheckManager(scheduler, setupManagerWithInterval("300"));
            // a parked task has no ScheduledFuture yet: stopping it must not throw
            manager.stopChecker();
            manager.afterSingletonsInstantiated();

            verifyNothingScheduled(scheduler);
        }
    }

    @Test
    public void testAfterStartupNewTasksAreScheduledAtOnce() {
        ThreadPoolTaskScheduler scheduler = mock(ThreadPoolTaskScheduler.class);
        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class);
                MockedStatic<AppUtil> app = mockStatic(AppUtil.class)) {
            host.when(HostManager::isVirtualHostEnabled).thenReturn(false);
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn("default");
            app.when(AppUtil::getApplicationContext).thenReturn(null);

            GovHealthCheckManager manager = new GovHealthCheckManager(scheduler, setupManagerWithInterval(null));
            manager.afterSingletonsInstantiated();
            verifyNothingScheduled(scheduler);

            // e.g. an interval set later from the governance page, for a profile without a task
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn("other");
            try (MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
                manager.startChecker("600", null);
                log.verify(() -> LogUtil.info(GovHealthCheckManager.class.getName(), "Gov Health Checker started"), times(1));
            }

            verify(scheduler, times(1)).scheduleAtFixedRate(any(GovHealthCheckTask.class), eq(600000L));
        }
    }

    @Test
    public void testCreatedAfterTheContextHasRefreshedSchedulesAtOnce() {
        ThreadPoolTaskScheduler scheduler = mock(ThreadPoolTaskScheduler.class);
        GenericApplicationContext context = new GenericApplicationContext();
        context.refresh();
        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class);
                MockedStatic<AppUtil> app = mockStatic(AppUtil.class)) {
            host.when(HostManager::isVirtualHostEnabled).thenReturn(false);
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn("default");
            app.when(AppUtil::getApplicationContext).thenReturn((ApplicationContext) context);

            GovHealthCheckManager manager = new GovHealthCheckManager(scheduler, setupManagerWithInterval("300"));

            verify(scheduler, times(1)).scheduleAtFixedRate(eq(manager.getTask()), any(Date.class), eq(300000L));
        } finally {
            context.close();
        }
    }

    /**
     * The production state: the context reference is already set while the context is still
     * refreshing, and Spring itself calls afterSingletonsInstantiated() at the end of the
     * pre-instantiation. Nothing may be scheduled from the constructor.
     */
    @Test
    public void testParkedWhileTheContextIsRefreshingAndReleasedBySpring() {
        ThreadPoolTaskScheduler scheduler = mock(ThreadPoolTaskScheduler.class);
        final GenericApplicationContext context = new GenericApplicationContext();
        final AtomicReference<GovHealthCheckManager> created = new AtomicReference<GovHealthCheckManager>();
        final List<String> scheduledInConstructor = new ArrayList<String>();
        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class);
                MockedStatic<AppUtil> app = mockStatic(AppUtil.class)) {
            host.when(HostManager::isVirtualHostEnabled).thenReturn(false);
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn("default");
            app.when(AppUtil::getApplicationContext).thenReturn((ApplicationContext) context);

            context.registerBean("govHealthCheckManager", GovHealthCheckManager.class, () -> {
                GovHealthCheckManager manager = new GovHealthCheckManager(scheduler, setupManagerWithInterval("300"));
                try {
                    verifyNothingScheduled(scheduler);
                } catch (AssertionError e) {
                    scheduledInConstructor.add(e.getMessage());
                }
                created.set(manager);
                return manager;
            }, bd -> bd.setLazyInit(false));

            long before = System.currentTimeMillis();
            context.refresh();
            long after = System.currentTimeMillis();

            Assertions.assertEquals(Collections.emptyList(), scheduledInConstructor, "nothing scheduled while the context is refreshing");
            ArgumentCaptor<Date> start = ArgumentCaptor.forClass(Date.class);
            verify(scheduler, times(1)).scheduleAtFixedRate(eq(created.get().getTask()), start.capture(), eq(300000L));
            Assertions.assertTrue(start.getValue().getTime() >= before + GovHealthCheckManager.STARTUP_DELAY
                    && start.getValue().getTime() <= after + GovHealthCheckManager.STARTUP_DELAY, "first run about 30 s after Spring's callback: " + start.getValue());
        } finally {
            context.close();
        }
    }

    /**
     * The tenants' tasks are released with fixed offsets STARTUP_STAGGER apart, cycling over
     * STARTUP_STAGGER_SLOTS offsets, so they do not run in lockstep in any period. The log line says
     * so for more tenants than slots.
     */
    @Test
    public void testReleasedTasksAreStaggeredPerTenant() {
        ThreadPoolTaskScheduler scheduler = mock(ThreadPoolTaskScheduler.class);
        int tenants = GovHealthCheckManager.STARTUP_STAGGER_SLOTS + 2;
        Properties profiles = new Properties();
        for (int i = 0; i < tenants; i++) {
            profiles.setProperty("host" + i, "tenant" + i);
        }
        final AtomicReference<String> current = new AtomicReference<String>();
        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class);
                MockedStatic<AppUtil> app = mockStatic(AppUtil.class);
                MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            withTenants(host, ds, profiles, current);
            app.when(AppUtil::getApplicationContext).thenReturn(null);

            GovHealthCheckManager manager = new GovHealthCheckManager(scheduler, setupManagerWithInterval("300"));
            verifyNothingScheduled(scheduler);

            long before = System.currentTimeMillis();
            manager.afterSingletonsInstantiated();
            long after = System.currentTimeMillis();

            ArgumentCaptor<GovHealthCheckTask> tasks = ArgumentCaptor.forClass(GovHealthCheckTask.class);
            ArgumentCaptor<Date> starts = ArgumentCaptor.forClass(Date.class);
            verify(scheduler, times(tenants)).scheduleAtFixedRate(tasks.capture(), starts.capture(), eq(300000L));
            Assertions.assertEquals(tenants, new java.util.HashSet<GovHealthCheckTask>(tasks.getAllValues()).size(), "one task per tenant");

            List<Long> delays = new ArrayList<Long>();
            for (Date d : starts.getAllValues()) {
                delays.add(d.getTime() - before);
            }
            Collections.sort(delays);
            List<Long> expected = new ArrayList<Long>();
            for (int i = 0; i < tenants; i++) {
                expected.add(GovHealthCheckManager.STARTUP_DELAY + (i % GovHealthCheckManager.STARTUP_STAGGER_SLOTS) * GovHealthCheckManager.STARTUP_STAGGER);
            }
            Collections.sort(expected);
            for (int i = 0; i < tenants; i++) {
                long d = delays.get(i);
                long e = expected.get(i);
                Assertions.assertTrue(d >= e && d <= e + (after - before), "offset " + d + " ms, expected " + e + " ms (+ the time the callback took)");
            }
            Assertions.assertEquals(GovHealthCheckManager.STARTUP_DELAY + (GovHealthCheckManager.STARTUP_STAGGER_SLOTS - 1) * GovHealthCheckManager.STARTUP_STAGGER,
                    (long) expected.get(tenants - 1), "the spread is bounded");
            log.verify(() -> LogUtil.info(GovHealthCheckManager.class.getName(), "Gov Health Checker: " + tenants
                    + " checks of this node (all profiles) scheduled, their first runs in 30 to 87 s, 20 start times 3 s apart"), times(1));
        }
    }

    /** Virtual hosts with these profiles; HostManager.setCurrentProfile switches the profile the mocks report. */
    private static void withTenants(MockedStatic<HostManager> host, MockedStatic<DynamicDataSourceManager> ds,
            Properties profiles, final AtomicReference<String> current) {
        host.when(HostManager::isVirtualHostEnabled).thenReturn(true);
        host.when(() -> HostManager.setCurrentProfile(anyString())).thenAnswer(i -> {
            current.set(i.getArgument(0));
            return null;
        });
        ds.when(DynamicDataSourceManager::getProfileProperties).thenReturn(profiles);
        ds.when(DynamicDataSourceManager::getCurrentProfile).thenAnswer(i -> current.get());
    }

    /**
     * A task whose scheduling fails at the release is not dropped: the other tenants' tasks are still
     * released, the error names the profile, and the task stays parked until its checker is started
     * again on this node, even with the same interval (e.g. saved again on the governance page).
     */
    @Test
    public void testATaskTheReleaseCannotScheduleIsKeptForTheNextStart() {
        ThreadPoolTaskScheduler scheduler = mock(ThreadPoolTaskScheduler.class);
        Properties profiles = new Properties();
        profiles.setProperty("hostA", "tenantA");
        profiles.setProperty("hostB", "tenantB");
        final AtomicReference<String> current = new AtomicReference<String>();
        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class);
                MockedStatic<AppUtil> app = mockStatic(AppUtil.class);
                MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            withTenants(host, ds, profiles, current);
            app.when(AppUtil::getApplicationContext).thenReturn(null);

            GovHealthCheckManager manager = new GovHealthCheckManager(scheduler, setupManagerWithInterval("300"));
            current.set("tenantA");
            GovHealthCheckTask taskA = manager.getTask();
            current.set("tenantB");
            GovHealthCheckTask taskB = manager.getTask();
            Assertions.assertNotSame(taskA, taskB, "fixture: one task per tenant");
            ScheduledFuture futureB = mock(ScheduledFuture.class);
            TaskRejectedException rejected = new TaskRejectedException("test: the scheduler does not accept the task");
            when(scheduler.scheduleAtFixedRate(eq(taskB), any(Date.class), anyLong())).thenReturn(futureB);
            when(scheduler.scheduleAtFixedRate(eq(taskA), any(Date.class), anyLong())).thenThrow(rejected);

            manager.afterSingletonsInstantiated();

            Assertions.assertSame(futureB, taskB.getScheduledFuture(), "the other tenant's task is released");
            Assertions.assertNull(taskA.getScheduledFuture());
            log.verify(() -> LogUtil.error(eq(GovHealthCheckManager.class.getName()), same(rejected),
                    contains("Gov Health Checker of profile tenantA could not be scheduled after startup")), times(1));
            log.verify(() -> LogUtil.info(GovHealthCheckManager.class.getName(),
                    "Gov Health Checker: 1 check of this node (all profiles) scheduled, its first run in 30 s"), times(1));

            // the same interval set again for tenantA on this node schedules its task
            current.set("tenantA");
            ScheduledFuture futureA = mock(ScheduledFuture.class);
            when(scheduler.scheduleAtFixedRate(eq(taskA), eq(300000L))).thenReturn(futureA);
            manager.startChecker("300", null);
            Assertions.assertSame(futureA, taskA.getScheduledFuture(), "scheduled by the next start");

            // from then on the same interval changes nothing, as for a task that was scheduled at the release
            manager.startChecker("300", null);
            current.set("tenantB");
            manager.startChecker("300", null);
            verify(scheduler, times(1)).scheduleAtFixedRate(eq(taskA), eq(300000L));
            verify(scheduler, never()).scheduleAtFixedRate(eq(taskB), anyLong());
            verify(futureA, never()).cancel(anyBoolean());
            verify(futureB, never()).cancel(anyBoolean());
        }
    }

    /**
     * A task has at most one live schedule: a parked task that already holds a schedule (its future
     * can be set through a public setter) has that schedule cancelled when the release schedules it.
     */
    @Test
    public void testTheReleaseCancelsAScheduleTheParkedTaskAlreadyHeld() {
        ThreadPoolTaskScheduler scheduler = mock(ThreadPoolTaskScheduler.class);
        ScheduledFuture released = mock(ScheduledFuture.class);
        when(scheduler.scheduleAtFixedRate(any(Runnable.class), any(Date.class), anyLong())).thenReturn(released);
        GovHealthCheckManager manager = parkedManager(scheduler);
        GovHealthCheckTask task = manager.getTask();
        ScheduledFuture held = mock(ScheduledFuture.class);
        task.setScheduledFuture(held);

        try (MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            manager.afterSingletonsInstantiated();
        }

        Assertions.assertSame(released, task.getScheduledFuture());
        verify(held, times(1)).cancel(false);
        verify(released, never()).cancel(anyBoolean());
    }

    // Releasing the parked tasks is atomic with stopChecker/startChecker.

    /** A manager whose task is parked; its profile no longer needs the static mocks, so other threads can use it. */
    private static GovHealthCheckManager parkedManager(ThreadPoolTaskScheduler scheduler) {
        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class);
                MockedStatic<AppUtil> app = mockStatic(AppUtil.class)) {
            host.when(HostManager::isVirtualHostEnabled).thenReturn(false);
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn("default");
            app.when(AppUtil::getApplicationContext).thenReturn(null);
            GovHealthCheckManager manager = new GovHealthCheckManager(scheduler, setupManagerWithInterval("300")) {
                @Override
                protected String getProfile() {
                    return "default";
                }
            };
            verifyNothingScheduled(scheduler);
            return manager;
        }
    }

    /** The release blocks inside the scheduler call until released, as if another thread came in right then. */
    private static CountDownLatch[] blockReleaseInScheduler(ThreadPoolTaskScheduler scheduler, ScheduledFuture released) {
        final CountDownLatch inScheduler = new CountDownLatch(1);
        final CountDownLatch proceed = new CountDownLatch(1);
        when(scheduler.scheduleAtFixedRate(any(Runnable.class), any(Date.class), anyLong())).thenAnswer(i -> {
            inScheduler.countDown();
            proceed.await(20, TimeUnit.SECONDS);
            return released;
        });
        return new CountDownLatch[]{inScheduler, proceed};
    }

    /** Waits until the thread is blocked (on the lock) or has finished. */
    private static void awaitBlockedOrDone(Thread t) throws InterruptedException {
        for (int i = 0; i < 1000; i++) {
            Thread.State state = t.getState();
            if (state == Thread.State.BLOCKED || state == Thread.State.TERMINATED) {
                return;
            }
            Thread.sleep(5);
        }
    }

    @Test
    @Timeout(value = 60000, unit = TimeUnit.MILLISECONDS)
    public void testStopDuringTheReleaseCancelsWhatTheReleaseScheduled() throws Exception {
        ThreadPoolTaskScheduler scheduler = mock(ThreadPoolTaskScheduler.class);
        ScheduledFuture released = mock(ScheduledFuture.class);
        CountDownLatch[] latches = blockReleaseInScheduler(scheduler, released);
        GovHealthCheckManager manager = parkedManager(scheduler);
        GovHealthCheckTask task = manager.getTask();

        Thread release = new Thread(manager::afterSingletonsInstantiated, "test-2475-release");
        release.start();
        Assertions.assertTrue(latches[0].await(20, TimeUnit.SECONDS), "fixture: the release reaches the scheduler");
        Thread stop = new Thread(manager::stopChecker, "test-2475-stop");
        stop.start();
        awaitBlockedOrDone(stop);
        latches[1].countDown();
        release.join(20000);
        stop.join(20000);

        verify(released, times(1)).cancel(false);
        Assertions.assertNull(task.getScheduledFuture(), "the stopped task holds no schedule");
    }

    @Test
    @Timeout(value = 60000, unit = TimeUnit.MILLISECONDS)
    public void testIntervalChangeDuringTheReleaseLeavesOneLiveSchedule() throws Exception {
        ThreadPoolTaskScheduler scheduler = mock(ThreadPoolTaskScheduler.class);
        ScheduledFuture released = mock(ScheduledFuture.class);
        ScheduledFuture restarted = mock(ScheduledFuture.class);
        CountDownLatch[] latches = blockReleaseInScheduler(scheduler, released);
        when(scheduler.scheduleAtFixedRate(any(Runnable.class), anyLong())).thenReturn(restarted);
        GovHealthCheckManager manager = parkedManager(scheduler);
        GovHealthCheckTask task = manager.getTask();

        Thread release = new Thread(manager::afterSingletonsInstantiated, "test-2475-release");
        release.start();
        Assertions.assertTrue(latches[0].await(20, TimeUnit.SECONDS), "fixture: the release reaches the scheduler");
        // e.g. a setting change from another node, applied while the release is under way
        Thread start = new Thread(() -> manager.startChecker("900", null), "test-2475-start");
        start.start();
        awaitBlockedOrDone(start);
        latches[1].countDown();
        release.join(20000);
        start.join(20000);

        verify(scheduler, times(1)).scheduleAtFixedRate(eq(task), any(Date.class), eq(300000L));
        verify(scheduler, times(1)).scheduleAtFixedRate(eq(task), eq(900000L));
        verify(released, times(1)).cancel(false);
        verify(restarted, never()).cancel(anyBoolean());
        Assertions.assertSame(restarted, task.getScheduledFuture(), "the task holds its only live schedule");
    }

    /**
     * The schedule lock is node-wide, and a task's ScheduledFuture can be set by plugin code: a
     * cancel() that never returns must not hold the lock, or every other profile's start and stop
     * would wait for it.
     */
    @Test
    @Timeout(value = 60000, unit = TimeUnit.MILLISECONDS)
    public void testABlockingCancelDoesNotHoldTheScheduleLock() throws Exception {
        ThreadPoolTaskScheduler scheduler = mock(ThreadPoolTaskScheduler.class);
        final ThreadLocal<String> profile = ThreadLocal.withInitial(() -> "default");
        final GovHealthCheckManager manager;
        final GovHealthCheckTask stuckTask;
        final GovHealthCheckTask otherTask;
        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class);
                MockedStatic<AppUtil> app = mockStatic(AppUtil.class)) {
            host.when(HostManager::isVirtualHostEnabled).thenReturn(false);
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn("stuck");
            app.when(AppUtil::getApplicationContext).thenReturn(null);
            manager = new GovHealthCheckManager(scheduler, setupManagerWithInterval(null)) {
                @Override
                protected String getProfile() {
                    return profile.get();
                }
            };
            stuckTask = new GovHealthCheckTask(3600);
            otherTask = new GovHealthCheckTask(900);
        }
        manager.afterSingletonsInstantiated();

        final CountDownLatch inCancel = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        ScheduledFuture stuck = mock(ScheduledFuture.class);
        when(stuck.cancel(anyBoolean())).thenAnswer(i -> {
            inCancel.countDown();
            release.await(30, TimeUnit.SECONDS);
            return true;
        });
        stuckTask.setScheduledFuture(stuck);
        Thread stopper = new Thread(() -> {
            profile.set("stuck");
            manager.setTask(stuckTask);
            manager.stopChecker();
        }, "test-2475-stuck-stop");
        stopper.start();
        try {
            Assertions.assertTrue(inCancel.await(20, TimeUnit.SECONDS), "fixture: the cancel has started");
            Thread other = new Thread(() -> {
                profile.set("other");
                manager.setTask(otherTask);
                manager.startChecker("300", null);
                manager.stopChecker();
            }, "test-2475-other-profile");
            other.start();
            other.join(10000);
            Assertions.assertFalse(other.isAlive(), "another profile's start and stop must not wait for that cancel");
            verify(scheduler, times(1)).scheduleAtFixedRate(eq(otherTask), eq(300000L));
        } finally {
            release.countDown();
            stopper.join(20000);
        }
    }
}
