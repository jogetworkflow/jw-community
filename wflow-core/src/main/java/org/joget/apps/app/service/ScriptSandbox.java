package org.joget.apps.app.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.mozilla.javascript.BaseFunction;
import org.mozilla.javascript.CompilerEnvirons;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.ContextFactory;
import org.mozilla.javascript.Parser;
import org.mozilla.javascript.Script;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptRuntime;
import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.WrapFactory;
import org.mozilla.javascript.Function;
import org.mozilla.javascript.IRFactory;
import org.mozilla.javascript.NativeArray;
import org.mozilla.javascript.NativeJavaClass;
import org.mozilla.javascript.NativeJavaObject;
import org.mozilla.javascript.Node;
import org.mozilla.javascript.Token;
import org.mozilla.javascript.ast.AstNode;
import org.mozilla.javascript.ast.AstRoot;
import org.mozilla.javascript.ast.ElementGet;
import org.mozilla.javascript.ast.StringLiteral;
import org.mozilla.javascript.ast.ExpressionStatement;
import org.mozilla.javascript.ast.ForInLoop;
import org.mozilla.javascript.ast.FunctionCall;
import org.mozilla.javascript.ast.FunctionNode;
import org.mozilla.javascript.ast.ParenthesizedExpression;
import org.mozilla.javascript.ast.WithStatement;
import org.mozilla.javascript.ast.ScriptNode;

/**
 * Runs a tenant designer's server-side JavaScript under virtual host: datalist Condition Formatter rules and formats,
 * and XPDL transition and deadline conditions. Those scripts run on shared threads (request threads, Shark engine
 * threads) with no tenant code on the stack, so the multi-tenant SecurityManager does not limit them; this class does.
 *
 * <ul>
 * <li><b>Classes.</b> Every context gets {@link ScriptClassShutter}, so Java access is limited to value and formatting
 * types, and Java strings, numbers and booleans become script values. The arguments of a Java method, constructor
 * or bean property are converted once and may hold at most {@link #MAX_JAVA_STRING_LENGTH} characters of strings
 * together.</li>
 * <li><b>Time.</b> Rhino's instruction observer stops interpreted code at the time limit, but it is never called while a
 * built-in function or a Java method runs. So each evaluation runs on a worker thread, and the caller waits only until
 * the limit (plus a short grace) and then gets a {@link LimitException}: the calling thread is always released.</li>
 * <li><b>Workers.</b> A worker that is still inside one long call after the limit cannot be stopped (Thread.stop is
 * gone). Each evaluation holds a slot of its tenant ({@link #MAX_WORKERS_PER_TENANT}) and of the pool until its worker
 * really ends, so a tenant's running and abandoned evaluations together never take more than its share of the pool.
 * A caller waits a short time for a free slot and is then refused.</li>
 * <li><b>Memory.</b> The observer also stops an evaluation once its thread has allocated more than
 * {@link #ALLOCATION_LIMIT_BYTES}. A guard script run on every fresh scope coerces the input of every built-in function
 * that loops over it or builds a result from it to plain values once and refuses inputs and results above a size limit,
 * and reimplements in script the ones that recurse into nested values; it removes typed arrays, Proxy, BigInt, source
 * decompilers and Rhino's Java and E4X extensions. Every tenant source (the script itself, eval and Function) is
 * compiled here ({@link #compile}): BigInt literals are refused (BigInt arithmetic is one uninterruptible call),
 * {@code with} is refused, and the object of every {@code for…in} and {@code for each…in} loop is checked first, so a
 * loop over a long string (one key per character, built in one step) is refused. An OutOfMemoryError in the worker is
 * caught. The result of a format is capped too.</li>
 * </ul>
 *
 * <p>Setting up a guarded scope (the guard script) costs far more time and memory than a short format, so a caller that
 * runs one script once per row can pass a {@link ScopeCache}: the guarded scope is then set up once for many rows,
 * and each evaluation gets a fresh child scope of it (its own variables, time limit and memory budget). See
 * {@link ScopeCache} for when it is kept.
 *
 * <p>Not covered: a single allocation can still happen between two observer checks (for example when a long lazily
 * concatenated string is first read as a whole), and a Java method that loops without allocating keeps its worker busy
 * until it ends; the per-tenant slots bound how many such workers a tenant can hold.
 */
public final class ScriptSandbox {

    /** Wall-clock limit for one evaluation. */
    public static final long TIME_LIMIT_MILLIS = 10000L;

    /** Time limit in use; package-private and not final only so tests can shorten it. */
    static volatile long timeLimitMillis = TIME_LIMIT_MILLIS;

    /** Extra time the caller waits after the limit, for the observer to stop interpreted code itself. */
    static final long GRACE_MILLIS = 1000L;

    /**
     * How long a caller waits for a free slot (its tenant's, then the pool's) before it is refused. A caller waiting for
     * its tenant's slot keeps waiting, up to the time limit, while those slots are turning over (one was given back
     * within this time: a burst of ordinary formats); it is refused after this wait when none was given back
     * meanwhile (they are held by long-running or abandoned evaluations).
     */
    static final long SLOT_WAIT_MILLIS = 1000L;

    /** Evaluations of one tenant, running or abandoned after the limit, that may hold a worker at a time. */
    static final int MAX_WORKERS_PER_TENANT = 8;

    /** Worker threads for all tenants together. */
    static final int MAX_WORKERS = 512;

    /** Bytes one evaluation's thread may allocate, garbage included. */
    static final long ALLOCATION_LIMIT_BYTES = 128L * 1024 * 1024;

    /**
     * Bytes the evaluations through one {@link ScopeCache} may allocate together, the guard script included, before the
     * guarded scope is set up again. A short format allocates a few kilobytes and the guard script about one megabyte.
     */
    static final long REUSE_ALLOCATION_LIMIT_BYTES = 8L * 1024 * 1024;

    /** Characters a format result may have. */
    static final int MAX_RESULT_LENGTH = 1000000;

    /**
     * Characters all strings passed to one Java method, constructor or bean property together may have. Some JDK
     * formatting calls take time or memory that grows with the product or the square of their string arguments
     * (pattern padding, message formats), and the time limit cannot stop a Java call.
     */
    static final int MAX_JAVA_STRING_LENGTH = 4000;

    /** Deepest interpreted call nesting; deeper recursion is a script error rather than a StackOverflowError. */
    static final int MAX_STACK_DEPTH = 1000;

    /**
     * Interpreted instructions between two time and memory checks: every instruction, so two built-in calls that each
     * allocate a lot (reading a long lazily concatenated string, say) never run without a check between them. The
     * check costs well under a microsecond.
     */
    static final int OBSERVER_THRESHOLD = 1;

    private static final Object BUDGET_KEY = new Object();

    private static final ConcurrentHashMap<String, Semaphore> TENANT_SLOTS = new ConcurrentHashMap<String, Semaphore>();
    /**
     * XPDL conditions of one tenant that may hold a worker at a time; their own pool, so list formats cannot use it up,
     * kept smaller than the format pool so a tenant's share of the shared pool grows by half, not double.
     */
    static final int MAX_CONDITION_WORKERS_PER_TENANT = 4;
    /**
     * Shortest run an evaluation gets after waiting for its slots, enough for an ordinary format or condition. Waiting
     * and running share one deadline, so the caller waits at most the time limit plus this plus {@link #GRACE_MILLIS}.
     */
    static final long MIN_CONDITION_RUN_MILLIS = 1000L;
    /**
     * Condition callers of one tenant that may wait the whole time limit for a slot at once; the rest wait as a format
     * does. Each waiter holds a request or engine thread, so without a cap a tenant's runaway conditions could hold one
     * thread for every concurrent request that reaches a condition.
     */
    static final int MAX_CONDITION_WAITERS_PER_TENANT = 16;
    /**
     * Condition callers of all tenants that may wait the whole time limit at once, so several tenants together cannot
     * hold most of the container's request threads; the rest wait as a format does.
     */
    static final int MAX_CONDITION_WAITERS = 32;
    private static final ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger> CONDITION_WAITERS =
            new ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>();
    private static final java.util.concurrent.atomic.AtomicInteger CONDITION_WAITERS_TOTAL =
            new java.util.concurrent.atomic.AtomicInteger();
    /** Appended to the profile for the slot pool of XPDL conditions; a profile name cannot contain it. */
    private static final String CONDITION_SLOTS_SUFFIX = "\u0000condition";

