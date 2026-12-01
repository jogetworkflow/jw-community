package org.joget.workflow.shark;

import static java.lang.Thread.sleep;
import org.joget.commons.util.LogUtil;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.util.WorkflowUtil;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.enhydra.shark.client.utilities.LimitStruct;
import org.enhydra.shark.utilities.MiscUtilities;
import org.joget.commons.spring.model.Setting;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.ServerUtil;
import org.joget.commons.util.SetupDao;
import org.joget.workflow.model.dao.WorkflowHelper;
import org.joget.workflow.shark.model.dao.DeadlineDao;
import org.joget.workflow.util.WorkflowRecoveryUtil;
import org.springframework.context.i18n.LocaleContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.web.servlet.LocaleContextResolver;

public class DeadlineChecker extends Thread {

    /**
     * Prefix for per-node marker rows storing process ids currently claimed by a deadline checker.
     * The misspelling is kept for backward compatibility with existing marker rows.
     */
    public static final String DEADLINE_PREFIX = "deadlinecheker_";
    protected static final String CLAIM_SEPARATOR = ";";
    protected static final String CLAIM_TIME_SEPARATOR = "|";
    protected static final long DEFAULT_CLAIM_TIMEOUT = 12 * 60 * 60 * 1000L;
    protected static final String DEADLINE_CHECKER_CLAIM_TIMEOUT = "wflow.deadlineCheckerClaimTimeout";

    /**
     * Claims in this node's own marker row stamped before this time were written by an earlier run of
     * this node (e.g. a crash or shutdown mid-batch), so this JVM cannot still be executing them.
     */
    protected static final long CHECKER_START_TIME = System.currentTimeMillis();

    private final String profile;
    protected long delay;
    protected int instancesPerTransaction;
    protected int failuresToIgnore;
    protected boolean stopped = true;
    protected List limitStructs;
    protected boolean isInitialized = false;
    protected boolean deadlineReeval = false;
    protected Map<String, Long> unreleasedClaims = new LinkedHashMap<String, Long>();

    /**
     * When this checker last triggered a stuck activity recovery scan, as {@link System#nanoTime()} so
     * a wall clock step cannot suspend the scans. Starts at construction time so the first periodic
     * scan happens one full recovery interval after startup - the startup scan in
     * SharkDeadlineThreadManager has just run at that point.
     */
    protected long lastRecoveryNanos = System.nanoTime();

    public DeadlineChecker(
            List limitStructs,
            long delay,
            int instPerTrans,
            int failToIgnore,
            boolean startImmediatelly) {
        // Profile captured from the ambient context at construction, never from the caller: this thread
        // restores it (setCurrentProfile) before running deadline checks and this class is exempted from
        // the profile-mutation guard, so a caller-supplied profile would let untrusted code run the
        // checker under a tenant it does not own. Pinned to the constructor's tenant.
        this.profile = DynamicDataSourceManager.getCurrentProfile();
        this.limitStructs = limitStructs;
        this.delay = delay;
        this.setDaemon(true);
        this.instancesPerTransaction = instPerTrans;
        this.failuresToIgnore = failToIgnore;

        if (startImmediatelly) {
            startChecker();
        }

        LogUtil.info(getClass().getName(), "Deadline checking time initialized to " + delay + " ms. Deadline times: " + limitStructs + ". Checking " + instancesPerTransaction + " instances per transaction, ignoring " + failuresToIgnore + " failures for profile " + profile);
    }

    public String getProfile() {
        return profile;
    }


    public long getDelay() {
        return delay;
    }

    public void setDelay(long delay) {
        this.delay = delay;
    }

    public List getLimitStructs() {
        return this.limitStructs;
    }

    public void setLimitStructs(List ls) {
        this.limitStructs = ls;
    }

    public void setLimitStructsByString(String str) {
        List lcStrLst = new ArrayList();
        try {
            String[] lcStructs = MiscUtilities.tokenize(str, ",");
            if (lcStructs != null) {
                for (int i = 0; i < lcStructs.length; i++) {
                    String lcstruct = lcStructs[i];
                    try {
                        String[] hma = MiscUtilities.tokenize(lcstruct, ":");
                        String h = hma[0];
                        String m = hma[1];
                        String a = hma[2];
                        lcStrLst.add(new LimitStruct(Integer.parseInt(h),
                                Integer.parseInt(m),
                                Integer.parseInt(a)));
                    } catch (Exception ex) {
                    }
                }
            }
        } catch (Exception ex) {
            System.err.println("DeadlineChecker: Problem while setting limit structures through string!");
        }
        setLimitStructs(lcStrLst);
    }

