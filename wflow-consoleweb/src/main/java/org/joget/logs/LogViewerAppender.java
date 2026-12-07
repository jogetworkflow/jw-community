package org.joget.logs;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.google.common.cache.RemovalNotification;
import com.google.common.collect.MapMaker;
import com.google.common.util.concurrent.Uninterruptibles;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import org.apache.commons.lang3.SystemUtils;
import org.apache.logging.log4j.core.Appender;
import org.apache.logging.log4j.core.Core;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.Layout;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.StringLayout;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.plugins.Plugin;
import org.apache.logging.log4j.core.config.plugins.PluginAttribute;
import org.apache.logging.log4j.core.config.plugins.PluginElement;
import org.apache.logging.log4j.core.config.plugins.PluginFactory;
import org.eclipse.jgit.util.FileUtils;
import org.joget.apps.datalist.table.DataListExportFilter;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.service.AppUtil;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.SecurityUtil;
import org.joget.commons.util.ServerUtil;
import org.joget.commons.util.SetupManager;

/**
 * Writes the files the Log Viewer tails: every log event goes to the node's console log
 * ({@value #CONSOLE_LOG}) and, when an app is current, to that app's own log, at
 * {@code <base dir>/app_logs/<node>/<appId>/viewer.log}. A file is rolled to {@code .rolling} once
 * it reaches {@link #MAX_FILESIZE}.
 *
 * <p><b>The logging thread never waits on file I/O for long.</b> {@link #append(LogEvent)} runs on
 * whichever thread logged, which may be holding a database connection, a transaction, or
 * the Cloud datasource's per-profile lock, so one log file on a stalled mount must not
 * freeze it (or every tenant whose lines share the console log). Therefore:
 * <ul>
 * <li>every open, write, flush and close runs on {@link #writerOpenExecutor}, and each wait for
 * one (and for the file lock or write slot before it) is bounded by
 * {@link #WRITER_OPEN_TIMEOUT_SECONDS} ({@link #loadWriter}, {@link #runBounded},
 * {@link #closeBounded}), so a log event waits at most a small multiple of that timeout;</li>
 * <li>a file or writer whose open, write or flush timed out is skipped for
 * {@link #WRITER_UNHEALTHY_COOLDOWN_SECONDS}, and nothing new is submitted for it while the
 * timed-out operation is still running, so a dead mount ties up one open or write worker per file
 * rather than one per log event (each timed-out close still holds its own worker until the close
 * returns);</li>
 * <li>a writer that leaves the cache while one of its writes is running is closed by that write's
 * worker once the write returns, and until then no new writer is opened for its file
 * ({@link #inFlightWrites}), so a file that stalls takes no further workers while its writers are
 * evicted and reopened in the time before its first write times out;</li>
 * <li>only one write per writer is in flight ({@link #writeSlots}), so callers queueing behind a
 * stuck writer do not each take a worker;</li>
 * <li>rollover (size check, close, rename) runs on {@link #rolloverExecutor}, and closes of writers
 * leaving the cache run on {@link #removalDispatchExecutor};</li>
 * <li>a saturated pool drops the line rather than running the work on the caller, and the
 * messages that can repeat on every log event (saturation, write failures, dropped lines,
 * containment refusals) are rate-limited; a timed-out open or write is reported once per
 * cooldown.</li>
 * </ul>
 *
 * <p><b>Rollover.</b> Writers are cached per filename. Rolling a file over closes its writer and
 * renames the file; this is done under the file's lock ({@link #filenameLocks}), which the cache
 * loader also holds while opening, so no writer is opened on the old file between the close and
 * the rename. {@link #liveWriters} catches a writer that was still on its way into the cache when
 * the rollover ran, and {@link #pendingRollovers} keeps one rollover per file at a time. A line
 * whose writer a rollover closed under it is written to the new writer ({@link #writeLine}).
 *
 * <p><b>Tenant isolation.</b> Worker threads inherit no thread-locals ({@link #newWorkerThread}),
 * so they carry no tenant profile or tenant security context and the Cloud security manager does
 * not restrict what they open. Instead, every path a worker opens, renames or deletes must resolve
 * inside the tenant's app_logs directory and must not be a symbolic link
 * ({@link #isContainedLogFile}); that directory is resolved on the logging thread and passed along
 * ({@link #logRoots}).
 *
 * <p>Timeout, cooldown and pool size can be tuned with the {@code wflow.logviewer.*} system
 * properties below.
 */
@Plugin(name = "LogViewerAppender", category = Core.CATEGORY_NAME, elementType = Appender.ELEMENT_TYPE, printObject = true)
public class LogViewerAppender extends AbstractAppender {

    protected volatile LoadingCache<String, Writer> qwCache = null;

    /** Writers kept open at once; the least recently used one is closed beyond this. */
    protected static final int SIZE = 40;
    public static final int MAX_FILESIZE = 200 * 1024; //200kb
    public static final String SYSTEM_PROPERTY_NODE_NAME = "wflow.name";

    public static final String LOG_DIRECTORY = "app_logs";
    public static final String LOG_NAME = "viewer";
    public static final String LOG_NAME_EXT = ".log";
    public static final String LOG_ROLLING_EXT = ".rolling";
    public static final String CONSOLE_LOG = "CONSOLE_LOG";

    // ---------------------------------------------------------------------------------------
    // Configuration
    // ---------------------------------------------------------------------------------------

    /**
     * Longest a caller waits for one open, write, flush or close, in seconds (default 10). Also
     * bounds waiting for a file's lock or for another thread's close of the same writer.
     */
    public static final String SYSTEM_PROPERTY_WRITER_OPEN_TIMEOUT_SECONDS = "wflow.logviewer.writerOpenTimeoutSeconds";
    protected static final long WRITER_OPEN_TIMEOUT_SECONDS =
            Math.max(1L, Long.getLong(SYSTEM_PROPERTY_WRITER_OPEN_TIMEOUT_SECONDS, 10L));

    /**
     * Maximum number of {@link #writerOpenExecutor} threads (default 200). Kept well above
     * {@link #SIZE} so a burst of first writes to many app logs is not rejected.
     */
    public static final String SYSTEM_PROPERTY_WRITER_OPEN_MAX_THREADS = "wflow.logviewer.writerOpenMaxThreads";
    /**
     * With virtual hosts, allows a profile's app_logs to be a link that leads outside the
     * profile's directory (an administrator's, e.g. to a larger volume). Off by default. It cannot
     * tell an administrator's link from one a tenant made before links were denied, so it
     * re-admits those as well. Read once, when this class loads.
     */
    public static final String SYSTEM_PROPERTY_ALLOW_LINKED_LOG_DIRECTORY = "wflow.logviewer.allowLinkedLogDirectory";
    protected static final boolean ALLOW_LINKED_LOG_DIRECTORY = Boolean.getBoolean(SYSTEM_PROPERTY_ALLOW_LINKED_LOG_DIRECTORY);
    protected static final int WRITER_OPEN_MAX_THREADS =
            Math.max(1, Integer.getInteger(SYSTEM_PROPERTY_WRITER_OPEN_MAX_THREADS, 200));

    /**
     * How long, in seconds, a file or writer whose operation timed out is skipped without trying
     * again (default 30). Without it, a permanently broken path (dead mount, full disk) would hold
     * a worker for a full timeout on every log event and starve every healthy file. Also the
     * interval between two copies of the same stderr message.
     */
    public static final String SYSTEM_PROPERTY_WRITER_UNHEALTHY_COOLDOWN_SECONDS = "wflow.logviewer.writerUnhealthyCooldownSeconds";
    protected static final long WRITER_UNHEALTHY_COOLDOWN_SECONDS =
            Math.max(1L, Long.getLong(SYSTEM_PROPERTY_WRITER_UNHEALTHY_COOLDOWN_SECONDS, 30L));

    // ---------------------------------------------------------------------------------------
    // Worker pools. Private: their threads have no tenant context, so nothing outside this class
    // may hand them work (the Cloud reflection guard also blocks scripts from reading them).
    // ---------------------------------------------------------------------------------------

