package org.joget.apps.form.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Date;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.joget.apps.form.model.FormRowSet;
import org.joget.commons.util.DynamicCacheElement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

public class FormOptionsCacheAspectSyncTest {

    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();

    @AfterEach
    public void tearDown() {
        pool.shutdownNow();
        timer.shutdownNow();
    }

    // a load that counts its runs and, on its first run, waits until the test lets it go
    private static class BlockingLoad implements FormOptionsCacheAspect.OptionsSync {
        final AtomicInteger runs = new AtomicInteger();
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        public FormRowSet load() throws Exception {
            if (runs.incrementAndGet() == 1) {
                started.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("never released");
                }
            }
            return new FormRowSet();
        }
    }

    private Future<?> runSyncAsync(final String key, final FormOptionsCacheAspect.OptionsSync sync) {
        return pool.submit(new Runnable() {
            public void run() {
                FormOptionsCacheAspect.runSync(key, sync);
            }
        });
    }

    @Test
    public void slowLoadDoesNotBlockAnotherKey() throws Exception {
        BlockingLoad slow = new BlockingLoad();
        Future<?> slowRun = runSyncAsync("tenant1::slow", slow);
        assertTrue(slow.started.await(5, TimeUnit.SECONDS));

        final AtomicInteger fastRuns = new AtomicInteger();
        Future<?> fastRun = runSyncAsync("tenant2::fast", new FormOptionsCacheAspect.OptionsSync() {
            public FormRowSet load() {
                fastRuns.incrementAndGet();
                return new FormRowSet();
            }
        });
        fastRun.get(2, TimeUnit.SECONDS);
        assertEquals(1, fastRuns.get());

        slow.release.countDown();
        slowRun.get(5, TimeUnit.SECONDS);
    }

    @Test
    public void requestsDuringALoadOfTheSameKeyRunItOnceMore() throws Exception {
        BlockingLoad load = new BlockingLoad();
        Future<?> owner = runSyncAsync("k", load);
        assertTrue(load.started.await(5, TimeUnit.SECONDS));

        for (int i = 0; i < 3; i++) {
            // returns at once instead of waiting for, or running beside, the load in progress
            runSyncAsync("k", load).get(2, TimeUnit.SECONDS);
        }
        assertEquals(1, load.runs.get());

        load.release.countDown();
        owner.get(5, TimeUnit.SECONDS);
        assertEquals(2, load.runs.get(), "three requests during the load make one more load");
    }

    @Test
    public void failedLoadFreesTheKey() throws Exception {
        final AtomicInteger runs = new AtomicInteger();
        FormOptionsCacheAspect.OptionsSync failing = new FormOptionsCacheAspect.OptionsSync() {
            public FormRowSet load() {
                runs.incrementAndGet();
                throw new IllegalStateException("query failed");
            }
        };
        FormOptionsCacheAspect.runSync("bad", failing);
        FormOptionsCacheAspect.runSync("bad", failing);
        assertEquals(2, runs.get());
    }

    @Test
    public void errorIsLoggedAndFreesTheKey() {
        final AtomicInteger runs = new AtomicInteger();
        FormOptionsCacheAspect.OptionsSync erroring = new FormOptionsCacheAspect.OptionsSync() {
            public FormRowSet load() {
                runs.incrementAndGet();
                throw new LinkageError("plugin class");
            }
        };
        FormOptionsCacheAspect.runSync("err", erroring);
        FormOptionsCacheAspect.runSync("err", erroring);
        assertEquals(2, runs.get());
    }

    // a reload asked for during a load that then fails (e.g. after a save) must still run
    @Test
    public void loadAskedForDuringAFailingLoadStillRuns() throws Exception {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        Future<?> owner = runSyncAsync("k2", new FormOptionsCacheAspect.OptionsSync() {
            public FormRowSet load() throws Exception {
                started.countDown();
                release.await(10, TimeUnit.SECONDS);
                throw new LinkageError("plugin class");
            }
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        final AtomicInteger requested = new AtomicInteger();
        runSyncAsync("k2", new FormOptionsCacheAspect.OptionsSync() {
            public FormRowSet load() {
                requested.incrementAndGet();
                return new FormRowSet();
            }
        }).get(2, TimeUnit.SECONDS);
        release.countDown();
        owner.get(5, TimeUnit.SECONDS);
        assertEquals(1, requested.get());
    }

    // the load that runs again is the one asked for last, so it carries that caller's context
    @Test
    public void rerunUsesTheLatestRequestedLoad() throws Exception {
        BlockingLoad first = new BlockingLoad();
        Future<?> owner = runSyncAsync("k3", first);
        assertTrue(first.started.await(5, TimeUnit.SECONDS));
        final AtomicInteger older = new AtomicInteger();
        final AtomicInteger latest = new AtomicInteger();
        runSyncAsync("k3", new FormOptionsCacheAspect.OptionsSync() {
            public FormRowSet load() {
                older.incrementAndGet();
                return null;
            }
        }).get(2, TimeUnit.SECONDS);
        runSyncAsync("k3", new FormOptionsCacheAspect.OptionsSync() {
            public FormRowSet load() {
                latest.incrementAndGet();
                return null;
            }
        }).get(2, TimeUnit.SECONDS);
        first.release.countDown();
        owner.get(5, TimeUnit.SECONDS);
        assertEquals(1, first.runs.get());
        assertEquals(0, older.get());
        assertEquals(1, latest.get());
    }

    // every tenant's binders share this class, so a class-wide lock on these stalls all of them
    @Test
    public void syncMethodsTakeNoClassLock() throws Exception {
        for (Method m : FormOptionsCacheAspect.class.getDeclaredMethods()) {
            String n = m.getName();
            if (n.equals("syncOptionsCache") || n.equals("startSyncCache") || n.equals("syncPaused") || n.equals("runSync")) {
                assertFalse(Modifier.isSynchronized(m.getModifiers()), n + " must not be synchronized");
            }
        }
    }

    @Test
    public void idleMarkerCountsFromTheLastUseNotTheLastRead() {
        long used = 1_000_000L;
        DynamicCacheElement marker = new DynamicCacheElement(new Date(used), 10L);
        assertTrue(FormOptionsCacheAspect.lastActiveWithinIdle(marker, used + 9_999));
        // the sync task reading the marker every few seconds must not keep it active
        assertFalse(FormOptionsCacheAspect.lastActiveWithinIdle(marker, used + 10_000));
        assertFalse(FormOptionsCacheAspect.lastActiveWithinIdle(marker, used + 60_000));
    }

    @Test
    public void idleMarkerWithoutAnIdleSettingUsesTheDefault20Seconds() {
        long used = 1_000_000L;
        DynamicCacheElement marker = new DynamicCacheElement(new Date(used), 0L);
        assertTrue(FormOptionsCacheAspect.lastActiveWithinIdle(marker, used + 19_999));
        assertFalse(FormOptionsCacheAspect.lastActiveWithinIdle(marker, used + 20_000));
    }

    @Test
    public void missingIdleMarkerMeansPaused() {
        assertFalse(FormOptionsCacheAspect.lastActiveWithinIdle(null, 0));
        assertFalse(FormOptionsCacheAspect.lastActiveWithinIdle(new DynamicCacheElement(null, 10L), 0));
    }

    // schedules a sync that never runs during the test, and counts how often it was asked to
    private class CountingScheduler implements FormOptionsCacheAspect.SyncScheduler {
        final AtomicInteger scheduled = new AtomicInteger();
        ScheduledFuture last;

        public ScheduledFuture schedule() {
            scheduled.incrementAndGet();
            last = timer.scheduleAtFixedRate(new Runnable() {
                public void run() {
                }
            }, 1, 1, TimeUnit.HOURS);
            return last;
        }
    }

    private static FormOptionsCacheAspect.IdleCheck idle(final boolean idle) {
        return new FormOptionsCacheAspect.IdleCheck() {
            public boolean idle() {
                return idle;
            }
        };
    }

    @Test
    public void startWhileASyncRunsSchedulesNothing() {
        CountingScheduler scheduler = new CountingScheduler();
        assertTrue(FormOptionsCacheAspect.scheduleUnlessRunning("dup", scheduler));
        assertFalse(FormOptionsCacheAspect.scheduleUnlessRunning("dup", scheduler));
        assertEquals(1, scheduler.scheduled.get());
    }

    @Test
    public void activeSyncKeepsRunning() {
        CountingScheduler scheduler = new CountingScheduler();
        FormOptionsCacheAspect.scheduleUnlessRunning("active", scheduler);
        assertFalse(FormOptionsCacheAspect.stopIfIdle("active", scheduler.last, idle(false)));
        assertFalse(scheduler.last.isCancelled());
    }

    @Test
    public void startAfterTheSyncStoppedSchedulesAgain() {
        CountingScheduler scheduler = new CountingScheduler();
        FormOptionsCacheAspect.scheduleUnlessRunning("restart", scheduler);
        ScheduledFuture first = scheduler.last;
        assertTrue(FormOptionsCacheAspect.stopIfIdle("restart", first, idle(true)));
        assertTrue(first.isCancelled());
        // a use after the pause refreshes the idle marker, but the sync must still be started again
        assertTrue(FormOptionsCacheAspect.scheduleUnlessRunning("restart", scheduler));
        assertEquals(2, scheduler.scheduled.get());
    }

    @Test
    public void startDuringTheIdleCheckKeepsTheSync() {
        final CountingScheduler scheduler = new CountingScheduler();
        FormOptionsCacheAspect.scheduleUnlessRunning("racing", scheduler);
        ScheduledFuture running = scheduler.last;
        boolean stopped = FormOptionsCacheAspect.stopIfIdle("racing", running, new FormOptionsCacheAspect.IdleCheck() {
            public boolean idle() {
                // a request starts the binder after the sync read an old idle marker
                FormOptionsCacheAspect.scheduleUnlessRunning("racing", scheduler);
                return true;
            }
        });
        assertFalse(stopped);
        assertFalse(running.isCancelled());
        assertEquals(1, scheduler.scheduled.get());
    }

    @Test
    public void idleSyncWhoseFutureIsNotHandedOverYetSkipsTheRun() {
        CountingScheduler scheduler = new CountingScheduler();
        FormOptionsCacheAspect.scheduleUnlessRunning("early", scheduler);
        assertTrue(FormOptionsCacheAspect.stopIfIdle("early", null, idle(true)));
        // still registered, so the next run can cancel it and no second sync starts meanwhile
        assertFalse(FormOptionsCacheAspect.scheduleUnlessRunning("early", scheduler));
        assertTrue(FormOptionsCacheAspect.stopIfIdle("early", scheduler.last, idle(true)));
        assertTrue(scheduler.last.isCancelled());
    }
}
