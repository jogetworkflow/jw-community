package org.joget.apps.form.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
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
        if (thisObj instanceof FormLoadOptionsBinder && isCachingEnabled(((FormBinder)thisObj).getPropertyString("cacheInterval"))) {
            // skip without a current app context; we could never safely invalidate it later
            final AppDefinition appDef = AppUtil.getCurrentAppDefinition();
            if (isCacheableApp(appDef) && !isSyncing(thisObj)) {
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
        if (thisObj instanceof FormLoadOptionsBinder && isCachingEnabled(thisObj.getPropertyString("cacheInterval"))
                && isCacheableApp(AppUtil.getCurrentAppDefinition()) && !isSyncing(thisObj)) {
            String cacheKey = getCacheKey(thisObj);
            if (!isInProgress(cacheKey)) {
                return getCachedOptions(cacheKey, thisObj.getPropertyString("cacheIdlePause"), pjp);
            }
        }
        return pjp.proceed();
    }

    // the cache key names the app and its version, so options are only cached within one
    private static boolean isCacheableApp(AppDefinition appDef) {
        return appDef != null && appDef.getAppId() != null && appDef.getVersion() != null;
    }

    // Options are cached only for a cache interval of at least a second. Nothing ever syncs a binder
    // whose interval is 0 or not a number, so it loads as if the interval were empty.
    static boolean isCachingEnabled(String intervalStr) {
        return parseSeconds(intervalStr) > 0;
    }

    private static long parseSeconds(String value) {
        if (value != null && !value.isEmpty()) {
            try {
                // capped, so a time in milliseconds or an entry's lifetime never overflows
                return Math.min(Long.parseLong(value.trim()), Integer.MAX_VALUE / 2);
            } catch (NumberFormatException e) {
                // not a number
            }
        }
        return 0;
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
    // getCachedOptions(..), or has the options loaded, so it never sees stale options.
    // A binder that is loading while the rows are saved may have read them before the save, so its
    // load is run again whether or not its options were cached yet.
    // Keys of the app's other versions are evicted too, as the versions share their tables. They are
    // not reloaded here, where the app definition is the saving version's: their next reader, or
    // their own periodic sync, reloads them in their own version.
    // Every node keeps its own cached options, so on a cluster the save is also added to the app's
    // stamp, on which the other nodes evict what it affects (see applyChangesOfOtherNodes(..)).
    private static void refreshOptionsCaches(String formDefId, String tableName) {
        AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        if (appDef == null) {
            LogUtil.warn(FormOptionsCacheAspect.class.getName(), "options cache refresh skipped for formDefId " + formDefId + ": no current app context on this thread");
            return;
        }
        // whether this node evicted what the save affects; only then may it take the app's new
        // stamp as seen
        boolean evicted = false;
        try {
            Cache cache = AppUtil.getCache("org.joget.cache.FORM_OPTIONS_CACHE");
            if (cache == null) {
                evicted = true;
                return;
            }
            List<String> keys = findAffectedKeys(cache, appDef, formDefId, tableName);
            List<String> toResync = new ArrayList<String>();
            String versionPrefix = getCacheKeyPrefix() + appDef.getVersion() + "::";
            for (String key : keys) {
                if (isInProgress(key)) {
                    // Saved by this key's own load. It is not asked to run again, which would have
                    // it save and run again without end. The options cached before its save go, and
                    // the rows it is loading, which it may have read before saving, are not cached.
                    discardInFlight(key);
                    cache.remove(key);
                    continue;
                }
                // asked for before the removal: a load that ends in between has either been told to
                // run again, or has cached its rows already and loses them to the removal
                boolean reloading = rerunIfInFlight(key);
                cache.remove(key);
                if (!reloading && key.startsWith(versionPrefix) && PENDING_RESYNC.add(key)) {
                    toResync.add(key);
                }
            }
            evicted = true;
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
        } finally {
            // A save by an options load is left out: each node's own load makes it, and telling
            // the others would have them load, save and tell again, without end.
            if (!inOptionsLoad()) {
                tellOtherNodes(formDefId, tableName, evicted);
            }
        }
    }

    // the threads that read and write the stamps: their own few, so a stamp is never queued behind
    // slow options loads, and an options load never waits for a stamp
    static final String STAMP_EXECUTOR = "formOptionsStampExecutor";

    // Has the app's stamp write run after delay millis, by a stamp thread in the caller's profile.
    // Without one to give it to, it is written now and, if that fails, not waited for.
    static void scheduleStampWrite(String appKey, long delay) {
        try {
            // dispatched via FormOptionsCacheTask so it runs in the caller's profile
            ThreadPoolTaskScheduler scheduler = (ThreadPoolTaskScheduler) AppUtil.getApplicationContext().getBean(STAMP_EXECUTOR);
            scheduler.schedule(FormOptionsCacheTask.forStampWrite(appKey), new Date(System.currentTimeMillis() + delay));
        } catch (VirtualMachineError e) {
            // not handed over: the next save asks for the write again
            FormOptionsAppStamp.unschedule(appKey);
            throw e;
        } catch (Throwable e) {
            if (FormOptionsAppStamp.flush(appKey) > 0) {
                FormOptionsAppStamp.unschedule(appKey);
            }
        }
    }

    private static void tellOtherNodes(String formDefId, String tableName, boolean evictedHere) {
        try {
            String appKey = getCacheKeyPrefix();
            long delay = FormOptionsAppStamp.changed(appKey, new FormOptionsAppStamp.Save(formDefId, tableName), evictedHere);
            if (delay > 0) {
                scheduleStampWrite(appKey, delay);
            }
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable e) {
            LogUtil.warn(FormOptionsCacheAspect.class.getName(), "refreshOptionsCaches: could not tell the other nodes about the save of form " + formDefId + ": " + e);
        }
    }

    // apps whose eviction has been handed to the background threads
    static final Set<String> STAMP_HANDOFFS = ConcurrentHashMap.newKeySet();

    // Before a node serves cached options of the current app, it evicts the ones that saves on other
    // nodes since it last looked affect. A failure here never fails the read.
    static void applyChangesOfOtherNodes(final Cache cache, final AppDefinition appDef) {
        applyChangesOfOtherNodes(cache, appDef, true);
    }

    // handOff: whether a reader that may not list the cache's keys (plugin code on its stack, on
    // Cloud) has the eviction run by the sync's own threads, which may. That reader is served the
    // options it finds.
    static void applyChangesOfOtherNodes(final Cache cache, final AppDefinition appDef, boolean handOff) {
        final String appPrefix = getCacheKeyPrefix();
        try {
            // the background threads' own check is not held back by the reader's
            FormOptionsAppStamp.check(appPrefix, new FormOptionsAppStamp.Evictor() {
                public void evictAll(boolean rerunLoading) {
                    evictApp(cache, appPrefix, rerunLoading);
                }

                public void evictSaved(Collection<FormOptionsAppStamp.Save> saves) {
                    evictSavedElsewhere(cache, appDef, saves);
                }

                public void evictUnlessFrom(String latest) {
                    evictUnlessLoadedFrom(cache, appPrefix, latest);
                }
            }, !handOff);
        } catch (SecurityException e) {
            if (!handOff) {
                logCacheFailure("getCachedOptions", appPrefix, e);
            } else if (STAMP_HANDOFFS.add(appPrefix)) {
                try {
                    // dispatched via FormOptionsCacheTask so it runs in this reader's profile
                    ThreadPoolTaskScheduler scheduler = (ThreadPoolTaskScheduler) AppUtil.getApplicationContext().getBean(STAMP_EXECUTOR);
                    scheduler.execute(FormOptionsCacheTask.forStampCheck(appPrefix, appDef));
                } catch (RuntimeException ex) {
                    STAMP_HANDOFFS.remove(appPrefix);
                    logCacheFailure("getCachedOptions", appPrefix, ex);
                }
            }
        } catch (VirtualMachineError e) {
            throw e;
        } catch (Throwable e) {
            logCacheFailure("getCachedOptions", appPrefix, e);
        }
    }

    // Evicts all of the app's cached options, of every version, and when rerunLoading, has a load of
    // them that is running now run again. The idle markers stay: they keep each sync's own schedule.
    static void evictApp(Cache cache, String appPrefix, boolean rerunLoading) {
        Set<String> keys = new LinkedHashSet<String>(keysInFlight());
        for (Iterator i = cache.iterator(); i.hasNext();) {
            Cache.Entry entry = (Cache.Entry) i.next();
            if (entry != null) {
                keys.add(entry.getKey().toString());
            }
        }
        for (String key : keys) {
            if (key.startsWith(appPrefix)) {
                if (rerunLoading) {
                    rerunIfInFlight(key);
                }
                cache.remove(key);
            }
        }
    }

    // Evicts what saves on another node affect, by the rule the saving node evicts by, and has a load
    // of it that is running now run again. The next reader, or the key's own sync, loads it again.
    static void evictSavedElsewhere(Cache cache, AppDefinition appDef, Collection<FormOptionsAppStamp.Save> saves) {
        for (String key : findAffectedKeys(cache, appDef, saves)) {
            rerunIfInFlight(key);
            cache.remove(key);
        }
    }

    // The stamp each load of a key started from, while it runs, and that the options it cached started
    // from; kept only on a node that has not looked at the app's stamp yet (see baseline).
    private static final Map<String, String> LOAD_BASE = new ConcurrentHashMap<String, String>();
    static final Map<String, String> CACHED_BASE = new ConcurrentHashMap<String, String>();

    // A node's first look at the app's stamp: options cached by a load that started from the stamp
    // latest stay, and so does a load running from it; everything else of the app is of unknown age,
    // and goes or runs again.
    static void evictUnlessLoadedFrom(Cache cache, String appPrefix, String latest) {
        Set<String> loading = new LinkedHashSet<String>(keysInFlight());
        Set<String> keys = new LinkedHashSet<String>(loading);
        for (Iterator i = cache.iterator(); i.hasNext();) {
            Cache.Entry entry = (Cache.Entry) i.next();
            if (entry != null) {
                keys.add(entry.getKey().toString());
            }
        }
        for (String key : keys) {
            if (!key.startsWith(appPrefix)) {
                continue;
            }
            if (loading.contains(key) && !latest.equals(LOAD_BASE.get(key))) {
                rerunIfInFlight(key);
            }
            if (!latest.equals(CACHED_BASE.get(key))) {
                cache.remove(key);
            }
        }
        // the node follows the app's stamp from now on
        CACHED_BASE.keySet().removeIf(key -> key.startsWith(appPrefix));
    }

    // only returns keys owned by the current app; two apps can share a formDefId
    private static List<String> findAffectedKeys(Cache cache, final AppDefinition appDef, String formDefId, String tableName) {
        return findAffectedKeys(cache, appDef, java.util.Collections.singleton(new FormOptionsAppStamp.Save(formDefId, tableName)));
    }

    // the keys any of the saves affects, from one pass over the cache
    private static List<String> findAffectedKeys(Cache cache, final AppDefinition appDef, Collection<FormOptionsAppStamp.Save> saves) {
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
        String version = String.valueOf(appDef.getVersion());
        // the keys that are loading now are checked as well: their options may not be cached yet
        Set<String> candidates = new LinkedHashSet<String>(keysInFlight());
        for (Iterator i = cache.iterator(); i.hasNext();) {
            Cache.Entry entry = (Cache.Entry) i.next();
            if (entry != null) {
                candidates.add(entry.getKey().toString());
            }
        }
        List<String> keys = new ArrayList<String>();
        for (String key : candidates) {
            for (FormOptionsAppStamp.Save save : saves) {
                if (isKeyAffectedBySave(key, appPrefix, version, save.formDefId, save.tableName.isEmpty() ? null : save.tableName, resolver)) {
                    keys.add(key);
                    break;
                }
            }
        }
        return keys;
    }

    interface TableNameResolver {
        String getTableName(String formDefId);
    }

    // true when the cached binder key (owned by this app) loads from the saved form, or from another
    // form that maps to the same table. The resolver knows the forms of the saving version only, so
    // a key of another version that loads from any other form counts as affected: its version may
    // map that form to the saved table.
    static boolean isKeyAffectedBySave(String key, String appPrefix, String version, String formDefId, String tableName, TableNameResolver resolver) {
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
            // version::className::json
            String[] parts = key.substring(appPrefix.length()).split("::", 3);
            String boundFormDefId = new JSONObject(parts[2]).optString("formDefId", "");
            if (boundFormDefId.isEmpty()) {
                return false;
            }
            return !parts[0].equals(version) || tableName.equals(resolver.getTableName(boundFormDefId));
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
    
    // how long a reader waits for its options to be loaded into the cache
    static final long MISS_WAIT_MILLIS = 10000;
    // How long a reader waits for that load to be picked up by a thread. The threads are shared by
    // every tenant's loads, so when they are all busy the reader loads its own options instead of
    // waiting out loads that are not its own.
    static final long FILL_START_WAIT_MILLIS = 2000;
    // Once a load was not picked up within that time, the threads are all busy: for this long, or
    // until a load is picked up, readers load their own options without waiting for a thread first,
    // so a page with many cached binders does not wait FILL_START_WAIT_MILLIS for each of them.
    static final long FILLS_BUSY_MILLIS = 5000;
    // until when (elapsedClockMillis) the threads are taken to be busy; null when they are not
    private static volatile Long fillsBusyUntil = null;

    // for tests: the threads are not taken to be busy
    static void resetFillsBusy() {
        fillsBusyUntil = null;
    }

    // Returns the binder's cached options. A reader that finds none does not wait for the next run of
    // the periodic sync, which may be a whole interval away or may never come: it has the options
    // loaded now and waits for that load.
    public static FormRowSet getCachedOptions(final String cacheKey, String idleStr, final ProceedingJoinPoint pjp) throws Throwable {
        Cache cache = null;
        try {
            cache = AppUtil.getCache("org.joget.cache.FORM_OPTIONS_CACHE");
        } catch (RuntimeException e) {
            logCacheFailure("getCachedOptions", cacheKey, e);
        }
        final AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        if (cache != null && appDef != null) {
            applyChangesOfOtherNodes(cache, appDef);
        }
        final Cache optionsCache = cache;
        // The periodic sync is started when a binder is given its properties, and stops when the
        // binder is idle. A binder that is read again without that start would be served cached
        // options that nothing refreshes, so a read starts the sync when this node runs none.
        // Options cached before the sync stopped stay until its first load replaces them: this
        // node cannot tell them from options another node sharing the cache has just loaded.
        Object binder = pjp.getThis();
        if (cache != null && binder instanceof FormBinder && !isSyncScheduled(cacheKey)) {
            try {
                startSyncCache(cacheKey, ((FormBinder) binder).getPropertyString("cacheInterval"), idleStr, appDef);
            } catch (RuntimeException e) {
                logCacheFailure("getCachedOptions", cacheKey, e);
            }
        }
        return readThrough(cache, cacheKey, idleStr, new Runnable() {
            public void run() {
                awaitFill(cacheKey, new FillDispatcher() {
                    public void dispatch(Fill fill) {
                        // The task captures this thread's profile. It runs on the sync's own threads:
                        // cached options are shared by every reader, so they are never loaded on a
                        // reader's thread, where a binder can see that reader's request and user.
                        ThreadPoolTaskScheduler scheduler = (ThreadPoolTaskScheduler) AppUtil.getApplicationContext().getBean("formOptionsCacheExecutor");
                        scheduler.execute(FormOptionsCacheTask.forKeyFill(cacheKey, appDef, fill));
                    }
                }, new FillCheck() {
                    public boolean filled() {
                        return readCachedOptions(optionsCache, cacheKey) != null;
                    }
                }, FILL_START_WAIT_MILLIS, MISS_WAIT_MILLIS);
            }
        }, new OptionsLoad() {
            public FormRowSet load() throws Throwable {
                try {
                    return (FormRowSet) pjp.proceed();
                } catch (Exception e) {
                    // as before caching was reworked: a cached binder that cannot load shows no
                    // options, it does not fail the page
                    LogUtil.error(FormOptionsCacheAspect.class.getName(), e, "getCachedOptions: " + describeKey(cacheKey));
                    return null;
                }
            }
        });
    }

    interface FillDispatcher {
        // starts a background load of the options, which reports to the fill: started() once a
        // thread has picked it up, run() once it has ended
        void dispatch(Fill fill);
    }

    interface FillCheck {
        // whether the options are in the cache by now
        boolean filled();
    }

    // how often a waiting reader looks in the cache for options another node has loaded
    static final long FILL_RECHECK_MILLIS = 500;

    // A load readers have asked for. run() ends it, whatever its outcome.
    static final class Fill implements Runnable {
        private final String cacheKey;
        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch done = new CountDownLatch(1);
        // set once a reader has waited its full limit for this load: readers that come after do not
        // wait for it, until it ends
        private volatile boolean overdue = false;

        Fill(String cacheKey) {
            this.cacheKey = cacheKey;
        }

        void started() {
            fillsBusyUntil = null;
            started.countDown();
        }

        public void run() {
            synchronized (FILLS) {
                if (FILLS.get(cacheKey) == this) {
                    FILLS.remove(cacheKey);
                }
            }
            started.countDown();
            done.countDown();
        }
    }

    // keys a reader has asked to be loaded, until that load ends
    private static final Map<String, Fill> FILLS = new HashMap<String, Fill>();

    // Has the key's options loaded in the background, unless a reader already asked for that, and
    // waits for the load to end. The wait is bounded: a load that is slow, hangs or cannot start
    // costs the reader no more than waitMillis, and one that no thread picks up no more than
    // startWaitMillis, before the reader falls back to its own load. The wait also ends once the
    // check finds the options cached, which another node sharing the cache may have done first.
    // Once one reader has waited its full limit for a load, the readers after it do not wait for that
    // load at all until it ends, so a load that hangs costs one wait, not one per read.
    static void awaitFill(String cacheKey, FillDispatcher dispatcher, long startWaitMillis, long waitMillis) {
        awaitFill(cacheKey, dispatcher, null, startWaitMillis, waitMillis);
    }

    static void awaitFill(final String cacheKey, FillDispatcher dispatcher, FillCheck check, long startWaitMillis, long waitMillis) {
        long asked = elapsedClockMillis();
        long deadline = asked + waitMillis;
        Long busyUntil = fillsBusyUntil;
        boolean busy = busyUntil != null && asked - busyUntil < 0;
        long startBy = asked + (busy ? 0 : Math.min(startWaitMillis, waitMillis));
        final Fill fill;
        boolean first = false;
        synchronized (FILLS) {
            Fill existing = FILLS.get(cacheKey);
            if (existing == null) {
                existing = new Fill(cacheKey);
                FILLS.put(cacheKey, existing);
                first = true;
            }
            fill = existing;
        }
        if (!first && fill.overdue) {
            // a load that has outlasted a reader's whole wait, and may hang: this reader loads its own
            return;
        }
        if (first) {
            try {
                dispatcher.dispatch(fill);
            } catch (Throwable e) {
                // also an Error, so the key is never left waiting for a load that did not start
                fill.run();
                if (e instanceof VirtualMachineError) {
                    throw (VirtualMachineError) e;
                }
                logCacheFailure("getCachedOptions", cacheKey, e);
                return;
            }
        }
        try {
            while (true) {
                boolean started = fill.started.getCount() == 0;
                long until = started ? deadline : startBy;
                long now = elapsedClockMillis();
                long left = until - now;
                if (left <= 0) {
                    if (!started && !busy) {
                        fillsBusyUntil = now + FILLS_BUSY_MILLIS;
                    } else if (started) {
                        fill.overdue = true;
                    }
                    return;
                }
                if (fill.done.await(Math.min(left, FILL_RECHECK_MILLIS), TimeUnit.MILLISECONDS)) {
                    return;
                }
                if (check != null && check.filled()) {
                    return;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // A clock that only moves forward, for the reader's wait limits: a change of the system time
    // must not stretch them.
    private static long elapsedClockMillis() {
        return System.nanoTime() / 1000000L;
    }

    interface OptionsLoad {
        FormRowSet load() throws Throwable;
    }

    // sync: fills the cache for the key. direct: the caller's own load.
    // Only the sync's rows are cached. They are loaded in the background without a form element,
    // record, form data, request or user, as every cached entry is, while the caller's own load can
    // depend on those, so its rows are returned to that caller alone when the sync left nothing in
    // the cache. A failure of the caller's own load is thrown from here, and getCachedOptions(..)
    // decides what the page is shown; a failure of the cache is logged and never fails the page.
    static FormRowSet readThrough(Cache cache, String cacheKey, String idleStr, Runnable sync, OptionsLoad direct) throws Throwable {
        if (cache == null) {
            return direct.load();
        }
        boolean debug = LogUtil.isDebugEnabled(FormOptionsCacheAspect.class.getName());
        FormRowSet rowset = readCachedOptions(cache, cacheKey);
        if (rowset == null) {
            if (debug) {
                LogUtil.debug(FormOptionsCacheAspect.class.getName(), "cache " + cacheKey + " is not ready, loading the options");
            }
            sync.run();
            rowset = readCachedOptions(cache, cacheKey);
        }
        if (rowset == null) {
            if (debug) {
                LogUtil.debug(FormOptionsCacheAspect.class.getName(), "cache " + cacheKey + " could not be filled");
            }
            return direct.load();
        }
        try {
            updateLastActive(cache, cacheKey, idleStr);
        } catch (RuntimeException e) {
            logCacheFailure("getCachedOptions", cacheKey, e);
        }
        if (debug) {
            LogUtil.debug(FormOptionsCacheAspect.class.getName(), "getCachedOptions: " + cacheKey);
        }
        return rowset;
    }

    private static FormRowSet readCachedOptions(Cache cache, String cacheKey) {
        try {
            DynamicCacheElement cacheElement = (DynamicCacheElement) cache.get(cacheKey);
            if (cacheElement != null) {
                return (FormRowSet) cacheElement.getValue();
            }
        } catch (RuntimeException e) {
            logCacheFailure("getCachedOptions", cacheKey, e);
        }
        return null;
    }

    // cached a little longer than the interval, so the next sync replaces the entry before it expires
    static void putCachedOptions(Cache cache, String cacheKey, FormRowSet rowset, String intervalStr) {
        long interval = parseSeconds(intervalStr);
        Long duration = (interval > 0) ? Long.valueOf(interval + BUFFER_SECONDS) : null;
        cache.put(cacheKey, new DynamicCacheElement(rowset, duration));
    }

    // the key can hold a datasource password, so it is only logged at debug level
    private static void logCacheFailure(String where, String cacheKey, Throwable e) {
        String name = FormOptionsCacheAspect.class.getName();
        if (LogUtil.isDebugEnabled(name)) {
            LogUtil.error(name, e, where + ": " + cacheKey);
        } else {
            LogUtil.warn(name, where + ": the form options cache failed for " + describeKey(cacheKey) + ": " + e);
        }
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
        // read the way the cached entry's own lifetime is, so an entry never outlives its sync
        final long duration = parseSeconds(durationStr);
        if (duration <= 0) {
            return;
        }
        // marked before the start is recorded, so a task that checks for idleness after the start sees it
        updateLastActive(cacheKey, idleStr);

        // looked up before scheduling, which holds the sync registry's lock
        final ThreadPoolTaskScheduler scheduler = (ThreadPoolTaskScheduler) AppUtil.getApplicationContext().getBean("formOptionsCacheExecutor");
        boolean scheduled = scheduleUnlessRunning(cacheKey, new SyncScheduler() {
            public ScheduledFuture schedule() {
                // Task captures the ambient profile itself at construction (we are on the correct
                // profile's thread here); never pass a caller-chosen profile in.
                FormOptionsCacheTask task = new FormOptionsCacheTask(cacheKey, appDef);
                ScheduledFuture scheduledFuture = scheduler.scheduleAtFixedRate(task, duration * 1000L);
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
    // Written under its own lock; a read may look a key up without it.
    private static final Map<String, ScheduledFuture> SCHEDULED_SYNCS = new ConcurrentHashMap<>();
    private static final Map<String, Long> LAST_START = new HashMap<>();
    private static long startCount = 0;

    // Not under the registry's lock: every cached read asks, and must not wait for another
    // binder's sync being scheduled or cancelled.
    static boolean isSyncScheduled(String cacheKey) {
        ScheduledFuture running = SCHEDULED_SYNCS.get(cacheKey);
        return running != null && !running.isDone();
    }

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
        updateLastActive(AppUtil.getCache("org.joget.cache.FORM_OPTIONS_CACHE"), cacheKey, idleStr);
    }

    static void updateLastActive(Cache cache, String cacheKey, String idleStr) {
        if (cache != null) {
            long duration = parseSeconds(idleStr);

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
        OptionsSync sync = optionsSync(cacheKey);
        if (sync != null) {
            runSync(cacheKey, sync);
        }
    }

    // The periodic sync's load. Unlike a reload after a save, it adds nothing to a load of the same
    // options that is running, so it is skipped then.
    static void syncOptionsCacheUnlessLoading(String cacheKey) {
        OptionsSync sync = optionsSync(cacheKey);
        if (sync != null) {
            runSyncUnlessRunning(cacheKey, sync);
        }
    }

    // The load a reader asked for; whenDone runs once the options have been loaded or the load has
    // failed. When the same options are loading already, whenDone is handed to that load, so this
    // call never holds its thread waiting for another one.
    static void fillOptionsCache(String cacheKey, Runnable whenDone) {
        boolean handedOver = false;
        try {
            Cache cache = AppUtil.getCache("org.joget.cache.FORM_OPTIONS_CACHE");
            // a sync that ran since the reader asked may have cached them already
            if (cache != null && readCachedOptions(cache, cacheKey) == null) {
                OptionsSync sync = optionsSync(cacheKey);
                if (sync != null) {
                    handedOver = runSyncOrNotify(cacheKey, sync, whenDone);
                }
            }
        } finally {
            if (!handedOver) {
                whenDone.run();
            }
        }
    }

    // a load of the key's options under the calling thread's current app definition
    private static OptionsSync optionsSync(final String cacheKey) {
        final Cache cache = AppUtil.getCache("org.joget.cache.FORM_OPTIONS_CACHE");
        if (cache == null) {
            return null;
        }
        final AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        // Refused here, and not only when it runs: a load queued behind one that is running is run
        // by that load's thread under this caller's app definition, so it is only taken from a
        // caller that is in the key's own profile, app and version.
        if (!isKeyOfCurrentApp(cacheKey.split("::", 6))) {
            return null;
        }
        return new OptionsSync() {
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
        };
    }

    private static FormRowSet loadAndCache(Cache cache, String cacheKey) {
        String[] params = cacheKey.split("::", 6);
        if (params.length < 6) {
            return null;
        }
        // A binder reads the current profile's data and can resolve its form against the current app,
        // so options loaded under another profile, app or version, or under no app, are not this
        // key's options and must not be cached under it.
        if (!isKeyOfCurrentApp(params)) {
            if (LogUtil.isDebugEnabled(FormOptionsCacheAspect.class.getName())) {
                LogUtil.debug(FormOptionsCacheAspect.class.getName(), "syncOptionsCache skipped, not in the app of " + cacheKey);
            }
            return null;
        }
        String className = params[4];
        String json = params[5];

        // a save another node tells of from now on is newer than this load
        String base = FormOptionsAppStamp.baseline(buildCacheKeyPrefix(params[1], params[2]));
        if (base != null) {
            LOAD_BASE.put(cacheKey, base);
        } else {
            LOAD_BASE.remove(cacheKey);
        }

        PluginManager pluginManager = (PluginManager) AppUtil.getApplicationContext().getBean("pluginManager");
        FormBinder optionBinder = (FormBinder) pluginManager.getPlugin(className);
        if (optionBinder == null) {
            return null;
        }
        // The binder itself is marked, not only its key: the key the advice builds from the
        // properties set below is not guaranteed to equal this one, and a load that took the cached
        // path here would cache nothing.
        Object previous = SYNCING_BINDER.get();
        SYNCING_BINDER.set(optionBinder);
        setInProgress(cacheKey, true);
        try {
            optionBinder.setProperties(PropertyUtil.getPropertiesValueFromJson(json));
            FormRowSet rowset = ((FormLoadBinder) optionBinder).load(null, null, null);
            if (rowset != null) {
                boolean cached = publishOptions(cache, cacheKey, rowset, optionBinder.getPropertyString("cacheInterval"));
                if (cached) {
                    if (base != null) {
                        CACHED_BASE.put(cacheKey, base);
                    } else {
                        CACHED_BASE.remove(cacheKey);
                    }
                }
                if (cached && LogUtil.isDebugEnabled(FormOptionsCacheAspect.class.getName())) {
                    LogUtil.debug(FormOptionsCacheAspect.class.getName(), "syncOptionsCache: " + cacheKey);
                }
            }
            return rowset;
        } finally {
            LOAD_BASE.remove(cacheKey);
            setInProgress(cacheKey, false);
            if (previous != null) {
                SYNCING_BINDER.set(previous);
            } else {
                SYNCING_BINDER.remove();
            }
        }
    }

    // the binder this thread is loading for the cache, whose own load must not read the cache
    private static final ThreadLocal<Object> SYNCING_BINDER = new ThreadLocal<Object>();

    private static boolean isSyncing(Object binder) {
        return SYNCING_BINDER.get() == binder;
    }

    private static boolean isKeyOfCurrentApp(String[] params) {
        AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        return isKeyOfApp(params, DynamicDataSourceManager.getCurrentProfile(), (appDef != null) ? appDef.getAppId() : null, (appDef != null) ? appDef.getVersion() : null);
    }

    // params: the parts of a cache key, as split by "::"
    static boolean isKeyOfApp(String[] params, String profile, String appId, Long version) {
        return profile != null && appId != null && version != null && params.length >= 4
                && profile.equals(params[1]) && appId.equals(params[2]) && version.toString().equals(params[3]);
    }

    // keys whose options are loading now, each with the load asked for while it runs, if any
    private static final Map<String, PendingSync> SYNCS_IN_FLIGHT = new HashMap<String, PendingSync>();

    private static class PendingSync {
        OptionsSync current;
        OptionsSync next;
        // the load that is running saved rows it may have read before: its rows are not cached
        boolean discard;
        // run when the load that is running has ended
        final List<Runnable> waiters = new ArrayList<Runnable>();
        // held while a load caches its rows
        final Object publishLock = new Object();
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
        runOwned(cacheKey, pending, sync);
    }

    // Runs the load on this thread unless one for the same key is already running, which is not
    // asked to run again. Returns whether this call ran the load.
    static boolean runSyncUnlessRunning(String cacheKey, OptionsSync sync) {
        PendingSync pending = new PendingSync();
        synchronized (SYNCS_IN_FLIGHT) {
            if (SYNCS_IN_FLIGHT.containsKey(cacheKey)) {
                return false;
            }
            SYNCS_IN_FLIGHT.put(cacheKey, pending);
        }
        runOwned(cacheKey, pending, sync);
        return true;
    }

    // Runs the load on this thread, or leaves it to one that is already running for the same key and
    // returns at once. whenDone is run once the load that is running, or the first one run here,
    // has ended: loads asked for meanwhile, which this thread runs next, do not hold it back.
    // Returns whether whenDone was taken over, which it is whenever it is given.
    static boolean runSyncOrNotify(String cacheKey, OptionsSync sync, Runnable whenDone) {
        PendingSync pending = new PendingSync();
        synchronized (SYNCS_IN_FLIGHT) {
            PendingSync running = SYNCS_IN_FLIGHT.get(cacheKey);
            if (running != null) {
                if (whenDone != null) {
                    running.waiters.add(whenDone);
                }
                return true;
            }
            if (whenDone != null) {
                pending.waiters.add(whenDone);
            }
            SYNCS_IN_FLIGHT.put(cacheKey, pending);
        }
        runOwned(cacheKey, pending, sync);
        return whenDone != null;
    }

    // Makes a load that is running for the key run once more when it ends, as the same load. On
    // return, the running load has either cached its rows already or will not cache them, so the
    // caller can evict the key without those rows coming back.
    static boolean rerunIfInFlight(String cacheKey) {
        PendingSync running;
        synchronized (SYNCS_IN_FLIGHT) {
            running = SYNCS_IN_FLIGHT.get(cacheKey);
            if (running == null) {
                return false;
            }
            if (running.next == null) {
                running.next = running.current;
            }
        }
        synchronized (running.publishLock) {
            // waits for rows that are being cached right now
        }
        return true;
    }

    // Keeps the load that is running for the key from caching its rows, without running it again.
    static void discardInFlight(String cacheKey) {
        synchronized (SYNCS_IN_FLIGHT) {
            PendingSync running = SYNCS_IN_FLIGHT.get(cacheKey);
            if (running != null) {
                running.discard = true;
            }
        }
    }

    // Caches the rows a load of the key has read, unless the load was asked to run again meanwhile,
    // or saved the rows itself: the rows may predate that save, and the next run caches its own.
    static boolean publishOptions(Cache cache, String cacheKey, FormRowSet rowset, String intervalStr) {
        PendingSync flight;
        synchronized (SYNCS_IN_FLIGHT) {
            flight = SYNCS_IN_FLIGHT.get(cacheKey);
        }
        if (flight == null) {
            putCachedOptions(cache, cacheKey, rowset, intervalStr);
            return true;
        }
        synchronized (flight.publishLock) {
            boolean superseded;
            synchronized (SYNCS_IN_FLIGHT) {
                superseded = flight.next != null || flight.discard;
            }
            if (!superseded) {
                putCachedOptions(cache, cacheKey, rowset, intervalStr);
            }
            return !superseded;
        }
    }

    static List<String> keysInFlight() {
        synchronized (SYNCS_IN_FLIGHT) {
            return new ArrayList<String>(SYNCS_IN_FLIGHT.keySet());
        }
    }

    // pending: this thread's entry for the key in SYNCS_IN_FLIGHT
    private static void runOwned(String cacheKey, PendingSync pending, OptionsSync sync) {
        boolean released = false;
        try {
            while (true) {
                synchronized (SYNCS_IN_FLIGHT) {
                    pending.current = sync;
                    pending.discard = false;
                }
                try {
                    sync.load();
                } catch (VirtualMachineError e) {
                    throw e;
                } catch (Throwable e) {
                    // also a LinkageError from a plugin binder, so a load asked for meanwhile still runs
                    logSyncFailure(cacheKey, e);
                }
                // checked and released under one lock, so no request can land in between and be lost
                List<Runnable> waiters = null;
                synchronized (SYNCS_IN_FLIGHT) {
                    if (pending.next == null) {
                        waiters = new ArrayList<Runnable>(pending.waiters);
                        pending.waiters.clear();
                        SYNCS_IN_FLIGHT.remove(cacheKey);
                        released = true;
                    } else {
                        sync = pending.next;
                        pending.next = null;
                    }
                }
                // A load asked to run again cached nothing, so its readers wait for the next run: told
                // now, each would load the options itself. Their own wait limit still bounds them.
                if (released) {
                    notifyWaiters(cacheKey, waiters);
                    return;
                }
            }
        } finally {
            if (!released) {
                List<Runnable> waiters;
                synchronized (SYNCS_IN_FLIGHT) {
                    SYNCS_IN_FLIGHT.remove(cacheKey);
                    // no waiter is added once the key has left the map
                    waiters = new ArrayList<Runnable>(pending.waiters);
                    pending.waiters.clear();
                }
                notifyWaiters(cacheKey, waiters);
            }
        }
    }

    private static void notifyWaiters(String cacheKey, List<Runnable> waiters) {
        for (Runnable waiter : waiters) {
            try {
                waiter.run();
            } catch (VirtualMachineError e) {
                throw e;
            } catch (Throwable e) {
                logSyncFailure(cacheKey, e);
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
        LogUtil.warn(name, "Could not load the cached options of " + describeKey(cacheKey) + ": " + e);
    }

    // profile, app, version and binder class of a key, without its properties
    static String describeKey(String cacheKey) {
        String[] params = cacheKey.split("::", 6);
        return (params.length >= 5) ? params[1] + "::" + params[2] + "::" + params[3] + "::" + params[4] : "";
    }

    // FORMOPTIONS::profile::appId::appVersion::binderClass::properties. The app and its version are
    // part of the key because a binder can resolve its form against the current app: the same
    // properties can read different tables in two apps, or in two versions of one app.
    protected static String getCacheKey(FormBinder binder) {
        AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        String version = (appDef != null && appDef.getVersion() != null) ? appDef.getVersion().toString() : "";
        return getCacheKeyPrefix() + version + "::" + binder.getClassName() + "::" + canonicalJson(binder.getProperties());
    }

    // The properties with their names in sorted order at every level. A binder's properties sit in
    // hash maps that are filled as the properties are read, so their own order differs from one use
    // of the same binder to the next and would give one binder several keys.
    static String canonicalJson(Map properties) {
        try {
            return ((JSONObject) canonical(properties)).toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static Object canonical(Object value) {
        if (value instanceof Map) {
            Map<String, Object> sorted = new TreeMap<String, Object>();
            for (Object o : ((Map) value).entrySet()) {
                Map.Entry entry = (Map.Entry) o;
                if (entry.getKey() != null && entry.getValue() != null) {
                    sorted.put(entry.getKey().toString(), canonical(entry.getValue()));
                }
            }
            // filled in sorted order, which fixes the order the JSON is written in
            JSONObject json = new JSONObject();
            for (Map.Entry<String, Object> entry : sorted.entrySet()) {
                json.put(entry.getKey(), entry.getValue());
            }
            return json;
        } else if (value instanceof Collection) {
            JSONArray array = new JSONArray();
            for (Object item : (Collection) value) {
                array.put(canonical(item));
            }
            return array;
        } else if (value instanceof Object[]) {
            JSONArray array = new JSONArray();
            for (Object item : (Object[]) value) {
                array.put(canonical(item));
            }
            return array;
        }
        return value;
    }

    // the app's part of the key, shared with the options cache refresh; the app version follows it
    protected static String getCacheKeyPrefix() {
        String profile = DynamicDataSourceManager.getCurrentProfile();
        AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        return buildCacheKeyPrefix(profile, (appDef != null) ? appDef.getAppId() : "");
    }

    static String buildCacheKeyPrefix(String profile, String appId) {
        return CACHE_KEY_PREFIX + "::" + profile + "::" + appId + "::";
    }

    // whether this thread is running an options load
    static boolean inOptionsLoad() {
        Map<String, Boolean> flags = (Map<String, Boolean>) callInProgress.get();
        return flags != null && !flags.isEmpty();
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