    /**
     * Runs every writer open, write, flush and close. Rejects work when all threads are busy
     * (AbortPolicy) instead of {@code CallerRunsPolicy}, which would run the I/O on the logging
     * thread with no timeout at all.
     */
    private static final ExecutorService writerOpenExecutor = new ThreadPoolExecutor(
            0, WRITER_OPEN_MAX_THREADS, 60L, TimeUnit.SECONDS,
            new SynchronousQueue<Runnable>(),
            r -> newWorkerThread(r, "LogViewerAppender-writerOpen"));

    /**
     * Closes writers that leave the cache (eviction, expiry, invalidation), because Guava runs the
     * removal listener on whichever thread caused the removal, often a logging thread. A separate
     * pool from {@link #writerOpenExecutor}: each close is itself submitted there, and with one
     * shared pool a saturated pool would reject the dispatch and the close would be lost. A fixed
     * set of core threads with a queue, so a burst of removals queues instead of starting a thread
     * each; the core size must not be 0, since a ThreadPoolExecutor only grows past its core size
     * once the queue is full. When the queue is full, the close runs on a fallback thread
     * ({@link #startFallbackClose}).
     */
    protected static final int REMOVAL_DISPATCH_THREADS = 8;
    private static final ExecutorService removalDispatchExecutor = newDaemonPool(REMOVAL_DISPATCH_THREADS, "LogViewerAppender-removalDispatch");

    /**
     * Runs {@link #rollOverIfFull}. Its own pool: the size check and rename are plain filesystem
     * calls with no timeout, and renames stuck on one tenant's dead mount must not hold up other
     * tenants' writer closes.
     */
    protected static final int ROLLOVER_THREADS = 4;
    private static final ExecutorService rolloverExecutor = newDaemonPool(ROLLOVER_THREADS, "LogViewerAppender-rollover");

    /**
     * Cap on concurrent fallback close threads ({@link #startFallbackClose}). Removals are driven
     * by log events, so with every dispatch thread stuck an eviction storm could otherwise start
     * one thread per evicted writer.
     */
    protected static final int MAX_FALLBACK_CLOSE_THREADS = REMOVAL_DISPATCH_THREADS;
    protected static final AtomicInteger fallbackCloseThreads = new AtomicInteger();

    // ---------------------------------------------------------------------------------------
    // Failure tracking. Maps keyed by tenant-influenced filenames are bounded and expire (an app
    // id comes from the current app definition, which tenant code can set), except stuckOpens and
    // stuckFileWrites, which are bounded by the writer pool instead (each entry holds a worker
    // until its I/O returns); maps keyed by Writer are cleared when the
    // writer closes (deferredCloses: when the writer's running write returns), or hold it weakly.
    // ---------------------------------------------------------------------------------------

    /** Files whose last open timed out, with the time their cooldown ends. */
    protected static final ConcurrentMap<String, Long> openUnhealthyUntil = boundedMap(10000, WRITER_UNHEALTHY_COOLDOWN_SECONDS * 2);
    /** Writers whose last write or flush timed out, with the time their cooldown ends. */
    protected static final ConcurrentHashMap<Writer, Long> writeUnhealthyUntil = new ConcurrentHashMap<Writer, Long>();

    /**
     * Timed-out opens (by filename) and writes (by writer) that are still running. Blocking I/O on
     * a dead mount ignores {@code Future.cancel(true)} and keeps its worker, so while the previous
     * attempt is still running no new one is submitted, even after the cooldown ends; otherwise
     * each retry would strand one more worker until the pool was full. The flag is set by the task
     * when it actually starts and cleared when its I/O returns, so a task cancelled before it
     * started is not mistaken for a stuck one.
     *
     * <p>{@code stuckOpens} does not expire, unlike the other filename-keyed maps: a forgotten open
     * that is still blocked would let the next one strand another worker. An entry leaves when its
     * open returns, so the map holds only opens still running, each of which holds a pool thread.
     * Meanwhile that file's log lines are dropped (one "timed out opening writer" message, then
     * silence); logging to it resumes by itself once the open returns, e.g. when the mount comes
     * back. An open that never returns keeps the file skipped until a restart.
     */
    protected static final ConcurrentMap<String, AtomicBoolean> stuckOpens = new ConcurrentHashMap<String, AtomicBoolean>();
    protected static final ConcurrentHashMap<Writer, AtomicBoolean> stuckWrites = new ConcurrentHashMap<Writer, AtomicBoolean>();
    /**
     * By filename: a write still running on one of the file's writers that has timed out or
     * whose writer has left the cache (see {@link #inFlightWrites}). The writer leaves the cache
     * (size eviction, expiry, rollover) while its write hangs, and without this the next line
     * would open a new writer on the same stalled file whose write would hold another worker, one
     * per replaced writer, until the pool was gone. Like {@code stuckOpens}, an entry leaves when
     * its write returns, and meanwhile no writer is opened for the file and its lines are dropped
     * (after {@link #DEPARTED_WRITE_GRACE_MS} for a write that has not timed out).
     */
    protected static final ConcurrentMap<String, AtomicBoolean> stuckFileWrites = new ConcurrentHashMap<String, AtomicBoolean>();
    /**
     * The write or flush running on each writer right now, from the moment its worker starts it
     * until its I/O returns. {@link #closeBounded} reads it: a writer that leaves the cache
     * (eviction, expiry, rollover) with a write still running may be on a stalled file whose
     * timeout has not passed yet. Its file is then recorded in {@link #stuckFileWrites} at once,
     * not at the timeout, so the next line does not open another writer whose first write would
     * block one more worker, and its close is left to the write's own worker
     * ({@link #deferredCloses}) instead of taking a second worker that blocks behind the write.
     */
    protected static final ConcurrentMap<Writer, InFlightWrite> inFlightWrites =
            new MapMaker().weakKeys().<Writer, InFlightWrite>makeMap();

    /**
     * Closes waiting for a running write, by writer: the write's worker runs the close when the
     * write returns. An entry leaves when it is run (or is withdrawn by {@link #deferClose}, the
     * write having returned first), so the map holds only writers with a write still running,
     * each of which holds a pool thread.
     */
    protected static final ConcurrentMap<Writer, Runnable> deferredCloses = new ConcurrentHashMap<Writer, Runnable>();

    /**
     * How long, in milliseconds, a log event waits for a write still running on a writer that has
     * left the cache before its file is taken as stalled and the line dropped (default 1000).
     * Counted from the start of that write, so however many events arrive, none waits past that
     * moment. A healthy write returns well within it, also on a loaded host, so a line arriving
     * just as its file's writer is evicted or rolled over mid-write is written to the new writer,
     * not lost.
     */
    public static final String SYSTEM_PROPERTY_DEPARTED_WRITE_GRACE_MILLIS = "wflow.logviewer.departedWriteGraceMillis";
    protected static final long DEPARTED_WRITE_GRACE_MS =
            Math.max(0L, Math.min(WRITER_OPEN_TIMEOUT_SECONDS * 1000L, Long.getLong(SYSTEM_PROPERTY_DEPARTED_WRITE_GRACE_MILLIS, 1000L)));

    /** The "still running" flag of one write or flush, with when it started and a latch for its end. */
    protected static final class InFlightWrite extends AtomicBoolean {
        volatile long startedNanos;
        final CountDownLatch done = new CountDownLatch(1);
    }

    /** The filename each live writer was opened for, so a stuck write can be recorded for its file. */
    protected static final ConcurrentMap<Writer, String> writerFilenames =
            new MapMaker().weakKeys().<Writer, String>makeMap();

    /**
     * One in-flight write or flush per writer. Writes to one writer are serialised by the writer's
     * own lock anyway; without this, every thread logging to a stuck writer would take a worker of
     * its own, blocked on that lock, before the first timeout was even recorded.
     */
    protected static final ConcurrentMap<Writer, Semaphore> writeSlots =
            new MapMaker().weakKeys().<Writer, Semaphore>makeMap();