    public int getInstancesPerTransaction() {
        return instancesPerTransaction;
    }

    public void setInstancesPerTransaction(int insPerTrans) {
        this.instancesPerTransaction = insPerTrans;
    }

    public int getFailuresToIgnore() {
        return failuresToIgnore;
    }

    public void setFailuresToIgnore(int failToIgnore) {
        this.failuresToIgnore = failToIgnore;
    }

    public void stopChecker() {
        stopped = true;
    }

    public void startChecker() {
        stopped = false;
        if (!isInitialized) {
            isInitialized = true;
            start();
        }
    }

    @Override
    public void run() {
        while (true) {
            try {
                sleepThroughInterrupts(delay);
                runOnce();
            } catch (Exception ex) {
                LogUtil.error(getClass().getName(), ex, "");
            }
        }
    }

    /**
     * One pass of the checking loop. This thread starts while the application context is still creating
     * its singletons; a pass before startup has finished would look up beans alongside it (see
     * WorkflowUtil.isApplicationContextRefreshed), so it is skipped and the next interval tries again.
     */
    void runOnce() {
        if (!stopped) {
            if (WorkflowUtil.isApplicationContextRefreshed()) {
                runMe();
                recoverStuckActivitiesIfDue();
            } else if (LogUtil.isDebugEnabled(getClass().getName())) {
                LogUtil.debug(getClass().getName(), "Application context not ready, deadline check skipped for profile " + profile);
            }
        }
    }

    /**
     * Waits out the whole delay. Any code holding this thread can interrupt it, and nothing stops the
     * checker that way, so an interrupt must not restart the wait: one arriving more often than the
     * delay would otherwise keep the deadline check and the recovery tick from ever running.
     */
    private static void sleepThroughInterrupts(long millis) {
        // capped so that adding it to nanoTime cannot overflow
        long nanos = Math.min(TimeUnit.MILLISECONDS.toNanos(Math.max(millis, 1)), Long.MAX_VALUE / 2);
        long deadline = System.nanoTime() + nanos;
        long remaining;
        while ((remaining = deadline - System.nanoTime()) > 0) {
            try {
                TimeUnit.NANOSECONDS.sleep(remaining);
            } catch (InterruptedException e) {
                // not a stop; keep waiting for the rest of the delay
            }
        }
    }

    /**
     * Triggers a stuck activity recovery scan when one is due, so recovery gets a periodic tick
     * without a second timer thread per profile.
     *
     * <p>Due-ness is measured in elapsed time rather than in ticks. The deadline interval is an admin
     * setting that can change while this thread is alive, and a deadline run executes its tools
     * inline so it can overrun its own interval - a tick count would silently retune the recovery
     * cadence in both cases. Measuring elapsed time keeps the recovery interval meaning what it
     * says, with the deadline interval only setting how precisely it can be hit.
     *
     * <p>The scan is asynchronous and self-throttling (it takes a cross-node lock and skips activities
     * that are still heartbeating), so it never delays the next deadline check.
     *
     * <p>Everything here is best effort: any failure is logged and the deadline loop continues, because
     * recovery is a background safety net and must not be able to stop deadline processing.
     *
     * <p>Periodic recovery rides on this thread and has no timer of its own, so it is only as periodic
     * as the deadline checker: setting deadlineCheckerInterval to 0 stops deadline checking AND
     * periodic recovery, and a deadline interval longer than the recovery interval makes recovery run
     * at the deadline cadence instead. On a fresh install that setting is blank, so a stock deployment
     * gets only the startup scan and its follow-up (see
     * SharkDeadlineThreadManager#scheduleFollowUpRecoveryScan), which recover whatever a crash left
     * behind but not an activity that becomes stuck later without a restart.
     */
    protected void recoverStuckActivitiesIfDue() {
        try {
            long interval = WorkflowRecoveryUtil.getRecoveryIntervalMillis();
            if (interval <= 0 || !WorkflowRecoveryUtil.isRecoveryEnabled()) {
                return;
            }

            long now = System.nanoTime();
            if (now - lastRecoveryNanos < TimeUnit.MILLISECONDS.toNanos(interval)) {
                return;
            }
            lastRecoveryNanos = now;

            // Outside the try: a refused switch pushes nothing, so there is nothing of ours to pop.
            setProfile();
            try {
                LogUtil.debug(getClass().getName(), "Checking stuck activities for profile " + profile);
                getWorkflowManager().internalRecoverStuckToolActivities();
            } finally {
                HostManager.resetProfile();
            }
        } catch (Exception e) {
            LogUtil.error(getClass().getName(), e, "");
        }
    }