    /** Per profile, when one of its slots was last given back (System.nanoTime). */
    private static final ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong> TENANT_LAST_RELEASE =
            new ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>();

    private static final Semaphore POOL_SLOTS = new Semaphore(MAX_WORKERS);

    private static final AtomicInteger WORKER_COUNT = new AtomicInteger();

    // Twice the pool slots: a worker gives its slots back just before its thread is idle again, so a new evaluation
    // admitted in that moment still finds room for a thread.
    private static final ThreadPoolExecutor WORKERS = new ThreadPoolExecutor(0, 2 * MAX_WORKERS, 60L, TimeUnit.SECONDS,
            new SynchronousQueue<Runnable>(), r -> {
                // no inherited thread-locals: a pooled worker must not keep the profile of the request that created it
                Thread t = new Thread(null, r, "ScriptSandbox-" + WORKER_COUNT.incrementAndGet(), 0, false);
                t.setDaemon(true);
                t.setContextClassLoader(ScriptSandbox.class.getClassLoader());
                return t;
            });

    private static final java.lang.management.ThreadMXBean THREADS = threadBean();

    private static volatile Script guardScript;

    private ScriptSandbox() {
    }

    /** A script evaluation, given a fresh confined context and scope on the worker thread. */
    public interface Evaluation<T> {
        /**
         * Runs the script, with {@link #evaluateString}. Convert the result to a plain Java value here (see
         * {@link #toPlainValue}), on the worker, so the caller never touches script objects.
         */
        T evaluate(Context cx, Scriptable scope) throws Exception;
    }

    /**
     * A guarded scope kept between evaluations of one script, for a caller that runs it once per row (a datalist
     * column format on one page). Each evaluation still gets a fresh child scope, so its variables do not carry over,
     * but what it stores on shared objects (a built-in prototype, the guarded scope itself, or through {@code eval},
     * which runs in the guarded scope) is seen by later evaluations through the same cache. {@code eval} and
     * {@code Function} code runs in the guarded scope, so it does not see the child scope's variables: a caller whose
     * script uses them should not pass a cache. One cache must only serve one script for one request; the evaluations
     * it serves run one at a time.
     *
     * <p>The guarded scope is kept only while every evaluation through it ends normally, for the same profile and
     * calling thread, and while the evaluations that used it have allocated less than
     * {@link #REUSE_ALLOCATION_LIMIT_BYTES} together. What scripts keep on it is built by those evaluations (apart
     * from the values the caller passes in, which the caller already holds), so that limit also bounds what a reused
     * scope can build up. Otherwise the next evaluation sets up a new one.
     */
    public static final class ScopeCache {
        private Scriptable scope;
        private String profile;
        private Thread thread;
        private long allocated;

        /** Drops the kept scope; the next evaluation sets up a new one. */
        public void clear() {
            scope = null;
            profile = null;
            thread = null;
            allocated = 0;
        }

        /** Whether a guarded scope is kept now; for tests. */
        boolean isKept() {
            return scope != null;
        }
    }

    /** An evaluation that was refused or stopped by a limit. Its message says which. */
    public static final class LimitException extends Exception {
        private static final long serialVersionUID = 1L;
        private final boolean stopsLaterEvaluations;

        LimitException(String message, boolean stopsLaterEvaluations) {
            super(message);
            this.stopsLaterEvaluations = stopsLaterEvaluations;
        }

        /**
         * True when the same script would hold or wait for a worker again (time limit, no free slot), so a caller
         * evaluating it once per row should stop for the rest of the request; false for a limit of this one
         * evaluation (memory, result length, stack depth).
         */
        public boolean stopsLaterEvaluations() {
            return stopsLaterEvaluations;
        }
    }

    /**
     * Thrown from the instruction observer when an evaluation passes its time or allocation limit. An Error, not an
     * Exception, so a script's try/catch cannot swallow it.
     */
    static final class BudgetExceededError extends Error {
        private static final long serialVersionUID = 1L;
        final boolean time;

        BudgetExceededError(String message, boolean time) {
            super(message, null, false, false);
            this.time = time;
        }
    }

    private static final class Budget {
        final long deadline;
        final long allocationLimit;

        Budget(long deadline, long allocationLimit) {
            this.deadline = deadline;
            this.allocationLimit = allocationLimit;
        }
    }

    static final ContextFactory FACTORY = new ContextFactory() {
        @Override
        protected Context makeContext() {
            Context cx = super.makeContext();
            cx.setOptimizationLevel(-1);
            cx.setMaximumInterpreterStackDepth(MAX_STACK_DEPTH);
            cx.setInstructionObserverThreshold(OBSERVER_THRESHOLD);
            cx.setClassShutter(ScriptClassShutter.INSTANCE);
            // strings and numbers that Java methods return stay Java objects, as everywhere else in Joget, so their
            // Java methods behave as before; the members that could run long are refused (DENIED_MEMBERS)
            cx.setWrapFactory(new GuardedWrapFactory());
            return cx;
        }

        /**
         * No {@code __parent__} or {@code __proto__}: {@code __parent__} would hand a script the guard script's own
         * scopes (and the originals it keeps), and both let a script replace a scope or prototype chain behind the
         * guard's checks. Object.getPrototypeOf / setPrototypeOf still work.
         */
        @Override
        protected boolean hasFeature(Context cx, int featureIndex) {
            if (featureIndex == Context.FEATURE_PARENT_PROTO_PROPERTIES) {
                return false;
            }
            return super.hasFeature(cx, featureIndex);
        }

        @Override
        protected void observeInstructionCount(Context cx, int instructionCount) {
            Object b = cx.getThreadLocal(BUDGET_KEY);
            if (b instanceof Budget) {
                Budget budget = (Budget) b;
                if (System.nanoTime() - budget.deadline > 0) {
                    throw new BudgetExceededError("Script exceeded the time limit", true);
                }
                if (budget.allocationLimit >= 0 && allocatedBytes() > budget.allocationLimit) {
                    throw new BudgetExceededError("Script exceeded the memory limit", false);
                }
            }
        }
    };

    /**
     * Runs an evaluation on a sandbox worker for the current profile and waits for it up to the time limit.
     *
     * @throws LimitException when the evaluation is refused (no free slot for this profile or in the pool, a context
     *         already active) or stopped (time, memory, stack depth, result length)
     * @throws Exception what the evaluation itself throws, such as a script error
     */
    public static <T> T run(final Evaluation<T> evaluation) throws Exception {
        return run(null, evaluation);
    }

    /**
     * Like {@link #run(Evaluation)}, keeping the guarded scope in the given cache between evaluations (see
     * {@link ScopeCache}); a null cache sets up a new one every time.
     */
    public static <T> T run(final ScopeCache cache, final Evaluation<T> evaluation) throws Exception {
        return run(false, cache, evaluation);
    }

    /**
     * Like {@link #run(Evaluation)} for an XPDL condition. Conditions take slots from their own per-tenant pool, so
     * slow list formats cannot use them up, and wait for a slot up to the time limit: a refused condition stalls its
     * process instance for good.
     */
    public static <T> T runCondition(final Evaluation<T> evaluation) throws Exception {
        return run(true, null, evaluation);
    }

