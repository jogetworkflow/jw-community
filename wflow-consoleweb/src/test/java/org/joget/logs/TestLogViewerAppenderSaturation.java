package org.joget.logs;

import java.io.File;
import java.io.Writer;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression coverage for the writer-open pool's rejection policy, which was initially
 * {@code CallerRunsPolicy}: that runs a rejected task synchronously on the calling thread BEFORE
 * {@code submit()} even returns -- bypassing {@code future.get(timeout)} entirely and re-introducing an unbounded block
 * on the caller (which can be a thread holding the Cloud datasource's per-profile lock,
 * via the {@code LogUtil} re-entrant call chain). The fix switched to the default
 * {@code AbortPolicy} plus an explicit {@code RejectedExecutionException} catch.
 *
 * These two tests need {@code WRITER_OPEN_MAX_THREADS} pinned to a small, exact value
 * ({@code -Dwflow.logviewer.writerOpenMaxThreads=2}) to saturate the pool deterministically with
 * only two filler tasks. That system property is read once into a {@code static final} field the
 * first time {@link LogViewerAppender} loads in this JVM fork, so it only takes effect if this
 * class is the first to touch {@code LogViewerAppender} in its Surefire fork. The module's
 * Surefire configuration runs every test class in a fork of its own ({@code reuseForks=false}) for
 * this reason. If the pinned value is still not observed (e.g. a run with forks reused), the tests
 * skip via {@link Assume} rather than assert against a configuration this class did not control.
 */
public class TestLogViewerAppenderSaturation {

    private static boolean poolSizeAsExpected;

    private static File tempHome;

