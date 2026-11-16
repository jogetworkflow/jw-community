package org.joget.logs;

import java.io.File;
import java.io.FileInputStream;
import java.io.Writer;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.joget.commons.util.SecurityUtil;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression coverage for issue #2280's primary finding: an unbounded Guava {@code LoadingCache}
 * load in {@link LogViewerAppender} could block every subsequent same-key caller forever, and so
 * could the per-line {@code write()}/{@code flush()} path and the cache's synchronous
 * removal-listener {@code close()}.
 *
 * Self-configures {@code wflow.home} unconditionally in a static initializer (see
 * {@link org.joget.commons.util.SetupManager}'s static field resolution) so this runs correctly
 * under a plain {@code mvn test} with no external {@code -D} flags.
 */
public class TestLogViewerAppenderConcurrency {

    private static final File TEMP_HOME;

    static {
        try {
            TEMP_HOME = Files.createTempDirectory("lva-junit-").toFile();
            System.setProperty("wflow.home", TEMP_HOME.getAbsolutePath());
            // Other test classes call this class's static helpers, which runs this block in their
            // JVM without running its @AfterClass.
            Runtime.getRuntime().addShutdownHook(new Thread(TestLogViewerAppenderConcurrency::deleteTempHome));
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * Removes the temporary wflow home with every log file and FIFO the tests made in it. Best
     * effort: a rollover still in flight may remove an entry while the walk runs.
     */
    @AfterAll
    public static void deleteTempHome() {
        try (java.util.stream.Stream<java.nio.file.Path> paths = Files.walk(TEMP_HOME.toPath())) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        } catch (java.io.IOException | java.io.UncheckedIOException e) {
            // leftovers in the temp folder only
        }
    }

    private static LogViewerAppender newAppender() {
        return LogViewerAppender.createAppender("TEST", null, null);
    }

    /** Like BlockableWriter, but ignores interrupts while blocked, as blocking file I/O does. */
    private static class UninterruptibleWriter extends Writer {
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger writeCount = new AtomicInteger();
        /** Calls that reached this writer, counted before Writer's own lock is taken. */
        final AtomicInteger arrivals = new AtomicInteger();

        @Override
        public void write(String str) throws java.io.IOException {
            arrivals.incrementAndGet();
            super.write(str);
        }

        @Override
        public void write(char[] cbuf, int off, int len) {
            writeCount.incrementAndGet();
            com.google.common.util.concurrent.Uninterruptibles.awaitUninterruptibly(release);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    /**
     * Skips the test where symbolic links cannot be created (Windows without Developer Mode or
     * administrator rights). Called first, before the test creates any files.
     */
    static void assumeLinksCanBeCreated() throws java.io.IOException {
        java.nio.file.Path dir = Files.createTempDirectory("link-probe-");
        java.nio.file.Path link = dir.resolve("link");
        try {
            Files.createSymbolicLink(link, dir.resolve("target"));
        } catch (java.io.IOException | UnsupportedOperationException e) {
            Assumptions.abort("symbolic links cannot be created here" + ": " + e);
        } finally {
            Files.deleteIfExists(link);
            Files.delete(dir);
        }
    }

    /** Creates a FIFO at {@code f}, or skips the test on Windows or where mkfifo is unavailable. */
    static void makeFifoOrSkip(File f) throws Exception {
        // An MSYS or Cygwin mkfifo on a Windows PATH succeeds, but Java opens what it makes as a plain file.
        Assumptions.assumeFalse(System.getProperty("os.name").startsWith("Windows"), "needs a POSIX FIFO");
        int rc;
        try {
            ProcessBuilder pb = new ProcessBuilder("mkfifo", f.getAbsolutePath());
            pb.inheritIO();
            rc = pb.start().waitFor();
        } catch (java.io.IOException noMkfifo) {
            rc = -1;
        }
        Assumptions.assumeTrue(rc == 0, "needs mkfifo");
    }

    /** A Writer that only counts close() calls. */
    private static class CountingWriter extends Writer {
        final AtomicInteger closeCount = new AtomicInteger();

        @Override
        public void write(char[] cbuf, int off, int len) {
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
            closeCount.incrementAndGet();
        }
    }

    /**
     * Waits until no earlier test still has tasks on the shared static dispatch pool, so a test
     * that fills it is not rejected by leftovers.
     */
    static void awaitRemovalDispatchIdle() throws InterruptedException {
        java.util.concurrent.ThreadPoolExecutor pool = (java.util.concurrent.ThreadPoolExecutor) LogViewerAppender.removalDispatchExecutor();
        long deadline = System.currentTimeMillis() + 15000;
        while ((pool.getActiveCount() > 0 || !pool.getQueue().isEmpty()) && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
    }

    /**
     * Waits until no fallback close thread is running and the writer I/O pool is idle, failing
     * if leftovers of earlier tests are still there after 30 seconds.
     */
    static void awaitFallbackClosesAndWriterPoolIdle() throws InterruptedException {
        java.util.concurrent.ThreadPoolExecutor pool = (java.util.concurrent.ThreadPoolExecutor) LogViewerAppender.writerOpenExecutor();
        long deadline = System.currentTimeMillis() + 30000;
        while ((LogViewerAppender.fallbackCloseThreads.get() > 0 || pool.getActiveCount() > 0 || !pool.getQueue().isEmpty())
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertEquals(0, LogViewerAppender.fallbackCloseThreads.get(), "close threads left running by earlier tests");
        assertEquals(0, pool.getActiveCount() + pool.getQueue().size(), "writer I/O left running by earlier tests");
    }

    /**
     * Fills the shared dispatch pool: every worker running a blocker and the queue full. A
     * rejection alone is not enough -- a worker still idle in poll() then drains a slot -- so
     * this keeps refilling until all workers are blocked.
     */
    static void saturateRemovalDispatch(final CountDownLatch release) throws InterruptedException {
        final AtomicInteger running = new AtomicInteger();
        Runnable blocker = () -> {
            running.incrementAndGet();
            com.google.common.util.concurrent.Uninterruptibles.awaitUninterruptibly(release);
        };
        long deadline = System.currentTimeMillis() + 10000;
        while (System.currentTimeMillis() < deadline) {
            try {
                LogViewerAppender.removalDispatchExecutor().execute(blocker);
            } catch (java.util.concurrent.RejectedExecutionException full) {
                if (running.get() >= LogViewerAppender.REMOVAL_DISPATCH_THREADS) {
                    return;
                }
                Thread.sleep(5);
            }
        }
        fail("could not saturate the removal dispatch pool");
    }

    private static File writeOversizedLog(String filename) throws java.io.IOException {
        File currentFile = new File(filename);
        currentFile.getParentFile().mkdirs();
        try (java.io.FileWriter fw = new java.io.FileWriter(currentFile)) {
            char[] filler = new char[LogViewerAppender.MAX_FILESIZE + 10];
            java.util.Arrays.fill(filler, 'x');
            fw.write(filler);
        }
        return currentFile;
    }

    /** A Writer stub whose write()/flush()/close() block until explicitly released -- used to
     * deterministically exercise the bounded-executor paths without depending on OS-level FIFO
     * buffer sizes for write()/flush() specifically (only the open() path is FIFO-based here). */
    private static class BlockableWriter extends Writer {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger writeCount = new AtomicInteger();
        volatile boolean writeCalled, flushCalled, closeCalled;

        @Override
        public void write(char[] cbuf, int off, int len) throws java.io.IOException {
            writeCalled = true;
            writeCount.incrementAndGet();
            block();
        }

        @Override
        public void flush() throws java.io.IOException {
            flushCalled = true;
            block();
        }

        @Override
        public void close() throws java.io.IOException {
            closeCalled = true;
            block();
        }

        private void block() {
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException ignored) {
            }
        }
    }

    /**
     * Positive control: a stuck same-key loader (FIFO-blocked FileOutputStream open, real and
     * unmodified) must unblock a concurrent same-key caller within the bounded timeout rather than
     * hanging indefinitely. Load-bearing: hangs (JUnit test timeout) against the pre-fix code.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testStuckSameKeyLoadIsBoundedByTimeout() throws Exception {
        LogViewerAppender appender = newAppender();
        String appId = "stuckSameKey";
        String filename = LogViewerAppender.getFileName(appId, null);
        File f = new File(filename);
        f.getParentFile().mkdirs();

        makeFifoOrSkip(f);

        CountDownLatch loaderEntered = new CountDownLatch(1);
        Thread loaderThread = new Thread(() -> {
            loaderEntered.countDown();
            appender.getWriter(appId); // blocks inside the loader's FileOutputStream open()
        }, "stuck-loader");

        AtomicLong secondCallMs = new AtomicLong(-1);
        Thread followerThread = new Thread(() -> {
            long t0 = System.nanoTime();
            appender.getWriter(appId); // same key -- must queue on the loader's Future
            secondCallMs.set((System.nanoTime() - t0) / 1_000_000);
        }, "same-key-follower");

        loaderThread.start();
        loaderEntered.await();
        Thread.sleep(300);

        followerThread.start();
        followerThread.join(15000);

        // Release the (still-blocked pre-fix, or already-timed-out post-fix) loader so the JVM
        // can exit cleanly either way.
        try (FileInputStream reader = new FileInputStream(f)) {
            // opening the read end unblocks the writer's open()
        }
        loaderThread.join(5000);

        assertTrue(secondCallMs.get() >= 0, "follower must have completed (not still blocked)");
        assertTrue(secondCallMs.get() < 15000, "follower's call must be bounded by the writer-open timeout, not the full FIFO hold: took "
                + secondCallMs.get() + "ms");
    }

    /**
     * A stuck key must not block an unrelated key's getWriter() call, as getWriter()'s former
     * instance-wide synchronized modifier did.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testStuckKeyDoesNotBlockDifferentKey() throws Exception {
        LogViewerAppender appender = newAppender();

        String stuckAppId = "crossKeyStuck";
        String stuckFilename = LogViewerAppender.getFileName(stuckAppId, null);
        File stuckFile = new File(stuckFilename);
        stuckFile.getParentFile().mkdirs();
        makeFifoOrSkip(stuckFile);

        String otherAppId = "crossKeyOther";
        new File(LogViewerAppender.getFileName(otherAppId, null)).getParentFile().mkdirs();

        CountDownLatch loaderEntered = new CountDownLatch(1);
        Thread stuckThread = new Thread(() -> {
            loaderEntered.countDown();
            appender.getWriter(stuckAppId);
        }, "stuck-loader-crosskey");

        AtomicLong otherCallMs = new AtomicLong(-1);
        Thread otherThread = new Thread(() -> {
            long t0 = System.nanoTime();
            appender.getWriter(otherAppId);
            otherCallMs.set((System.nanoTime() - t0) / 1_000_000);
        }, "other-key-caller");

        stuckThread.start();
        loaderEntered.await();
        Thread.sleep(300);

        otherThread.start();
        otherThread.join(3000);

        long observedOtherCallMs = otherCallMs.get();

        try (FileInputStream reader = new FileInputStream(stuckFile)) {
        }
        stuckThread.join(15000);

        assertTrue(observedOtherCallMs >= 0, "a different key's getWriter() must not be blocked by a stuck key");
        assertTrue(observedOtherCallMs < 1000,
                "other-key call should be fast (well under 1s): took " + observedOtherCallMs + "ms");
    }

    /**
     * Legitimate (non-stuck) concurrent burst across many distinct keys must all succeed -- the
     * writer-open pool cap must be sized comfortably above realistic concurrency, not just above
     * zero.
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testConcurrentDistinctKeysAllSucceed() throws Exception {
        LogViewerAppender appender = newAppender();
        int keyCount = 15;
        int threadsPerKey = 2;
        AtomicInteger nonNullWriters = new AtomicInteger(0);
        CountDownLatch done = new CountDownLatch(keyCount * threadsPerKey);

        for (int k = 0; k < keyCount; k++) {
            String appId = "burstKey" + k;
            new File(LogViewerAppender.getFileName(appId, null)).getParentFile().mkdirs();
            for (int t = 0; t < threadsPerKey; t++) {
                Thread th = new Thread(() -> {
                    try {
                        if (appender.getWriter(appId) != null) {
                            nonNullWriters.incrementAndGet();
                        }
                    } finally {
                        done.countDown();
                    }
                });
                th.start();
            }
        }
        assertTrue(done.await(20, TimeUnit.SECONDS));
        assertEquals(keyCount * threadsPerKey,
                nonNullWriters.get(), "every legitimate concurrent call should succeed (no needless pool-cap rejections)");
    }

    /**
     * The per-log-line write() path must be bounded the same way open() is -- a hung write must
     * not block the calling (logging) thread forever. Load-bearing: hangs against the pre-fix
     * code, which called {@code writer.write(...)} directly with no bound at all.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testWriteIsBoundedByTimeout() throws Exception {
        BlockableWriter stuck = new BlockableWriter();
        Thread caller = new Thread(() -> LogViewerAppender.writeBounded(stuck, "some log line"));
        long t0 = System.nanoTime();
        caller.start();
        assertTrue(stuck.entered.await(5, TimeUnit.SECONDS), "write() must have actually been invoked");
        caller.join(15000);
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000;
        stuck.release.countDown();

        assertFalse(caller.isAlive(), "calling thread must not still be blocked in write()");
        assertTrue(elapsedMs < 15000,
                "write() must be bounded by the writer-open timeout, not hang forever: took " + elapsedMs + "ms");
    }

    /**
     * Same as above, for flush(). Load-bearing: hangs against the pre-fix code.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testFlushIsBoundedByTimeout() throws Exception {
        BlockableWriter stuck = new BlockableWriter();
        Thread caller = new Thread(() -> LogViewerAppender.flushBounded(stuck));
        long t0 = System.nanoTime();
        caller.start();
        assertTrue(stuck.entered.await(5, TimeUnit.SECONDS), "flush() must have actually been invoked");
        caller.join(15000);
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000;
        stuck.release.countDown();

        assertFalse(caller.isAlive(), "calling thread must not still be blocked in flush()");
        assertTrue(elapsedMs < 15000,
                "flush() must be bounded by the writer-open timeout, not hang forever: took " + elapsedMs + "ms");
    }

    /**
     * The cache's removal listener used to call {@code writer.close()} synchronously on whatever
     * thread triggered the removal (an invalidate, size eviction, or invalidateAll()) -- a stuck
     * close blocked that thread for up to the full writer-open timeout (bounded, but still ~10s by
     * default). The removal listener now hands the close to a separate executor (see
     * {@code removalDispatchExecutor}'s javadoc), so {@code invalidate()} returns near-instantly
     * regardless of how long the evicted writer's close() takes to finish in the background.
     * Load-bearing: this tight bound fails (elapsed close to the ~10s writer-open timeout, not
     * milliseconds) against synchronous dispatch, even though that code was itself already
     * bounded and would not hang the JUnit test outright.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testRemovalListenerCloseDoesNotBlockInvalidatingThread() throws Exception {
        LogViewerAppender appender = newAppender();
        BlockableWriter stuck = new BlockableWriter();
        String key = "stuck-removal-key";

        appender.getCache().put(key, stuck);

        long t0 = System.nanoTime();
        appender.getCache().invalidate(key);
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000;

        assertTrue(stuck.entered.await(5, TimeUnit.SECONDS), "close() must have actually been invoked by the (now asynchronously-dispatched) "
                + "removal listener");
        stuck.release.countDown();

        assertTrue(elapsedMs < 3000,
                "invalidate() must return near-instantly -- the removal listener dispatch must not "
                + "wait for the (possibly slow) close() to finish: took " + elapsedMs + "ms");
    }

    /**
     * {@code rollOver()} used to call {@code getCache().invalidate(filename)} (which only
     * SCHEDULES the writer's close, on a separate dispatched thread, see the test above) and then
     * immediately rename the file on the
     * calling thread with no wait -- so the actual close() could run AFTER the rename had already
     * happened. Confirms the fix's ordering directly: the cached writer's {@code close()} must
     * observe the file NOT YET renamed. Load-bearing: against the pre-fix
     * invalidate()-then-immediately-rename code, the dispatched close() is scheduled onto another
     * thread pool and has no reason to win the race with the very next line running synchronously
     * on the calling thread -- the rolling file reliably already exists by the time close() runs.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testRolloverClosesWriterBeforeRenaming() throws Exception {
        LogViewerAppender appender = newAppender();
        String appId = "rolloverOrderKey";
        String filename = LogViewerAppender.getFileName(appId, null);
        File currentFile = new File(filename);
        currentFile.getParentFile().mkdirs();

        // Real file, sized past MAX_FILESIZE, so rollOver() actually takes the rolling branch.
        try (java.io.FileWriter fw = new java.io.FileWriter(currentFile)) {
            char[] filler = new char[LogViewerAppender.MAX_FILESIZE + 10];
            java.util.Arrays.fill(filler, 'x');
            fw.write(filler);
        }

        final File rollingFile = new File(filename + LogViewerAppender.LOG_ROLLING_EXT);
        AtomicBoolean closeObserved = new AtomicBoolean(false);
        AtomicBoolean closedBeforeRename = new AtomicBoolean(false);
        // The fix deliberately double-closes this writer: once via rollOver()'s own explicit
        // closeBounded() call (before the rename), and once more via the cache's async removal
        // listener (fired by the subsequent asMap().remove(), same as any other explicit
        // removal -- see buildCache()'s javadoc) on the already-closed writer. Only the FIRST
        // invocation's ordering is what this test verifies; a naive Writer would let the second,
        // later call silently overwrite the first's (correct) recorded result.
        AtomicBoolean firstCloseRecorded = new AtomicBoolean(false);
        CountDownLatch closed = new CountDownLatch(1);

        Writer orderCheckingWriter = new Writer() {
            @Override
            public void write(char[] cbuf, int off, int len) {
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() throws java.io.IOException {
                if (firstCloseRecorded.compareAndSet(false, true)) {
                    // Deliberate delay representing realistic close-time I/O latency: without
                    // this, the race between "rename() on the calling thread" (pre-fix) and
                    // "close() on a freshly dispatched thread" (needs real OS thread startup
                    // latency to even begin) is close enough that pre-fix code can win it by
                    // sheer luck on a fast machine, making this test flaky in the wrong
                    // direction (a false pass against genuinely broken code). This delay makes
                    // the pre-fix race's outcome deterministic: a rename that does not wait for
                    // close() will reliably run first.
                    try {
                        Thread.sleep(200);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    closeObserved.set(true);
                    closedBeforeRename.set(!rollingFile.exists());
                    closed.countDown();
                }
            }
        };
        appender.getCache().put(filename, orderCheckingWriter);

        appender.rollOver(appId);

        assertTrue(closed.await(15, TimeUnit.SECONDS), "writer must actually be closed as part of rollover");
        long deadline = System.currentTimeMillis() + 5000;
        while (!rollingFile.exists() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }

        assertTrue(closeObserved.get(), "close() must have been invoked by rollOver()");
        assertTrue(closedBeforeRename.get(), "close() must complete BEFORE the rename -- observed the rolling file already "
                + "existing at close()-time, meaning a replacement writer could have been opened "
                + "for the pre-rename filename in that window");
        assertTrue(rollingFile.exists(), "file must actually have been renamed to the .rolling extension");
        assertFalse(currentFile.exists(), "original filename must no longer exist after rollover");
    }

    /**
     * Rollover runs on its own thread, so it can close the writer a logging thread has just taken
     * from the cache, before that thread writes. The write then fails with "Stream closed", which
     * is not reported, and the line used to be lost. Load-bearing: against that code the line
     * never reaches the log file.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testLineIsNotLostWhenRolloverClosesItsWriter() throws Exception {
        final LogViewerAppender appender = LogViewerAppender.createAppender("TEST", null,
                org.apache.logging.log4j.core.layout.PatternLayout.newBuilder().withPattern("%m%n").build());
        final String filename = LogViewerAppender.getFileName(LogViewerAppender.CONSOLE_LOG, null);
        File logFile = new File(filename);
        logFile.getParentFile().mkdirs();
        final AtomicInteger writes = new AtomicInteger();

        final AtomicBoolean closed = new AtomicBoolean(false);
        final Writer closedByRollover = new Writer() {
            @Override
            public void write(char[] cbuf, int off, int len) throws java.io.IOException {
                writes.incrementAndGet();
                if (closed.get()) {
                    throw new java.io.IOException("Stream closed");
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
                closed.set(true);
            }
        };
        final String line = "line-written-during-rollover-" + System.nanoTime();
        // Does what a rollover does between this thread's getWriter() and its write: removes the
        // writer from the cache and closes it through closeBounded(), and the write then finds it
        // closed. append() formats the message after taking the writer and before writing.
        final AtomicBoolean rolledOver = new AtomicBoolean(false);
        org.apache.logging.log4j.message.Message message = new org.apache.logging.log4j.message.SimpleMessage(line) {
            private void rollOverOnce() {
                if (rolledOver.compareAndSet(false, true)) {
                    appender.getCache().asMap().remove(filename, closedByRollover);
                    appender.liveWriters.remove(filename, closedByRollover);
                    assertTrue(appender.closeBounded(closedByRollover), "the rollover close must finish");
                }
            }

            @Override
            public String getFormattedMessage() {
                rollOverOnce();
                return super.getFormattedMessage();
            }

            @Override
            public void formatTo(StringBuilder buffer) {
                rollOverOnce();
                super.formatTo(buffer);
            }
        };
        boolean wasLogging = LogViewerAppender.startLogging;
        LogViewerAppender.startLogging = true;
        try {
            appender.getCache().put(filename, closedByRollover);
            appender.liveWriters.put(filename, closedByRollover);
            appender.append(org.apache.logging.log4j.core.impl.Log4jLogEvent.newBuilder()
                    .setLoggerName("test")
                    .setLevel(org.apache.logging.log4j.Level.INFO)
                    .setMessage(message)
                    .build());

            assertTrue(rolledOver.get(), "the rollover must have run between taking the writer and writing");
            assertEquals(1, writes.get(), "the closed writer must be written to once");
            assertTrue(closed.get(), "the rollover must have closed the writer");
            // No file at all when the line was dropped: no replacement writer was opened.
            String content = logFile.exists()
                    ? new String(Files.readAllBytes(logFile.toPath()), java.nio.charset.StandardCharsets.UTF_8) : "";
            assertTrue(content.contains(line),
                    "the line must reach the log through the writer that replaced the closed one");
        } finally {
            LogViewerAppender.startLogging = wasLogging;
            appender.reset();
        }
    }

    /**
     * {@code reset()} (called from {@code stop()}) used to only call {@code invalidateAll()},
     * whose removal listener is dispatched asynchronously (see
     * {@link #testRemovalListenerCloseDoesNotBlockInvalidatingThread}) -- so {@code stop()} could
     * return before every writer had
     * actually finished closing, risking an abandoned close (lost final flush/footer) on an
     * abrupt JVM exit or a Log4j reconfiguration that opens a replacement appender for the same
     * file. Confirms {@code reset()} now drains synchronously: it must not return until every
     * cached writer's {@code close()} has actually completed. Load-bearing: against the pre-fix
     * invalidateAll()-only code, {@code reset()} returns near-instantly while the stuck writer is
     * still blocked inside {@code close()} on a separate dispatched thread.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testResetDrainsWriterClosesSynchronously() throws Exception {
        LogViewerAppender appender = newAppender();
        BlockableWriter stuck = new BlockableWriter();
        String key = "reset-drain-key";
        appender.getCache().put(key, stuck);

        Thread resetThread = new Thread(() -> appender.reset(), "reset-caller");
        resetThread.start();

        assertTrue(stuck.entered.await(5, TimeUnit.SECONDS),
                "close() must have actually been invoked as part of reset()'s drain");
        // reset() must still be blocked here, waiting on the still-in-progress close().
        assertTrue(resetThread.isAlive(),
                "reset() must not have returned yet -- it must wait for close() to finish");

        stuck.release.countDown();
        resetThread.join(15000);

        assertFalse(resetThread.isAlive(), "reset() must have returned once close() actually completed");
        assertTrue(stuck.closeCalled, "writer's close() must have been fully invoked");
    }

    /**
     * rollOver() runs on every log event. While a queued close-and-rename is still in progress the
     * file is still over MAX_FILESIZE, so the earlier code queued one more rollover per event; a
     * later duplicate then closed the freshly opened writer and renamed the new log over the
     * just-rolled .rolling file. Load-bearing: against that code the second writer put in the
     * cache below is closed by a duplicate rollover.
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testRolloverIsNotQueuedAgainWhileOneIsPending() throws Exception {
        LogViewerAppender appender = newAppender();
        String appId = "rolloverDuplicateKey";
        String filename = LogViewerAppender.getFileName(appId, null);
        writeOversizedLog(filename);
        File rollingFile = new File(filename + LogViewerAppender.LOG_ROLLING_EXT);

        BlockableWriter first = new BlockableWriter();
        appender.getCache().put(filename, first);
        appender.rollOver(appId);
        assertTrue(first.entered.await(5, TimeUnit.SECONDS),
                "the rollover must have started closing the current writer");

        // The rollover is now stuck in close(), before its rename: the file is still oversized.
        CountingWriter second = new CountingWriter();
        appender.getCache().put(filename, second);
        for (int i = 0; i < 20; i++) {
            appender.rollOver(appId); // spans past ROLLOVER_CHECK_INTERVAL_MS on purpose
            Thread.sleep(75);
        }

        first.release.countDown();
        long deadline = System.currentTimeMillis() + 5000;
        while (!rollingFile.exists() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertTrue(rollingFile.exists(), "the first rollover must have renamed the file");
        Thread.sleep(500); // give any duplicate rollover time to run

        assertEquals(0,
                second.closeCount.get(), "no second rollover may close the writer opened after the first one");
        assertSame(second, appender.getCache().getIfPresent(filename));
        assertTrue(rollingFile.length() >= LogViewerAppender.MAX_FILESIZE,
                "the rolled log must still be the full oversized file");
    }

    /**
     * rollOver() used to check the file size inside synchronized(appId.intern()) on the logging
     * thread; for the console log that string is shared by every tenant, so one stalled mount
     * stalled all logging. Load-bearing: against that code this call waits for the held monitor.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testRolloverDoesNotTakeSharedLockOnLoggingThread() throws Exception {
        LogViewerAppender appender = newAppender();
        final String appId = "rolloverInternLockKey";
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch releaseHolder = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            synchronized (appId.intern()) {
                held.countDown();
                try {
                    releaseHolder.await();
                } catch (InterruptedException ignored) {
                }
            }
        }, "intern-lock-holder");
        holder.start();
        assertTrue(held.await(5, TimeUnit.SECONDS));

        Thread caller = new Thread(() -> appender.rollOver(appId), "rollover-caller");
        caller.start();
        caller.join(3000);
        boolean blocked = caller.isAlive();
        releaseHolder.countDown();
        holder.join(5000);
        caller.join(5000);
        assertFalse(blocked, "rollOver() must not wait on a lock another logging thread holds");
    }

    /**
     * The dispatch pool must run tasks for different files concurrently. With a core size of 0 and
     * a bounded queue, ThreadPoolExecutor ran exactly one worker until the queue was full, so one
     * stuck close delayed every tenant's closes and rollovers. Load-bearing: against that pool the
     * second task never starts while the first is blocked.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testRemovalDispatchRunsTasksConcurrently() throws Exception {
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        Runnable task = () -> {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException ignored) {
            }
        };
        LogViewerAppender.removalDispatchExecutor().submit(task);
        LogViewerAppender.removalDispatchExecutor().submit(task);
        boolean bothStarted = started.await(5, TimeUnit.SECONDS);
        release.countDown();
        assertTrue(bothStarted, "two dispatched tasks must be able to run at the same time");
    }

    /**
     * Rollover and reset close a writer and then remove it from the cache, which fires the removal
     * listener's close again; with more than one dispatch thread the footer could be written twice.
     * Load-bearing: against the earlier closeBounded() the writer is closed twice.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testCloseBoundedClosesEachWriterOnce() throws Exception {
        LogViewerAppender appender = newAppender();
        CountingWriter writer = new CountingWriter();
        appender.closeBounded(writer);
        appender.closeBounded(writer);
        assertEquals(1, writer.closeCount.get());
    }

    /**
     * A blocking write on a dead mount ignores Future.cancel(true) and keeps its pool thread. Once
     * the cooldown expired each retry used to strand another thread, until the whole shared pool
     * was stuck. Load-bearing: against that code the second write below is submitted and waits out
     * the full timeout again.
     */
    @Test
    @Timeout(value = 40, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testTimedOutWriteIsNotRetriedWhileStillStuck() throws Exception {
        UninterruptibleWriter writer = new UninterruptibleWriter();
        try {
            assertFalse(LogViewerAppender.writeBounded(writer, "first"));
            LogViewerAppender.writeUnhealthyUntil.remove(writer); // cooldown over

            long t0 = System.nanoTime();
            boolean written = LogViewerAppender.writeBounded(writer, "second");
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000;

            assertFalse(written);
            assertTrue(elapsedMs < 1000,
                    "a write behind a still-stuck one must be skipped at once, took " + elapsedMs + "ms");
            assertEquals(1, writer.writeCount.get(), "only the first write may have reached the writer");
        } finally {
            writer.release.countDown();
        }
    }

    /**
     * When an open times out, the open itself keeps running (FileOutputStream ignores interrupts).
     * Its writer used to be dropped when it finally returned, leaking the descriptor, and each
     * retry after the cooldown stranded another thread. Uses a real FIFO, whose open blocks until a
     * reader appears. Load-bearing: against that code the retry blocks for the full timeout again,
     * and the reader below never sees end-of-file because the opened writer is never closed.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testTimedOutOpenClosesItsWriterAndIsNotRetriedWhileStuck() throws Exception {
        LogViewerAppender appender = newAppender();
        String appId = "stuckOpenFdKey";
        String filename = LogViewerAppender.getFileName(appId, null);
        File f = new File(filename);
        f.getParentFile().mkdirs();
        makeFifoOrSkip(f);

        assertNull(appender.getWriter(appId), "the first open must time out");
        LogViewerAppender.openUnhealthyUntil.remove(filename); // cooldown over

        long t0 = System.nanoTime();
        Writer retried = appender.getWriter(appId);
        long retryMs = (System.nanoTime() - t0) / 1_000_000;

        // Opening the read end lets the stuck open finish; the reader then reads until EOF.
        AtomicBoolean sawEof = new AtomicBoolean(false);
        Thread reader = new Thread(() -> {
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[1024];
                while (in.read(buf) != -1) {
                    // drain
                }
                sawEof.set(true);
            } catch (Exception ignored) {
            }
        }, "fifo-reader");
        reader.setDaemon(true);
        reader.start();
        reader.join(10000);

        assertNull(retried);
        assertTrue(retryMs < 1000,
                "an open behind a still-stuck one must be skipped at once, took " + retryMs + "ms");
        assertTrue(sawEof.get(), "the timed-out open must close the writer it eventually opened");
    }

    /**
     * The record of a timed-out open must last as long as the open is blocked, or each time it is
     * forgotten the next open strands one more worker until the pool is full; and it must go when
     * the open returns. Uses a real FIFO, whose open blocks until a reader appears. Load-bearing:
     * against an expiring map the type check fails, and without the removal on return the record
     * stays.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testStuckOpenIsRememberedUntilItReturns() throws Exception {
        assertTrue(LogViewerAppender.stuckOpens instanceof java.util.concurrent.ConcurrentHashMap,
                "stuckOpens must not expire its entries");
        LogViewerAppender appender = newAppender();
        String appId = "stuckOpenRememberedKey";
        String filename = LogViewerAppender.getFileName(appId, null);
        File f = new File(filename);
        f.getParentFile().mkdirs();
        makeFifoOrSkip(f);

        assertNull(appender.getWriter(appId), "the open must time out");
        assertTrue(LogViewerAppender.stuckOpens.containsKey(filename),
                "a timed-out open that is still blocked must be recorded");

        // Opening the read end lets the stuck open finish; it then closes the writer it opened.
        try (FileInputStream in = new FileInputStream(f)) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (LogViewerAppender.stuckOpens.containsKey(filename) && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
        }
        assertFalse(LogViewerAppender.stuckOpens.containsKey(filename), "the record must go when the open returns");
    }

    /**
     * A rollover stuck in a rename on a dead mount holds the filename lock. The loader gives up on
     * the lock after the writer timeout; it must then cool the file down, or every following log
     * event waits the full timeout again. Load-bearing: without the cooldown the second call below
     * waits the full timeout too.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testLockTimeoutStartsCooldown() throws Exception {
        LogViewerAppender appender = newAppender();
        String appId = "rolloverLockCooldownKey";
        String filename = LogViewerAppender.getFileName(appId, null);
        new File(filename).getParentFile().mkdirs();

        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch releaseHolder = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            try {
                java.util.concurrent.locks.ReentrantLock lock = LogViewerAppender.lockFilename(filename);
                held.countDown();
                releaseHolder.await();
                lock.unlock();
            } catch (InterruptedException ignored) {
            }
        }, "stuck-rollover");
        holder.start();
        try {
            assertTrue(held.await(5, TimeUnit.SECONDS));
            assertNull(appender.getWriter(appId), "the first load must give up on the held lock");

            long t0 = System.nanoTime();
            assertNull(appender.getWriter(appId));
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000;
            assertTrue(elapsedMs < 1000,
                    "a load during the cooldown must not wait for the lock again, took " + elapsedMs + "ms");
        } finally {
            releaseHolder.countDown();
            holder.join(5000);
        }
    }

    /**
     * Guava stores a loaded writer only after load() returns, and asMap().remove() ignores a
     * still-loading entry, so a rollover in that gap renamed the file and the writer stored
     * afterwards kept writing into .rolling. Models the end state: a cached writer that is not the
     * loader's live writer for its file. Load-bearing: the earlier getWriter() returns it as is.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testCachedWriterThatIsNoLongerLiveIsReplaced() throws Exception {
        LogViewerAppender appender = newAppender();
        String appId = "staleCachedWriterKey";
        String filename = LogViewerAppender.getFileName(appId, null);
        new File(filename).getParentFile().mkdirs();

        CountingWriter stale = new CountingWriter();
        appender.getCache().put(filename, stale);

        Writer writer = appender.getWriter(appId);
        assertNotNull(writer);
        assertNotSame(stale, writer, "a writer stored after its file was rolled over must not be used");
        assertSame(writer, appender.getWriter(appId), "the replacement must be the cached writer from now on");
    }

    /**
     * Rollover and the removal listener can both close the same writer. The second caller used to
     * return at once because the close had merely started, so a rollover could rename the file
     * while the first close was still running. Load-bearing: against that code the second call
     * below returns while the first close is still blocked.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testSecondCloseWaitsForTheFirstToFinish() throws Exception {
        LogViewerAppender appender = newAppender();
        BlockableWriter writer = new BlockableWriter();
        Thread first = new Thread(() -> appender.closeBounded(writer), "first-close");
        first.start();
        assertTrue(writer.entered.await(5, TimeUnit.SECONDS));

        Thread second = new Thread(() -> appender.closeBounded(writer), "second-close");
        second.start();
        second.join(500);
        boolean secondReturnedEarly = !second.isAlive();

        writer.release.countDown();
        first.join(5000);
        second.join(5000);
        assertFalse(secondReturnedEarly, "a second close must wait until the first one has finished");
        assertFalse(second.isAlive());
    }

    /**
     * When the removal dispatch queue is full, Guava's RemovalListeners.asynchronous dropped the
     * notification and the writer was never closed. Load-bearing: against that wrapper the writer
     * below is never closed.
     */
    @Test
    @Timeout(value = 90, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testRemovalCloseRunsEvenWhenDispatchQueueIsFull() throws Exception {
        LogViewerAppender appender = newAppender();
        awaitRemovalDispatchIdle();
        // Earlier tests fill the close-thread cap and leave writes stuck on the I/O pool on
        // purpose; until those are gone the close below is skipped past the cap, or queued
        // behind them for longer than this test waits.
        awaitFallbackClosesAndWriterPoolIdle();
        CountDownLatch release = new CountDownLatch(1);
        try {
            saturateRemovalDispatch(release);
            CountingWriter writer = new CountingWriter();
            appender.getCache().put("full-dispatch-queue-key", writer);
            appender.getCache().invalidate("full-dispatch-queue-key");
            // the close may wait for a busy I/O pool up to its own timeout
            long deadline = System.currentTimeMillis() + (LogViewerAppender.WRITER_OPEN_TIMEOUT_SECONDS + 5) * 1000;
            while (writer.closeCount.get() == 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertEquals(1, writer.closeCount.get(), "the evicted writer must still be closed");
        } finally {
            release.countDown();
        }
    }

    /**
     * Every logging thread writing to a writer stuck on a dead mount used to take a pool thread
     * of its own before the first timeout was recorded. Load-bearing: against that code all five
     * writes below reach the writer at the same time.
     */
    @Test
    @Timeout(value = 40, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testConcurrentWritesToOneStuckWriterUseOnePoolThread() throws Exception {
        UninterruptibleWriter writer = new UninterruptibleWriter();
        Thread[] writers = new Thread[5];
        try {
            for (int i = 0; i < writers.length; i++) {
                writers[i] = new Thread(() -> LogViewerAppender.writeBounded(writer, "line"), "concurrent-writer-" + i);
                writers[i].start();
            }
            Thread.sleep(1000);
            assertEquals(1, writer.arrivals.get(), "only one pool thread may be tied up by a stuck writer");
        } finally {
            writer.release.countDown();
            for (Thread t : writers) {
                t.join(30000);
            }
        }
    }

    /**
     * Rollovers used to run on the removal dispatch pool, so renames stuck on one tenant's mount
     * could starve every other tenant's rollovers and closes. Load-bearing: against that code this
     * rollover waits behind the blocked dispatch threads and never happens.
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testRolloverIsNotStarvedByBusyRemovalDispatch() throws Exception {
        LogViewerAppender appender = newAppender();
        String appId = "rolloverOwnPoolKey";
        String filename = LogViewerAppender.getFileName(appId, null);
        writeOversizedLog(filename);
        File rollingFile = new File(filename + LogViewerAppender.LOG_ROLLING_EXT);

        awaitRemovalDispatchIdle();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch busy = new CountDownLatch(LogViewerAppender.REMOVAL_DISPATCH_THREADS);
        try {
            for (int i = 0; i < LogViewerAppender.REMOVAL_DISPATCH_THREADS; i++) {
                LogViewerAppender.removalDispatchExecutor().execute(() -> {
                    busy.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException ignored) {
                    }
                });
            }
            assertTrue(busy.await(5, TimeUnit.SECONDS));

            appender.rollOver(appId);
            long deadline = System.currentTimeMillis() + 5000;
            while (!rollingFile.exists() && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertTrue(rollingFile.exists(), "rollover must run while every removal dispatch thread is busy");
        } finally {
            release.countDown();
        }
    }

    /**
     * A log event arriving while reset() runs used to open a writer into a cache nothing reads or
     * closes any more. Load-bearing: against that code getWriter() still opens one.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testStoppedAppenderOpensNoWriters() throws Exception {
        LogViewerAppender appender = newAppender();
        String appId = "stoppedAppenderKey";
        new File(LogViewerAppender.getFileName(appId, null)).getParentFile().mkdirs();
        appender.reset();
        assertNull(appender.getWriter(appId));
    }

    /**
     * Rollover closes the cached writer and then the live writer, which are usually the same one.
     * The removal listener normally clears the live entry first, but when the dispatch threads are
     * busy (as on a dead mount) it has not run yet, and a timed-out close was waited out a second
     * time while holding the file's lock. A rollover whose close did not finish must also leave
     * the file in place (the old writer may still be writing) and retry later.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testRolloverWaitsForATimedOutCloseOnlyOnce() throws Exception {
        LogViewerAppender appender = newAppender();
        String appId = "rolloverSingleCloseWaitKey";
        String filename = LogViewerAppender.getFileName(appId, null);
        writeOversizedLog(filename);
        File rollingFile = new File(filename + LogViewerAppender.LOG_ROLLING_EXT);
        long timeoutMs = LogViewerAppender.WRITER_OPEN_TIMEOUT_SECONDS * 1000L;

        // close() ignores interrupts, like a close stuck on a dead mount, so the timed-out close
        // really is still running when rollover reaches its second close call.
        final CountDownLatch release = new CountDownLatch(1);
        Writer stuck = new java.io.StringWriter() {
            @Override
            public void close() {
                com.google.common.util.concurrent.Uninterruptibles.awaitUninterruptibly(release);
            }
        };
        appender.getCache().put(filename, stuck);
        appender.liveWriters.put(filename, stuck);
        awaitRemovalDispatchIdle();
        CountDownLatch busy = new CountDownLatch(LogViewerAppender.REMOVAL_DISPATCH_THREADS);
        for (int i = 0; i < LogViewerAppender.REMOVAL_DISPATCH_THREADS; i++) {
            LogViewerAppender.removalDispatchExecutor().execute(() -> {
                busy.countDown();
                com.google.common.util.concurrent.Uninterruptibles.awaitUninterruptibly(release);
            });
        }
        try {
            assertTrue(busy.await(5, TimeUnit.SECONDS));
            long t0 = System.nanoTime();
            appender.rollOver(appId);
            long deadline = System.currentTimeMillis() + 3 * timeoutMs + 5000;
            while (LogViewerAppender.pendingRollovers.contains(filename) && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000;
            assertTrue(elapsedMs < timeoutMs * 3 / 2, "rollover must wait for a stuck close only once (timeout " + timeoutMs + "ms), took "
                    + elapsedMs + "ms");
            assertFalse(rollingFile.exists(),
                    "the file must not be renamed while the old writer's close is still running");

            // Once the close finishes, a later log event rolls the file over.
            release.countDown();
            Thread.sleep(LogViewerAppender.ROLLOVER_CHECK_INTERVAL_MS + 200);
            appender.rollOver(appId);
            deadline = System.currentTimeMillis() + 5000;
            while (!rollingFile.exists() && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertTrue(rollingFile.exists(), "the retried rollover must rename the file");
        } finally {
            release.countDown();
        }
    }

    /**
     * Pool workers are created on whichever logging thread first needs one. They used to copy
     * that thread's InheritableThreadLocals for life -- on Cloud, the security manager's
     * "active" flag and the tenant profile of a BeanShell script that happened to log, which made
     * every later file operation for other tenants fail the security check. Load-bearing: against
     * that code each worker below sees the creating thread's value.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testWorkerThreadsDoNotInheritThreadLocals() throws Exception {
        final InheritableThreadLocal<String> tenantContext = new InheritableThreadLocal<>();
        tenantContext.set("tenant-a");
        try {
            java.util.concurrent.ExecutorService[] pools = {
                LogViewerAppender.writerOpenExecutor(), LogViewerAppender.removalDispatchExecutor(), LogViewerAppender.rolloverExecutor()
            };
            for (java.util.concurrent.ExecutorService pool : pools) {
                java.util.concurrent.ThreadFactory factory = ((java.util.concurrent.ThreadPoolExecutor) pool).getThreadFactory();
                java.util.concurrent.atomic.AtomicReference<String> seen = new java.util.concurrent.atomic.AtomicReference<>("unset");
                Thread worker = factory.newThread(() -> seen.set(tenantContext.get()));
                worker.start();
                worker.join(5000);
                assertNull(seen.get(), "worker " + worker.getName() + " must not inherit the creating thread's context");
            }
        } finally {
            tenantContext.remove();
        }
    }

    /**
     * Code that restores an interrupt and then logs why (e.g. "interrupted while waiting for the
     * pull-push lock") used to lose that line, because every bounded wait threw at once on an
     * interrupted thread. Load-bearing: against that code both calls below fail.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testInterruptedCallerStillLogs() throws Exception {
        LogViewerAppender appender = newAppender();
        String appId = "interruptedCallerKey";
        new File(LogViewerAppender.getFileName(appId, null)).getParentFile().mkdirs();
        java.io.StringWriter target = new java.io.StringWriter();

        Thread.currentThread().interrupt();
        boolean written;
        Writer opened;
        boolean stillInterrupted;
        try {
            written = LogViewerAppender.writeBounded(target, "line");
            opened = appender.getWriter(appId);
        } finally {
            stillInterrupted = Thread.interrupted();
        }
        assertTrue(written, "an interrupted caller's line must still be written");
        assertEquals("line", target.toString());
        assertNotNull(opened, "an interrupted caller must still get a writer");
        assertTrue(stillInterrupted, "the caller's interrupt status must be preserved");
    }

    /**
     * The per-file rollover timestamps were never pruned, and the app id in a log file name comes
     * from the current app definition, which tenant code can set -- so a script could grow this
     * node-wide map without limit. Load-bearing: against that code it holds every name.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testRolloverTimestampsAreBounded() throws Exception {
        LogViewerAppender appender = newAppender();
        for (int i = 0; i < 12000; i++) {
            appender.rollOver("boundedRolloverKey" + i);
        }
        long size = LogViewerAppender.lastRolloverCheck.size();
        assertTrue(size <= 10000, "rollover timestamps must stay bounded, held " + size);
    }

    /**
     * An appender stopped and then started again (programmatic Log4j API) refused every new
     * writer forever, because reset()'s stopped flag was never cleared. Load-bearing: against that
     * code getWriter() returns null after the restart.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testRestartedAppenderOpensWritersAgain() throws Exception {
        LogViewerAppender appender = newAppender();
        String appId = "restartedAppenderKey";
        new File(LogViewerAppender.getFileName(appId, null)).getParentFile().mkdirs();
        appender.reset();
        appender.start();
        assertNotNull(appender.getWriter(appId));
    }

    /**
     * With every dispatch thread busy and its queue full, each further eviction started a new
     * close thread with no cap. Load-bearing: against that code twenty evictions start twenty.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testOverflowCloseThreadsAreCapped() throws Exception {
        LogViewerAppender appender = newAppender();
        awaitRemovalDispatchIdle();
        CountDownLatch release = new CountDownLatch(1);
        try {
            saturateRemovalDispatch(release);
            for (int i = 0; i < 20; i++) {
                String key = "overflow-close-key-" + i;
                appender.getCache().put(key, new java.io.StringWriter() {
                    @Override
                    public void close() {
                        com.google.common.util.concurrent.Uninterruptibles.awaitUninterruptibly(release);
                    }
                });
                appender.getCache().invalidate(key);
            }
            Thread.sleep(300);
            int fallbackThreads = 0;
            for (Thread t : Thread.getAllStackTraces().keySet()) {
                if (t.isAlive() && "LogViewerAppender-removalFallback".equals(t.getName())) {
                    fallbackThreads++;
                }
            }
            assertTrue(fallbackThreads <= LogViewerAppender.REMOVAL_DISPATCH_THREADS,
                    "overflow close threads must be capped, found " + fallbackThreads);
        } finally {
            release.countDown();
        }
    }

    /**
     * A failing write (disk full, permission denied) used to be swallowed without any message,
     * where the original appender printed it. Load-bearing: against that code nothing is printed.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testWriteFailureIsReported() throws Exception {
        try {
            java.lang.reflect.Field last = LogViewerAppender.class.getDeclaredField("lastWriteErrorReport");
            last.setAccessible(true);
            ((java.util.concurrent.atomic.AtomicLong) last.get(null)).set(0L);
        } catch (NoSuchFieldException absent) {
            // older code has no rate limiter to reset
        }
        Writer failing = new Writer() {
            @Override
            public void write(char[] cbuf, int off, int len) throws java.io.IOException {
                throw new java.io.IOException("disk full (test)");
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        java.io.PrintStream originalErr = System.err;
        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        System.setErr(new java.io.PrintStream(captured, true));
        try {
            assertFalse(LogViewerAppender.writeBounded(failing, "line"));
        } finally {
            System.setErr(originalErr);
        }
        assertTrue(captured.toString().contains("disk full (test)"), "a failed write must be reported");
    }

    /**
     * The "close threads saturated" warning (a writer left for GC to close) shared the pool
     * saturation message's rate limiter, so a saturation message printed in the same window hid
     * it. Load-bearing: against that code nothing is printed below.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testCloseCapWarningIsNotHiddenBySaturationMessage() throws Exception {
        LogViewerAppender appender = newAppender();
        awaitRemovalDispatchIdle();
        try {
            java.lang.reflect.Field own = LogViewerAppender.class.getDeclaredField("lastFallbackCloseReport");
            own.setAccessible(true);
            ((java.util.concurrent.atomic.AtomicLong) own.get(null)).set(0L);
        } catch (NoSuchFieldException absent) {
            // older code shares the saturation limiter
        }
        LogViewerAppender.lastSaturationReport.set(System.currentTimeMillis()); // a saturation message just printed
        CountDownLatch release = new CountDownLatch(1);
        java.io.PrintStream originalErr = System.err;
        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        try {
            saturateRemovalDispatch(release);
            System.setErr(new java.io.PrintStream(captured, true));
            for (int i = 0; i < LogViewerAppender.REMOVAL_DISPATCH_THREADS + 4; i++) {
                String key = "close-cap-warning-key-" + i;
                appender.getCache().put(key, new java.io.StringWriter() {
                    @Override
                    public void close() {
                        com.google.common.util.concurrent.Uninterruptibles.awaitUninterruptibly(release);
                    }
                });
                appender.getCache().invalidate(key);
            }
            Thread.sleep(300);
        } finally {
            System.setErr(originalErr);
            release.countDown();
        }
        assertTrue(captured.toString().contains("close threads saturated"), "the close-threads warning must be printed");
    }

    /**
     * The pools' workers run with no tenant context, so nothing outside the appender may reach
     * them. Load-bearing: against the earlier code these fields are protected.
     */
    @Test
    public void testPoolsAndLocksAreNotExposed() throws Exception {
        for (String name : new String[] {"writerOpenExecutor", "removalDispatchExecutor", "rolloverExecutor", "filenameLocks"}) {
            java.lang.reflect.Field field = LogViewerAppender.class.getDeclaredField(name);
            assertTrue(java.lang.reflect.Modifier.isPrivate(field.getModifiers()), name + " must be private");
        }
    }

    /**
     * Log files are opened on workers with no tenant context, so the security manager's own
     * checks do not apply there. A tenant could replace its app's log file with a symbolic link
     * to any file -- e.g. the shared app_session.properties -- and have its log lines appended.
     * Load-bearing: against the earlier code the link is followed.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testSymlinkedLogFileIsNotOpened() throws Exception {
        assumeLinksCanBeCreated();
        LogViewerAppender appender = newAppender();
        String appId = "symlinkedLogFileKey";
        File logFile = new File(LogViewerAppender.getFileName(appId, null));
        logFile.getParentFile().mkdirs();
        java.nio.file.Path outside = Files.createTempFile("lva-outside-", ".properties");
        Files.write(outside, "key=original\n".getBytes("UTF-8"));
        Files.createSymbolicLink(logFile.toPath(), outside);
        try {
            assertNull(appender.getWriter(appId), "a log file that is a symbolic link must not be opened");
            assertEquals("key=original\n", new String(Files.readAllBytes(outside), "UTF-8"));
        } finally {
            Files.deleteIfExists(logFile.toPath());
            Files.deleteIfExists(outside);
        }
    }

    /** Same, for an app log directory linked to a directory outside app_logs. */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testLogDirectoryLinkedOutsideIsNotUsed() throws Exception {
        assumeLinksCanBeCreated();
        LogViewerAppender appender = newAppender();
        String appId = "linkedLogDirKey";
        File appDir = new File(LogViewerAppender.getFileName(appId, null)).getParentFile();
        appDir.getParentFile().mkdirs();
        java.nio.file.Path outsideDir = Files.createTempDirectory("lva-outside-dir-");
        Files.createSymbolicLink(appDir.toPath(), outsideDir);
        try {
            assertNull(appender.getWriter(appId), "a log directory linked outside app_logs must not be used");
            assertFalse(new File(outsideDir.toFile(), LogViewerAppender.LOG_NAME + LogViewerAppender.LOG_NAME_EXT).exists());
        } finally {
            Files.deleteIfExists(appDir.toPath());
            Files.deleteIfExists(new File(outsideDir.toFile(), LogViewerAppender.LOG_NAME + LogViewerAppender.LOG_NAME_EXT).toPath());
            Files.deleteIfExists(outsideDir);
        }
    }

    /**
     * Rollover renames and deletes on the same context-free workers; a linked app directory
     * must not let it rename a file outside app_logs. Load-bearing: against the earlier code the
     * outside file is renamed.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testRolloverDoesNotFollowLinkedDirectory() throws Exception {
        assumeLinksCanBeCreated();
        LogViewerAppender appender = newAppender();
        String appId = "linkedRolloverDirKey";
        File appDir = new File(LogViewerAppender.getFileName(appId, null)).getParentFile();
        appDir.getParentFile().mkdirs();
        java.nio.file.Path outsideDir = Files.createTempDirectory("lva-outside-roll-");
        File outsideLog = new File(outsideDir.toFile(), LogViewerAppender.LOG_NAME + LogViewerAppender.LOG_NAME_EXT);
        writeOversizedLog(outsideLog.getPath());
        Files.createSymbolicLink(appDir.toPath(), outsideDir);
        try {
            appender.rollOver(appId);
            // wait for the queued rollover itself, not a fixed time: other tests may have queued many
            String filename = LogViewerAppender.getFileName(appId, null);
            long deadline = System.currentTimeMillis() + 30000;
            while (LogViewerAppender.pendingRollovers.contains(filename) && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertFalse(LogViewerAppender.pendingRollovers.contains(filename), "the rollover must have run");
            assertTrue(outsideLog.exists(), "the outside file must not be renamed");
            assertFalse(new File(outsideLog.getPath() + LogViewerAppender.LOG_ROLLING_EXT).exists());
        } finally {
            Files.deleteIfExists(appDir.toPath());
            Files.deleteIfExists(outsideLog.toPath());
            Files.deleteIfExists(new File(outsideLog.getPath() + LogViewerAppender.LOG_ROLLING_EXT).toPath());
            Files.deleteIfExists(outsideDir);
        }
    }

    /**
     * A line dropped because it waited the whole timeout behind other writes to the same file
     * used to vanish without a trace. Load-bearing: against that code nothing is printed.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testDroppedQueuedLineIsReported() throws Exception {
        try {
            java.lang.reflect.Field last = LogViewerAppender.class.getDeclaredField("lastQueuedDropReport");
            last.setAccessible(true);
            ((java.util.concurrent.atomic.AtomicLong) last.get(null)).set(0L);
        } catch (NoSuchFieldException absent) {
            // older code has no such report
        }
        UninterruptibleWriter writer = new UninterruptibleWriter();
        java.io.PrintStream originalErr = System.err;
        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        Thread first = new Thread(() -> LogViewerAppender.writeBounded(writer, "first"), "slot-holder");
        try {
            first.start();
            long deadline = System.currentTimeMillis() + 5000;
            while (writer.arrivals.get() == 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            System.setErr(new java.io.PrintStream(captured, true));
            assertFalse(LogViewerAppender.writeBounded(writer, "second"));
        } finally {
            System.setErr(originalErr);
            writer.release.countDown();
            first.join(30000);
        }
        assertTrue(captured.toString().contains("queued"), "a line dropped after queueing must be reported");
    }

    /**
     * The open-cooldown map was keyed by tenant-influenced filenames and never pruned.
     * Load-bearing: against that code it holds every name.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testOpenCooldownMapIsBounded() throws Exception {
        for (int i = 0; i < 12000; i++) {
            LogViewerAppender.markUnhealthy(LogViewerAppender.openUnhealthyUntil, "bounded-cooldown-" + i);
        }
        long size = LogViewerAppender.openUnhealthyUntil.size();
        assertTrue(size <= 10000, "the open cooldown map must stay bounded, held " + size);
    }

    /**
     * reset() used to close writers one at a time, so N writers on a dead mount held up shutdown
     * for N timeouts. Load-bearing: against that code three stuck closes take three timeouts.
     */
    @Test
    @Timeout(value = 90, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testResetHasOneOverallDeadline() throws Exception {
        LogViewerAppender appender = newAppender();
        long timeoutMs = LogViewerAppender.WRITER_OPEN_TIMEOUT_SECONDS * 1000L;
        final CountDownLatch release = new CountDownLatch(1);
        for (int i = 0; i < 3; i++) {
            appender.getCache().put("reset-deadline-key-" + i, new java.io.StringWriter() {
                @Override
                public void close() {
                    com.google.common.util.concurrent.Uninterruptibles.awaitUninterruptibly(release);
                }
            });
        }
        try {
            long t0 = System.nanoTime();
            appender.reset();
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000;
            assertTrue(elapsedMs < timeoutMs * 2,
                    "reset must not take one timeout per writer (timeout " + timeoutMs + "ms), took " + elapsedMs + "ms");
        } finally {
            release.countDown();
        }
    }

    /**
     * When both the dispatch queue and the overflow-close cap are full, the eviction is dropped.
     * The writer used to stay in liveWriters, so it stayed reachable and the descriptor cleaner
     * could never close it. Load-bearing: against that code it is still there.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testDroppedEvictionDoesNotKeepWriterReachable() throws Exception {
        LogViewerAppender appender = newAppender();
        awaitRemovalDispatchIdle();
        CountDownLatch release = new CountDownLatch(1);
        try {
            saturateRemovalDispatch(release);
            // Fill the overflow-close cap with closes that cannot finish.
            for (int i = 0; i < LogViewerAppender.REMOVAL_DISPATCH_THREADS; i++) {
                String key = "cap-filler-key-" + i;
                appender.getCache().put(key, new java.io.StringWriter() {
                    @Override
                    public void close() {
                        com.google.common.util.concurrent.Uninterruptibles.awaitUninterruptibly(release);
                    }
                });
                appender.getCache().invalidate(key);
            }
            String appId = "droppedEvictionKey";
            String filename = LogViewerAppender.getFileName(appId, null);
            new File(filename).getParentFile().mkdirs();
            assertNotNull(appender.getWriter(appId));
            assertNotNull(appender.liveWriters.get(filename));
            appender.getCache().invalidate(filename);
            assertNull(appender.liveWriters.get(filename), "a writer whose close was dropped must not stay referenced");
        } finally {
            release.countDown();
        }
    }

    /**
     * Administrators commonly point app_logs at a larger volume with a symbolic link. The first
     * containment check refused that and logging stopped; it now follows the app_logs link and
     * only requires everything below it to stay inside wherever it points. Load-bearing: against
     * that code the first assertion fails.
     */
    @Test
    public void testAdminLinkedLogRootIsAllowed() throws Exception {
        assumeLinksCanBeCreated();
        java.nio.file.Path base = Files.createTempDirectory("lva-base-");
        java.nio.file.Path volume = Files.createTempDirectory("lva-volume-");
        java.nio.file.Path elsewhere = Files.createTempDirectory("lva-elsewhere-");
        java.nio.file.Path appLogs = base.resolve(LogViewerAppender.LOG_DIRECTORY);
        java.nio.file.Path nodeLink = volume.resolve("linkedNode");
        try {
            Files.createSymbolicLink(appLogs, volume);
            String logRoot = appLogs.toString();
            File logFile = appLogs.resolve("node").resolve("app").resolve("viewer.log").toFile();
            assertTrue(LogViewerAppender.isContainedLogFile(logFile, logRoot),
                    "a log file under an administrator's app_logs link must be accepted");

            // Below app_logs, a directory linked outside it is still refused.
            Files.createSymbolicLink(nodeLink, elsewhere);
            File escaped = appLogs.resolve("linkedNode").resolve("app").resolve("viewer.log").toFile();
            assertFalse(LogViewerAppender.isContainedLogFile(escaped, logRoot),
                    "a node directory linked outside app_logs must be refused");
        } finally {
            Files.deleteIfExists(nodeLink);
            Files.deleteIfExists(appLogs);
            Files.deleteIfExists(base);
            Files.deleteIfExists(volume);
            Files.deleteIfExists(elsewhere);
        }
    }

    /**
     * A log directory that is a dangling link must be refused, not taken for a directory still to
     * be created below app_logs: once its target appears, the log would be written there.
     * Load-bearing: File.getCanonicalPath keeps an unresolvable link as a plain name, so against
     * the earlier check the file counts as inside.
     */
    @Test
    public void testDanglingLinkedLogDirectoryIsRefused() throws Exception {
        assumeLinksCanBeCreated();
        java.nio.file.Path base = Files.createTempDirectory("lva-dangling-");
        java.nio.file.Path appLogs = base.resolve(LogViewerAppender.LOG_DIRECTORY);
        java.nio.file.Path nodeLink = appLogs.resolve("node");
        try {
            Files.createDirectories(appLogs);
            Files.createSymbolicLink(nodeLink, base.resolve("not-yet-there"));
            File logFile = nodeLink.resolve("app").resolve("viewer.log").toFile();
            assertFalse(LogViewerAppender.isContainedLogFile(logFile, appLogs.toString()),
                    "a log directory below a dangling link must be refused");
            // the check itself still accepts a directory that does not exist yet
            File newDir = appLogs.resolve("newNode").resolve("app").resolve("viewer.log").toFile();
            assertTrue(LogViewerAppender.isContainedLogFile(newDir, appLogs.toString()),
                    "a log directory still to be created must be accepted");
        } finally {
            Files.deleteIfExists(nodeLink);
            Files.deleteIfExists(appLogs);
            Files.deleteIfExists(base);
        }
    }

    /**
     * A write that timed out on a stalled file is not written again to the writer that replaced
     * it, even when a rollover is closing the stalled writer: the retry is only for a write that
     * found its writer closed. Retrying would make the log call wait one more timeout on the
     * replacement and strand another worker.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testTimedOutWriteIsNotRetriedOnTheReplacement() throws Exception {
        final LogViewerAppender appender = newAppender();
        final String appId = "timedOutNotRetried" + System.nanoTime();
        final String filename = LogViewerAppender.getFileName(appId, null);
        File logFile = new File(filename);
        logFile.getParentFile().mkdirs();
        final CountDownLatch release = new CountDownLatch(1);
        Writer stalled = new Writer() {
            @Override
            public void write(char[] cbuf, int off, int len) {
                // a rollover starts closing this writer while its write is stalled
                LogViewerAppender.closingWriters.putIfAbsent(this, new CountDownLatch(0));
                appender.getCache().asMap().remove(filename, this);
                appender.liveWriters.remove(filename, this);
                com.google.common.util.concurrent.Uninterruptibles.awaitUninterruptibly(release);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        String line = "timed-out-line-" + System.nanoTime();
        try {
            appender.getCache().put(filename, stalled);
            appender.writeLine(appId, stalled, line);
            String content = logFile.exists()
                    ? new String(Files.readAllBytes(logFile.toPath()), java.nio.charset.StandardCharsets.UTF_8) : "";
            assertFalse(content.contains(line), "a timed-out write must not be written again to a replacement writer");
        } finally {
            release.countDown();
            LogViewerAppender.stuckWrites.remove(stalled);
            LogViewerAppender.writeUnhealthyUntil.remove(stalled);
            appender.stop();
        }
    }

    /**
     * Something logging on the thread that is rolling a file over (it holds the file's reentrant
     * lock) must not open a writer on the file being renamed.
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testLoadOnTheThreadHoldingTheFileLockOpensNothing() throws Exception {
        LogViewerAppender appender = newAppender();
        String appId = "reentrantLoad" + System.nanoTime();
        String filename = LogViewerAppender.getFileName(appId, null);
        new File(filename).getParentFile().mkdirs();
        java.util.concurrent.locks.ReentrantLock lock = LogViewerAppender.lockFilename(filename);
        assertNotNull(lock);
        try {
            assertNull(appender.getWriter(appId), "a load re-entering from the lock holder must open nothing");
            assertFalse(new File(filename).exists(), "no file may have been created");
        } finally {
            lock.unlock();
            appender.stop();
        }
    }

    /**
     * A folder named like the rolled file (tenant code can make one in its own log folder) makes
     * every rename fail after about a second of retries; rollover must skip such a file at once,
     * before it closes the writer.
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testRolloverSkipsAFolderInPlaceOfTheRolledFile() throws Exception {
        LogViewerAppender appender = newAppender();
        String appId = "rollingFolder" + System.nanoTime();
        String filename = LogViewerAppender.getFileName(appId, null);
        File currentFile = new File(filename);
        currentFile.getParentFile().mkdirs();
        try (java.io.FileWriter fw = new java.io.FileWriter(currentFile)) {
            char[] filler = new char[LogViewerAppender.MAX_FILESIZE + 10];
            java.util.Arrays.fill(filler, 'x');
            fw.write(filler);
        }
        File rollingFolder = new File(filename + LogViewerAppender.LOG_ROLLING_EXT);
        assertTrue(new File(rollingFolder, "keep").mkdirs());
        try {
            Writer writer = appender.getWriter(appId);
            assertNotNull(writer);
            long start = System.nanoTime();
            appender.rollOverIfFull(filename, LogViewerAppender.getLogRoot());
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue(ms < 500, "rollover must skip at once, took " + ms + "ms");
            assertTrue(currentFile.isFile(), "the log file must stay in place");
            assertSame(writer, appender.getCache().getIfPresent(filename), "the writer must stay open and cached");
        } finally {
            appender.stop();
        }
    }

    /**
     * With virtual hosts, a profile's app_logs that is a link leading outside the profile's
     * directory (one a tenant could create before links were denied) is refused unless an
     * administrator allows it; one inside the profile's directory, and any link without virtual
     * hosts, stays allowed.
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testLinkedLogDirectoryOutsideTheProfileIsRefusedWithVirtualHosts() throws Exception {
        assumeLinksCanBeCreated();
        java.nio.file.Path base = Files.createTempDirectory("lva-profile-");
        java.nio.file.Path outside = Files.createTempDirectory("lva-elsewhere-");
        java.nio.file.Path inside = Files.createDirectories(base.resolve("logs-volume"));
        java.nio.file.Path logRoot = base.resolve("app_logs");
        String previousVirtualHost = System.getProperty("wflow.virtualhost");
        try {
            Files.createSymbolicLink(logRoot, outside);
            File log = logRoot.resolve("node/app/viewer.log").toFile();
            assertTrue(LogViewerAppender.isContainedLogFile(log, logRoot.toString()),
                    "without virtual hosts an administrator's link is allowed");
            System.setProperty("wflow.virtualhost", "true");
            assertFalse(LogViewerAppender.isContainedLogFile(log, logRoot.toString()),
                    "with virtual hosts a link leading outside the profile is refused");
            // read once at class load, so code that may set properties cannot switch it on later
            assertFalse(LogViewerAppender.ALLOW_LINKED_LOG_DIRECTORY);
            System.setProperty(LogViewerAppender.SYSTEM_PROPERTY_ALLOW_LINKED_LOG_DIRECTORY, "true");
            assertFalse(LogViewerAppender.isContainedLogFile(log, logRoot.toString()),
                    "setting the option at run time must not re-admit the link");
            System.clearProperty(LogViewerAppender.SYSTEM_PROPERTY_ALLOW_LINKED_LOG_DIRECTORY);
            Files.delete(logRoot);
            Files.createSymbolicLink(logRoot, inside);
            assertTrue(LogViewerAppender.isContainedLogFile(log, logRoot.toString()),
                    "a link inside the profile's directory stays allowed");
        } finally {
            System.clearProperty(LogViewerAppender.SYSTEM_PROPERTY_ALLOW_LINKED_LOG_DIRECTORY);
            if (previousVirtualHost == null) {
                System.clearProperty("wflow.virtualhost");
            } else {
                System.setProperty("wflow.virtualhost", previousVirtualHost);
            }
            Files.deleteIfExists(logRoot);
            Files.deleteIfExists(inside);
            Files.deleteIfExists(base);
            Files.deleteIfExists(outside);
        }
    }

    /**
     * An open that fails outright (the app's log directory cannot be created) cools the file down
     * like a timed-out open, instead of being tried again, with a stack trace, on every log event.
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testFailedOpenCoolsTheFileDown() throws Exception {
        LogViewerAppender appender = newAppender();
        String appId = "failedOpen" + System.nanoTime();
        String filename = LogViewerAppender.getFileName(appId, null);
        File appDir = new File(filename).getParentFile();
        appDir.getParentFile().mkdirs();
        // a plain file where the app's directory belongs: mkdirs and the open fail
        assertTrue(appDir.createNewFile());
        try {
            assertNull(appender.getWriter(appId));
            assertTrue(LogViewerAppender.isCoolingDown(LogViewerAppender.openUnhealthyUntil, SecurityUtil.normalizedFileName(filename)),
                    "a failed open must cool the file down");
        } finally {
            LogViewerAppender.openUnhealthyUntil.remove(SecurityUtil.normalizedFileName(filename));
            LogViewerAppender.openUnhealthyUntil.remove(filename);
            appDir.delete();
            appender.stop();
        }
    }

    /**
     * A close that is skipped because a write to the writer is still stuck leaves the writer open,
     * so a later close of the same writer must report it still open too, instead of reading the
     * released latch of the skipped close as a finished one (rollover would then rename the file
     * under a writer still writing to it).
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testLaterCloseOfASkippedCloseReportsTheWriterOpen() throws Exception {
        LogViewerAppender appender = newAppender();
        final AtomicBoolean closedForReal = new AtomicBoolean(false);
        Writer writer = new java.io.StringWriter() {
            @Override
            public void close() {
                closedForReal.set(true);
            }
        };
        LogViewerAppender.stuckWrites.put(writer, new AtomicBoolean(true));
        try {
            assertFalse(appender.closeBounded(writer), "a close skipped behind a stuck write must report the writer open");
            assertFalse(appender.closeBounded(writer), "a later close of the same writer must report it open as well");
            assertFalse(closedForReal.get(), "the writer must not have been closed");
        } finally {
            LogViewerAppender.stuckWrites.remove(writer);
            appender.stop();
        }
    }

    /**
     * Heavy logging to more app logs than the writer cache holds, rolling each one over several
     * times, must not keep closed writers on the heap: once garbage collected, only the writers
     * still held by the cache are reachable, and none of them is left marked stuck or unhealthy.
     * Looks only at this test's own writers and files, since the bookkeeping maps are shared by
     * every test in the class.
     */
    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testHeavyLoggingAcrossRolloversRetainsNoClosedWriters() throws Exception {
        LogViewerAppender appender = newAppender();
        try {
            int apps = LogViewerAppender.SIZE + 20;
            int rollovers = 4;
            char[] chars = new char[2048];
            java.util.Arrays.fill(chars, 'x');
            String line = new String(chars) + "\n";
            int linesPerFile = LogViewerAppender.MAX_FILESIZE / line.length() + 1;
            java.util.List<java.lang.ref.WeakReference<Writer>> opened = new java.util.ArrayList<java.lang.ref.WeakReference<Writer>>();
            java.util.Set<Integer> seen = new java.util.HashSet<Integer>();
            java.util.Set<String> filenames = new java.util.HashSet<String>();
            for (int r = 0; r <= rollovers; r++) {
                for (int a = 0; a < apps; a++) {
                    String appId = "heavyLoggingApp" + a;
                    String filename = LogViewerAppender.getFileName(appId, null);
                    filenames.add(filename);
                    new File(filename).getParentFile().mkdirs();
                    for (int i = 0; i < linesPerFile; i++) {
                        Writer writer = appender.getWriter(appId);
                        if (writer != null && seen.add(System.identityHashCode(writer))) {
                            opened.add(new java.lang.ref.WeakReference<Writer>(writer));
                        }
                        appender.writeLine(appId, writer, line);
                    }
                    LogViewerAppender.lastRolloverCheck.invalidateAll();
                    appender.rollOver(appId);
                }
                long deadline = System.currentTimeMillis() + 30000;
                while (!java.util.Collections.disjoint(LogViewerAppender.pendingRollovers, filenames)
                        && System.currentTimeMillis() < deadline) {
                    Thread.sleep(20);
                }
            }
            awaitRemovalDispatchIdle();
            assertTrue(opened.size() > apps * 2, "rollovers must have replaced writers");

            // The writers this appender still holds, each counted once (most are in both places).
            java.util.Set<Writer> held = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Writer, Boolean>());
            held.addAll(appender.getCache().asMap().values());
            held.addAll(appender.liveWriters.values());
            int bound = held.size();
            int reachable = Integer.MAX_VALUE;
            long deadline = System.currentTimeMillis() + 20000;
            while (System.currentTimeMillis() < deadline) {
                System.gc();
                reachable = 0;
                for (java.lang.ref.WeakReference<Writer> ref : opened) {
                    if (ref.get() != null) {
                        reachable++;
                    }
                }
                if (reachable <= bound) {
                    break;
                }
                Thread.sleep(100);
            }
            assertTrue(reachable <= bound, "of " + opened.size() + " writers opened, " + reachable + " are still reachable; at most "
                    + bound + " (the ones the appender still holds) may be");
            for (java.lang.ref.WeakReference<Writer> ref : opened) {
                Writer writer = ref.get();
                if (writer != null) {
                    assertFalse(LogViewerAppender.writeUnhealthyUntil.containsKey(writer), "no writer may stay marked unhealthy");
                    assertFalse(LogViewerAppender.stuckWrites.containsKey(writer), "no writer may stay marked stuck");
                }
            }
            assertTrue(appender.getCache().size() <= LogViewerAppender.SIZE, "the writer cache must stay within its size");
        } finally {
            appender.stop();
        }
    }

    /**
     * A file whose writes hang (opens work) must not take one more worker each time its writer
     * leaves the cache: while a write to the file is stuck, no new writer is opened for it and a
     * rollover leaves it alone; once the write returns, logging to the file resumes.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testStalledWriteOpensNoNewWriterAfterEvictionOrRollover() throws Exception {
        final LogViewerAppender appender = newAppender();
        final String appId = "stalledWrite" + System.nanoTime();
        final String filename = LogViewerAppender.getFileName(appId, null);
        File logFile = writeOversizedLog(filename);
        UninterruptibleWriter stalled = new UninterruptibleWriter();
        try {
            appender.markLive(filename, stalled);
            appender.getCache().put(filename, stalled);
            appender.writeLine(appId, stalled, "stalled-line\n");
            assertTrue(LogViewerAppender.stuckFileWrites.containsKey(filename), "precondition: the write is stuck");

            // the stalled writer leaves the cache (eviction, expiry, reset)
            appender.getCache().invalidate(filename);
            awaitRemovalDispatchIdle();
            java.util.concurrent.ThreadPoolExecutor pool = (java.util.concurrent.ThreadPoolExecutor) LogViewerAppender.writerOpenExecutor();
            long tasksBefore = pool.getTaskCount();
            for (int i = 0; i < 5; i++) {
                assertNull(appender.getWriter(appId), "no writer may be opened on a file whose write is stuck");
            }
            assertEquals(tasksBefore, pool.getTaskCount(), "nothing may be submitted for the stalled file");

            // a full file is not rolled over under the stuck write
            appender.rollOverIfFull(filename, LogViewerAppender.getLogRoot());
            assertTrue(logFile.isFile(), "the file must stay in place");
            assertFalse(new File(filename + LogViewerAppender.LOG_ROLLING_EXT).exists());

            stalled.release.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (LogViewerAppender.stuckFileWrites.containsKey(filename) && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertFalse(LogViewerAppender.stuckFileWrites.containsKey(filename), "the entry must leave once the write returns");
            assertNotNull(appender.getWriter(appId), "logging to the file resumes once the write returns");
        } finally {
            stalled.release.countDown();
            LogViewerAppender.stuckWrites.remove(stalled);
            LogViewerAppender.writeUnhealthyUntil.remove(stalled);
            LogViewerAppender.stuckFileWrites.remove(filename);
            appender.stop();
        }
    }

    /** An {@link UninterruptibleWriter} that counts its closes. */
    private static class HeldWriter extends UninterruptibleWriter {
        final AtomicInteger closes = new AtomicInteger();

        @Override
        public void close() {
            closes.incrementAndGet();
        }
    }

    /** Starts a write to {@code writer} on a new thread and returns once it is running on a pool worker. */
    private static Thread startWrite(final LogViewerAppender appender, final String appId, final UninterruptibleWriter writer) throws InterruptedException {
        Thread logging = new Thread(() -> appender.writeLine(appId, writer, "line\n"), "test-logging");
        logging.setDaemon(true);
        logging.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (writer.writeCount.get() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertEquals(1, writer.writeCount.get(), "precondition: the write is running");
        return logging;
    }

    /**
     * The time before a stalled file's first write times out: its writer leaving the cache
     * (eviction, expiry) must not cost a second worker for a close that blocks behind the write,
     * and the next lines must not each open a new writer whose first write blocks one more. The
     * file is skipped from the moment the writer leaves, and the write's own worker closes the
     * writer once the write returns.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testWriterLeavingTheCacheMidWriteTakesNoMoreWorkersBeforeTheTimeout() throws Exception {
        final LogViewerAppender appender = newAppender();
        final String appId = "midWrite" + System.nanoTime();
        final String filename = LogViewerAppender.getFileName(appId, null);
        HeldWriter stalled = new HeldWriter();
        Thread logging = null;
        try {
            appender.markLive(filename, stalled);
            appender.getCache().put(filename, stalled);
            long started = System.nanoTime();
            logging = startWrite(appender, appId, stalled);
            // closes still queued by earlier tests would count as tasks below
            awaitRemovalDispatchIdle();
            java.util.concurrent.ThreadPoolExecutor pool = (java.util.concurrent.ThreadPoolExecutor) LogViewerAppender.writerOpenExecutor();
            long tasksBefore = pool.getTaskCount();

            appender.getCache().invalidate(filename);
            awaitRemovalDispatchIdle();

            assertTrue(LogViewerAppender.stuckFileWrites.containsKey(filename),
                    "the file must be skipped as soon as its writer leaves the cache mid-write");
            for (int i = 0; i < 5; i++) {
                assertNull(appender.getWriter(appId), "no writer may be opened on a file with a write still running");
            }
            assertEquals(tasksBefore, pool.getTaskCount(), "neither a close nor an open may be submitted while the write runs");
            assertEquals(0, stalled.closes.get(), "the writer cannot be closed under its running write");
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertTrue(elapsedMs < LogViewerAppender.WRITER_OPEN_TIMEOUT_SECONDS * 1000L,
                    "all of this must happen before the write times out, took " + elapsedMs + " ms");

            stalled.release.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while ((stalled.closes.get() == 0 || LogViewerAppender.stuckFileWrites.containsKey(filename)) && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertEquals(1, stalled.closes.get(), "the write's worker closes the writer once the write returns");
            assertFalse(LogViewerAppender.stuckFileWrites.containsKey(filename), "the entry must leave once the write returns");
            assertFalse(LogViewerAppender.deferredCloses.containsKey(stalled));
            assertNotNull(appender.getWriter(appId), "logging to the file resumes once the write returns");
        } finally {
            stalled.release.countDown();
            if (logging != null) {
                logging.join(15000);
            }
            LogViewerAppender.stuckWrites.remove(stalled);
            LogViewerAppender.writeUnhealthyUntil.remove(stalled);
            LogViewerAppender.stuckFileWrites.remove(filename);
            LogViewerAppender.deferredCloses.remove(stalled);
            appender.stop();
        }
    }

    /**
     * The file is recorded when its writer leaves the cache, on the thread that caused the
     * removal, not when the dispatched close gets to run: with the dispatch threads all busy (on
     * closes on the same stalled mount, say) every line until then would open another writer.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testWriterLeavingTheCacheMidWriteIsRecordedBeforeItsCloseIsDispatched() throws Exception {
        final LogViewerAppender appender = newAppender();
        final String appId = "midWriteBusyDispatch" + System.nanoTime();
        final String filename = LogViewerAppender.getFileName(appId, null);
        HeldWriter stalled = new HeldWriter();
        final CountDownLatch releaseDispatch = new CountDownLatch(1);
        Thread logging = null;
        try {
            appender.markLive(filename, stalled);
            appender.getCache().put(filename, stalled);
            logging = startWrite(appender, appId, stalled);
            // every dispatch thread busy, the queue free: the close below is queued, not run
            awaitRemovalDispatchIdle();
            final AtomicInteger busy = new AtomicInteger();
            for (int i = 0; i < LogViewerAppender.REMOVAL_DISPATCH_THREADS; i++) {
                LogViewerAppender.removalDispatchExecutor().execute(() -> {
                    busy.incrementAndGet();
                    com.google.common.util.concurrent.Uninterruptibles.awaitUninterruptibly(releaseDispatch);
                });
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (busy.get() < LogViewerAppender.REMOVAL_DISPATCH_THREADS && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
            assertEquals(LogViewerAppender.REMOVAL_DISPATCH_THREADS, busy.get(), "precondition: every dispatch thread is busy");

            appender.getCache().invalidate(filename);

            assertTrue(LogViewerAppender.stuckFileWrites.containsKey(filename),
                    "the file must be recorded by the removal itself");
            assertNull(appender.getWriter(appId), "no writer may be opened while the close is still queued");
        } finally {
            releaseDispatch.countDown();
            stalled.release.countDown();
            if (logging != null) {
                logging.join(15000);
            }
            awaitRemovalDispatchIdle();
            LogViewerAppender.stuckFileWrites.remove(filename);
            LogViewerAppender.deferredCloses.remove(stalled);
            appender.stop();
        }
    }

    /**
     * A healthy file loses no line when its writer is evicted in the middle of a write: the next
     * line waits for that write, within the grace, and is given a new writer.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testLineArrivingAsItsWriterIsEvictedMidWriteGetsANewWriter() throws Exception {
        final LogViewerAppender appender = newAppender();
        final String appId = "evictedMidWrite" + System.nanoTime();
        final String filename = LogViewerAppender.getFileName(appId, null);
        final HeldWriter slow = new HeldWriter();
        Thread logging = null;
        try {
            appender.markLive(filename, slow);
            appender.getCache().put(filename, slow);
            logging = startWrite(appender, appId, slow);
            // the removal records the file itself, so nothing is waited for here: the grace runs
            // from the start of the write
            appender.getCache().invalidate(filename);
            assertTrue(LogViewerAppender.stuckFileWrites.containsKey(filename), "precondition: the write is still running");
            // the write returns a little later, well within the grace
            Thread releaser = new Thread(() -> {
                com.google.common.util.concurrent.Uninterruptibles.sleepUninterruptibly(50, TimeUnit.MILLISECONDS);
                slow.release.countDown();
            });
            releaser.start();

            Writer next = appender.getWriter(appId);

            assertNotNull(next, "the line must get a writer once the running write returns");
            assertNotSame(slow, next);
            releaser.join();
        } finally {
            slow.release.countDown();
            if (logging != null) {
                logging.join(15000);
            }
            LogViewerAppender.stuckFileWrites.remove(filename);
            LogViewerAppender.deferredCloses.remove(slow);
            appender.stop();
        }
    }

    /**
     * A caller that needs the result (a rollover) waits for a close left to a running write: true
     * once the write's worker has closed the writer, with no close task of its own.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testCloseDuringARunningWriteIsDoneByThatWriteAndWaitedFor() throws Exception {
        final LogViewerAppender appender = newAppender();
        final String appId = "closeMidWrite" + System.nanoTime();
        final String filename = LogViewerAppender.getFileName(appId, null);
        final HeldWriter slow = new HeldWriter();
        Thread logging = null;
        try {
            appender.markLive(filename, slow);
            logging = startWrite(appender, appId, slow);
            awaitRemovalDispatchIdle();
            java.util.concurrent.ThreadPoolExecutor pool = (java.util.concurrent.ThreadPoolExecutor) LogViewerAppender.writerOpenExecutor();
            long tasksBefore = pool.getTaskCount();
            // the write returns once the close has been left to it
            Thread releaser = new Thread(() -> {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
                while (!LogViewerAppender.deferredCloses.containsKey(slow) && System.nanoTime() < deadline) {
                    com.google.common.util.concurrent.Uninterruptibles.sleepUninterruptibly(5, TimeUnit.MILLISECONDS);
                }
                slow.release.countDown();
            });
            releaser.start();

            assertTrue(appender.closeBounded(slow), "the close must be reported once the write's worker has closed the writer");

            assertEquals(1, slow.closes.get());
            assertEquals(tasksBefore, pool.getTaskCount(), "the close must not take a worker of its own");
            assertTrue(appender.closeBounded(slow), "a second close of the same writer sees it closed");
            assertEquals(1, slow.closes.get());
            releaser.join();
        } finally {
            slow.release.countDown();
            if (logging != null) {
                logging.join(15000);
            }
            LogViewerAppender.stuckFileWrites.remove(filename);
            LogViewerAppender.deferredCloses.remove(slow);
            appender.stop();
        }
    }

    /**
     * With virtual hosts, a refused linked log folder names the option that allows it, and the
     * file cools down instead of being resolved again on every log event.
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testRefusedLinkedLogFolderCoolsDownAndNamesTheOption() throws Exception {
        assumeLinksCanBeCreated();
        java.nio.file.Path base = Files.createTempDirectory("lva-profile-");
        java.nio.file.Path outside = Files.createTempDirectory("lva-elsewhere-");
        java.nio.file.Path logRoot = base.resolve("app_logs");
        String previousVirtualHost = System.getProperty("wflow.virtualhost");
        java.io.PrintStream previousErr = System.err;
        java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();
        LogViewerAppender appender = newAppender();
        String filename = logRoot.resolve("node/app/viewer.log").toString();
        try {
            Files.createSymbolicLink(logRoot, outside);
            System.setProperty("wflow.virtualhost", "true");
            LogViewerAppender.lastContainmentReport.set(0);
            System.setErr(new java.io.PrintStream(err, true));
            assertNull(appender.openWriter(filename, logRoot.toString()));
            System.setErr(previousErr);
            assertTrue(err.toString().contains(LogViewerAppender.SYSTEM_PROPERTY_ALLOW_LINKED_LOG_DIRECTORY), err.toString());
            assertTrue(LogViewerAppender.isCoolingDown(LogViewerAppender.openUnhealthyUntil, filename), "a refused file must cool down");
            assertFalse(Files.exists(outside.resolve("node")), "nothing may be created through the link");
        } finally {
            System.setErr(previousErr);
            LogViewerAppender.openUnhealthyUntil.remove(filename);
            if (previousVirtualHost == null) {
                System.clearProperty("wflow.virtualhost");
            } else {
                System.setProperty("wflow.virtualhost", previousVirtualHost);
            }
            appender.stop();
            Files.deleteIfExists(logRoot);
            Files.deleteIfExists(base);
            Files.deleteIfExists(outside);
        }
    }

    /** A close whose task threw (an Error from close()) reports the writer as not closed. */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testCloseThatThrowsReportsTheWriterOpen() throws Exception {
        LogViewerAppender appender = newAppender();
        Writer writer = new java.io.StringWriter() {
            @Override
            public void close() {
                throw new AssertionError("close failed");
            }
        };
        try {
            assertFalse(appender.closeBounded(writer));
        } finally {
            appender.stop();
        }
    }
}