    private static <T> T run(final boolean condition, final ScopeCache cache, final Evaluation<T> evaluation)
            throws Exception {
        final String profile = currentProfile();
        final String slotKey = condition ? profile + CONDITION_SLOTS_SUFFIX : profile;
        final Semaphore tenantSlots = TENANT_SLOTS.computeIfAbsent(slotKey,
                k -> new Semaphore(condition ? MAX_CONDITION_WORKERS_PER_TENANT : MAX_WORKERS_PER_TENANT));
        final java.util.concurrent.atomic.AtomicLong tenantLastRelease = TENANT_LAST_RELEASE.computeIfAbsent(slotKey,
                k -> new java.util.concurrent.atomic.AtomicLong(System.nanoTime()));
        final long limit = timeLimitMillis;
        final long requested = System.nanoTime();
        // the wait for slots and the run share one deadline; the run keeps at least MIN_CONDITION_RUN_MILLIS
        final long[] runLimit = {limit};
        // the kept scope is read here and replaced only below, after the worker handed back its result: an abandoned
        // worker never touches the cache, and the cache is cleared before anything else can use its scope
        final boolean reuse = cache != null && cache.scope != null && profile.equals(cache.profile)
                && cache.thread == Thread.currentThread();
        final Scriptable kept = reuse ? cache.scope : null;
        final long allocatedBefore = reuse ? cache.allocated : 0;
        if (cache != null) {
            cache.clear();
        }
        final Scriptable[] used = new Scriptable[1];
        final long[] allocatedNow = new long[1];
        // The task always runs once submitted (the pool has room for a thread for every pool slot, and the task is
        // never cancelled), and from then on only the task gives the slots back, when its worker ends: an abandoned
        // worker keeps them. Until the hand-off, this method gives back whatever it took, whatever is thrown.
        Callable<T> task = () -> {
            try {
                return evaluate(evaluation, runLimit[0], cache != null, kept, used, allocatedNow);
            } finally {
                POOL_SLOTS.release();
                tenantLastRelease.set(System.nanoTime());
                tenantSlots.release();
            }
        };
        boolean tenantSlot = false;
        boolean poolSlot = false;
        boolean handedOff = false;
        Future<T> future;
        final java.util.concurrent.atomic.AtomicInteger waiters = condition
                ? CONDITION_WAITERS.computeIfAbsent(slotKey, k -> new java.util.concurrent.atomic.AtomicInteger()) : null;
        // only callers within both caps (the tenant's and all tenants') are counted; one past either waits as a format
        // does
        boolean waiting = waiters != null && increment(waiters, MAX_CONDITION_WAITERS_PER_TENANT);
        if (waiting && !increment(CONDITION_WAITERS_TOTAL, MAX_CONDITION_WAITERS)) {
            waiters.decrementAndGet();
            waiting = false;
        }
        final boolean longWait = waiting;
        try {
            tenantSlot = acquireTenantSlot(tenantSlots, tenantLastRelease, limit, longWait);
            if (!tenantSlot) {
                throw new LimitException("Script refused: earlier scripts of this profile are still running", true);
            }
            // the pool wait stays inside the shared deadline too
            long left = Math.max(0L, limit - elapsedMillis(requested));
            poolSlot = acquire(POOL_SLOTS, longWait ? left : Math.min(SLOT_WAIT_MILLIS, left));
            if (!poolSlot) {
                throw new LimitException("Script refused: no script worker is free", true);
            }
            if (waiting) {
                waiters.decrementAndGet();
                CONDITION_WAITERS_TOTAL.decrementAndGet();
                waiting = false;
            }
            runLimit[0] = Math.max(Math.min(MIN_CONDITION_RUN_MILLIS, limit), limit - elapsedMillis(requested));
            try {
                future = WORKERS.submit(task);
            } catch (RejectedExecutionException e) {
                throw new LimitException("Script refused: no script worker is free", true);
            }
            handedOff = true;
        } finally {
            if (waiting) {
                waiters.decrementAndGet();
                CONDITION_WAITERS_TOTAL.decrementAndGet();
            }
            if (!handedOff) {
                if (poolSlot) {
                    POOL_SLOTS.release();
                }
                if (tenantSlot) {
                    tenantSlots.release();
                }
            }
        }
        try {
            T result = future.get(runLimit[0] + GRACE_MILLIS, TimeUnit.MILLISECONDS);
            long allocated = allocatedBefore + allocatedNow[0];
            if (cache != null && used[0] != null && allocatedNow[0] >= 0 && allocated < REUSE_ALLOCATION_LIMIT_BYTES) {
                cache.scope = used[0];
                cache.profile = profile;
                cache.thread = Thread.currentThread();
                cache.allocated = allocated;
            }
            return result;
        } catch (TimeoutException e) {
            throw new LimitException("Script stopped: exceeded the time limit inside a single call", true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LimitException("Script stopped: the waiting thread was interrupted", true);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof LimitException) {
                throw (LimitException) cause;
            }
            if (cause instanceof BudgetExceededError) {
                throw new LimitException("Script stopped: " + cause.getMessage(), ((BudgetExceededError) cause).time);
            }
            if (cause instanceof OutOfMemoryError) {
                throw new LimitException("Script stopped: out of memory", false);
            }
            if (cause instanceof StackOverflowError) {
                throw new LimitException("Script stopped: stack overflow", false);
            }
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            throw new LimitException("Script stopped: " + cause, false);
        }
    }

    /**
     * The profile whose slots an evaluation takes: the thread's profile, else the one its request host resolves to.
     * Callers with neither (no request, no profile set) share one key.
     */
    private static String currentProfile() {
        String profile = HostManager.getCurrentProfile();
        if (profile == null || profile.isEmpty()) {
            try {
                profile = DynamicDataSourceManager.getCurrentProfile();
            } catch (RuntimeException e) {
                profile = null;
            }
        }
        return (profile != null) ? profile : "";
    }