    /**
     * Resolves the workflow manager lazily rather than holding a reference, because this thread outlives
     * individual requests and is constructed before the application context is necessarily ready.
     * Overridable so the recovery tick can be unit tested without a Spring context.
     *
     * @return the {@code workflowManager} bean
     */
    protected WorkflowManager getWorkflowManager() {
        return (WorkflowManager) WorkflowUtil.getApplicationContext().getBean("workflowManager");
    }

    /*
     * Move it to a private method so that security manager can whitelist this method without 
     * affecting other processing.
     */
    private void setProfile() {
        HostManager.setCurrentProfile(profile);
    }

    protected void runMe() {
        // This checker's own thread loops indefinitely across profiles it's reused for. Without
        // the outer finally below, an exception (or the early `return` when the datasource isn't
        // available) leaves HostManager's previousProfileStack ThreadLocal leaked, recoverable by a
        // later, unrelated task via a bare HostManager.resetProfile() call (unguarded, no
        // SecurityManager check applies to it).
        try {
            setProfile();

            // verify datasource
            if (DynamicDataSourceManager.getProperties().isEmpty()) {
                // datasource is no longer available, stop the deadline checker
                stopChecker();
                LogUtil.info(getClass().getName(), "Datasource not available, deadline checker stopped for profile " + profile);
                return;
            }
            
            LogUtil.debug(getClass().getName(), "Checking deadlines for profile " + profile);
            long start = System.currentTimeMillis();
            final long deadlineBoundary = start;
            
            final WorkflowManager workflowManager = (WorkflowManager) WorkflowUtil.getApplicationContext().getBean("workflowManager");
            final DeadlineDao deadlineDao = (DeadlineDao) WorkflowUtil.getApplicationContext().getBean("deadlineDao");
            
            LocaleContextResolver localeResolver = (LocaleContextResolver) WorkflowUtil.getApplicationContext().getBean("localeResolver");
            if (localeResolver != null) {
                LocaleContext localeContext = localeResolver.resolveLocaleContext(null);
                LocaleContextHolder.setLocaleContext(localeContext, true);
            }
            
            try {
                int[] result = checkDeadlines(workflowManager, deadlineDao, deadlineBoundary);
                long end = System.currentTimeMillis();

                LogUtil.debug(getClass().getName(), "Deadline check lasted " + (end - start) + " ms for profile " + profile + ". Checked:" + result[0] + ". Failed:" + result[1]);
            } finally {
                WorkflowHelper workflowMapper = (WorkflowHelper) WorkflowUtil.getApplicationContext().getBean("workflowHelper");
                workflowMapper.cleanForDeadline();
            }
        } catch (Exception e) {
            LogUtil.error(getClass().getName(), e, "");
        } finally {
            HostManager.resetProfile();
        }
    }

    /**
     * Claims and executes due deadlines batch by batch until no due, unclaimed candidates are left.
     *
     * @param workflowManager workflow manager used to execute the claimed deadlines
     * @param deadlineDao deadline DAO used to query due process ids and acquire the marker lock
     * @param deadlineBoundary only include deadlines due at or before this timestamp
     * @return the number of process instances checked, and the number that failed
     */
    protected int[] checkDeadlines(WorkflowManager workflowManager, DeadlineDao deadlineDao, long deadlineBoundary) {
        retryUnreleasedClaims(deadlineDao);

        int sizeToCheck = 0;
        int failureCount = 0;
        DeadlineCursor deadlineCursor = new DeadlineCursor();
        boolean continueChecking = true;

        // Failed batches do not stop the run: the cursor already moves past them, and the
        // candidates restart oldest-first every run, so stopping here would let a few
        // persistently failing processes block every later deadline.
        while (continueChecking) {
            final Map<String, Long> currentBatch = new LinkedHashMap<String, Long>();
            boolean hasMore = false;
            int failed = 0;

            try {
                BatchClaim claim = claimDeadlineBatch(deadlineDao, deadlineCursor, deadlineBoundary);
                for (String processId : claim.processIds) {
                    currentBatch.put(processId, claim.claimedAt);
                }
                hasMore = claim.hasMore;

                if (!claim.processIds.isEmpty()) {
                    failed = executeDeadlines(workflowManager, claim.processIds);
                }
            } catch (Exception ex) {
                LogUtil.error(getClass().getName(), ex, "Profile : " + profile);
                failed = currentBatch.isEmpty() ? 1 : currentBatch.size();
            } finally {
                try {
                    releaseDeadlineBatch(deadlineDao, currentBatch);
                } catch (Exception ex) {
                    LogUtil.error(getClass().getName(), ex, "Unable to release deadline checker claims for profile " + profile);
                    unreleasedClaims.putAll(currentBatch);
                    hasMore = false;
                }
            }

            sizeToCheck += currentBatch.size();
            failureCount += failed;
            continueChecking = !currentBatch.isEmpty() && hasMore;
        }

        return new int[]{sizeToCheck, failureCount};
    }

