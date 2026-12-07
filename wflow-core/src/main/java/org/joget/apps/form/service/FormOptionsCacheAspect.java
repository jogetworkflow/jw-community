package org.joget.apps.form.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import javax.cache.Cache;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.AfterReturning;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.UserviewDefinition;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.form.model.FormBinder;
import org.joget.apps.form.model.FormLoadBinder;
import org.joget.apps.form.model.FormLoadOptionsBinder;
import org.joget.apps.form.model.FormRowSet;
import org.joget.apps.userview.service.UserviewCache;
import org.joget.commons.util.DynamicCacheElement;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.PluginThread;
import org.joget.commons.util.ResourceBundleUtil;
import org.joget.plugin.base.PluginManager;
import org.joget.plugin.property.service.PropertyUtil;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Aspect
public class FormOptionsCacheAspect {
    public static final String CACHE_KEY_PREFIX = "FORMOPTIONS";
    public static final String LAST_ACTIVE_CACHE_KEY_PREFIX = "LAST_ACTIVE_";
    public static final int BUFFER_SECONDS = 5;
    private static final ThreadLocal callInProgress = new ThreadLocal();
    
    @Pointcut("execution(* org.joget.plugin.base.ExtDefaultPlugin.setProperties(..))")
    private void setPropertiesMethod() {
    }

    @Around("org.joget.apps.form.service.FormOptionsCacheAspect.setPropertiesMethod()")
    public Object setProperties(ProceedingJoinPoint pjp) throws Throwable {
        Object obj = pjp.proceed();

        Object thisObj = pjp.getThis();
        if (thisObj instanceof FormLoadOptionsBinder && !((FormBinder)thisObj).getPropertyString("cacheInterval").isEmpty()) {
            // skip without a current app context; we could never safely invalidate it later
            final AppDefinition appDef = AppUtil.getCurrentAppDefinition();
            if (appDef != null) {
                final String cacheKey = getCacheKey((FormBinder) thisObj);
                if (!isInProgress(cacheKey)) {
                    final String cacheInterval = ((FormBinder)thisObj).getPropertyString("cacheInterval");
                    final String cacheIdlePause = ((FormBinder)thisObj).getPropertyString("cacheIdlePause");
                    Thread startThread = new PluginThread(new Runnable() {
                        public void run() {
                            startSyncCache(cacheKey, cacheInterval, cacheIdlePause, appDef);
                        }
                    });
                    startThread.setDaemon(true);
                    startThread.start();
                }
            }
        }

        return obj;
    }

    @Pointcut("execution(* org.joget.apps.form.model.FormLoadOptionsBinder.load(..))")
    private void loadMethod() {
    }

    @Around("org.joget.apps.form.service.FormOptionsCacheAspect.loadMethod()")
    public Object load(ProceedingJoinPoint pjp) throws Throwable {
        FormBinder thisObj = (FormBinder) pjp.getThis();
        if (thisObj instanceof FormLoadOptionsBinder && !thisObj.getPropertyString("cacheInterval").isEmpty()
                && AppUtil.getCurrentAppDefinition() != null) {
            String cacheKey = getCacheKey(thisObj);
            if (!isInProgress(cacheKey)) {
                return getCachedOptions(cacheKey, thisObj.getPropertyString("cacheIdlePause"), pjp);
            }
        }
        return pjp.proceed();
    }

    @Pointcut("execution(* org.joget.apps.app.service.AppServiceImpl.storeFormData(String, String, org.joget.apps.form.model.FormRowSet, String))")
    private void storeFormDataMethod() {
    }