    /** Removes the temporary wflow home this class made. Best effort. */
    @AfterAll
    public static void deleteTempHome() {
        if (tempHome == null) {
            return;
        }
        try (java.util.stream.Stream<java.nio.file.Path> paths = Files.walk(tempHome.toPath())) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        } catch (java.io.IOException | java.io.UncheckedIOException e) {
            // leftovers in the temp folder only
        }
    }

    @BeforeAll
    public static void configureAndCheck() throws Exception {
        System.setProperty("wflow.logviewer.writerOpenMaxThreads", "2");
        tempHome = Files.createTempDirectory("lva-sat-junit-").toFile();
        System.setProperty("wflow.home", tempHome.getAbsolutePath());

        Field f = LogViewerAppender.class.getDeclaredField("WRITER_OPEN_MAX_THREADS");
        f.setAccessible(true);
        int actual = f.getInt(null);
        poolSizeAsExpected = (actual == 2);
    }

    private static Future<?> submitFiller(CountDownLatch entered, CountDownLatch release) {
        return LogViewerAppender.writerOpenExecutor().submit((java.util.concurrent.Callable<Void>) () -> {
            entered.countDown();
            release.await();
            return null;
        });
    }

    /**
     * Load-bearing: passes with AbortPolicy; fails (stays blocked past the
     * assertion window) against a CallerRunsPolicy-reinstated copy, since CallerRunsPolicy would
     * run the 3rd call's task synchronously on the calling thread instead of rejecting it.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testThirdDistinctKeyNotBlockedWhenPoolSaturated() throws Exception {
        Assumptions.assumeTrue(poolSizeAsExpected, "requires isolated run so WRITER_OPEN_MAX_THREADS=2 actually took effect "
                + "(mvn test -Dtest=TestLogViewerAppenderSaturation)");

        CountDownLatch filler1Entered = new CountDownLatch(1);
        CountDownLatch filler2Entered = new CountDownLatch(1);
        CountDownLatch releaseFillers = new CountDownLatch(1);
        Future<?> f1 = submitFiller(filler1Entered, releaseFillers);
        Future<?> f2 = submitFiller(filler2Entered, releaseFillers);
        assertTrue(filler1Entered.await(5, TimeUnit.SECONDS));
        assertTrue(filler2Entered.await(5, TimeUnit.SECONDS));

        // Pool (max=2) is now fully occupied by the two filler tasks.
        LogViewerAppender appender = LogViewerAppender.createAppender("SAT", null, null);
        String appId = "thirdDistinctKey";
        new File(LogViewerAppender.getFileName(appId, null)).getParentFile().mkdirs();

        long t0 = System.nanoTime();
        Writer result = appender.getWriter(appId); // must be rejected (AbortPolicy), not run on this thread
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000;

        releaseFillers.countDown();
        f1.get(5, TimeUnit.SECONDS);
        f2.get(5, TimeUnit.SECONDS);

        assertTrue(elapsedMs < 3000, "a saturated pool must reject immediately (AbortPolicy), not run the task "
                + "synchronously on the caller (CallerRunsPolicy): took " + elapsedMs + "ms");
        assertNull(result, "a rejected open() must return null (dropped), not silently succeed out-of-band");
    }

    /**
     * Load-bearing: fails against a fire-and-forget removal listener, which silently dropped the
     * close on RejectedExecutionException, leaking a file descriptor under pool saturation.
     * Passes against closeBounded(), which hands a rejected close to a fallback thread
     * ({@code startFallbackClose}) instead.
     *
     * The removal listener itself is dispatched asynchronously
     * (onto the separate {@code removalDispatchExecutor}, not {@code writerOpenExecutor} --
     * dispatching onto the SAME pool this test saturates would let the dispatch itself be
     * rejected before the listener ever ran at all, silently dropping the close again; this is
     * exactly what this test would also have caught had that mistake been made instead). Because
     * the close no longer completes synchronously within {@code invalidate()}, this test polls for
     * {@code closed[0]} rather than asserting immediately after it returns.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testRemovalListenerClosesWriterEvenWhenPoolSaturated() throws Exception {
        Assumptions.assumeTrue(poolSizeAsExpected, "requires isolated run so WRITER_OPEN_MAX_THREADS=2 actually took effect "
                + "(mvn test -Dtest=TestLogViewerAppenderSaturation)");

        CountDownLatch filler1Entered = new CountDownLatch(1);
        CountDownLatch filler2Entered = new CountDownLatch(1);
        CountDownLatch releaseFillers = new CountDownLatch(1);
        Future<?> f1 = submitFiller(filler1Entered, releaseFillers);
        Future<?> f2 = submitFiller(filler2Entered, releaseFillers);
        assertTrue(filler1Entered.await(5, TimeUnit.SECONDS));
        assertTrue(filler2Entered.await(5, TimeUnit.SECONDS));

        LogViewerAppender appender = LogViewerAppender.createAppender("SAT2", null, null);
        final CountDownLatch closedLatch = new CountDownLatch(1);
        Writer trackedWriter = new Writer() {
            @Override public void write(char[] cbuf, int off, int len) { }
            @Override public void flush() { }
            @Override public void close() {
                closedLatch.countDown();
            }
        };
        appender.getCache().put("saturated-removal-key", trackedWriter);

        // Pool is fully occupied -- the removal listener's close submission must be rejected, and
        // must fall back to closing directly rather than leaking the descriptor. The listener
        // itself now runs asynchronously (see class javadoc), so this returns before the close
        // necessarily has.
        appender.getCache().invalidate("saturated-removal-key");

        releaseFillers.countDown();
        f1.get(5, TimeUnit.SECONDS);
        f2.get(5, TimeUnit.SECONDS);

        assertTrue(closedLatch.await(10, TimeUnit.SECONDS),
                "writer must be closed even when the pool was saturated at eviction time");
    }

    /**
     * Under pool saturation every dropped operation used to print a stderr line on the logging
     * thread. Load-bearing: against that code each of the five writes below prints one.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testSaturationIsReportedOncePerWindow() throws Exception {
        Assumptions.assumeTrue(poolSizeAsExpected, "requires isolated run so WRITER_OPEN_MAX_THREADS=2 actually took effect "
                + "(mvn test -Dtest=TestLogViewerAppenderSaturation)");

        CountDownLatch filler1Entered = new CountDownLatch(1);
        CountDownLatch filler2Entered = new CountDownLatch(1);
        CountDownLatch releaseFillers = new CountDownLatch(1);
        Future<?> f1 = submitFiller(filler1Entered, releaseFillers);
        Future<?> f2 = submitFiller(filler2Entered, releaseFillers);
        java.io.PrintStream originalErr = System.err;
        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        try {
            assertTrue(filler1Entered.await(5, TimeUnit.SECONDS));
            assertTrue(filler2Entered.await(5, TimeUnit.SECONDS));
            System.setErr(new java.io.PrintStream(captured, true));
            LogViewerAppender.lastSaturationReport.set(0L);
            for (int i = 0; i < 5; i++) {
                assertFalse(LogViewerAppender.writeBounded(new java.io.StringWriter(), "line"));
            }
        } finally {
            System.setErr(originalErr);
            releaseFillers.countDown();
            f1.get(5, TimeUnit.SECONDS);
            f2.get(5, TimeUnit.SECONDS);
        }
        int lines = 0;
        for (String line : captured.toString().split("\\n")) {
            if (line.contains("pool saturated")) {
                lines++;
            }
        }
        assertEquals(1, lines, "saturation must be reported exactly once per window");
    }

    /**
     * When both the dispatch queue and the writer pool are full, the removal close used to run
     * inline on the thread that triggered the removal, and with the writer pool full it closes
     * with no timeout -- on what can be a logging thread. Load-bearing: against that code the
     * invalidate() below blocks on the stuck close.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testRemovalCloseNeverRunsOnTheTriggeringThreadWhenBothPoolsAreFull() throws Exception {
        Assumptions.assumeTrue(poolSizeAsExpected, "requires isolated run so WRITER_OPEN_MAX_THREADS=2 actually took effect "
                + "(mvn test -Dtest=TestLogViewerAppenderSaturation)");

        TestLogViewerAppenderConcurrency.awaitRemovalDispatchIdle();
        // the close below needs a free close thread: none may be left running by earlier tests
        TestLogViewerAppenderConcurrency.awaitFallbackClosesAndWriterPoolIdle();
        CountDownLatch filler1Entered = new CountDownLatch(1);
        CountDownLatch filler2Entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<?> f1 = submitFiller(filler1Entered, release);
        Future<?> f2 = submitFiller(filler2Entered, release);
        final CountDownLatch closeEntered = new CountDownLatch(1);
        Writer stuck = new java.io.StringWriter() {
            @Override
            public void close() {
                closeEntered.countDown();
                com.google.common.util.concurrent.Uninterruptibles.awaitUninterruptibly(release);
            }
        };
        try {
            assertTrue(filler1Entered.await(5, TimeUnit.SECONDS));
            assertTrue(filler2Entered.await(5, TimeUnit.SECONDS));
            TestLogViewerAppenderConcurrency.saturateRemovalDispatch(release);

            LogViewerAppender appender = LogViewerAppender.createAppender("SAT2", null, null);
            appender.getCache().put("both-pools-full-key", stuck);
            long t0 = System.nanoTime();
            appender.getCache().invalidate("both-pools-full-key");
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000;

            assertTrue(closeEntered.await(5, TimeUnit.SECONDS), "the close must still happen");
            assertTrue(elapsedMs < 1000,
                    "invalidate() must not run the stuck close itself, took " + elapsedMs + "ms");
        } finally {
            release.countDown();
            f1.get(5, TimeUnit.SECONDS);
            f2.get(5, TimeUnit.SECONDS);
        }
    }

    /**
     * With the writer pool saturated, closeBounded() used to close directly on the calling
     * thread with no timeout -- a logging, rollover or shutdown thread. Load-bearing: against
     * that code the call below blocks until the close is released.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testCloseWithSaturatedPoolDoesNotBlockTheCaller() throws Exception {
        Assumptions.assumeTrue(poolSizeAsExpected, "requires isolated run so WRITER_OPEN_MAX_THREADS=2 actually took effect "
                + "(mvn test -Dtest=TestLogViewerAppenderSaturation)");

        CountDownLatch filler1Entered = new CountDownLatch(1);
        CountDownLatch filler2Entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<?> f1 = submitFiller(filler1Entered, release);
        Future<?> f2 = submitFiller(filler2Entered, release);
        Writer stuck = new java.io.StringWriter() {
            @Override
            public void close() {
                com.google.common.util.concurrent.Uninterruptibles.awaitUninterruptibly(release);
            }
        };
        LogViewerAppender appender = LogViewerAppender.createAppender("SAT3", null, null);
        Thread closer = new Thread(() -> appender.closeBounded(stuck), "saturated-closer");
        try {
            assertTrue(filler1Entered.await(5, TimeUnit.SECONDS));
            assertTrue(filler2Entered.await(5, TimeUnit.SECONDS));
            closer.start();
            closer.join(LogViewerAppender.WRITER_OPEN_TIMEOUT_SECONDS * 1000L + 3000);
            assertFalse(closer.isAlive(),
                    "closeBounded() must return within its timeout even when it has to fall back");
        } finally {
            release.countDown();
            closer.join(5000);
            f1.get(5, TimeUnit.SECONDS);
            f2.get(5, TimeUnit.SECONDS);
        }
    }
}