    public boolean isStopped(){
        return stopped;
    }

    /**
     * Executes the deadlines of a claimed batch.
     * <p>
     * Shark stops at the first process that fails, so a failed batch is retried one process at a time.
     * Otherwise a persistently failing process would also block the rest of its batch on every run.
     * This is safe because the batch is still claimed and, with Deadlines.raiseAsyncDeadlineOnlyOnce on
     * (the default), Shark only fires deadlines not yet executed.
     * An exception, e.g. from a transaction marked rollback-only, counts as a failure like a false return.
     *
     * @param workflowManager workflow manager used to execute the deadlines
     * @param processIds claimed process ids
     * @return the number of process instances that failed
     */
    protected int executeDeadlines(WorkflowManager workflowManager, List<String> processIds) {
        if (executeDeadlines(workflowManager, processIds.toArray(new String[processIds.size()]))) {
            return 0;
        }
        if (processIds.size() == 1) {
            return 1;
        }

        int failed = 0;
        for (String processId : processIds) {
            if (!executeDeadlines(workflowManager, new String[]{processId})) {
                failed++;
            }
        }
        return failed;
    }

    private boolean executeDeadlines(WorkflowManager workflowManager, String[] processIds) {
        try {
            return workflowManager.internalCheckDeadlines(processIds);
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "Profile : " + profile);
            return false;
        }
    }

    /**
     * Retries releasing claims whose release failed in an earlier run, so they do not keep blocking
     * those process ids on every node until the claim timeout.
     *
     * @param deadlineDao deadline DAO used to acquire the marker lock
     */
    protected void retryUnreleasedClaims(DeadlineDao deadlineDao) {
        if (unreleasedClaims.isEmpty()) {
            return;
        }
        try {
            releaseDeadlineBatch(deadlineDao, new LinkedHashMap<String, Long>(unreleasedClaims));
            unreleasedClaims.clear();
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "Unable to release deadline checker claims for profile " + profile);
        }
    }

    /**
     * Claims a batch of due process instances for this cluster node.
     * <p>
     * Claiming is protected by {@code deadline_checker_lock}, but the lock is released before the
     * actual deadline execution. This lets other nodes claim different process ids while a long-running
     * deadline tool is still executing on this node.
     *
     * @param deadlineDao deadline DAO used to query due process ids and acquire the marker lock
     * @param deadlineCursor cursor pointing to the last candidate claimed by this checker run
     * @param deadlineBoundary only include deadlines due at or before this timestamp
     * @return process ids claimed by this node, plus whether more candidates were seen
     */
    protected BatchClaim claimDeadlineBatch(final DeadlineDao deadlineDao, final DeadlineCursor deadlineCursor, final long deadlineBoundary) {
        final BatchClaim claim = new BatchClaim();
        final SetupDao setupDao = (SetupDao) WorkflowUtil.getApplicationContext().getBean("setupDao");
        final String currentProperty = DEADLINE_PREFIX + ServerUtil.getServerName();
        final long now = System.currentTimeMillis();
        final long claimTimeout = getClaimTimeout();
        claim.claimedAt = now;

        deadlineDao.executeWithDeadlineCheckerLock(new SetupDao.SettingLockCallback() {
            public void execute() throws Exception {
                Collection<Setting> deadlineSettings = setupDao.find("WHERE property like ?", new String[]{DEADLINE_PREFIX + "%"}, null, null, null, null);
                Set<String> activeClaimedProcessIds = new HashSet<String>();
                Map<String, Long> currentClaims = new LinkedHashMap<String, Long>();
                Setting currentSetting = null;

                if (deadlineSettings != null) {
                    for (Setting setting : deadlineSettings) {
                        Map<String, Long> activeClaims = parseActiveClaims(setting.getValue(), now, claimTimeout);
                        if (currentProperty.equals(setting.getProperty())) {
                            removeLeftoverClaims(activeClaims);
                        }
                        if (!activeClaims.isEmpty()) {
                            activeClaimedProcessIds.addAll(activeClaims.keySet());
                            if (currentProperty.equals(setting.getProperty())) {
                                currentSetting = setting;
                                currentClaims.putAll(activeClaims);
                            }
                        }

                        // Convert legacy claims to the compatible timestamped format and clean expired
                        // timestamped claims while the marker lock is held.
                        String activeClaimValue = formatClaims(activeClaims);
                        if (activeClaims.isEmpty()) {
                            setupDao.delete(setting);
                        } else if (!activeClaimValue.equals(setting.getValue())) {
                            setting.setValue(activeClaimValue);
                            setupDao.saveOrUpdate(setting);
                        }
                    }
                }

                Collection<DeadlineDao.DeadlineProcess> candidateProcesses = deadlineDao.getDeadlineProcessesWithDeadlines(deadlineBoundary, activeClaimedProcessIds, DeadlineChecker.this.instancesPerTransaction + 1, deadlineCursor.timeLimit, deadlineCursor.processId);
                if (candidateProcesses != null) {
                    for (DeadlineDao.DeadlineProcess candidateProcess : candidateProcesses) {
                        if (claim.processIds.size() >= DeadlineChecker.this.instancesPerTransaction) {
                            claim.hasMore = true;
                            break;
                        }

                        String processId = candidateProcess.getProcessId();
                        claim.processIds.add(processId);
                        currentClaims.put(processId, now);
                        claim.lastTimeLimit = candidateProcess.getTimeLimit();
                        claim.lastProcessId = processId;
                    }
                }

                if (!claim.processIds.isEmpty()) {
                    if (currentSetting == null) {
                        currentSetting = new Setting();
                        currentSetting.setProperty(currentProperty);
                    }
                    currentSetting.setValue(formatClaims(currentClaims));
                    setupDao.saveOrUpdate(currentSetting);
                }
            }
        });

        if (claim.lastProcessId != null) {
            deadlineCursor.timeLimit = claim.lastTimeLimit;
            deadlineCursor.processId = claim.lastProcessId;
        }

        return claim;
    }

    /**
     * Removes this node's marker claims after the selected deadline batch has completed or failed.
     * <p>
     * A claim is removed only if it still has the timestamp it was claimed with. If it expired and the
     * process was claimed again in the meantime, e.g. by another checker for the same profile, that
     * newer claim is kept.
     *
     * @param deadlineDao deadline DAO used to acquire the marker lock
     * @param claims claim timestamps to remove from this node's marker row, keyed by process id
     */
    protected void releaseDeadlineBatch(final DeadlineDao deadlineDao, final Map<String, Long> claims) {
        if (claims == null || claims.isEmpty()) {
            return;
        }

        final SetupDao setupDao = (SetupDao) WorkflowUtil.getApplicationContext().getBean("setupDao");
        final String currentProperty = DEADLINE_PREFIX + ServerUtil.getServerName();
        final long now = System.currentTimeMillis();
        final long claimTimeout = getClaimTimeout();

        deadlineDao.executeWithDeadlineCheckerLock(new SetupDao.SettingLockCallback() {
            public void execute() throws Exception {
                Collection<Setting> settings = setupDao.find("WHERE property = ?", new String[]{currentProperty}, null, null, null, null);
                if (settings == null || settings.isEmpty()) {
                    return;
                }

                Setting setting = settings.iterator().next();
                Map<String, Long> activeClaims = parseActiveClaims(setting.getValue(), now, claimTimeout);
                for (Map.Entry<String, Long> claim : claims.entrySet()) {
                    if (claim.getValue().equals(activeClaims.get(claim.getKey()))) {
                        activeClaims.remove(claim.getKey());
                    }
                }

                if (activeClaims.isEmpty()) {
                    setupDao.delete(setting);
                } else {
                    setting.setValue(formatClaims(activeClaims));
                    setupDao.saveOrUpdate(setting);
                }
            }
        });
    }

    /**
     * Parses marker values in {@code processId;processId|claimedAt} format and filters out expired
     * timestamped claims. Bare legacy process ids are treated as active until they are converted to the
     * compatible timestamped format.
     *
     * @param value stored marker value
     * @param now current timestamp in milliseconds
     * @param claimTimeout maximum age before a claim is considered stale
     * @return active claims keyed by process id
     */
    protected Map<String, Long> parseActiveClaims(String value, long now, long claimTimeout) {
        Map<String, Long> claims = new LinkedHashMap<String, Long>();
        if (value == null || value.trim().length() == 0) {
            return claims;
        }

        List<String> legacyProcessIds = new ArrayList<String>();
        Set<String> timestampedProcessIds = new HashSet<String>();
        String[] tokens = value.split(CLAIM_SEPARATOR);
        for (String token : tokens) {
            if (token == null) {
                continue;
            }

            token = token.trim();
            if (token.length() == 0) {
                continue;
            }

            int separatorIndex = token.lastIndexOf(CLAIM_TIME_SEPARATOR);
            if (separatorIndex <= 0 || separatorIndex >= token.length() - 1) {
                legacyProcessIds.add(token);
                continue;
            }

            String processId = token.substring(0, separatorIndex);
            try {
                long claimedAt = Long.parseLong(token.substring(separatorIndex + 1));
                timestampedProcessIds.add(processId);
                if (claimedAt > 0 && now - claimedAt <= claimTimeout) {
                    claims.put(processId, claimedAt);
                }
            } catch (Exception e) {
                legacyProcessIds.add(token);
            }
        }

        for (String processId : legacyProcessIds) {
            if (!timestampedProcessIds.contains(processId)) {
                // Rolling-upgrade compatibility: a fixed node that repeatedly sees a bare
                // legacy claim from an older/crashed node will re-stamp it with now each pass.
                // Stale reclamation for that claim only starts once legacy writers are gone.
                claims.put(processId, now);
            }
        }
        return claims;
    }

    /**
     * Removes claims stamped before {@link #CHECKER_START_TIME} from this node's own marker row.
     * <p>
     * Only this node's row is filtered: claims of other nodes still expire through the claim timeout.
     * This relies on {@code wflow.name} being unique per node, as the marker rows already do.
     *
     * @param claims active claims of this node's marker row, keyed by process id
     */
    protected void removeLeftoverClaims(Map<String, Long> claims) {
        Iterator<Long> claimTimes = claims.values().iterator();
        while (claimTimes.hasNext()) {
            if (claimTimes.next() < CHECKER_START_TIME) {
                claimTimes.remove();
            }
        }
    }

    /**
     * Serializes marker claims using {@code processId;processId|claimedAt} pairs.
     * <p>
     * The bare process id keeps the marker visible to older deadline checker nodes during rolling
     * upgrades, while the timestamp lets newer nodes reclaim stale claims after timeout.
     *
     * @param claims active claims keyed by process id
     * @return marker value suitable for {@code wf_setup.value}
     */
    protected String formatClaims(Map<String, Long> claims) {
        StringBuilder value = new StringBuilder();
        for (Map.Entry<String, Long> claim : claims.entrySet()) {
            if (value.length() > 0) {
                value.append(CLAIM_SEPARATOR);
            }
            value.append(claim.getKey());
            value.append(CLAIM_SEPARATOR);
            value.append(claim.getKey()).append(CLAIM_TIME_SEPARATOR).append(claim.getValue());
        }
        return value.toString();
    }

    /**
     * Returns the stale-claim timeout for marker rows.
     * <p>
     * This allows a process id to be reclaimed if a node crashes after claiming but before releasing.
     *
     * @return claim timeout in milliseconds
     */
    protected long getClaimTimeout() {
        try {
            return Long.parseLong(System.getProperty(DEADLINE_CHECKER_CLAIM_TIMEOUT, Long.toString(DEFAULT_CLAIM_TIMEOUT)));
        } catch (Exception e) {
            return DEFAULT_CLAIM_TIMEOUT;
        }
    }

    protected static class BatchClaim {
        protected List<String> processIds = new ArrayList<String>();
        protected boolean hasMore = false;
        protected long claimedAt;
        protected Long lastTimeLimit = null;
        protected String lastProcessId = null;
    }

    protected static class DeadlineCursor {
        protected Long timeLimit = null;
        protected String processId = null;
    }
}