    /**
     * Waits for a slot of the caller's tenant: up to {@link #SLOT_WAIT_MILLIS}, then on up to the time limit only while
     * the tenant's slots keep being given back (none given back within {@link #SLOT_WAIT_MILLIS} means they are held by
     * long-running or abandoned evaluations, and waiting on would only hold the calling thread). A condition within
     * {@link #MAX_CONDITION_WAITERS_PER_TENANT} and {@link #MAX_CONDITION_WAITERS} waits up to the time limit.
     */
    private static boolean acquireTenantSlot(Semaphore slots, java.util.concurrent.atomic.AtomicLong lastRelease,
            long limit, boolean waitWholeLimit) throws LimitException {
        long start = System.nanoTime();
        long shortWait = TimeUnit.MILLISECONDS.toNanos(SLOT_WAIT_MILLIS);
        long longWait = Math.max(shortWait, TimeUnit.MILLISECONDS.toNanos(limit));
        try {
            while (true) {
                long waited = System.nanoTime() - start;
                if (waited >= longWait) {
                    return false;
                }
                if (!waitWholeLimit && waited >= shortWait && System.nanoTime() - lastRelease.get() >= shortWait) {
                    return false;
                }
                long next = Math.min(longWait - waited, TimeUnit.MILLISECONDS.toNanos(SLOT_POLL_MILLIS));
                if (slots.tryAcquire(next, TimeUnit.NANOSECONDS)) {
                    return true;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LimitException("Script refused: the waiting thread was interrupted", true);
        }
    }

    /** How often a caller waiting for its tenant's slot looks again at whether its slots are turning over. */
    private static final long SLOT_POLL_MILLIS = 100L;

    private static boolean acquire(Semaphore slots) throws LimitException {
        return acquire(slots, SLOT_WAIT_MILLIS);
    }

    /** Adds one to the counter unless it has reached the cap; whether it did. */
    private static boolean increment(java.util.concurrent.atomic.AtomicInteger counter, int cap) {
        for (int c = counter.get(); c < cap; c = counter.get()) {
            if (counter.compareAndSet(c, c + 1)) {
                return true;
            }
        }
        return false;
    }

    private static long elapsedMillis(long sinceNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - sinceNanos);
    }

    private static boolean acquire(Semaphore slots, long waitMillis) throws LimitException {
        try {
            return slots.tryAcquire(waitMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LimitException("Script refused: the waiting thread was interrupted", true);
        }
    }

    /**
     * Runs the evaluation on this worker in a guarded scope (the kept one if given, else a new one), or, when the scope
     * may be kept ({@code keep}), in a fresh child scope of it. Only when the evaluation ends normally, the guarded scope is handed back in {@code used} and the bytes this
     * thread allocated meanwhile in {@code allocatedNow} (-1 when the JVM cannot tell).
     */
    private static <T> T evaluate(Evaluation<T> evaluation, long limit, boolean keep, Scriptable kept,
            Scriptable[] used, long[] allocatedNow) throws Exception {
        if (Context.getCurrentContext() != null) {
            throw new LimitException("Script refused: a script context is already active on the worker", false);
        }
        Context cx = FACTORY.enterContext();
        try {
            // compiled once per JVM and shared: not charged to this evaluation's memory budget or scope reuse
            Script guard = guardScript(cx);
            long allocated = allocatedBytes();
            cx.putThreadLocal(BUDGET_KEY, new Budget(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limit),
                    (allocated >= 0) ? allocated + ALLOCATION_LIMIT_BYTES : -1));
            Scriptable guarded = kept;
            if (guarded == null) {
                // a TopLevel caches its built-ins, so a primitive's prototype stays the real one whatever a script
                // binds to String, Function, ... later (see FOR_IN_CHECK)
                guarded = cx.initStandardObjects(new org.mozilla.javascript.TopLevel());
                // the guard script takes this function for its eval and Function wrappers, then removes it from the
                // scope
                SourceRun run = new SourceRun();
                ScriptRuntime.setFunctionProtoAndParent(run, cx, guarded);
                guarded.put("__sandboxSourceRun", guarded, run);
                KnownLocaleTag knownLocaleTag = new KnownLocaleTag();
                ScriptRuntime.setFunctionProtoAndParent(knownLocaleTag, cx, guarded);
                guarded.put("__sandboxKnownLocaleTag", guarded, knownLocaleTag);
                defineForInCheck(cx, guarded);
                guard.exec(cx, guarded);
            }
            Scriptable scope = guarded;
            if (keep) {
                // a kept scope: the script's own variables go to a child scope, the built-ins are found through its
                // prototype. eval and Function run in the guarded scope and so do not see the child's variables.
                // a top level of its own, holding the guarded scope's own built-ins (not whatever a script has since
                // bound to their names), so primitives keep their real prototypes (see FOR_IN_CHECK)
                org.mozilla.javascript.TopLevel child = new org.mozilla.javascript.TopLevel();
                child.setPrototype(guarded);
                child.setParentScope(null);
                org.mozilla.javascript.NativeObject builtins = new org.mozilla.javascript.NativeObject();
                builtins.setPrototype(guarded);
                for (org.mozilla.javascript.TopLevel.Builtins b : org.mozilla.javascript.TopLevel.Builtins.values()) {
                    Object ctor = org.mozilla.javascript.TopLevel.getBuiltinCtor(cx, guarded, b);
                    if (ctor != null) {
                        builtins.put(b.name(), builtins, ctor);
                    }
                }
                // cacheBuiltins reads the names through the child itself, so it looks at the seed while it caches
                child.setPrototype(builtins);
                child.cacheBuiltins(builtins, false);
                child.setPrototype(guarded);
                scope = child;
            }
            T result = evaluation.evaluate(cx, scope);
            long allocatedAfter = allocatedBytes();
            allocatedNow[0] = (allocated >= 0 && allocatedAfter >= 0) ? allocatedAfter - allocated : -1;
            used[0] = guarded;
            return result;
        } finally {
            Context.exit();
        }
    }

    /**
     * Evaluates a tenant script in a sandbox scope, compiled by {@link #compile}: BigInt literals and {@code with} are
     * refused, and every {@code for…in} loop checks its object first.
     */
    public static Object evaluateString(Context cx, Scriptable scope, String source) {
        return compile(cx, source, false, false).exec(cx, scope);
    }

    /**
     * Property of String.prototype holding the function every compiled {@code for…in} and {@code for each…in} loop
     * passes its object to, called as {@code ""["#sandboxForIn"](object)}. A string literal's prototype is the top-level
     * scope's own String.prototype (kept by Rhino when the scope is set up, whatever a script binds to {@code String}
     * later), and the property is fixed there, so no scope a script can reach (catch, let, with) shadows it.
     */
    static final String FOR_IN_CHECK = "#sandboxForIn";

    private static final int FOR_IN_CHECK_ATTRIBUTES = ScriptableObject.DONTENUM | ScriptableObject.READONLY
            | ScriptableObject.PERMANENT;

    /** The longest string a {@code for…in} loop may walk: it makes one key per character in one step. */
    static final int MAX_FOR_IN_STRING_LENGTH = 1000000;

    /**
     * Compiles tenant source, the same way for the script itself and for its eval and Function code, so what is checked
     * is exactly what runs. Refuses BigInt literals (BigInt arithmetic runs as one uninterruptible call whose cost grows
     * with its operands) and {@code with}; wraps the object of every {@code for…in} and {@code for each…in} loop in
     * {@link #FOR_IN_CHECK}. For eval and Function code ({@code dynamic}) a syntax error is a script SyntaxError, as
     * with the native ones. With {@code functionExpression}, the source must be one parenthesized function expression
     * and nothing else (the Function constructor's source).
     */
    static Script compile(Context cx, String source, boolean dynamic, boolean functionExpression) {
        CompilerEnvirons env = new CompilerEnvirons();
        env.initFromContext(cx);
        AstRoot root;
        try {
            root = new Parser(env).parse(source, "", 1);
        } catch (org.mozilla.javascript.EvaluatorException e) {
            if (dynamic) {
                throw ScriptRuntime.constructError("SyntaxError", e.details());
            }
            throw e;
        }
        if (functionExpression && !isOneFunctionExpression(root)) {
            throw ScriptRuntime.constructError("SyntaxError", "Function source is not one function");
        }
        org.mozilla.javascript.ast.NodeVisitor[] rewrite = new org.mozilla.javascript.ast.NodeVisitor[1];
        rewrite[0] = node -> {
            if (node instanceof FunctionNode && ((FunctionNode) node).getDefaultParams() != null) {
                // FunctionNode.visit leaves out default parameter values, which run like any other code
                for (Object value : new java.util.ArrayList<Object>(((FunctionNode) node).getDefaultParams())) {
                    if (value instanceof AstNode) {
                        ((AstNode) value).visit(rewrite[0]);
                    }
                }
            }
            if (node instanceof WithStatement) {
                throw Context.reportRuntimeError("with is not available to sandboxed scripts");
            }
            if (node instanceof ForInLoop && !((ForInLoop) node).isForOf()) {
                ForInLoop loop = (ForInLoop) node;
                AstNode object = loop.getIteratedObject();
                FunctionCall call = new FunctionCall(object.getAbsolutePosition(), object.getLength());
                call.setLineColumnNumber(object.getLineno(), object.getColumn());
                StringLiteral receiver = new StringLiteral(object.getAbsolutePosition(), 0);
                receiver.setValue("");
                receiver.setQuoteCharacter('"');
                StringLiteral name = new StringLiteral(object.getAbsolutePosition(), 0);
                name.setValue(FOR_IN_CHECK);
                name.setQuoteCharacter('"');
                ElementGet check = new ElementGet(receiver, name);
                check.setLineColumnNumber(object.getLineno(), object.getColumn());
                call.setTarget(check);
                call.addArgument(object);
                loop.setIteratedObject(call);
            }
            return true;
        };
        try {
            root.visit(rewrite[0]);
        } catch (NullPointerException e) {
            // Rhino's syntax tree walk fails on some newer syntax it parses (catch without a binding): refused, not run
            // unchecked
            String message = "This syntax is not available to sandboxed scripts (for example catch without a binding:"
                    + " use catch (e))";
            if (dynamic) {
                throw ScriptRuntime.constructError("SyntaxError", message);
            }
            throw Context.reportRuntimeError(message);
        }
        // the compiled tree, not the syntax tree: it holds every expression that can run, default parameter values
        // and nested functions included
        ScriptNode tree = new IRFactory(env, source).transformTree(root);
        if (hasBigInt(tree)) {
            throw Context.reportRuntimeError("BigInt is not available to sandboxed scripts");
        }
        // a second line for anything the syntax tree walk above did not reach
        refuseUncheckedLoopsAndWith(tree);
        org.mozilla.javascript.Interpreter interpreter = new org.mozilla.javascript.Interpreter();
        return interpreter.createScriptObject(interpreter.compile(env, tree, source, false), null);
    }

    private static boolean isOneFunctionExpression(AstRoot root) {
        Node first = root.getFirstChild();
        if (first == null || first.getNext() != null || !(first instanceof ExpressionStatement)) {
            return false;
        }
        AstNode e = ((ExpressionStatement) first).getExpression();
        return e instanceof ParenthesizedExpression
                && ((ParenthesizedExpression) e).getExpression() instanceof FunctionNode;
    }

    /** Puts the {@link #FOR_IN_CHECK} function on a new guarded scope's own String.prototype, fixed. */
    private static void defineForInCheck(Context cx, Scriptable guarded) {
        ForInCheck check = new ForInCheck();
        ScriptRuntime.setFunctionProtoAndParent(check, cx, guarded);
        Scriptable stringPrototype = org.mozilla.javascript.TopLevel.getBuiltinPrototype(guarded,
                org.mozilla.javascript.TopLevel.Builtins.String);
        ((ScriptableObject) stringPrototype).defineProperty(FOR_IN_CHECK, check, FOR_IN_CHECK_ATTRIBUTES);
    }

    /**
     * Returns the object a {@code for…in} loop walks, refusing a string longer than {@link #MAX_FOR_IN_STRING_LENGTH},
     * or an object with a String object that long on its prototype chain (the loop walks the chain's keys too): Rhino
     * makes all of a string's keys in one step, outside the observer, enough to fill the heap.
     */
    private static final class ForInCheck extends BaseFunction {
        private static final long serialVersionUID = 1L;

        @Override
        public Object call(Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
            Object value = (args.length > 0) ? args[0] : org.mozilla.javascript.Undefined.instance;
            if (value instanceof CharSequence) {
                refuseLongForIn(((CharSequence) value).length());
            }
            for (Object o = value; o instanceof Scriptable; o = ((Scriptable) o).getPrototype()) {
                if ("String".equals(((Scriptable) o).getClassName())) {
                    Object l = ScriptableObject.getProperty((Scriptable) o, "length");
                    refuseLongForIn((l instanceof Number) ? ((Number) l).longValue() : Long.MAX_VALUE);
                }
            }
            return value;
        }

        private static void refuseLongForIn(long length) {
            if (length > MAX_FOR_IN_STRING_LENGTH) {
                throw ScriptRuntime.constructError("RangeError", "Value too large for a sandboxed script");
            }
        }
    }

    /**
     * Refuses a {@code with} block, and a {@code for…in} or {@code for each…in} loop whose object is not passed to
     * {@link #FOR_IN_CHECK}, anywhere in the compiled tree, nested functions included. A catch block is compiled as a
     * with block over its catch scope, which the compiler loads from a local of its own (no script expression can
     * compile to that), and stays allowed.
     */
    static void refuseUncheckedLoopsAndWith(Node node) {
        int type = node.getType();
        if (type == Token.ENTERWITH && (node.getFirstChild() == null || node.getFirstChild().getType() != Token.LOCAL_LOAD)) {
            throw Context.reportRuntimeError("with is not available to sandboxed scripts");
        }
        if ((type == Token.ENUM_INIT_KEYS || type == Token.ENUM_INIT_VALUES || type == Token.ENUM_INIT_ARRAY)
                && !isForInCheckCall(node.getFirstChild())) {
            throw Context.reportRuntimeError("This loop is not available to sandboxed scripts");
        }
        for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
            refuseUncheckedLoopsAndWith(child);
        }
        if (node instanceof ScriptNode) {
            ScriptNode script = (ScriptNode) node;
            for (int i = 0; i < script.getFunctionCount(); i++) {
                refuseUncheckedLoopsAndWith(script.getFunctionNode(i));
            }
        }
    }

