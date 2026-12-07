package org.joget.apps.form.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.joget.apps.form.model.FormRowSet;
import org.joget.commons.util.DynamicCacheElement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

public class FormOptionsCacheAspectSyncTest {

    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private final List<ScheduledFuture> scheduledSyncs = new ArrayList<ScheduledFuture>();

    @AfterEach
    public void tearDown() throws InterruptedException {
        // The aspect's registry of scheduled syncs is static: a sync left scheduled by one test
        // would still count as running for the next test of the same key in this JVM.
        for (ScheduledFuture future : scheduledSyncs) {
            future.cancel(false);
        }
        pool.shutdownNow();
        timer.shutdownNow();
        // a test whose fill no thread picked up leaves the threads taken to be busy
        FormOptionsCacheAspect.resetFillsBusy();
        pool.awaitTermination(5, TimeUnit.SECONDS);
        timer.awaitTermination(5, TimeUnit.SECONDS);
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
            scheduledSyncs.add(last);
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

    // a load that signals when it starts and runs until released
    private static class Gate implements FormOptionsCacheAspect.OptionsSync {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger runs = new AtomicInteger();

        public FormRowSet load() throws Exception {
            runs.incrementAndGet();
            started.countDown();
            release.await(10, TimeUnit.SECONDS);
            return null;
        }
    }

    private static class Counting implements FormOptionsCacheAspect.OptionsSync {
        final AtomicInteger runs = new AtomicInteger();

        public FormRowSet load() {
            runs.incrementAndGet();
            return null;
        }
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void askedForLoadRunsWhenNothingIsLoadingTheKey() {
        Counting mine = new Counting();
        AtomicInteger notified = new AtomicInteger();
        assertTrue(FormOptionsCacheAspect.runSyncOrNotify("w1", mine, notified::incrementAndGet));
        assertEquals(1, mine.runs.get());
        assertEquals(1, notified.get(), "told once, when the load it ran has ended");
        assertFalse(FormOptionsCacheAspect.keysInFlight().contains("w1"));
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void askedForLoadIsHandedToTheRunningLoadWithoutWaiting() throws Exception {
        Gate owner = new Gate();
        Future<?> ownerRun = runSyncAsync("w2", owner);
        assertTrue(owner.started.await(5, TimeUnit.SECONDS));
        assertTrue(FormOptionsCacheAspect.keysInFlight().contains("w2"));

        Counting mine = new Counting();
        final CountDownLatch notified = new CountDownLatch(1);
        long start = System.currentTimeMillis();
        assertTrue(FormOptionsCacheAspect.runSyncOrNotify("w2", mine, notified::countDown));
        assertTrue(System.currentTimeMillis() - start < 1000, "must not hold its thread while the other load runs");
        assertFalse(notified.await(300, TimeUnit.MILLISECONDS), "not notified before the load has ended");

        owner.release.countDown();
        assertTrue(notified.await(5, TimeUnit.SECONDS), "notified when the load ends");
        ownerRun.get(5, TimeUnit.SECONDS);
        assertEquals(0, mine.runs.get(), "it did not load");
        assertEquals(1, owner.runs.get(), "it did not ask for another run");
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void periodicSyncSkipsAKeyThatIsLoading() throws Exception {
        Gate owner = new Gate();
        Future<?> ownerRun = runSyncAsync("w4", owner);
        assertTrue(owner.started.await(5, TimeUnit.SECONDS));
        Counting periodic = new Counting();
        long start = System.currentTimeMillis();
        assertFalse(FormOptionsCacheAspect.runSyncUnlessRunning("w4", periodic));
        assertTrue(System.currentTimeMillis() - start < 1000, "returns at once");
        owner.release.countDown();
        ownerRun.get(5, TimeUnit.SECONDS);
        assertEquals(0, periodic.runs.get());
        assertEquals(1, owner.runs.get(), "no extra run was queued");

        assertTrue(FormOptionsCacheAspect.runSyncUnlessRunning("w4", periodic));
        assertEquals(1, periodic.runs.get());
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void loadRunningDuringASaveIsRunAgain() throws Exception {
        assertFalse(FormOptionsCacheAspect.rerunIfInFlight("w5"), "nothing to rerun when the key is not loading");

        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger runs = new AtomicInteger();
        Future<?> ownerRun = runSyncAsync("w5", new FormOptionsCacheAspect.OptionsSync() {
            public FormRowSet load() throws Exception {
                if (runs.incrementAndGet() == 1) {
                    started.countDown();
                    release.await(10, TimeUnit.SECONDS);
                }
                return null;
            }
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        assertTrue(FormOptionsCacheAspect.rerunIfInFlight("w5"));
        assertTrue(FormOptionsCacheAspect.rerunIfInFlight("w5"), "two saves during one load ask for one rerun");
        release.countDown();
        ownerRun.get(5, TimeUnit.SECONDS);
        assertEquals(2, runs.get());
        assertFalse(FormOptionsCacheAspect.keysInFlight().contains("w5"));
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void waitersOfALoadAskedToRunAgainWaitForTheRerun() throws Exception {
        final CountDownLatch firstStarted = new CountDownLatch(1);
        final CountDownLatch releaseFirst = new CountDownLatch(1);
        final CountDownLatch secondStarted = new CountDownLatch(1);
        final CountDownLatch releaseSecond = new CountDownLatch(1);
        final AtomicInteger runs = new AtomicInteger();
        Future<?> ownerRun = runSyncAsync("w7", new FormOptionsCacheAspect.OptionsSync() {
            public FormRowSet load() throws Exception {
                if (runs.incrementAndGet() == 1) {
                    firstStarted.countDown();
                    releaseFirst.await(10, TimeUnit.SECONDS);
                } else {
                    secondStarted.countDown();
                    releaseSecond.await(10, TimeUnit.SECONDS);
                }
                return null;
            }
        });
        assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
        CountDownLatch notified = new CountDownLatch(1);
        assertTrue(FormOptionsCacheAspect.runSyncOrNotify("w7", new Counting(), notified::countDown));
        // a save asks for another run while the first one is still loading
        assertTrue(FormOptionsCacheAspect.rerunIfInFlight("w7"));
        releaseFirst.countDown();
        try {
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
            // the first run cached nothing: told now, the waiter would load the options itself
            assertFalse(notified.await(300, TimeUnit.MILLISECONDS), "not told while the rerun is loading");
        } finally {
            releaseSecond.countDown();
        }
        assertTrue(notified.await(5, TimeUnit.SECONDS), "told once the rerun has ended");
        ownerRun.get(5, TimeUnit.SECONDS);
        assertEquals(2, runs.get());
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void waitersAreNotifiedWhenTheLoadFails() throws Exception {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        Future<?> ownerRun = runSyncAsync("w6", new FormOptionsCacheAspect.OptionsSync() {
            public FormRowSet load() throws Exception {
                started.countDown();
                release.await(10, TimeUnit.SECONDS);
                throw new IllegalStateException("load failed");
            }
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        final CountDownLatch notified = new CountDownLatch(2);
        assertTrue(FormOptionsCacheAspect.runSyncOrNotify("w6", new Counting(), new Runnable() {
            public void run() {
                notified.countDown();
                throw new IllegalStateException("a failing waiter must not stop the others");
            }
        }));
        assertTrue(FormOptionsCacheAspect.runSyncOrNotify("w6", new Counting(), notified::countDown));
        release.countDown();
        assertTrue(notified.await(5, TimeUnit.SECONDS));
        ownerRun.get(3, TimeUnit.SECONDS);
        assertFalse(FormOptionsCacheAspect.keysInFlight().contains("w6"));
    }

    // runs each asked-for fill on the pool, holding it until the test lets it go
    private class PoolDispatcher implements FormOptionsCacheAspect.FillDispatcher {
        final AtomicInteger dispatched = new AtomicInteger();
        final CountDownLatch release = new CountDownLatch(1);

        public void dispatch(final FormOptionsCacheAspect.Fill whenDone) {
            dispatched.incrementAndGet();
            pool.submit(new Runnable() {
                public void run() {
                    try {
                        release.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        whenDone.run();
                    }
                }
            });
        }
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void readersOfOneKeyShareOneBackgroundFillAndWaitForIt() throws Exception {
        final PoolDispatcher dispatcher = new PoolDispatcher();
        Future<?>[] readers = new Future<?>[5];
        for (int i = 0; i < readers.length; i++) {
            readers[i] = pool.submit(new Runnable() {
                public void run() {
                    FormOptionsCacheAspect.awaitFill("f1", dispatcher, 8000, 8000);
                }
            });
        }
        try {
            readers[0].get(300, TimeUnit.MILLISECONDS);
            fail("readers should wait while the fill runs");
        } catch (TimeoutException expected) {
            // still waiting
        }
        dispatcher.release.countDown();
        for (Future<?> reader : readers) {
            reader.get(5, TimeUnit.SECONDS);
        }
        assertEquals(1, dispatcher.dispatched.get(), "one fill for all readers");

        // the fill has ended, so the next miss asks for a new one
        FormOptionsCacheAspect.awaitFill("f1", dispatcher, 8000, 8000);
        assertEquals(2, dispatcher.dispatched.get());
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void readerGivesUpOnAFillThatHangs() throws Exception {
        PoolDispatcher dispatcher = new PoolDispatcher();
        try {
            long start = System.currentTimeMillis();
            FormOptionsCacheAspect.awaitFill("f2", dispatcher, 200, 200);
            long took = System.currentTimeMillis() - start;
            assertTrue(took >= 150 && took < 3000, "waited " + took + " ms");
        } finally {
            dispatcher.release.countDown();
        }
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void fillThatDiesWithAnErrorDoesNotLeaveTheKeyWaiting() {
        final AtomicInteger attempts = new AtomicInteger();
        FormOptionsCacheAspect.FillDispatcher broken = new FormOptionsCacheAspect.FillDispatcher() {
            public void dispatch(FormOptionsCacheAspect.Fill whenDone) {
                attempts.incrementAndGet();
                throw new NoClassDefFoundError("task class");
            }
        };
        long start = System.currentTimeMillis();
        FormOptionsCacheAspect.awaitFill("f4", broken, 8000, 8000);
        FormOptionsCacheAspect.awaitFill("f4", broken, 8000, 8000);
        assertTrue(System.currentTimeMillis() - start < 2000, "returns at once");
        assertEquals(2, attempts.get());
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void fillThatCannotStartDoesNotHoldReaders() {
        final AtomicInteger attempts = new AtomicInteger();
        FormOptionsCacheAspect.FillDispatcher rejecting = new FormOptionsCacheAspect.FillDispatcher() {
            public void dispatch(FormOptionsCacheAspect.Fill whenDone) {
                attempts.incrementAndGet();
                throw new IllegalStateException("scheduler is shut down");
            }
        };
        long start = System.currentTimeMillis();
        FormOptionsCacheAspect.awaitFill("f3", rejecting, 8000, 8000);
        FormOptionsCacheAspect.awaitFill("f3", rejecting, 8000, 8000);
        assertTrue(System.currentTimeMillis() - start < 2000, "returns at once");
        assertEquals(2, attempts.get(), "a failed start is not remembered");
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void readerDoesNotWaitOutAFillThatNoThreadPicksUp() {
        final FormOptionsCacheAspect.Fill[] queued = new FormOptionsCacheAspect.Fill[1];
        FormOptionsCacheAspect.FillDispatcher busy = new FormOptionsCacheAspect.FillDispatcher() {
            public void dispatch(FormOptionsCacheAspect.Fill fill) {
                // accepted, but every thread is busy with other loads
                queued[0] = fill;
            }
        };
        try {
            long start = System.currentTimeMillis();
            FormOptionsCacheAspect.awaitFill("f5", busy, 200, 8000);
            long took = System.currentTimeMillis() - start;
            assertTrue(took >= 150 && took < 3000, "waited " + took + " ms");
        } finally {
            queued[0].run();
        }
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void afterAFillNoThreadPickedUpReadersDoNotWaitForAThreadUntilOneIs() {
        final List<FormOptionsCacheAspect.Fill> queued = new ArrayList<FormOptionsCacheAspect.Fill>();
        FormOptionsCacheAspect.FillDispatcher busy = new FormOptionsCacheAspect.FillDispatcher() {
            public void dispatch(FormOptionsCacheAspect.Fill fill) {
                queued.add(fill);
            }
        };
        try {
            long start = System.currentTimeMillis();
            FormOptionsCacheAspect.awaitFill("b1", busy, 300, 8000);
            long first = System.currentTimeMillis() - start;
            assertTrue(first >= 250, "first reader waited " + first + " ms");
            // the other binders of the page: their loads are asked for, and not waited for. Each would
            // wait up to 3 s for a thread otherwise, so the bound is far from what a slow machine takes.
            start = System.currentTimeMillis();
            for (int i = 2; i <= 10; i++) {
                FormOptionsCacheAspect.awaitFill("b" + i, busy, 3000, 8000);
            }
            long rest = System.currentTimeMillis() - start;
            assertTrue(rest < 3000, "nine more readers took " + rest + " ms");
            assertEquals(10, queued.size());
            // a thread picks a load up: readers wait for a thread again
            queued.get(0).started();
            start = System.currentTimeMillis();
            FormOptionsCacheAspect.awaitFill("b11", busy, 300, 8000);
            long again = System.currentTimeMillis() - start;
            assertTrue(again >= 250, "waited " + again + " ms");
        } finally {
            for (FormOptionsCacheAspect.Fill fill : queued) {
                fill.run();
            }
        }
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void readerWaitsOnForAFillThatHasBeenPickedUp() throws Exception {
        final CountDownLatch release = new CountDownLatch(1);
        final FormOptionsCacheAspect.FillDispatcher started = new FormOptionsCacheAspect.FillDispatcher() {
            public void dispatch(final FormOptionsCacheAspect.Fill fill) {
                pool.submit(new Runnable() {
                    public void run() {
                        fill.started();
                        try {
                            release.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        } finally {
                            fill.run();
                        }
                    }
                });
            }
        };
        Future<?> reader = pool.submit(new Runnable() {
            public void run() {
                FormOptionsCacheAspect.awaitFill("f6", started, 200, 8000);
            }
        });
        try {
            reader.get(1000, TimeUnit.MILLISECONDS);
            fail("the reader should wait for a load that is running");
        } catch (TimeoutException expected) {
            // still waiting, well past the start wait
        }
        release.countDown();
        reader.get(5, TimeUnit.SECONDS);
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void readerStopsWaitingOnceTheOptionsAreCachedByAnotherLoad() throws Exception {
        final PoolDispatcher dispatcher = new PoolDispatcher();
        final CountDownLatch cachedElsewhere = new CountDownLatch(1);
        try {
            Future<?> reader = pool.submit(new Runnable() {
                public void run() {
                    FormOptionsCacheAspect.awaitFill("f7", dispatcher, new FormOptionsCacheAspect.FillCheck() {
                        public boolean filled() {
                            return cachedElsewhere.getCount() == 0;
                        }
                    }, 8000, 8000);
                }
            });
            try {
                reader.get(1200, TimeUnit.MILLISECONDS);
                fail("nothing is cached yet and the fill is still running");
            } catch (TimeoutException expected) {
                // still waiting
            }
            // another node caches the options while this node's fill is still running
            cachedElsewhere.countDown();
            reader.get(3, TimeUnit.SECONDS);
        } finally {
            dispatcher.release.countDown();
        }
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void readerGivesUpOnAFillThatWasPickedUpButHangs() {
        final CountDownLatch release = new CountDownLatch(1);
        FormOptionsCacheAspect.FillDispatcher hanging = new FormOptionsCacheAspect.FillDispatcher() {
            public void dispatch(final FormOptionsCacheAspect.Fill fill) {
                fill.started();
                pool.submit(new Runnable() {
                    public void run() {
                        try {
                            release.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        } finally {
                            fill.run();
                        }
                    }
                });
            }
        };
        try {
            long start = System.currentTimeMillis();
            FormOptionsCacheAspect.awaitFill("f8", hanging, 100, 700);
            long took = System.currentTimeMillis() - start;
            assertTrue(took >= 600 && took < 4000, "waited " + took + " ms");
        } finally {
            release.countDown();
        }
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void loadThatRunsHereReportsDoneAfterItsRerun() throws Exception {
        final CountDownLatch firstDone = new CountDownLatch(1);
        final CountDownLatch notified = new CountDownLatch(1);
        final AtomicInteger told = new AtomicInteger();
        final CountDownLatch releaseRerun = new CountDownLatch(1);
        final AtomicInteger runs = new AtomicInteger();
        final FormOptionsCacheAspect.OptionsSync sync = new FormOptionsCacheAspect.OptionsSync() {
            public org.joget.apps.form.model.FormRowSet load() throws Exception {
                if (runs.incrementAndGet() == 1) {
                    // a save asks for another run while this one is loading
                    assertTrue(FormOptionsCacheAspect.rerunIfInFlight("w8"));
                    firstDone.countDown();
                } else {
                    releaseRerun.await(10, TimeUnit.SECONDS);
                }
                return null;
            }
        };
        Future<Boolean> owner = pool.submit(new java.util.concurrent.Callable<Boolean>() {
            public Boolean call() {
                return FormOptionsCacheAspect.runSyncOrNotify("w8", sync, new Runnable() {
                    public void run() {
                        told.incrementAndGet();
                        notified.countDown();
                    }
                });
            }
        });
        try {
            assertTrue(firstDone.await(5, TimeUnit.SECONDS));
            assertFalse(notified.await(300, TimeUnit.MILLISECONDS), "not told while the rerun is loading");
            assertFalse(owner.isDone());
        } finally {
            releaseRerun.countDown();
        }
        assertTrue(notified.await(5, TimeUnit.SECONDS));
        assertTrue(owner.get(5, TimeUnit.SECONDS), "whenDone was taken over");
        assertEquals(2, runs.get());
        assertEquals(1, told.get(), "told once");
        assertFalse(FormOptionsCacheAspect.keysInFlight().contains("w8"));
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    public void readersAfterOneHasWaitedOutAHangingLoadDoNotWaitForIt() throws Exception {
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger dispatched = new AtomicInteger();
        FormOptionsCacheAspect.FillDispatcher hanging = new FormOptionsCacheAspect.FillDispatcher() {
            public void dispatch(final FormOptionsCacheAspect.Fill fill) {
                dispatched.incrementAndGet();
                fill.started();
                pool.submit(new Runnable() {
                    public void run() {
                        try {
                            release.await(15, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        } finally {
                            fill.run();
                        }
                    }
                });
            }
        };
        try {
            // a reader that joins the load before anyone has waited it out waits for it
            Future<?> early = pool.submit(new Runnable() {
                public void run() {
                    FormOptionsCacheAspect.awaitFill("h1", hanging, 100, 400);
                }
            });
            early.get(5, TimeUnit.SECONDS);
            // the load is still running: the readers after that do not wait for it at all, though
            // each would wait 8 s otherwise
            long start = System.currentTimeMillis();
            for (int i = 0; i < 5; i++) {
                FormOptionsCacheAspect.awaitFill("h1", hanging, 8000, 8000);
            }
            long took = System.currentTimeMillis() - start;
            assertTrue(took < 8000, "five readers took " + took + " ms");
            assertEquals(1, dispatched.get(), "no new load is asked for while that one runs");
        } finally {
            release.countDown();
        }
        // once it has ended, the next reader asks for a new load and waits for it again
        final CountDownLatch release2 = new CountDownLatch(1);
        FormOptionsCacheAspect.FillDispatcher quick = new FormOptionsCacheAspect.FillDispatcher() {
            public void dispatch(final FormOptionsCacheAspect.Fill fill) {
                dispatched.incrementAndGet();
                fill.started();
                pool.submit(new Runnable() {
                    public void run() {
                        try {
                            release2.await(15, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        } finally {
                            fill.run();
                        }
                    }
                });
            }
        };
        // the hanging load has ended once its Fill left the map; wait for that
        long until = System.currentTimeMillis() + 5000;
        Future<?> next = null;
        while (System.currentTimeMillis() < until) {
            int before = dispatched.get();
            next = pool.submit(new Runnable() {
                public void run() {
                    FormOptionsCacheAspect.awaitFill("h1", quick, 8000, 8000);
                }
            });
            Thread.sleep(200);
            if (dispatched.get() > before) {
                break;
            }
            next.get(5, TimeUnit.SECONDS);
        }
        try {
            next.get(300, TimeUnit.MILLISECONDS);
            fail("a new load is waited for again");
        } catch (TimeoutException expected) {
            // waiting
        } finally {
            release2.countDown();
        }
        next.get(5, TimeUnit.SECONDS);
    }
}