    /**
     * Writers {@link #closeBounded} has started closing, each with a latch released when the
     * close finishes. Rollover and reset both close a writer and remove it from the cache, so the
     * removal listener closes it as well; whichever close starts second waits for the first
     * instead of closing again, so the writer is closed once and a rollover does not rename the
     * file while the close of the writer it removed is still running. (A later rollover may, once
     * a new writer has replaced that one; the old writer's descriptor follows the renamed file.)
     */
    protected static final ConcurrentMap<Writer, CountDownLatch> closingWriters =
            new MapMaker().weakKeys().<Writer, CountDownLatch>makeMap();

    /**
     * The latch {@link #closeBounded} puts in {@link #closingWriters}, which also records whether
     * the writer was closed: a close can be skipped (the pool and the fallback threads full) or
     * still be waiting for a running write, and a later closer of the same writer must not take a
     * released latch for a closed writer.
     */
    protected static final class CloseLatch extends CountDownLatch {
        volatile boolean closed;
        /** The close was left to the worker of a write still running (see {@link #deferredCloses}). */
        volatile boolean deferred;

        CloseLatch() {
            super(1);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Rollover and writer bookkeeping
    // ---------------------------------------------------------------------------------------

    /**
     * Per-filename lock held by the cache loader while it opens a writer and by
     * {@link #rollOverIfFull} while it closes and renames. Always acquired with a timeout
     * ({@link #lockFilename}), since the holder may be stuck in a rename on a stalled mount. Weak
     * values: an entry disappears once no thread holds or waits for its lock.
     */
    private static final ConcurrentMap<String, ReentrantLock> filenameLocks =
            new MapMaker().weakValues().<String, ReentrantLock>makeMap();

    /**
     * The writer the loader most recently opened for each filename, recorded while the loader
     * still holds the file's lock. Guava stores a loaded value only after load() returns, and
     * {@code asMap().remove()} treats an entry that is still loading as absent, so a rollover in
     * that gap would remove nothing and the writer stored afterwards would keep writing into the
     * renamed {@code .rolling} file. Rollover therefore also closes the writer recorded here, and
     * {@link #getWriter(String)} discards a cached writer that is not the live one for its file.
     * Per instance, like the cache.
     */
    protected final ConcurrentHashMap<String, Writer> liveWriters = new ConcurrentHashMap<String, Writer>();

    /**
     * Filenames with a rollover queued or running. Without it, every log event arriving before
     * the rename finished would see the file still over {@link #MAX_FILESIZE} and queue another
     * rollover, and a late duplicate would rename the fresh log over the just-rolled file.
     */
    protected static final Set<String> pendingRollovers = ConcurrentHashMap.newKeySet();

    /** Minimum time between two rollover size checks of the same file. */
    protected static final long ROLLOVER_CHECK_INTERVAL_MS = 1000L;
    protected static final Cache<String, Long> lastRolloverCheck = CacheBuilder.newBuilder()
            .maximumSize(10000)
            .expireAfterWrite(1, TimeUnit.MINUTES)
            .build();

    /**
     * The app_logs directory each log file must stay inside, keyed by filename. It depends on the
     * tenant profile, so it is computed on the logging thread and read by the worker that opens
     * the file.
     */
    protected static final Cache<String, String> logRoots = CacheBuilder.newBuilder()
            .maximumSize(10000)
            .expireAfterAccess(1, TimeUnit.HOURS)
            .build();

    // ---------------------------------------------------------------------------------------
    // Rate-limited stderr messages: each kind is printed at most once per cooldown window, on its
    // own timestamp so a frequent kind cannot hide a rarer one.
    // ---------------------------------------------------------------------------------------

    /** A pool rejected work. */
    protected static final AtomicLong lastSaturationReport = new AtomicLong();
    /** A write or flush failed. */
    protected static final AtomicLong lastWriteErrorReport = new AtomicLong();
    /** The fallback close threads are all in use. */
    protected static final AtomicLong lastFallbackCloseReport = new AtomicLong();
    /** A line was dropped after queueing too long behind other writes to the same file. */
    protected static final AtomicLong lastQueuedDropReport = new AtomicLong();
    /** Lines are dropped for a file whose replaced writer still has a write running. */
    protected static final AtomicLong lastRunningWriteDropReport = new AtomicLong();
    /** A log path resolved outside app_logs. */
    protected static final AtomicLong lastContainmentReport = new AtomicLong();

    /** Set by {@link #reset()}, cleared by {@link #start()}; a stopped appender opens no new writers. */
    protected volatile boolean stopped = false;

    protected static boolean startLogging = false;

    @PluginFactory
    public static LogViewerAppender createAppender(
            @PluginAttribute("name") final String name,
            @PluginElement("Filter") final Filter filter,
            @PluginElement("Layout") final StringLayout layout) {
        return new LogViewerAppender(name, filter, layout);
    }

    private LogViewerAppender(final String name, final Filter filter, final StringLayout layout) {
        super(name, filter, layout, true, null);
    }

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    private static ExecutorService newDaemonPool(int threads, final String name) {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                threads, threads, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<Runnable>(1000),
                r -> newWorkerThread(r, name));
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    /**
     * A daemon thread that inherits no thread-locals. Workers are created lazily on whichever
     * logging thread first needs one, and a plain {@code new Thread(r, name)} would copy that
     * thread's InheritableThreadLocals for the worker's whole life, including
     * the Cloud security manager's "active" flag and HostManager's tenant profile. Every later
     * open, rename or close the worker did for another tenant's log would then be checked against
     * the first tenant's directory and denied.
     */
    protected static Thread newWorkerThread(Runnable r, String name) {
        Thread t = new Thread(null, r, name, 0, false);
        t.setDaemon(true);
        return t;
    }

    // Package-private accessors for tests only.
    static ExecutorService writerOpenExecutor() {
        return writerOpenExecutor;
    }

    static ExecutorService removalDispatchExecutor() {
        return removalDispatchExecutor;
    }

    static ExecutorService rolloverExecutor() {
        return rolloverExecutor;
    }

    /** A size-bounded, expiring map for state keyed by tenant-influenced names. */
    private static <K, V> ConcurrentMap<K, V> boundedMap(long maxSize, long expireSeconds) {
        return CacheBuilder.newBuilder()
                .maximumSize(maxSize)
                .expireAfterWrite(expireSeconds, TimeUnit.SECONDS)
                .<K, V>build()
                .asMap();
    }

    /** Whether {@code key}'s cooldown is still running; drops the entry once it has ended. */
    protected static boolean isCoolingDown(Map<?, Long> unhealthyMap, Object key) {
        Long until = unhealthyMap.get(key);
        if (until == null) {
            return false;
        }
        if (System.currentTimeMillis() >= until) {
            unhealthyMap.remove(key, until);
            return false;
        }
        return true;
    }

    protected static <K> void markUnhealthy(Map<K, Long> unhealthyMap, K key) {
        unhealthyMap.put(key, System.currentTimeMillis() + (WRITER_UNHEALTHY_COOLDOWN_SECONDS * 1000L));
    }

    protected static <K> void markHealthy(Map<K, Long> unhealthyMap, K key) {
        unhealthyMap.remove(key);
    }

    /** True while a previously timed-out task for {@code key} is still running. */
    protected static <K> boolean isStillStuck(Map<K, AtomicBoolean> stuckMap, K key) {
        AtomicBoolean running = stuckMap.get(key);
        if (running == null) {
            return false;
        }
        if (running.get()) {
            return true;
        }
        stuckMap.remove(key, running);
        return false;
    }

    /**
     * Whether a write to {@code filename} is still running on a writer that has left the cache
     * (see {@link #stuckFileWrites}). A write that started less than
     * {@link #DEPARTED_WRITE_GRACE_MS} ago is waited for first, up to that long.
     */
    protected static boolean hasUnfinishedWrite(String filename) {
        AtomicBoolean running = stuckFileWrites.get(filename);
        if (running instanceof InFlightWrite && running.get()) {
            InFlightWrite write = (InFlightWrite) running;
            long leftNanos = TimeUnit.MILLISECONDS.toNanos(DEPARTED_WRITE_GRACE_MS) - (System.nanoTime() - write.startedNanos);
            if (leftNanos > 0) {
                Uninterruptibles.awaitUninterruptibly(write.done, leftNanos, TimeUnit.NANOSECONDS);
            }
        }
        if (!isStillStuck(stuckFileWrites, filename)) {
            return false;
        }
        reportRateLimited(lastRunningWriteDropReport, "LogViewerAppender: dropping log lines for " + filename
                + " while a write to it is still running");
        return true;
    }

    /**
     * If a write is running on {@code writer}, records the writer's file in
     * {@link #stuckFileWrites} and returns the write; otherwise null. No I/O, so it can run on a
     * logging thread.
     */
    protected static InFlightWrite recordRunningWrite(Writer writer) {
        InFlightWrite inFlight = inFlightWrites.get(writer);
        if (inFlight == null || !inFlight.get()) {
            return null;
        }
        String file = writerFilenames.get(writer);
        if (file != null) {
            stuckFileWrites.put(file, inFlight);
            if (!inFlight.get()) {
                // The write has returned meanwhile, so it is not stuck.
                stuckFileWrites.remove(file, inFlight);
            }
        }
        return inFlight;
    }

    /** {@link #reportRateLimited} for "pool saturated" messages. */
    protected static boolean reportSaturation(String message) {
        return reportRateLimited(lastSaturationReport, message);
    }

    /**
     * Prints {@code message} to stderr unless a message sharing {@code last} was printed within
     * the cooldown window, so a persistent failure does not add a stderr write to every log event.
     * Returns whether it printed.
     */
    protected static boolean reportRateLimited(AtomicLong last, String message) {
        long now = System.currentTimeMillis();
        long previous = last.get();
        if (now - previous < WRITER_UNHEALTHY_COOLDOWN_SECONDS * 1000L || !last.compareAndSet(previous, now)) {
            return false;
        }
        System.err.println(message);
        return true;
    }

    /** The current tenant's app_logs directory (string only, no I/O). */
    protected static String getLogRoot() {
        return SetupManager.getBaseDirectory() + File.separator + LOG_DIRECTORY;
    }

    /**
     * Whether {@code file} really lies inside {@code logRoot} once symbolic links (and, on
     * Windows, junctions) are resolved, and is not itself a symbolic link. A path below a
     * dangling link is refused (see {@link #realPath}). Without this, a tenant could point its
     * app's log file, or an app or node directory, at a file outside its app_logs (such as the
     * shared app_session.properties) and have log lines appended to it. {@code logRoot} itself may
     * be a link, e.g. an administrator pointing app_logs at a larger volume. With virtual hosts
     * (Joget Cloud), where tenant code could create links before the Cloud security manager
     * denied it, such a link must stay inside the profile's own directory unless
     * {@link #SYSTEM_PROPERTY_ALLOW_LINKED_LOG_DIRECTORY} is set: a tenant's own old link would
     * otherwise send its log lines anywhere. Only the last path component is opened without
     * following links, so a directory swapped for a link between this check and the open is not
     * caught; tenant code can no longer create such a link.
     */
    protected static boolean isContainedLogFile(File file, String logRoot) {
        if (file == null || logRoot == null) {
            return false;
        }
        try {
            if (Files.isSymbolicLink(file.toPath())) {
                return false;
            }
            File parent = file.getAbsoluteFile().getParentFile();
            if (parent == null) {
                return false;
            }
            File root = new File(logRoot).getAbsoluteFile();
            Path realRoot = realPath(root);
            if (isRefusedLinkedLogRoot(root, realRoot)) {
                return false;
            }
            return realPath(parent).startsWith(realRoot);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Whether {@code root}, a profile's app_logs, is refused for resolving outside its parent (the
     * profile's directory) with virtual hosts on and {@link #SYSTEM_PROPERTY_ALLOW_LINKED_LOG_DIRECTORY}
     * not set.
     */
    private static boolean isRefusedLinkedLogRoot(File root, Path realRoot) throws IOException {
        return HostManager.isVirtualHostEnabled() && !ALLOW_LINKED_LOG_DIRECTORY
                && root.getParentFile() != null && !realRoot.startsWith(realPath(root.getParentFile()));
    }

    /** {@link #isRefusedLinkedLogRoot} for a log root by name; false if it cannot be resolved. */
    private static boolean isRefusedLinkedLogRoot(String logRoot) {
        try {
            File root = new File(logRoot).getAbsoluteFile();
            return isRefusedLinkedLogRoot(root, realPath(root));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * {@code file} with every symbolic link resolved, including on Windows, where
     * {@link File#getCanonicalPath()} leaves links (and junctions) in place. The part of the path
     * that does not exist yet, such as a log directory about to be created, is appended as it is.
     * A dangling link fails the resolution, so it is never taken for a directory still to come.
     * On Windows, a parent that the server account may not list falls back to the canonical path,
     * which leaves junctions below it unresolved; only the operating system account can create
     * those, since tenant code does not run there.
     */
    private static Path realPath(File file) throws IOException {
        Path path = file.toPath().toAbsolutePath();
        Path existing = path;
        while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
            existing = existing.getParent();
        }
        if (existing == null) {
            return path.normalize();
        }
        Path real;
        try {
            real = existing.toRealPath();
        } catch (AccessDeniedException e) {
            if (!SystemUtils.IS_OS_WINDOWS) {
                throw e;
            }
            // On Windows toRealPath() lists every folder from the drive root down, so a parent the
            // server account may pass through but not list fails it. Fall back to the canonical
            // path, as this check did before it resolved links on Windows too.
            real = existing.toFile().getCanonicalFile().toPath();
        }
        return real.resolve(existing.relativize(path)).normalize();
    }

    /**
     * {@link #isContainedLogFile} for each of {@code files}; reports (rate-limited) and returns
     * false at the first one that is not contained.
     */
    private static boolean checkContained(String action, String filename, String logRoot, File... files) {
        for (File file : files) {
            if (!isContainedLogFile(file, logRoot)) {
                if (logRoot != null && isRefusedLinkedLogRoot(logRoot)) {
                    reportRateLimited(lastContainmentReport, "LogViewerAppender: refusing to " + action + " " + filename
                            + ": " + logRoot + " is a link to a folder outside the profile's folder; set -D"
                            + SYSTEM_PROPERTY_ALLOW_LINKED_LOG_DIRECTORY + "=true to allow it");
                } else {
                    reportRateLimited(lastContainmentReport, "LogViewerAppender: refusing to " + action + " " + filename
                            + ", it resolves outside " + logRoot + ", is a symbolic link, or its path cannot be resolved");
                }
                return false;
            }
        }
        return true;
    }

    /**
     * {@code lock.tryLock(timeout)} that keeps waiting when interrupted and restores the interrupt
     * afterwards. Logging must not depend on the caller's interrupt status: code that restores an
     * interrupt and then logs why would otherwise lose exactly that line. The other waits in this
     * class are uninterruptible for the same reason.
     */
    protected static boolean tryLockUninterruptibly(ReentrantLock lock, long timeout, TimeUnit unit) {
        boolean interrupted = false;
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        try {
            while (true) {
                try {
                    return lock.tryLock(Math.max(0L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                } catch (InterruptedException ie) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Acquires {@code filename}'s lock within the writer timeout; returns null if it could not. */
    protected static ReentrantLock lockFilename(String filename) {
        ReentrantLock lock = filenameLocks.computeIfAbsent(filename, k -> new ReentrantLock());
        return tryLockUninterruptibly(lock, WRITER_OPEN_TIMEOUT_SECONDS, TimeUnit.SECONDS) ? lock : null;
    }

    protected static void closeQuietly(Writer writer) {
        if (writer != null) {
            try {
                writer.close();
            } catch (Exception e) {
                // best-effort close
            }
        }
    }

    /**
     * Runs {@code close} on a new worker thread, at most {@link #MAX_FALLBACK_CLOSE_THREADS} at a
     * time. Used when a pool rejects a close, instead of closing on the calling thread, which may
     * be a logging thread and would then close with no timeout. Past the cap the close is skipped
     * and false returned: the writer is already out of the cache, and the JDK's file-descriptor
     * cleaner releases its descriptor once it is unreachable.
     */
    protected static boolean startFallbackClose(final Runnable close) {
        if (fallbackCloseThreads.incrementAndGet() > MAX_FALLBACK_CLOSE_THREADS) {
            fallbackCloseThreads.decrementAndGet();
            reportRateLimited(lastFallbackCloseReport, "LogViewerAppender: writer close threads saturated, leaving a writer to be closed by GC");
            return false;
        }
        boolean started = false;
        try {
            newWorkerThread(() -> {
                try {
                    close.run();
                } finally {
                    fallbackCloseThreads.decrementAndGet();
                }
            }, "LogViewerAppender-removalFallback").start();
            started = true;
        } finally {
            if (!started) {
                fallbackCloseThreads.decrementAndGet();
            }
        }
        return true;
    }

    // ---------------------------------------------------------------------------------------
    // Writer cache
    // ---------------------------------------------------------------------------------------

    protected LoadingCache<String, Writer> getCache() {
        LoadingCache<String, Writer> cache = qwCache;
        if (cache == null) {
            synchronized (this) {
                cache = qwCache;
                if (cache == null) {
                    cache = buildCache();
                    qwCache = cache;
                }
            }
        }
        return cache;
    }

    /**
     * Writers by filename, opened by {@link #loadWriter} and closed by {@link #onWriterRemoved}
     * when they leave the cache.
     */
    protected LoadingCache<String, Writer> buildCache() {
        return CacheBuilder.newBuilder()
                .maximumSize(SIZE)
                .expireAfterAccess(10, TimeUnit.MINUTES)
                .removalListener(this::onWriterRemoved)
                .build(new CacheLoader<String, Writer>() {
                    @Override
                    public Writer load(String filename) {
                        return loadWriter(filename);
                    }
                });
    }

    /**
     * Cache loader: opens {@code filename}'s writer on {@link #writerOpenExecutor} under the
     * file's lock (see {@link #filenameLocks}) and waits for it, bounded. Returns null, which
     * {@link #getWriter} sees as {@code InvalidCacheLoadException}, when the appender is stopped,
     * the file is cooling down, an earlier open of it or a write on a writer it replaces is still
     * running, a rollover holds the lock too long, the pool is saturated, or the open times out.
     */
    protected Writer loadWriter(final String filename) {
        final String normalizedFilename = SecurityUtil.normalizedFileName(filename);
        // a failed open cools down under the name openWriter is given, which can differ from the
        // cache key (an encoded or non-NFC path)
        if (stopped || isCoolingDown(openUnhealthyUntil, filename) || isCoolingDown(openUnhealthyUntil, normalizedFilename)
                || isStillStuck(stuckOpens, filename) || hasUnfinishedWrite(filename)) {
            return null;
        }
        ReentrantLock held = filenameLocks.get(filename);
        if (held != null && held.isHeldByCurrentThread()) {
            // This thread is rolling this file over (e.g. something logs during the rename); the
            // lock is reentrant, so without this the line would open a writer on the file being
            // renamed.
            return null;
        }
        final String logRoot = logRoots.getIfPresent(filename);
        // Guava already serialises loads of the same key within this cache; the lock is shared
        // with rollovers of the same file and with any other appender instance (the lock map is
        // static, e.g. during a Log4j reconfiguration).
        ReentrantLock lock = lockFilename(filename);
        if (lock == null) {
            // A rollover of this file is stuck in filesystem I/O. Cool the file down like a
            // timed-out open, so only one log event per cooldown waits for the lock.
            markUnhealthy(openUnhealthyUntil, filename);
            System.err.println("LogViewerAppender: timed out waiting for rollover of " + normalizedFilename
                    + " after " + WRITER_OPEN_TIMEOUT_SECONDS + "s");
            return null;
        }
        try {
            if (isStillStuck(stuckOpens, filename) || hasUnfinishedWrite(filename)) {
                // Again under the lock: another appender instance's open may have timed out
                // meanwhile, or a write still running was recorded for the file after the check
                // above (its writer only just left the cache, or the rollover that held the lock
                // gave up on it). The same grace applies; it ends at a fixed moment, so the two
                // checks together wait no longer than one.
                return null;
            }
            // Whichever side gives up first owns the writer: if this caller times out first, the
            // still-running open closes its own writer when it returns (see abandonOpen()).
            final AtomicBoolean handedOff = new AtomicBoolean(false);
            final AtomicBoolean running = new AtomicBoolean(false);
            Future<Writer> future;
            try {
                future = writerOpenExecutor.submit(() -> {
                    running.set(true);
                    try {
                        if (handedOff.get()) {
                            // The caller gave up before this open started. Checked after setting
                            // running, so either this open is skipped or abandonOpen() sees it
                            // running and keeps its stuckOpens entry.
                            return null;
                        }
                        Writer writer = openWriter(normalizedFilename, logRoot);
                        if (handedOff.compareAndSet(false, true)) {
                            return writer;
                        }
                        closeQuietly(writer);
                        return null;
                    } finally {
                        running.set(false);
                        stuckOpens.remove(filename, running);
                    }
                });
            } catch (RejectedExecutionException ree) {
                // Saturation is not this file's fault, so it is not cooled down.
                reportSaturation("LogViewerAppender: writer-open pool saturated, dropping open for "
                        + normalizedFilename);
                return null;
            }
            try {
                Writer writer = Uninterruptibles.getUninterruptibly(future, WRITER_OPEN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                if (writer != null) {
                    // a failed open has cooled the file down itself (see openWriter)
                    markHealthy(openUnhealthyUntil, filename);
                }
                return markLive(filename, writer);
            } catch (TimeoutException te) {
                Writer writer = abandonOpen(filename, future, handedOff, running);
                if (writer != null) {
                    markHealthy(openUnhealthyUntil, filename);
                    return markLive(filename, writer);
                }
                markUnhealthy(openUnhealthyUntil, filename);
                System.err.println("LogViewerAppender: timed out opening writer for " + normalizedFilename
                        + " after " + WRITER_OPEN_TIMEOUT_SECONDS + "s");
                return null;
            } catch (Exception e) {
                e.printStackTrace();
                return null;
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Gives up on an open that did not finish in time. Returns the writer instead if the open
     * completed in the instant between the timeout and this call (it has already handed it over,
     * so nobody else will close it); otherwise the open closes its own writer when it returns.
     */
    private static Writer abandonOpen(String filename, Future<Writer> future, AtomicBoolean handedOff, AtomicBoolean running) {
        if (handedOff.compareAndSet(false, true)) {
            future.cancel(true);
            stuckOpens.put(filename, running);
            if (!running.get()) {
                // The open has returned, or will skip itself, so it is not stuck.
                stuckOpens.remove(filename, running);
            }
            return null;
        }
        try {
            return Uninterruptibles.getUninterruptibly(future);
        } catch (ExecutionException e) {
            return null;
        }
    }

    /** Records {@code writer} as the live writer for {@code filename}; call with its lock held. */
    protected Writer markLive(String filename, Writer writer) {
        if (writer != null && stopped) {
            // Opened while reset() ran: this cache is no longer used, so nothing would close it.
            closeBounded(writer);
            return null;
        }
        if (writer != null) {
            liveWriters.put(filename, writer);
            writerFilenames.put(writer, filename);
        }
        return writer;
    }

    /**
     * The file I/O of an open, run on {@link #writerOpenExecutor}. Creates the file's directory
     * if needed, opens it for append without following links, and writes the layout header.
     * Returns null if the file is not contained in {@code logRoot} or cannot be opened.
     */
    protected Writer openWriter(String filename, String logRoot) {
        Writer writer = null;
        File file = new File(filename);
        try {
            // Checked before mkdirs, which would otherwise follow a linked directory. A refused file
            // cools down, so it is not resolved again on every log event.
            if (!checkContained("open", filename, logRoot, file)) {
                markUnhealthy(openUnhealthyUntil, filename);
                return null;
            }
            if (!file.exists()) {
                file.getParentFile().mkdirs();
                // Checked again: a directory swapped for a link while mkdirs ran is caught here.
                if (!checkContained("open", filename, logRoot, file)) {
                    markUnhealthy(openUnhealthyUntil, filename);
                    return null;
                }
            }
            // NOFOLLOW_LINKS: a link created after the check above is not followed either.
            OutputStream ostream = Files.newOutputStream(file.toPath(), StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            writer = new OutputStreamWriter(ostream, "UTF-8");
            writeHeader(writer);
        } catch (Exception e) {
            // e.g. app_logs not writable, or the header write failed: cooled down like a timed-out
            // open, so the file is not tried again on every log event
            closeQuietly(writer);
            writer = null;
            markUnhealthy(openUnhealthyUntil, filename);
            reportRateLimited(lastWriteErrorReport, "LogViewerAppender: could not open " + filename + ": " + e);
        }
        return writer;
    }

    /**
     * The writer for {@code appId}'s log, opening it if needed, or null if it cannot be opened
     * right now (see {@link #loadWriter}).
     */
    protected Writer getWriter(String appId) {
        try {
            String filename = getFileName(appId, null);
            if (logRoots.getIfPresent(filename) == null) {
                logRoots.put(filename, getLogRoot());
            }
            Writer writer = getCache().get(filename);
            if (writer != liveWriters.get(filename)) {
                // Stored after a rollover had already replaced its file (see liveWriters).
                getCache().asMap().remove(filename, writer);
                writer = getCache().get(filename);
            }
            return writer;
        } catch (CacheLoader.InvalidCacheLoadException e) {
            // The loader returned null (Guava forbids null values). Expected, e.g. for every log
            // event while a file cools down, and the loader has reported why (rate-limited).
            return null;
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    /**
     * Removal listener. Guava calls it on the thread that caused the removal, often a logging
     * thread, so the close is handed to {@link #removalDispatchExecutor}, or to a fallback thread
     * if that pool's queue is full. Guava's {@code RemovalListeners.asynchronous} is not used
     * because it drops the notification when the executor rejects it, leaking the writer's file
     * descriptor.
     */
    protected void onWriterRemoved(RemovalNotification<String, Writer> removal) {
        final Writer writer = removal.getValue();
        if (writer == null) {
            return;
        }
        // Released before the close is dispatched, so a writer whose close is skipped is not kept
        // reachable here and the JDK's descriptor cleaner can still close it.
        if (removal.getKey() != null) {
            liveWriters.remove(removal.getKey(), writer);
        }
        // Recorded here, not when the dispatched close runs: the dispatch threads may all be
        // waiting on closes on the same stalled mount, and until the file is recorded every line
        // for it opens another writer.
        recordRunningWrite(writer);
        // Nothing reads the result, so a close left to a running write is not waited for.
        Runnable close = () -> closeBounded(writer, false);
        try {
            removalDispatchExecutor.execute(close);
        } catch (RejectedExecutionException ree) {
            startFallbackClose(close);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Bounded writer I/O
    // ---------------------------------------------------------------------------------------

    private interface IOOperation {
        void run(Writer writer) throws Exception;
    }

    /** How a bounded operation ended; {@link #writeLine} retries only a {@code STREAM_CLOSED} write. */
    protected enum Outcome {
        DONE, STREAM_CLOSED, FAILED
    }

    /**
     * Runs {@code op} on {@code writer} through {@link #writerOpenExecutor} and waits for it,
     * bounded. Returns true if it completed; false if the writer is cooling down or still stuck,
     * the caller could not get the writer's write slot in time, the pool is saturated, the
     * operation failed, or it timed out (which cools the writer down and marks it stuck).
     */
    private static boolean runBounded(final Writer writer, final IOOperation op, String opName) {
        return runBoundedOutcome(writer, op, opName) == Outcome.DONE;
    }

    /**
     * {@link #runBounded}, saying how it ended: {@code STREAM_CLOSED} when the operation failed
     * because the writer had been closed (a concurrent rollover or eviction), {@code FAILED} for
     * every other failure, including a timeout.
     */
    private static Outcome runBoundedOutcome(final Writer writer, final IOOperation op, String opName) {
        if (writer == null) {
            return Outcome.FAILED;
        }
        if (isCoolingDown(writeUnhealthyUntil, writer) || isStillStuck(stuckWrites, writer)) {
            return Outcome.FAILED;
        }
        // Fair, so a burst of callers on a busy but healthy writer (the shared console log) is
        // served in order rather than one waiter being overtaken until it times out.
        final Semaphore slot = writeSlots.computeIfAbsent(writer, w -> new Semaphore(1, true));
        if (!Uninterruptibles.tryAcquireUninterruptibly(slot, WRITER_OPEN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            // Only this line is dropped. Whether the writer is stuck is decided by the timeout on
            // an operation that actually started (below), not by how long this caller queued.
            reportRateLimited(lastQueuedDropReport, "LogViewerAppender: dropped a log line queued "
                    + WRITER_OPEN_TIMEOUT_SECONDS + "s behind other writes to the same file");
            return Outcome.FAILED;
        }
        final InFlightWrite running = new InFlightWrite();
        // 0 = not started, 1 = started, 2 = abandoned before it started. Whichever side moves it
        // off 0 releases the slot: the task once its I/O ends (so a stuck write keeps the slot),
        // or this caller if it cancelled the task before it ran.
        final AtomicInteger claim = new AtomicInteger();
        Future<?> future = null;
        boolean submitted = false;
        try {
            future = writerOpenExecutor.submit(() -> {
                if (!claim.compareAndSet(0, 1)) {
                    return null;
                }
                running.startedNanos = System.nanoTime();
                try {
                    inFlightWrites.put(writer, running);
                    running.set(true);
                    op.run(writer);
                    return null;
                } finally {
                    // Cleared before the deferred close is looked up: closeBounded() registers the
                    // close first and reads this flag second, so one of the two always sees the other.
                    running.set(false);
                    inFlightWrites.remove(writer, running);
                    // A timed-out write that returns is no longer stuck; the timeout handler
                    // removes the entry itself if it records it only after this.
                    stuckWrites.remove(writer, running);
                    String file = writerFilenames.get(writer);
                    if (file != null) {
                        stuckFileWrites.remove(file, running);
                    }
                    running.done.countDown();
                    try {
                        Runnable deferredClose = deferredCloses.remove(writer);
                        if (deferredClose != null) {
                            deferredClose.run();
                        }
                    } finally {
                        slot.release();
                    }
                }
            });
            submitted = true;
        } catch (RejectedExecutionException ree) {
            // Saturation is not this writer's fault, so it is not cooled down.
            reportSaturation("LogViewerAppender: writer-open pool saturated, dropping " + opName);
            return Outcome.FAILED;
        } finally {
            // Also on an Error (e.g. no memory to start a worker thread): a slot never released
            // would block every later line for this writer.
            if (!submitted) {
                slot.release();
            }
        }
        try {
            // A full timeout of its own, so an operation that started late is not recorded as
            // stuck just because its caller spent the budget queueing.
            Uninterruptibles.getUninterruptibly(future, WRITER_OPEN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            markHealthy(writeUnhealthyUntil, writer);
            return Outcome.DONE;
        } catch (TimeoutException te) {
            future.cancel(true);
            if (claim.compareAndSet(0, 2)) {
                slot.release();
            }
            stuckWrites.put(writer, running);
            if (!running.get()) {
                // The write has returned meanwhile (see the write task's finally block).
                stuckWrites.remove(writer, running);
            }
            String stuckFile = writerFilenames.get(writer);
            if (stuckFile != null) {
                stuckFileWrites.put(stuckFile, running);
                if (!running.get()) {
                    // The write has returned meanwhile, so it is not stuck.
                    stuckFileWrites.remove(stuckFile, running);
                }
            }
            markUnhealthy(writeUnhealthyUntil, writer);
            CountDownLatch closing = closingWriters.get(writer);
            if (closing instanceof CloseLatch && ((CloseLatch) closing).closed) {
                // The write returned just now and its worker has closed the writer (a deferred
                // close); nothing would clear these two entries afterwards.
                stuckWrites.remove(writer, running);
                writeUnhealthyUntil.remove(writer);
            }
            System.err.println("LogViewerAppender: timed out during " + opName + " after "
                    + WRITER_OPEN_TIMEOUT_SECONDS + "s");
            return Outcome.FAILED;
        } catch (ExecutionException ee) {
            // The write itself failed (disk full, permission denied, ...). "Stream closed" is the
            // expected race with a concurrent rollover close and stays silent; writeLine() then
            // writes the line to the writer that replaced this one.
            Throwable cause = ee.getCause();
            if (cause != null && "Stream closed".equals(cause.getMessage())) {
                return Outcome.STREAM_CLOSED;
            }
            reportRateLimited(lastWriteErrorReport, "LogViewerAppender: " + opName + " failed: " + cause);
            return Outcome.FAILED;
        } catch (Exception e) {
            return Outcome.FAILED;
        }
    }

    /** {@link #runBounded} for a write alone, without a flush. */
    protected static boolean writeBounded(final Writer writer, final String content) {
        return runBounded(writer, w -> w.write(content), "write");
    }

    /** Writes and flushes as one bounded operation: one handoff per writer per log event. */
    protected static boolean writeAndFlushBounded(final Writer writer, final String content) {
        return writeAndFlushOutcome(writer, content) == Outcome.DONE;
    }

    /** {@link #writeAndFlushBounded}, saying how it ended. */
    protected static Outcome writeAndFlushOutcome(final Writer writer, final String content) {
        return runBoundedOutcome(writer, w -> {
            w.write(content);
            w.flush();
        }, "write");
    }

    /** {@link #runBounded} for a flush alone. */
    protected static boolean flushBounded(final Writer writer) {
        return runBounded(writer, Writer::flush, "flush");
    }

    /**
     * Writes the footer and closes {@code writer} on {@link #writerOpenExecutor}, waiting at most
     * {@link #WRITER_OPEN_TIMEOUT_SECONDS}. Returns true once the writer is closed, false if the
     * close timed out or was skipped and the writer may still be open. If another thread is
     * already closing the same writer, waits for that close instead (see {@link #closingWriters}).
     * A writer with a write still running is not closed here: close() would block behind the
     * write, on a second worker. Its file is recorded as having a write still running, and the
     * close is left to the write's own worker, which runs it once the write returns (see
     * {@link #inFlightWrites}); this call waits for that, bounded, unless the write has already
     * timed out. If the pool rejects the close, it runs on a fallback thread
     * ({@link #startFallbackClose}).
     */
    protected boolean closeBounded(final Writer writer) {
        return closeBounded(writer, true);
    }

    /**
     * {@link #closeBounded(Writer)}; with {@code waitForDeferred} false, a close left to a running
     * write is not waited for, and the result says only whether the writer is closed already.
     */
    protected boolean closeBounded(final Writer writer, boolean waitForDeferred) {
        if (writer == null) {
            return true;
        }
        final CloseLatch closed = new CloseLatch();
        CountDownLatch inProgress = closingWriters.putIfAbsent(writer, closed);
        if (inProgress != null) {
            CloseLatch first = inProgress instanceof CloseLatch ? (CloseLatch) inProgress : null;
            if (first != null && first.deferred && !waitForDeferred) {
                return first.closed;
            }
            boolean finished = Uninterruptibles.awaitUninterruptibly(inProgress, WRITER_OPEN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return finished && (first == null || first.closed);
        }
        final Runnable close = () -> {
            try {
                writeFooterAndClose(writer);
                closed.closed = true;
            } finally {
                closed.countDown();
            }
        };
        AtomicBoolean stuck = stuckWrites.remove(writer);
        boolean timedOut = stuck != null && stuck.get();
        InFlightWrite inFlight = recordRunningWrite(writer);
        if (inFlight != null && deferClose(writer, inFlight, close, closed)) {
            writeUnhealthyUntil.remove(writer);
            if (timedOut || !waitForDeferred) {
                return closed.closed;
            }
            return Uninterruptibles.awaitUninterruptibly(closed, WRITER_OPEN_TIMEOUT_SECONDS, TimeUnit.SECONDS) && closed.closed;
        }
        if (timedOut && stuck.get()) {
            // A timed-out write still running that could not be given the close: not closed, the
            // descriptor cleaner releases the writer once it is unreachable. (A timed-out write
            // that has returned meanwhile is closed as usual, below.)
            writeUnhealthyUntil.remove(writer);
            closed.countDown();
            return false;
        }
        Future<?> future = null;
        try {
            future = writerOpenExecutor.submit(close);
            Uninterruptibles.getUninterruptibly(future, WRITER_OPEN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return true;
        } catch (RejectedExecutionException ree) {
            if (!startFallbackClose(close)) {
                // Skipped past the cap; release anyone waiting for this close.
                closed.countDown();
                return false;
            }
            return Uninterruptibles.awaitUninterruptibly(closed, WRITER_OPEN_TIMEOUT_SECONDS, TimeUnit.SECONDS) && closed.closed;
        } catch (TimeoutException te) {
            future.cancel(true);
            System.err.println("LogViewerAppender: timed out closing writer after "
                    + WRITER_OPEN_TIMEOUT_SECONDS + "s");
            return false;
        } catch (Exception e) {
            // The close task threw (an Error from close()): closed only if the close got that far.
            return closed.closed;
        } finally {
            writeUnhealthyUntil.remove(writer);
        }
    }

    /**
     * Leaves {@code close} to the worker of {@code inFlight}, the write running on
     * {@code writer}. Returns false if the write returned meanwhile without taking the close,
     * which the caller then submits as usual.
     */
    private static boolean deferClose(final Writer writer, InFlightWrite inFlight, final Runnable close, CloseLatch closed) {
        final Runnable deferred = () -> {
            try {
                close.run();
            } finally {
                stuckWrites.remove(writer);
                writeUnhealthyUntil.remove(writer);
            }
        };
        closed.deferred = true;
        deferredCloses.put(writer, deferred);
        if (!inFlight.get() && deferredCloses.remove(writer, deferred)) {
            // The write returned before it could see the close.
            closed.deferred = false;
            return false;
        }
        return true;
    }

    /**
     * Best-effort {@link #writeFooter} then close. An Error from close() still propagates, after
     * the close was attempted.
     */
    private void writeFooterAndClose(Writer writer) {
        try {
            writeFooter(writer);
        } catch (Exception e) {
            // best-effort footer write
        } finally {
            closeQuietly(writer);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Rollover
    // ---------------------------------------------------------------------------------------

    /**
     * Queues a rollover check of {@code appId}'s log on {@link #rolloverExecutor}. Called on every
     * log event, so it does no filesystem I/O and takes no shared lock: it only skips the file if
     * it was checked in the last {@link #ROLLOVER_CHECK_INTERVAL_MS} or already has a rollover
     * pending ({@link #pendingRollovers}).
     */
    protected void rollOver(String appId) {
        final String filename;
        try {
            filename = getFileName(appId, null);
        } catch (Exception e) {
            e.printStackTrace();
            return;
        }
        long now = System.currentTimeMillis();
        Long lastCheck = lastRolloverCheck.getIfPresent(filename);
        if (lastCheck != null && now - lastCheck < ROLLOVER_CHECK_INTERVAL_MS) {
            return;
        }
        if (!pendingRollovers.add(filename)) {
            return;
        }
        lastRolloverCheck.put(filename, now);
        final String logRoot = getLogRoot();
        boolean submitted = false;
        try {
            rolloverExecutor.submit(() -> {
                try {
                    rollOverIfFull(filename, logRoot);
                } finally {
                    pendingRollovers.remove(filename);
                }
            });
            submitted = true;
        } catch (RejectedExecutionException ree) {
            // Retried on a later log event once the queue drains.
        } finally {
            if (!submitted) {
                pendingRollovers.remove(filename);
            }
        }
    }

    /**
     * If {@code filename} has reached {@link #MAX_FILESIZE}: under the file's lock, removes and
     * closes its writer (and any writer still on its way into the cache, see
     * {@link #liveWriters}), then replaces the previous {@code .rolling} file with it. Renames
     * nothing if a close did not finish, since the old writer may still be writing; a later log
     * event retries, and meanwhile the next line opens a new writer on the same file (once no
     * write is running on the old one), which grows past the limit until then. Runs once at a time per file, and nothing else renames the file, so the
     * size checked before taking the lock still holds when the rename runs.
     */
    protected void rollOverIfFull(String filename, String logRoot) {
        File currentFile = new File(filename);
        File rollingFile = new File(filename + LOG_ROLLING_EXT);
        // This thread has no tenant context, so a linked file or directory would otherwise let
        // the rename or delete reach outside the tenant's logs.
        if (!checkContained("roll over", filename, logRoot, currentFile, rollingFile)) {
            return;
        }
        if (currentFile.length() < MAX_FILESIZE) {
            return;
        }
        if (Files.isDirectory(rollingFile.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            // The rename target is a folder (tenant code can make one in its own log folder): the
            // rename would retry for about a second and fail every time, after closing the writer.
            reportRateLimited(lastContainmentReport, "LogViewerAppender: not rolling over " + filename
                    + ", " + rollingFile.getName() + " is a folder");
            return;
        }
        if (isStillStuck(stuckFileWrites, filename)) {
            // A write to this file is stuck in the OS: closing its writer would be skipped and the
            // rename would move the file under it. Tried again on a later log event.
            return;
        }
        ReentrantLock lock = lockFilename(filename);
        if (lock == null) {
            // A loader is stuck opening this file; try again on a later log event.
            return;
        }
        try {
            Writer writer = getCache().asMap().remove(filename);
            boolean closed = closeBounded(writer);
            // Usually the same writer; closing it again would wait out a timed-out close twice.
            Writer live = liveWriters.remove(filename);
            if (live != writer) {
                closed &= closeBounded(live);
            }
            if (!closed) {
                return;
            }
            // Checked again: the closes above can take a timeout each, a long window to swap a
            // directory for a link.
            if (!checkContained("roll over", filename, logRoot, currentFile, rollingFile)) {
                return;
            }
            //delete previous rolling file if exist
            if (rollingFile.exists()) {
                rollingFile.delete();
            }
            if (currentFile.exists()) {
                FileUtils.rename(currentFile, rollingFile);
            }
        } catch (NoSuchFileException nsfe) {
            // ignore file already deleted
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            lock.unlock();
        }
    }

    // ---------------------------------------------------------------------------------------
    // File names and appender lifecycle
    // ---------------------------------------------------------------------------------------

    protected static String getCurrentAppId() {
        AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        if (appDef != null) {
            return appDef.getAppId();
        } else {
            return null;
        }
    }

    public static String getFilepath(String appId, String node) {
        if (appId == null) {
            appId = getCurrentAppId();
        }
        String serverName;
        if (node != null && !node.isEmpty()) {
            serverName = File.separator + node;
        } else {
            serverName = ServerUtil.getServerName();
            if (!serverName.isEmpty()) {
                serverName = File.separator + serverName;
            }
        }
        return SetupManager.getBaseDirectory() + File.separator + LOG_DIRECTORY + SecurityUtil.normalizedFileName(serverName + File.separator + appId);
    }

    public static String getFileName(String appId, String node) {
        return getFilepath(appId, node) + File.separator + LOG_NAME + LOG_NAME_EXT;
    }

    protected String getFileName() {
        return getFileName(null, null);
    }

    protected boolean checkStartLogging(LogEvent event) {
        if (!startLogging) {
            //only start logging after the datalist export filter has started (it logs once from its init), else will causing Context fail to init
            if (DataListExportFilter.class.getName().equals(event.getLoggerName())) {
                startLogging = true;
                return false;
            }
        }
        return startLogging;
    }

    @Override
    public void start() {
        // An appender can be stopped and started again; reset() left it refusing new writers.
        stopped = false;
        super.start();
    }

    @Override
    public void append(LogEvent event) {
        if (checkStartLogging(event)) {
            Writer systemWriter = getWriter(CONSOLE_LOG);
            Writer appWriter = null;

            String appId = getCurrentAppId();
            if (appId != null) {
                appWriter = getWriter(appId);
            }
            String output = new String(getLayout().toByteArray(event));
            writeLine(CONSOLE_LOG, systemWriter, output);
            if (appId != null) {
                writeLine(appId, appWriter, output);
            }

            rollOver(CONSOLE_LOG);
            if (appId != null) {
                rollOver(appId);
            }
        }
    }

    /**
     * Writes and flushes one line to {@code appId}'s log. A rollover or eviction on another thread
     * can close {@code writer} after this caller got it from the cache and before the write ran;
     * the write then fails with "Stream closed" and the line is written again to the writer that
     * replaced it, instead of being dropped. The first write may still have reached the rolled
     * file when only its flush failed, so the line can appear in both: a rare duplicate rather
     * than a lost line. Only a "Stream closed" failure on a writer being closed is retried; a
     * write that timed out on a stalled file is not, so a log call waits at most one timeout per
     * writer (plus {@link #DEPARTED_WRITE_GRACE_MS} where its file's replaced writer has a write
     * still running).
     */
    protected void writeLine(String appId, Writer writer, String content) {
        if (writer == null || writeAndFlushOutcome(writer, content) != Outcome.STREAM_CLOSED
                || !closingWriters.containsKey(writer)) {
            return;
        }
        Writer replacement = getWriter(appId);
        if (replacement != null && replacement != writer) {
            writeAndFlushBounded(replacement, content);
        }
    }

    @Override
    public void stop() {
        reset();
        super.stop();
    }

    /**
     * Stops opening writers and closes every cached writer before returning, so {@link #stop()}
     * (shutdown, or a Log4j reconfiguration that opens a replacement appender on the same files)
     * does not race a close still in flight. The closes run in parallel with one overall deadline
     * of about {@link #WRITER_OPEN_TIMEOUT_SECONDS}, so writers on a dead mount cannot hold up
     * shutdown for one timeout each. The cache is then cleared; the removal listener's second
     * close of each writer waits on the first (see {@link #closingWriters}).
     */
    protected void reset() {
        stopped = true;
        LoadingCache<String, Writer> cache = qwCache;
        if (cache != null) {
            List<Writer> writers = new ArrayList<Writer>(cache.asMap().values());
            final CountDownLatch drained = new CountDownLatch(writers.size());
            for (final Writer writer : writers) {
                boolean started = false;
                try {
                    newWorkerThread(() -> {
                        try {
                            closeBounded(writer);
                        } finally {
                            drained.countDown();
                        }
                    }, "LogViewerAppender-shutdownClose").start();
                    started = true;
                } finally {
                    if (!started) {
                        drained.countDown();
                    }
                }
            }
            Uninterruptibles.awaitUninterruptibly(drained, WRITER_OPEN_TIMEOUT_SECONDS + 1, TimeUnit.SECONDS);
            cache.invalidateAll();
            // A load that finished after the writers were listed stores its writer anyway; the
            // second pass closes it through the removal listener.
            cache.invalidateAll();
            liveWriters.clear();
        }
    }

    protected void writeFooter(Writer writer) throws IOException {
        Layout layout = getLayout();
        if (layout != null && layout.getFooter() != null) {
            byte[] footer = layout.getFooter();
            if (writer != null && footer != null) {
                String h = new String(layout.getHeader());
                writer.write(h);
            }
        }
    }

    protected void writeHeader(Writer writer) throws IOException {
        Layout layout = getLayout();
        if (layout != null && layout.getHeader() != null) {
            byte[] header = layout.getHeader();
            if (writer != null && header != null) {
                String h = new String(layout.getHeader());
                writer.write(h);
            }
        }
    }

}
