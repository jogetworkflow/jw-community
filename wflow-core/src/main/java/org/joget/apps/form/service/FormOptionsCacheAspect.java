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

    public static synchronized void startSyncCache(String cacheKey, String durationStr, String idleStr, AppDefinition appDef) {
        if (syncPaused(cacheKey)) {
            Integer duration = 0;
            if (durationStr != null && !durationStr.isEmpty()) {
                try {
                    duration = Integer.parseInt(durationStr); 
                } catch(Exception ex) {}
            }

            if (duration > 0) {
                if (LogUtil.isDebugEnabled(FormOptionsCacheAspect.class.getName())) {    
                    LogUtil.debug(FormOptionsCacheAspect.class.getName(), "start sync cache for " + cacheKey + " with duration " + duration + "s");
                }
                updateLastActive(cacheKey, idleStr);
                
                ThreadPoolTaskScheduler scheduler = (ThreadPoolTaskScheduler) AppUtil.getApplicationContext().getBean("formOptionsCacheExecutor");
                // Task captures the ambient profile itself at construction (we are on the correct
                // profile's thread here); never pass a caller-chosen profile in.
                FormOptionsCacheTask task = new FormOptionsCacheTask(cacheKey, appDef);
                ScheduledFuture scheduledFuture = scheduler.scheduleAtFixedRate(task, duration * 1000);
                task.setScheduledFuture(scheduledFuture);
            }   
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
    
    public static synchronized boolean syncPaused(String cacheKey) {
        Cache cache = AppUtil.getCache("org.joget.cache.FORM_OPTIONS_CACHE");
        if (cache != null) {
            DynamicCacheElement cacheElement = (DynamicCacheElement)cache.get(LAST_ACTIVE_CACHE_KEY_PREFIX + cacheKey);
            if (cacheElement != null) {
                Date date = (Date) cacheElement.getValue();
                if (date != null) {
                    return false;
                }
            }
        }
        return true;
    }
    
    public static synchronized void syncOptionsCache(String cacheKey) {
        Cache cache = AppUtil.getCache("org.joget.cache.FORM_OPTIONS_CACHE");
        if (cache != null) {
            String[] params = cacheKey.split("::", 5);
            String className = params[3];
            String json = params[4];

            PluginManager pluginManager = (PluginManager) AppUtil.getApplicationContext().getBean("pluginManager");
            FormBinder optionBinder = (FormBinder) pluginManager.getPlugin(className);

            if (optionBinder != null) {
                setInProgress(cacheKey, true);
                optionBinder.setProperties(PropertyUtil.getPropertiesValueFromJson(json));
                try {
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
                } catch (Exception e) {
                    if (LogUtil.isDebugEnabled(FormOptionsCacheAspect.class.getName())) {    
                        LogUtil.error(FormOptionsCacheAspect.class.getName(), e, "syncOptionsCache: " + cacheKey);
                    }
                } finally {
                    setInProgress(cacheKey, false);
                }
            }
        }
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