    @AfterReturning(pointcut = "org.joget.apps.form.service.FormOptionsCacheAspect.storeFormDataMethod()", returning = "result")
    public void afterStoreFormData(final JoinPoint jp, Object result) {
        if (result == null) {
            return;
        }
        // deferred past commit, or run now if no transaction is active, so a still-open
        // ambient transaction (e.g. a workflow tool mid-activity) can't re-cache pre-save data
        runAfterCommit(jp, new Runnable() {
            public void run() {
                String formDefId = (String) jp.getArgs()[0];
                String tableName = (String) jp.getArgs()[1];
                if (formDefId != null && !formDefId.isEmpty()) {
                    refreshOptionsCaches(formDefId, tableName);
                }
                invalidateUserviewCacheForCurrentApp();
            }
        });
    }

    // never let an exception (e.g. a restricted caller's SecurityException) escape and
    // disrupt an already-succeeded save or its transaction commit
    private static void runAfterCommit(final JoinPoint jp, final Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                public void afterCommit() {
                    runSafely(jp, action);
                }
            });
        } else {
            runSafely(jp, action);
        }
    }

    private static void runSafely(JoinPoint jp, Runnable action) {
        try {
            action.run();
        } catch (Exception e) {
            LogUtil.error(FormOptionsCacheAspect.class.getName(), e, "afterStoreFormData: " + jp);
        }
    }

    // keys queued for a background resync; lets a burst of saves share one reload per key
    static final Set<String> PENDING_RESYNC = ConcurrentHashMap.newKeySet();

    // Evicts every cached binder that reads the saved rows (the saved form itself, or any other
    // form mapped to the same table) right away, so no reader is served the pre-save options, then
    // reloads them in the background. A reader arriving before the reload finishes waits for it in
    // getCachedOptions(..) and falls back to a direct load, so it never sees stale options.
    private static void refreshOptionsCaches(String formDefId, String tableName) {
        AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        if (appDef == null) {
            LogUtil.warn(FormOptionsCacheAspect.class.getName(), "options cache refresh skipped for formDefId " + formDefId + ": no current app context on this thread");
            return;
        }
        try {
            Cache cache = AppUtil.getCache("org.joget.cache.FORM_OPTIONS_CACHE");
            if (cache == null) {
                return;
            }
            List<String> keys = findAffectedKeys(cache, appDef, formDefId, tableName);
            List<String> toResync = new ArrayList<String>();
            for (String key : keys) {
                cache.remove(key);
                if (PENDING_RESYNC.add(key)) {
                    toResync.add(key);
                }
            }
            if (!toResync.isEmpty()) {
                try {
                    // dispatched via FormOptionsCacheTask (not a Runnable) so the security whitelist for
                    // HostManager.setCurrentProfile(..) recognizes the caller class
                    ThreadPoolTaskScheduler scheduler = (ThreadPoolTaskScheduler) AppUtil.getApplicationContext().getBean("formOptionsCacheExecutor");
                    scheduler.execute(FormOptionsCacheTask.forKeyResync(toResync, appDef));
                } catch (RuntimeException e) {
                    PENDING_RESYNC.removeAll(toResync);
                    throw e;
                }
            }
        } catch (SecurityException e) {
            // restricted (OSGi/BeanShell) caller blocked from enumerating the cache; degrades
            // to a stale binder cache until its own TTL/scheduled resync, not a crash
            if (LogUtil.isDebugEnabled(FormOptionsCacheAspect.class.getName())) {
                LogUtil.debug(FormOptionsCacheAspect.class.getName(), "refreshOptionsCaches: could not enumerate "
                        + "the form options cache for formDefId " + formDefId + " from a restricted caller "
                        + "context: " + e.getMessage());
            }
        } catch (Exception e) {
            LogUtil.error(FormOptionsCacheAspect.class.getName(), e, "refreshOptionsCaches: " + formDefId);
        }
    }

    // only returns keys owned by the current app; two apps can share a formDefId
    private static List<String> findAffectedKeys(Cache cache, final AppDefinition appDef, String formDefId, String tableName) {
        final AppService appService = (AppService) AppUtil.getApplicationContext().getBean("appService");
        // many cached keys point at the same form, so resolve each form's table only once per save
        final Map<String, String> tableNames = new HashMap<String, String>();
        TableNameResolver resolver = new TableNameResolver() {
            public String getTableName(String id) {
                if (!tableNames.containsKey(id)) {
                    tableNames.put(id, appService.getFormTableName(appDef, id));
                }
                return tableNames.get(id);
            }
        };
        String appPrefix = getCacheKeyPrefix();
        List<String> keys = new ArrayList<String>();
        for (Iterator i = cache.iterator(); i.hasNext();) {
            Cache.Entry entry = (Cache.Entry) i.next();
            if (entry == null) {
                continue;
            }
            String key = entry.getKey().toString();
            if (isKeyAffectedBySave(key, appPrefix, formDefId, tableName, resolver)) {
                keys.add(key);
            }
        }
        return keys;
    }

    interface TableNameResolver {
        String getTableName(String formDefId);
    }

    // true when the cached binder key (owned by this app) loads from the saved form, or from
    // another form that maps to the same table
    static boolean isKeyAffectedBySave(String key, String appPrefix, String formDefId, String tableName, TableNameResolver resolver) {
        if (!key.startsWith(appPrefix)) {
            return false;
        }
        if (key.contains("\"formDefId\":\"" + formDefId + "\"")) {
            return true;
        }
        if (tableName == null || tableName.isEmpty()) {
            return false;
        }
        try {
            String json = key.substring(appPrefix.length());
            json = json.substring(json.indexOf("::") + 2);
            String boundFormDefId = new JSONObject(json).optString("formDefId", "");
            return !boundFormDefId.isEmpty() && tableName.equals(resolver.getTableName(boundFormDefId));
        } catch (Exception e) {
            return false;
        }
    }

    // clears every userview in the saved-to app; there's no way to know which one depends on
    // the saved data, and only firing on a real save (not every non-GET render) avoids thrashing
    private static void invalidateUserviewCacheForCurrentApp() {
        AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        if (appDef == null) {
            return;
        }
        Collection<UserviewDefinition> userviews = appDef.getUserviewDefinitionList();
        if (userviews != null) {
            for (UserviewDefinition userviewDef : userviews) {
                UserviewCache.clearCachedContent(userviewDef.getId());
            }
        }
    }

    @Pointcut("execution(* org.joget.apps.form.model.FormBinder.getPropertyOptions(..))")
    private void getPropertyOptionsMethod() {
    }

    @Around("org.joget.apps.form.service.FormOptionsCacheAspect.getPropertyOptionsMethod()")
    public Object getPropertyOptions(ProceedingJoinPoint pjp) throws Throwable {
        Object thisObj = pjp.getThis();
        Object jsonObj = pjp.proceed();
        
        if (jsonObj != null && thisObj instanceof FormLoadOptionsBinder) {
            try {
                JSONArray jarr = new JSONArray(jsonObj.toString());
                JSONObject cacheOption = new JSONObject();
                cacheOption.put("type", "header");
                cacheOption.put("label", ResourceBundleUtil.getMessage("formOptionsCache.header"));
                JSONObject cacheOption1 = new JSONObject();
                cacheOption1.put("name", "cacheInterval");
                cacheOption1.put("type", "textfield");
                cacheOption1.put("label", ResourceBundleUtil.getMessage("formOptionsCache.interval"));
                cacheOption1.put("description", ResourceBundleUtil.getMessage("formOptionsCache.interval.desc"));
                cacheOption1.put("regex_validation", "^[0-9]+$");
                cacheOption1.put("validation_message", ResourceBundleUtil.getMessage("formOptionsCache.interval.error"));
                JSONObject cacheOption2 = new JSONObject();
                cacheOption2.put("name", "cacheIdlePause");
                cacheOption2.put("type", "textfield");
                cacheOption2.put("value", "120");
                cacheOption2.put("required", "true");
                cacheOption2.put("label", ResourceBundleUtil.getMessage("formOptionsCache.cacheIdlePause"));
                cacheOption2.put("description", ResourceBundleUtil.getMessage("formOptionsCache.cacheIdlePause.desc"));
                cacheOption2.put("regex_validation", "^[0-9]+$");
                cacheOption2.put("validation_message", ResourceBundleUtil.getMessage("formOptionsCache.interval.error"));
                cacheOption2.put("control_field", "cacheInterval");
                cacheOption2.put("control_value", "^[0-9]+$");
                cacheOption2.put("control_use_regex", "true");
                if (jarr.length() > 0) {
                    jarr.getJSONObject(0).accumulate("properties", cacheOption);
                    jarr.getJSONObject(0).accumulate("properties", cacheOption1);
                    jarr.getJSONObject(0).accumulate("properties", cacheOption2);
                }
                jsonObj = jarr.toString(4);
            } catch (Exception e) {}
        }
        
        return jsonObj;
    }
    
    public static FormRowSet getCachedOptions(String cacheKey, String idleStr, ProceedingJoinPoint pjp) throws Throwable {
        FormRowSet rowset = null;
        Cache cache = AppUtil.getCache("org.joget.cache.FORM_OPTIONS_CACHE");
        if (cache != null) {
            DynamicCacheElement cacheElement = (DynamicCacheElement)cache.get(cacheKey);
            if (cacheElement != null) {
                rowset = (FormRowSet) cacheElement.getValue();
            }
            try {
                int count = 0;
                while (rowset == null && count < 100) { //try for 10sec
                    if (LogUtil.isDebugEnabled(FormOptionsCacheAspect.class.getName())) {
                        LogUtil.debug(FormOptionsCacheAspect.class.getName(), "cache " + cacheKey + " is not ready! waiting...");
                    }
                    Thread.sleep(100);
                    cacheElement = (DynamicCacheElement) cache.get(cacheKey);
                    if (cacheElement != null) {
                        rowset = (FormRowSet) cacheElement.getValue();
                    }
                    count++;
                }
                if (rowset == null && count == 100) { //fallback
                    if (LogUtil.isDebugEnabled(FormOptionsCacheAspect.class.getName())) {
                        LogUtil.debug(FormOptionsCacheAspect.class.getName(), "cache " + cacheKey + " is not able to retrieve after 10sec");
                    }
                    return (FormRowSet) pjp.proceed();
                }
            } catch (Exception e) {
                if (LogUtil.isDebugEnabled(FormOptionsCacheAspect.class.getName())) {    
                    LogUtil.error(FormOptionsCacheAspect.class.getName(), e, "getCachedOptions: " + cacheKey);
                }
            }
            if (rowset != null) {
                updateLastActive(cacheKey, idleStr);
                if (LogUtil.isDebugEnabled(FormOptionsCacheAspect.class.getName())) {    
                    LogUtil.debug(FormOptionsCacheAspect.class.getName(), "getCachedOptions: " + cacheKey);
                }
            }
        }
        return rowset;
    }

    // Starts are guarded per key, never by a JVM-wide lock: every tenant's binders share this class,
    // so a slow cache or scheduler call for one binder must not hold up any other.
    public static void startSyncCache(String cacheKey, String durationStr, String idleStr, AppDefinition appDef) {
        if (!STARTS_IN_FLIGHT.add(cacheKey)) {
            // another thread is starting this binder's sync right now
            return;
        }
        try {
            scheduleSyncIfNotRunning(cacheKey, durationStr, idleStr, appDef);
        } finally {
            STARTS_IN_FLIGHT.remove(cacheKey);
        }
    }

    private static void scheduleSyncIfNotRunning(final String cacheKey, String durationStr, String idleStr, final AppDefinition appDef) {
        int duration = 0;
        if (durationStr != null && !durationStr.isEmpty()) {
            try {
                duration = Integer.parseInt(durationStr);
            } catch(Exception ex) {}
        }
        if (duration <= 0) {
            return;
        }
        // marked before the start is recorded, so a task that checks for idleness after the start sees it
        updateLastActive(cacheKey, idleStr);

        final int interval = duration;
        // looked up before scheduling, which holds the sync registry's lock
        final ThreadPoolTaskScheduler scheduler = (ThreadPoolTaskScheduler) AppUtil.getApplicationContext().getBean("formOptionsCacheExecutor");
        boolean scheduled = scheduleUnlessRunning(cacheKey, new SyncScheduler() {
            public ScheduledFuture schedule() {
                // Task captures the ambient profile itself at construction (we are on the correct
                // profile's thread here); never pass a caller-chosen profile in.
                FormOptionsCacheTask task = new FormOptionsCacheTask(cacheKey, appDef);
                ScheduledFuture scheduledFuture = scheduler.scheduleAtFixedRate(task, interval * 1000L);
                task.setScheduledFuture(scheduledFuture);
                return scheduledFuture;
            }
        });
        if (scheduled && LogUtil.isDebugEnabled(FormOptionsCacheAspect.class.getName())) {
            LogUtil.debug(FormOptionsCacheAspect.class.getName(), "start sync cache for " + cacheKey + " with duration " + duration + "s");
        }
    }

    interface SyncScheduler {
        ScheduledFuture schedule();
    }

    interface IdleCheck {
        boolean idle();
    }

    // The periodic syncs scheduled on this node, by cache key. Whether a sync runs is tracked here and
    // not read from the idle marker: a use refreshes the marker, so after a sync has paused the marker
    // can look active while nothing refreshes the options. Each start is numbered, so a sync that finds
    // its binder idle can tell whether a start came in while it was checking.
    private static final Map<String, ScheduledFuture> SCHEDULED_SYNCS = new HashMap<>();
    private static final Map<String, Long> LAST_START = new HashMap<>();
    private static long startCount = 0;

    // Records a start of the key's sync and schedules it unless this node already runs one.
    static boolean scheduleUnlessRunning(String cacheKey, SyncScheduler scheduler) {
        synchronized (SCHEDULED_SYNCS) {
            LAST_START.put(cacheKey, ++startCount);
            ScheduledFuture running = SCHEDULED_SYNCS.get(cacheKey);
            if (running != null && !running.isDone()) {
                return false;
            }
            ScheduledFuture future;
            try {
                future = scheduler.schedule();
            } catch (RuntimeException e) {
                // nothing runs for this key, so nothing would ever remove its start
                LAST_START.remove(cacheKey);
                throw e;
            }
            SCHEDULED_SYNCS.put(cacheKey, future);
            return true;
        }
    }

    // Called by a periodic sync before each run: true when its binder is idle, in which case the sync
    // is cancelled, or will be on its next run if its future is not handed over yet. The idle check
    // reads the cache, so it runs outside the lock.
    static boolean stopIfIdle(String cacheKey, ScheduledFuture future, IdleCheck check) {
        long checkedFrom;
        synchronized (SCHEDULED_SYNCS) {
            checkedFrom = startCount;
        }
        if (!check.idle()) {
            return false;
        }
        synchronized (SCHEDULED_SYNCS) {
            Long lastStart = LAST_START.get(cacheKey);
            if (lastStart != null && lastStart > checkedFrom) {
                // started again while this sync was checking
                return false;
            }
            if (future != null) {
                future.cancel(false);
                if (SCHEDULED_SYNCS.get(cacheKey) == future) {
                    SCHEDULED_SYNCS.remove(cacheKey);
                    LAST_START.remove(cacheKey);
                }
            }
            return true;
        }
    }
    
    public static void updateLastActive(String cacheKey, String idleStr) {
        Cache cache = AppUtil.getCache("org.joget.cache.FORM_OPTIONS_CACHE");
        if (cache != null) {
            long duration = 0;
            if (idleStr != null && !idleStr.isEmpty()) {
                try {
                    duration = Long.parseLong(idleStr); 
                } catch(Exception ex) {}
            }

            DynamicCacheElement element = new DynamicCacheElement(new Date(), duration);
            cache.put(LAST_ACTIVE_CACHE_KEY_PREFIX + cacheKey, element);
        }
    }
    
    public static boolean syncPaused(String cacheKey) {
        Cache cache = AppUtil.getCache("org.joget.cache.FORM_OPTIONS_CACHE");
        if (cache != null) {
            DynamicCacheElement cacheElement = (DynamicCacheElement)cache.get(LAST_ACTIVE_CACHE_KEY_PREFIX + cacheKey);
            if (lastActiveWithinIdle(cacheElement, System.currentTimeMillis())) {
                return false;
            }
        }
        return true;
    }

    // The cache's expiry policy renews an entry on every read, and the sync task reads this marker on
    // each run, so the entry alone never expires while the sync runs more often than the idle pause.
    // The marker's age is measured from the last use instead.
    static boolean lastActiveWithinIdle(DynamicCacheElement marker, long now) {
        if (marker == null || !(marker.getValue() instanceof Date)) {
            return false;
        }
        return now - ((Date) marker.getValue()).getTime() < marker.getExpiry() * 1000L;
    }
    
    // Loads the binder's options and caches them. The key holds the profile, the app and the binder
    // properties, so one load per key at a time is enough; loads of other binders, of this or any other
    // tenant, never wait for it. A request for a key that is already loading makes that load run once
    // more when it ends, so a reload asked for after a save still reads the saved rows. That reload
    // runs with the app definition of the call that asked for it, not of the load already running.
    public static void syncOptionsCache(final String cacheKey) {
        final Cache cache = AppUtil.getCache("org.joget.cache.FORM_OPTIONS_CACHE");
        if (cache == null) {
            return;
        }
        final AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        runSync(cacheKey, new OptionsSync() {
            public FormRowSet load() {
                AppDefinition previous = AppUtil.getCurrentAppDefinition();
                if (previous == appDef) {
                    return loadAndCache(cache, cacheKey);
                }
                AppUtil.setCurrentAppDefinition(appDef);
                try {
                    return loadAndCache(cache, cacheKey);
                } finally {
                    AppUtil.setCurrentAppDefinition(previous);
                }
            }
        });
    }

    private static FormRowSet loadAndCache(Cache cache, String cacheKey) {
        String[] params = cacheKey.split("::", 5);
        String className = params[3];
        String json = params[4];

        PluginManager pluginManager = (PluginManager) AppUtil.getApplicationContext().getBean("pluginManager");
        FormBinder optionBinder = (FormBinder) pluginManager.getPlugin(className);
        if (optionBinder == null) {
            return null;
        }
        setInProgress(cacheKey, true);
        try {
            optionBinder.setProperties(PropertyUtil.getPropertiesValueFromJson(json));
            FormRowSet rowset = ((FormLoadBinder) optionBinder).load(null, null, null);
            if (rowset != null) {
                Long duration = null;
                String durationStr = optionBinder.getPropertyString("cacheInterval");
                if (durationStr != null && !durationStr.isEmpty()) {
                    try {
                        duration = Long.parseLong(durationStr) + BUFFER_SECONDS;
                    } catch(Exception ex) {}
                }
                DynamicCacheElement element = new DynamicCacheElement(rowset, duration);
                cache.put(cacheKey, element);
                if (LogUtil.isDebugEnabled(FormOptionsCacheAspect.class.getName())) {
                    LogUtil.debug(FormOptionsCacheAspect.class.getName(), "syncOptionsCache: " + cacheKey);
                }
            }
            return rowset;
        } finally {
            setInProgress(cacheKey, false);
        }
    }

    // keys whose options are loading now, each with the load asked for while it runs, if any
    private static final Map<String, PendingSync> SYNCS_IN_FLIGHT = new HashMap<String, PendingSync>();

    private static class PendingSync {
        OptionsSync next;
    }

    // keys whose periodic sync is being started now
    private static final Set<String> STARTS_IN_FLIGHT = ConcurrentHashMap.newKeySet();

    interface OptionsSync {
        FormRowSet load() throws Exception;
    }

    // Runs the load on this thread unless one for the same key is already running, in which case
    // that one runs this load (the latest one asked for) when it ends and this call returns at once.
    // The map lock is only held for the bookkeeping, never across a load.
    static void runSync(String cacheKey, OptionsSync sync) {
        PendingSync pending = new PendingSync();
        synchronized (SYNCS_IN_FLIGHT) {
            PendingSync running = SYNCS_IN_FLIGHT.get(cacheKey);
            if (running != null) {
                running.next = sync;
                return;
            }
            SYNCS_IN_FLIGHT.put(cacheKey, pending);
        }
        boolean released = false;
        try {
            while (true) {
                try {
                    sync.load();
                } catch (VirtualMachineError e) {
                    throw e;
                } catch (Throwable e) {
                    // also a LinkageError from a plugin binder, so a load asked for meanwhile still runs
                    logSyncFailure(cacheKey, e);
                }
                // checked and released under one lock, so no request can land in between and be lost
                synchronized (SYNCS_IN_FLIGHT) {
                    if (pending.next == null) {
                        SYNCS_IN_FLIGHT.remove(cacheKey);
                        released = true;
                        return;
                    }
                    sync = pending.next;
                    pending.next = null;
                }
            }
        } finally {
            if (!released) {
                synchronized (SYNCS_IN_FLIGHT) {
                    SYNCS_IN_FLIGHT.remove(cacheKey);
                }
            }
        }
    }

    // The key ends with the binder's properties, which can hold a datasource password, so only its
    // profile, app and binder class are logged unless debug logging is on.
    private static void logSyncFailure(String cacheKey, Throwable e) {
        String name = FormOptionsCacheAspect.class.getName();
        if (LogUtil.isDebugEnabled(name)) {
            LogUtil.error(name, e, "syncOptionsCache: " + cacheKey);
            return;
        }
        String[] params = cacheKey.split("::", 5);
        String where = (params.length >= 4) ? params[1] + "::" + params[2] + "::" + params[3] : "";
        LogUtil.warn(name, "Could not load the cached options of " + where + ": " + e);
    }

    protected static String getCacheKey(FormBinder binder) {
        String json = "";
        try {
            json = new JSONObject(binder.getProperties()).toString();
        } catch (Exception e) {}
        return getCacheKeyPrefix() + binder.getClassName() + "::" + json;
    }

    // single source of truth for the key prefix, shared with the options cache refresh
    protected static String getCacheKeyPrefix() {
        String profile = DynamicDataSourceManager.getCurrentProfile();
        AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        return buildCacheKeyPrefix(profile, (appDef != null) ? appDef.getAppId() : "");
    }

    static String buildCacheKeyPrefix(String profile, String appId) {
        return CACHE_KEY_PREFIX + "::" + profile + "::" + appId + "::";
    }

    protected static boolean isInProgress(String cacheKey) {
        Map<String, Boolean> flags = (Map<String, Boolean>) callInProgress.get();
        return flags != null && flags.containsKey(cacheKey);
    }
    
    protected static void setInProgress(String cacheKey, boolean inProgress) {
        Map<String, Boolean> flags = (Map<String, Boolean>) callInProgress.get();
        if (flags == null) {
            flags = new HashMap<String, Boolean>();
        }
        if (inProgress) {
            flags.put(cacheKey, true);
        } else {
            flags.remove(cacheKey);
        }
        callInProgress.set(flags);
    }
}
