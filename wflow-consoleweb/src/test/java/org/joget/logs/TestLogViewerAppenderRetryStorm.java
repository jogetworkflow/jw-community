package org.joget.logs;

import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression coverage for the retry-storm/pool-exhaustion finding: bounding a single
 * open()/write()/flush()/close() call stops one stuck path from hanging its caller, but Guava
 * never caches a failed {@code load()}, so a permanently-broken key was retried on EVERY log
 * event, each burning a {@code writerOpenExecutor} slot for up to the full timeout -- eventually
 * starving every other, healthy key sharing the pool. The fix adds a per-key unhealthy-cooldown:
 * a key that just timed out is skipped instantly (no executor slot consumed) until the cooldown
 * expires.
 *
 * Uses a short 2s timeout / 5s cooldown (system properties, read once into {@code static final}
 * fields the first time {@link LogViewerAppender} loads) so the test runs quickly; guaranteed to
 * take effect only when this class is the first to touch {@code LogViewerAppender} in its
 * Surefire fork -- which the module's per-class forks ensure, and guarded with {@link Assume},
 * same pattern as {@link TestLogViewerAppenderSaturation}.
 */
public class TestLogViewerAppenderRetryStorm {

    private static boolean configAsExpected;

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
        System.setProperty("wflow.logviewer.writerOpenTimeoutSeconds", "2");
        System.setProperty("wflow.logviewer.writerUnhealthyCooldownSeconds", "5");
        tempHome = Files.createTempDirectory("lva-retry-junit-").toFile();
        System.setProperty("wflow.home", tempHome.getAbsolutePath());

        Field timeoutField = LogViewerAppender.class.getDeclaredField("WRITER_OPEN_TIMEOUT_SECONDS");
        timeoutField.setAccessible(true);
        Field cooldownField = LogViewerAppender.class.getDeclaredField("WRITER_UNHEALTHY_COOLDOWN_SECONDS");
        cooldownField.setAccessible(true);
        configAsExpected = (timeoutField.getLong(null) == 2L) && (cooldownField.getLong(null) == 5L);
    }

    /**
     * Load-bearing: fails (takes another ~2s instead of returning quickly) when the cooldown check
     * is temporarily removed and the pre-fix-equivalent (retry-every-time) code is restored.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testSecondCallForSameStuckKeyIsBoundedByCooldownNotFullTimeout() throws Exception {
        Assumptions.assumeTrue(configAsExpected, "requires isolated run so the timeout/cooldown overrides actually took effect "
                + "(mvn test -Dtest=TestLogViewerAppenderRetryStorm)");

        LogViewerAppender appender = LogViewerAppender.createAppender("RETRY", null, null);
        String appId = "retryStormKey";
        String filename = LogViewerAppender.getFileName(appId, null);
        File f = new File(filename);
        f.getParentFile().mkdirs();

        TestLogViewerAppenderConcurrency.makeFifoOrSkip(f);

        // First call: genuinely stuck (no reader ever attaches) -- must time out at ~2s, not hang
        // forever, and must return null.
        long t0 = System.nanoTime();
        Object firstResult = appender.getWriter(appId);
        long firstCallMs = (System.nanoTime() - t0) / 1_000_000;
        assertNull(firstResult, "a timed-out open() must return null");
        assertTrue(firstCallMs >= 1500 && firstCallMs < 10000,
                "first call should take roughly the 2s timeout (allow generous slack): took " + firstCallMs + "ms");

        // Second call, same key, immediately after: must be bounded by the cooldown check
        // (near-instant), not retry the full timeout again.
        long t1 = System.nanoTime();
        Object secondResult = appender.getWriter(appId);
        long secondCallMs = (System.nanoTime() - t1) / 1_000_000;
        assertNull(secondResult);
        assertTrue(secondCallMs < 1000, "second call for the same still-cooling-down key must return near-instantly, not "
                + "retry the full timeout: took " + secondCallMs + "ms");

        // Best-effort cleanup: release the FIFO's writer-side open() so the orphaned background
        // thread from the first (timed-out) attempt doesn't keep a real reader-less FIFO around.
        try (FileInputStream reader = new FileInputStream(f)) {
        } catch (Exception ignored) {
        }
    }

    /**
     * {@code buildCache()}'s loader deliberately
     * returns {@code null} while a key is cooling down (see {@link LogViewerAppender#isCoolingDown}), but Guava's
     * {@code LoadingCache} forbids a null value -- {@code get()} surfaces that as
     * {@code CacheLoader.InvalidCacheLoadException} on every single call. {@code getWriter()} used
     * to catch that with the same generic {@code catch(Exception)} as a genuine unexpected
     * failure and print a FULL STACK TRACE -- and {@code append()} calls {@code getWriter()} on
     * every log event, so this would spam stderr continuously for the entire cooldown window.
     * Load-bearing: without the dedicated {@code InvalidCacheLoadException} catch, repeated calls
     * during cooldown each print "...InvalidCacheLoadException..." to stderr.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testRepeatedCallsDuringCooldownDoNotSpamStackTraces() throws Exception {
        Assumptions.assumeTrue(configAsExpected, "requires isolated run so the timeout/cooldown overrides actually took effect "
                + "(mvn test -Dtest=TestLogViewerAppenderRetryStorm)");

        LogViewerAppender appender = LogViewerAppender.createAppender("RETRYSPAM", null, null);
        String appId = "retryStormSpamKey";
        String filename = LogViewerAppender.getFileName(appId, null);
        File f = new File(filename);
        f.getParentFile().mkdirs();

        TestLogViewerAppenderConcurrency.makeFifoOrSkip(f);

        // First call: times out and enters cooldown (same mechanism as the sibling test above).
        appender.getWriter(appId);

        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        java.io.PrintStream originalErr = System.err;
        System.setErr(new java.io.PrintStream(captured));
        try {
            // Simulates append() being called on every subsequent log event during cooldown.
            for (int i = 0; i < 5; i++) {
                assertNull(appender.getWriter(appId));
            }
        } finally {
            System.setErr(originalErr);
        }

        String stderrOutput = captured.toString("UTF-8");
        assertFalse(stderrOutput.contains("InvalidCacheLoadException"),
                "repeated getWriter() calls during cooldown must not print "
                + "InvalidCacheLoadException stack traces (would spam stderr for the entire "
                + "cooldown window on every real log event): " + stderrOutput);

        try (FileInputStream reader = new FileInputStream(f)) {
        } catch (Exception ignored) {
        }
    }
}