    /** Whether node is the call the rewrite in {@link #compile} makes: {@code ""["#sandboxForIn"](object)}. */
    private static boolean isForInCheckCall(Node node) {
        if (node == null || node.getType() != Token.CALL) {
            return false;
        }
        Node target = node.getFirstChild();
        if (target == null || (target.getType() != Token.GETELEM && target.getType() != Token.GETPROP)) {
            return false;
        }
        Node receiver = target.getFirstChild();
        Node name = (receiver != null) ? receiver.getNext() : null;
        return receiver != null && name != null && receiver.getType() == Token.STRING && "".equals(receiver.getString())
                && name.getType() == Token.STRING && FOR_IN_CHECK.equals(name.getString());
    }

    private static boolean hasBigInt(Node node) {
        if (node.getType() == Token.BIGINT) {
            return true;
        }
        for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
            if (hasBigInt(child)) {
                return true;
            }
        }
        if (node instanceof ScriptNode) {
            ScriptNode script = (ScriptNode) node;
            for (int i = 0; i < script.getFunctionCount(); i++) {
                if (hasBigInt(script.getFunctionNode(i))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * A value for a sandbox scope. A BigInteger (a BIGINT UNSIGNED column, say) would be a BigInt in a script: one
     * that fits a script number exactly becomes a Long, a larger one its exact decimal string. Anything else is
     * returned as it is.
     */
    public static Object scriptValue(Object value) {
        if (value instanceof java.math.BigInteger) {
            java.math.BigInteger big = (java.math.BigInteger) value;
            return (big.bitLength() <= 53) ? (Object) Long.valueOf(big.longValue()) : big.toString();
        }
        return value;
    }

    /**
     * The arguments of one Java call (method, constructor or bean property), converted here once and measured, so
     * Rhino's own conversion cannot produce anything longer: a script object becomes its primitive value (its
     * toString or valueOf runs once, here), a script array becomes a fresh array of converted elements read once each,
     * and the string elements of a Java array are measured as they are now. All strings of the call together may have
     * at most {@link #MAX_JAVA_STRING_LENGTH} characters. Numbers, booleans, null, undefined, dates, functions and
     * Java objects pass through as they are.
     */
    static Object[] javaArguments(Object[] args, Object target) {
        if (args == null) {
            return null;
        }
        long[] budget = {MAX_JAVA_STRING_LENGTH};
        // a format nested in another format (MessageFormat sub-formats, a date format's number format) re-formats
        // the other's output, multiplying it inside one Java call past any argument budget
        boolean noFormats = target instanceof java.text.Format;
        if (target instanceof CharSequence) {
            // a Java string's own methods (replace, concat, ...) size their result by it too
            spend(budget, ((CharSequence) target).length());
        }
        Object[] out = new Object[args.length];
        for (int i = 0; i < args.length; i++) {
            out[i] = javaArgument(args[i], budget, 0, noFormats);
        }
        return out;
    }

    private static void refuseFormat(Object javaObject, boolean noFormats) {
        if (noFormats && (javaObject instanceof java.text.Format || javaObject instanceof java.text.Format[])) {
            throw Context.reportRuntimeError("A format cannot be nested in another format in a sandboxed script");
        }
    }

    /**
     * The Java object a call on thisObj may reach. Rhino walks thisObj's prototype chain to the first wrapped object
     * of the method's class, so a script can put another Java object in front of a format (__proto__): any format on
     * the chain counts as the target, else the first wrapped object.
     */
    static Object javaTarget(Scriptable thisObj) {
        Object first = null;
        for (Scriptable o = thisObj; o != null; o = o.getPrototype()) {
            if (o instanceof org.mozilla.javascript.Wrapper) {
                Object javaObject = ((org.mozilla.javascript.Wrapper) o).unwrap();
                if (javaObject instanceof java.text.Format) {
                    return javaObject;
                }
                if (first == null) {
                    first = javaObject;
                }
            }
        }
        return first;
    }

    /**
     * Refuses a value a format hands out when it is one of its inner formats (a date format's number format, a message
     * format's sub-formats): mutated, it would multiply the outer format's output just like a nested format.
     */
    static Object refuseInnerFormat(Object owner, Object value) {
        if (owner instanceof java.text.Format) {
            Object v = (value instanceof org.mozilla.javascript.Wrapper) ? ((org.mozilla.javascript.Wrapper) value).unwrap() : value;
            boolean inner = v instanceof java.text.Format;
            if (v instanceof Object[]) {
                for (Object element : (Object[]) v) {
                    inner |= element instanceof java.text.Format;
                }
            }
            if (inner) {
                throw Context.reportRuntimeError("A format's inner formats are not available to sandboxed scripts");
            }
        }
        return value;
    }

    static Object javaArgument(Object arg, long[] budget, int depth, boolean noFormats) {
        if (arg == null || arg instanceof Boolean || arg instanceof Number || arg == org.mozilla.javascript.Undefined.instance) {
            return arg;
        }
        if (arg instanceof CharSequence) {
            spend(budget, ((CharSequence) arg).length());
            return arg.toString();
        }
        if (arg instanceof org.mozilla.javascript.Wrapper) {
            Object javaObject = ((org.mozilla.javascript.Wrapper) arg).unwrap();
            refuseFormat(javaObject, noFormats);
            refuseUnknownLocale(javaObject);
            if (javaObject instanceof Object[]) {
                spendJavaArray((Object[]) javaObject, budget, 0, noFormats);
            } else if (javaObject instanceof CharSequence) {
                spend(budget, ((CharSequence) javaObject).length());
            }
            return arg;
        }
        if (arg instanceof NativeArray) {
            if (depth > 2) {
                throw Context.reportRuntimeError("Array nested too deep for a Java call in a sandboxed script");
            }
            NativeArray array = (NativeArray) arg;
            long n = array.getLength();
            spend(budget, n);
            Object[] elements = new Object[(int) n];
            for (int i = 0; i < n; i++) {
                elements[i] = javaArgument(array.get(i, array), budget, depth + 1, noFormats);
            }
            Context cx = Context.getCurrentContext();
            return cx.newArray(ScriptableObject.getTopLevelScope(array), elements);
        }
        if (arg instanceof Scriptable) {
            if ("Date".equals(((Scriptable) arg).getClassName())) {
                return arg;
            }
            // a function too: Rhino would pass its decompiled source to a String parameter
            Object value = (arg instanceof Function) ? Context.toString(arg) : ((Scriptable) arg).getDefaultValue(null);
            if (value instanceof Scriptable) {
                throw Context.reportRuntimeError("Object not usable in a Java call in a sandboxed script");
            }
            return javaArgument(value, budget, depth, noFormats);
        }
        return arg;
    }

    /** Counts a Java array's length and every string in it, nested arrays included. */
    private static void spendJavaArray(Object[] array, long[] budget, int depth, boolean noFormats) {
        if (depth > 2) {
            throw Context.reportRuntimeError("Array nested too deep for a Java call in a sandboxed script");
        }
        spend(budget, array.length);
        for (Object element : array) {
            refuseFormat(element, noFormats);
            if (element instanceof CharSequence) {
                spend(budget, ((CharSequence) element).length());
            } else if (element instanceof Object[]) {
                spendJavaArray((Object[]) element, budget, depth + 1, noFormats);
            }
        }
    }

    private static void spend(long[] budget, long characters) {
        budget[0] -= characters;
        if (budget[0] < 0) {
            throw Context.reportRuntimeError("Strings too long for a Java call in a sandboxed script");
        }
    }

    /**
     * Members a script may not use, by class (subclasses included): java.lang.String's members that run a regular
     * expression (ReDoS past the time limit) or size their result by a count or a format width, and the JVM-wide
     * default setters of Locale and TimeZone (a bean-property assignment such as {@code Locale.default = x} included).
     */
    private static final java.util.Map<String, java.util.Set<String>> DENIED_MEMBERS = new java.util.HashMap<String, java.util.Set<String>>();

    static {
        DENIED_MEMBERS.put("java.lang.String", new java.util.HashSet<String>(java.util.Arrays.asList(
                "matches", "replaceAll", "replaceFirst", "split", "splitWithDelimiters", "repeat", "format", "formatted",
                "indent")));
        DENIED_MEMBERS.put("java.util.Locale", new java.util.HashSet<String>(java.util.Arrays.asList("setDefault", "default")));
        DENIED_MEMBERS.put("java.util.TimeZone", new java.util.HashSet<String>(java.util.Arrays.asList("setDefault", "default", "setID", "ID")));
    }

    static boolean isDeniedMember(Class<?> type, String name) {
        int paren = name.indexOf('(');
        String member = (paren >= 0) ? name.substring(0, paren) : name;
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            java.util.Set<String> denied = DENIED_MEMBERS.get(c.getName());
            if (denied != null && denied.contains(member)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The locales a script may hold: the ones the JVM ships. The JDK caches formatting data per Locale for good, so a
     * script making up locales (a long variant, say) would fill the shared heap with entries GC never reclaims.
     */
    private static final java.util.Set<java.util.Locale> KNOWN_LOCALES = knownLocales();

    private static java.util.Set<java.util.Locale> knownLocales() {
        java.util.Set<java.util.Locale> locales = new java.util.HashSet<java.util.Locale>(
                java.util.Arrays.asList(java.util.Locale.getAvailableLocales()));
        locales.add(java.util.Locale.ROOT);
        return java.util.Collections.unmodifiableSet(locales);
    }

    /** The known locales by language, country and variant, and by language tag, to check text before the JDK sees it. */
    private static final java.util.Set<String> KNOWN_LOCALE_PARTS = new java.util.HashSet<String>();
    private static final java.util.Set<String> KNOWN_LOCALE_TAGS = new java.util.HashSet<String>();

    /**
     * Language codes the JDK maps to one another when it makes a Locale (old and new ISO 639 codes): text with either
     * code makes the same, known locale.
     */
    private static final String[][] LANGUAGE_ALIASES = {{"he", "iw"}, {"id", "in"}, {"yi", "ji"}};

    static {
        for (java.util.Locale l : KNOWN_LOCALES) {
            for (String language : languageAndAliases(l.getLanguage())) {
                KNOWN_LOCALE_PARTS.add(language + "_" + l.getCountry() + "_" + l.getVariant());
            }
            String tag = l.toLanguageTag().toLowerCase(java.util.Locale.ROOT);
            int dash = tag.indexOf('-');
            String tagLanguage = (dash < 0) ? tag : tag.substring(0, dash);
            for (String language : languageAndAliases(tagLanguage)) {
                KNOWN_LOCALE_TAGS.add(language + tag.substring(tagLanguage.length()));
            }
        }
    }

    private static java.util.List<String> languageAndAliases(String language) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        out.add(language);
        for (String[] pair : LANGUAGE_ALIASES) {
            if (pair[0].equals(language)) {
                out.add(pair[1]);
            } else if (pair[1].equals(language)) {
                out.add(pair[0]);
            }
        }
        return out;
    }

    /** The time-zone ids the server knows, plus the fixed custom GMT offsets. */
    private static final java.util.Set<String> KNOWN_ZONE_IDS = new java.util.HashSet<String>(
            java.util.Arrays.asList(java.util.TimeZone.getAvailableIDs()));
    private static final java.util.regex.Pattern CUSTOM_ZONE_ID = java.util.regex.Pattern.compile("GMT([+-][0-9]{2}:[0-9]{2})?");

    /** The java.time region ids the server knows, plus UTC/GMT/UT with a whole-minute offset. */
    private static final java.util.Set<String> KNOWN_REGION_IDS = java.time.ZoneId.getAvailableZoneIds();
    private static final java.util.regex.Pattern PREFIXED_OFFSET_ID = java.util.regex.Pattern.compile("(UTC|GMT|UT)([+-][0-9]{2}:[0-9]{2})?");

    /** A java.time zone a script may use: a plain offset, a known region, or a prefixed whole-minute offset. */
    private static void refuseUnknownZone(java.time.ZoneId zone) {
        if (zone != null && !(zone instanceof java.time.ZoneOffset) && !KNOWN_REGION_IDS.contains(zone.getId())
                && !PREFIXED_OFFSET_ID.matcher(zone.getId()).matches()) {
            throw Context.reportRuntimeError("Only the time zones the server provides are available to sandboxed scripts");
        }
    }

    /**
     * Refuses a Locale outside the server's own set, and a TimeZone with an id outside the server's set (or a fixed GMT
     * offset): the JDK caches formatting data and display names per locale and per zone id for good, so script-made
     * values would fill the shared heap with entries GC never reclaims.
     */
    static void refuseUnknownLocale(Object javaObject) {
        if (javaObject instanceof java.util.Locale && !KNOWN_LOCALES.contains(javaObject)) {
            throw Context.reportRuntimeError("Only the locales the server provides are available to sandboxed scripts");
        }
        // java.time caches zone names per zone id too; a zone also travels inside date-times and formatters
        if (javaObject instanceof java.time.ZoneId) {
            refuseUnknownZone((java.time.ZoneId) javaObject);
        } else if (javaObject instanceof java.time.format.DateTimeFormatter) {
            refuseUnknownZone(((java.time.format.DateTimeFormatter) javaObject).getZone());
        } else if (javaObject instanceof java.time.temporal.TemporalAccessor) {
            java.time.ZoneId zone;
            try {
                zone = ((java.time.temporal.TemporalAccessor) javaObject).query(java.time.temporal.TemporalQueries.zoneId());
            } catch (RuntimeException e) {
                zone = null;
            }
            refuseUnknownZone(zone);
        }
        if (javaObject instanceof java.util.TimeZone) {
            String id = ((java.util.TimeZone) javaObject).getID();
            if (id == null || (!KNOWN_ZONE_IDS.contains(id) && !CUSTOM_ZONE_ID.matcher(id).matches())) {
                throw Context.reportRuntimeError("Only the time zones the server provides are available to sandboxed scripts");
            }
        }
    }

    /**
     * Checks the text a Locale would be made from (constructor or Locale.of: language, country, variant; or a
     * forLanguageTag tag) against the known locales before the JDK sees it: making a locale caches it, even one that is
     * refused afterwards.
     */
    static void refuseUnknownLocaleText(String member, Object[] args) {
        String[] parts = new String[3];
        for (int i = 0; i < args.length; i++) {
            Object a = (args[i] instanceof org.mozilla.javascript.Wrapper) ? ((org.mozilla.javascript.Wrapper) args[i]).unwrap() : args[i];
            if (!(a instanceof CharSequence) || i > 2) {
                throw Context.reportRuntimeError("Only the locales the server provides are available to sandboxed scripts");
            }
            parts[i] = a.toString();
        }
        boolean known;
        if ("forLanguageTag".equals(member)) {
            known = args.length == 1 && KNOWN_LOCALE_TAGS.contains(parts[0].toLowerCase(java.util.Locale.ROOT));
        } else {
            String key = ((parts[0] != null) ? parts[0].toLowerCase(java.util.Locale.ROOT) : "") + "_"
                    + ((parts[1] != null) ? parts[1].toUpperCase(java.util.Locale.ROOT) : "") + "_"
                    + ((parts[2] != null) ? parts[2] : "");
            known = args.length >= 1 && KNOWN_LOCALE_PARTS.contains(key);
        }
        if (!known) {
            throw Context.reportRuntimeError("Only the locales the server provides are available to sandboxed scripts");
        }
    }

    private static void refuseDeniedMember(Class<?> type, String name) {
        if (type != null && isDeniedMember(type, name)) {
            throw Context.reportRuntimeError("Java member " + name + " is not available to sandboxed scripts");
        }
    }

    /** Java objects and classes whose methods, constructors and bean properties take only short strings. */
    static final class GuardedWrapFactory extends WrapFactory {
        @Override
        public Object wrap(Context cx, Scriptable scope, Object obj, Class<?> staticType) {
            if (obj != null && obj.getClass().isArray()) {
                return new GuardedJavaArray(scope, obj);
            }
            return super.wrap(cx, scope, obj, staticType);
        }

        @Override
        public Scriptable wrapAsJavaObject(Context cx, Scriptable scope, Object javaObject, Class<?> staticType) {
            refuseUnknownLocale(javaObject);
            return new GuardedJavaObject(scope, javaObject, staticType);
        }

        @Override
        public Scriptable wrapJavaClass(Context cx, Scriptable scope, Class<?> javaClass) {
            return new GuardedJavaClass(scope, javaClass);
        }
    }

    private static Object guardMember(Object member, Scriptable owner, String name, Class<?> ownerType) {
        if (member instanceof Function && !(member instanceof GuardedJavaCall) && !(member instanceof NativeJavaClass)) {
            GuardedJavaCall call = new GuardedJavaCall((Function) member, name, ownerType);
            Scriptable top = ScriptableObject.getTopLevelScope(owner);
            call.setParentScope(top);
            call.setPrototype(ScriptableObject.getFunctionPrototype(top));
            return call;
        }
        return member;
    }

    static final class GuardedJavaObject extends NativeJavaObject {
        private static final long serialVersionUID = 1L;

        GuardedJavaObject(Scriptable scope, Object javaObject, Class<?> staticType) {
            super(scope, javaObject, staticType);
        }

        @Override
        public Object get(String name, Scriptable start) {
            refuseDeniedMember((javaObject != null) ? javaObject.getClass() : null, name);
            return guardMember(refuseInnerFormat(javaObject, super.get(name, start)), this, name,
                    (javaObject != null) ? javaObject.getClass() : null);
        }

        @Override
        public void put(String name, Scriptable start, Object value) {
            refuseDeniedMember((javaObject != null) ? javaObject.getClass() : null, name);
            super.put(name, start, javaArguments(new Object[] {value}, javaObject)[0]);
        }
    }

    /** A Java array whose elements a script may set only to values a Java call could take. */
    static final class GuardedJavaArray extends org.mozilla.javascript.NativeJavaArray {
        private static final long serialVersionUID = 1L;

        GuardedJavaArray(Scriptable scope, Object array) {
            super(scope, array);
        }

        @Override
        public void put(int index, Scriptable start, Object value) {
            super.put(index, start, javaArguments(new Object[] {value}, null)[0]);
        }
    }

    static final class GuardedJavaClass extends NativeJavaClass {
        private static final long serialVersionUID = 1L;

        GuardedJavaClass(Scriptable scope, Class<?> javaClass) {
            super(scope, javaClass);
        }

        @Override
        public Object get(String name, Scriptable start) {
            refuseDeniedMember(getClassObject(), name);
            return guardMember(super.get(name, start), this, name, getClassObject());
        }

        @Override
        public void put(String name, Scriptable start, Object value) {
            refuseDeniedMember(getClassObject(), name);
            super.put(name, start, javaArguments(new Object[] {value}, null)[0]);
        }

        @Override
        public Object call(Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
            return construct(cx, scope, args);
        }

        @Override
        public Scriptable construct(Context cx, Scriptable scope, Object[] args) {
            Object[] converted = javaArguments(args, null);
            if (getClassObject() == java.util.Locale.class) {
                refuseUnknownLocaleText("<init>", converted);
            }
            return super.construct(cx, scope, converted);
        }
    }

    /** A Java method (overload set) whose string arguments are measured before it is invoked. */
    static final class GuardedJavaCall extends BaseFunction {
        private static final long serialVersionUID = 1L;
        private final Function target;
        // a clone is a deep copy (inner formats included), so a format may hand it out
        private final boolean copies;
        // Locale.forLanguageTag / Locale.of make a locale from text
        private final String localeFactory;

        GuardedJavaCall(Function target, String name, Class<?> ownerType) {
            this.target = target;
            this.copies = name != null && name.startsWith("clone");
            String member = (name != null && name.indexOf('(') >= 0) ? name.substring(0, name.indexOf('(')) : name;
            this.localeFactory = (ownerType != null && java.util.Locale.class.isAssignableFrom(ownerType)
                    && ("forLanguageTag".equals(member) || "of".equals(member))) ? member : null;
        }

        @Override
        public Object call(Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
            Object self = javaTarget(thisObj);
            refuseUnknownLocale(self);
            Object[] converted = javaArguments(args, self);
            if (localeFactory != null) {
                refuseUnknownLocaleText(localeFactory, converted);
            }
            Object result = target.call(cx, scope, thisObj, converted);
            return copies ? result : refuseInnerFormat(self, result);
        }

        @Override
        public Scriptable construct(Context cx, Scriptable scope, Object[] args) {
            return target.construct(cx, scope, javaArguments(args, null));
        }

        @Override
        public String getFunctionName() {
            return (target instanceof BaseFunction) ? ((BaseFunction) target).getFunctionName() : "";
        }
    }

    /**
     * Compiles and runs eval and Function sources for the guard script, in the guarded scope (both run in the global
     * scope): source, and whether it must be one function expression.
     */
    private static final class SourceRun extends BaseFunction {
        private static final long serialVersionUID = 1L;

        @Override
        public Object call(Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
            if (args.length == 0 || !(args[0] instanceof CharSequence)) {
                return org.mozilla.javascript.Undefined.instance;
            }
            boolean functionExpression = args.length > 1 && Boolean.TRUE.equals(args[1]);
            Scriptable global = getParentScope();
            return compile(cx, args[0].toString(), true, functionExpression).exec(cx, global);
        }
    }

    /**
     * Tells the guard script whether a locale tag (Date#toLocale* argument) names a locale the server provides: the JDK
     * caches formatting data per locale for good, so a made-up tag would leave its data on the shared heap.
     */
    private static final class KnownLocaleTag extends BaseFunction {
        private static final long serialVersionUID = 1L;

        @Override
        public Object call(Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
            return args.length > 0 && args[0] instanceof CharSequence
                    && isKnownLocaleTag(args[0].toString());
        }
    }

    /** Whether tag (a BCP 47 language tag, any case) names a locale the server provides. */
    static boolean isKnownLocaleTag(String tag) {
        return tag != null && KNOWN_LOCALE_TAGS.contains(tag.toLowerCase(java.util.Locale.ROOT));
    }

    /**
     * Converts a script result to a plain Java value on the worker: a wrapped Java value is unwrapped first; null, a
     * Boolean or a Number as they are, anything else as its {@code toString()}. A string longer than {@link #MAX_RESULT_LENGTH} is refused; a lazily concatenated script string is
     * measured before it is materialised.
     */
    public static Object toPlainValue(Object result) throws LimitException {
        if (result instanceof org.mozilla.javascript.Wrapper) {
            // a Java value a script returned as it is: its own value, not the wrapper's identity
            result = ((org.mozilla.javascript.Wrapper) result).unwrap();
        }
        if (result == null || result instanceof Boolean || result instanceof Number) {
            return result;
        }
        if (result instanceof CharSequence && ((CharSequence) result).length() > MAX_RESULT_LENGTH) {
            throw new LimitException("Script stopped: result too long", false);
        }
        String s = result.toString();
        if (s.length() > MAX_RESULT_LENGTH) {
            throw new LimitException("Script stopped: result too long", false);
        }
        return s;
    }

    /** Workers the given profile holds now for formats, running or abandoned; for tests and diagnostics. */
    static int workersHeld(String profile) {
        Semaphore s = TENANT_SLOTS.get((profile != null) ? profile : "");
        return (s != null) ? MAX_WORKERS_PER_TENANT - s.availablePermits() : 0;
    }

    /** Condition callers of all profiles waiting for slots now; for tests and diagnostics. */
    static int conditionWaitersTotal() {
        return CONDITION_WAITERS_TOTAL.get();
    }

    /** Condition callers of the given profile waiting for slots now; for tests and diagnostics. */
    static int conditionWaiters(String profile) {
        java.util.concurrent.atomic.AtomicInteger w = CONDITION_WAITERS.get(((profile != null) ? profile : "") + CONDITION_SLOTS_SUFFIX);
        return (w != null) ? w.get() : 0;
    }

    /** Workers the given profile holds now for XPDL conditions; for tests and diagnostics. */
    static int conditionWorkersHeld(String profile) {
        Semaphore s = TENANT_SLOTS.get(((profile != null) ? profile : "") + CONDITION_SLOTS_SUFFIX);
        return (s != null) ? MAX_CONDITION_WORKERS_PER_TENANT - s.availablePermits() : 0;
    }

    private static Script guardScript(Context cx) throws IOException {
        Script s = guardScript;
        if (s == null) {
            synchronized (ScriptSandbox.class) {
                s = guardScript;
                if (s == null) {
                    try (InputStream in = ScriptSandbox.class.getResourceAsStream("script-sandbox-guard.js")) {
                        if (in == null) {
                            throw new IOException("script-sandbox-guard.js not found");
                        }
                        String source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                        // compiled once in interpreted mode; an interpreted Script holds no per-run state
                        s = cx.compileString(source, "script-sandbox-guard.js", 1, null);
                    }
                    guardScript = s;
                }
            }
        }
        return s;
    }

    private static java.lang.management.ThreadMXBean threadBean() {
        try {
            java.lang.management.ThreadMXBean bean = java.lang.management.ManagementFactory.getThreadMXBean();
            if (bean instanceof com.sun.management.ThreadMXBean) {
                com.sun.management.ThreadMXBean b = (com.sun.management.ThreadMXBean) bean;
                if (b.isThreadAllocatedMemorySupported()) {
                    if (!b.isThreadAllocatedMemoryEnabled()) {
                        b.setThreadAllocatedMemoryEnabled(true);
                    }
                    return bean;
                }
            }
        } catch (Throwable e) {
            // no allocation budget on this JVM
        }
        return null;
    }

    /** Bytes the current thread has allocated so far, or -1 when the JVM cannot tell. */
    static long allocatedBytes() {
        if (THREADS != null) {
            try {
                return ((com.sun.management.ThreadMXBean) THREADS).getThreadAllocatedBytes(Thread.currentThread().getId());
            } catch (Throwable e) {
                return -1;
            }
        }
        return -1;
    }
}
