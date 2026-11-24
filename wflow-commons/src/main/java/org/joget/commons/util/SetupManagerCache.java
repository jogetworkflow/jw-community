package org.joget.commons.util;

import org.joget.commons.spring.model.Setting;
import org.springframework.context.ApplicationContext;

import javax.cache.Cache;
import javax.cache.CacheManager;
import java.util.Collection;
import java.util.Set;
import java.util.concurrent.*;

public class SetupManagerCache {
    public static final String SYSTEM_PROPERTY_SETUP_STALE_CACHE = "wflow.setupStaleCache";

    protected static final String TABLE_LAST_UPDATED_KEY = "setup_lastUpdated";
    private static final int DEBOUNCE_MS = 20000; // 20 seconds
    private static final int MAX_DEBOUNCE_JITTER_MS = 5000; // 5 seconds
    private static final ConcurrentMap<String, Long> CACHE_LAST_UPDATED = new ConcurrentHashMap<>();
    private static final ConcurrentMap<String, Long> CACHE_LAST_CHECKED = new ConcurrentHashMap<>();
    private static final ConcurrentMap<String, CompletableFuture<Void>> PROFILE_IS_REFRESHING = new ConcurrentHashMap<>();
    private static final ThreadLocal<Boolean> THREAD_IS_REFRESHING = ThreadLocal.withInitial(() -> false);
    // #2475: profiles whose setting-change check was due while the application context was still
    // starting. The settings themselves are reloaded at once; only the check (which re-applies changed
    // intervals) waits. It is replayed by the profile's next debounced refresh, i.e. the next read of
    // that profile's settings after startup (a request of the tenant, or its governance check when
    // enabled), even when the table has not changed since. It is not replayed from the startup thread:
    // that would mean switching that thread into each pending profile.
    private static final Set<String> PENDING_SETTING_CHECK = ConcurrentHashMap.newKeySet();

    /**
     * Cache mapping: {@code Profile string -> ConcurrentMap<String, Setting>}.
     */
    private Cache<String, ConcurrentMap<String, Setting>> cache;
    private Cache<String, ConcurrentMap<String, Setting>> staleCache;
    private SetupDao setupDao;
    private SetupManagerHelper setupManagerHelper;
    private static CacheManager cacheManager;

    /**
     * Method used by system to clear cache of a property of the current profile
     */
    protected void clearCache() {
        String profile = DynamicDataSourceManager.getCurrentProfile();
        assertProfileNotNull(profile);
        if (cache != null) {
            cache.remove(profile);
        }
        if (staleCache != null) {
            staleCache.remove(profile);
        }
    }

    /**
     * Method used by system to update cache by property
     *
     * @param setting the Setting to update
     * @throws NullPointerException if Setting's property value is null
     */
    protected void updateCache(Setting setting) {
        String profile = DynamicDataSourceManager.getCurrentProfile();
        updateCacheInternal(profile, setting);
        updateTableModifiedTimestamp(profile);
    }

    /**
     * Updates the current profile's in-memory setup cache without touching the database timestamp row.
     * <p>
     * Use this for internal settings that are already persisted by another transaction and should not
     * trigger the normal setting-change side effects of {@link #updateCache(Setting)}.
     *
     * @param setting the setting to cache
     */
    protected void cacheSetting(Setting setting) {
        String profile = DynamicDataSourceManager.getCurrentProfile();
        updateCacheInternal(profile, setting);
    }

    /**
     * Method used by system to refresh entire cache for the current profile.
     *
     * <p>The cache refreshes in a separate {@link PluginThread}, and therefore the completion time is undetermined.
     * If there is a synchronous requirement, please use the return value.</p>
     *
     * <p><b>Note: This operation is potentially expensive, as it has to retrieve all rows from {@link SetupDao}.</b></p>
     *
     * @return {@link CompletableFuture} for the refresh operation
     */
    protected CompletableFuture<Void> refreshCache() {
        String profile = DynamicDataSourceManager.getCurrentProfile();
        return refreshCacheInternal(profile, false);
    }

    /**
     * Refresh the cache for the current profile, with optional debounce.
     *
     * @param profile  the profile key
     * @param debounce whether to respect debounce rules
     * @return {@link CompletableFuture} for the refresh operation
     */
    private CompletableFuture<Void> refreshCacheInternal(String profile, boolean debounce) {
        if (cache == null) {
            return CompletableFuture.failedFuture(new NullPointerException("No cache available"));
        }

        if (profile == null) {
            return CompletableFuture.failedFuture(new NullPointerException("Cannot obtain current profile"));
        }

        // Debounce check
        if (debounce) {
            long now = System.currentTimeMillis();
            long randomDelay = ThreadLocalRandom.current().nextLong(0, MAX_DEBOUNCE_JITTER_MS);
            long lastCheck = CACHE_LAST_CHECKED.getOrDefault(profile, 0L);
            boolean shouldCheck = now > lastCheck + DEBOUNCE_MS + randomDelay;
            if (!shouldCheck) {
                return CompletableFuture.completedFuture(null);
            }
            CACHE_LAST_CHECKED.put(profile, now);
        }

        // Single flight caching of CompletableFuture to execute refreshCacheFromDataSource
        // The refresh will only run once if multiple threads access the same key while the refresh is running.
        // However, if the same thread reenters, throw an exception to be handled by caller
        if (THREAD_IS_REFRESHING.get()) {
            return CompletableFuture.failedFuture(new IllegalThreadStateException("Current thread is refreshing"));
        }

        CompletableFuture<Void> future = new CompletableFuture<>();
        CompletableFuture<Void> result = PROFILE_IS_REFRESHING.putIfAbsent(profile, future);
        if (result != null) {
            return result; // another thread is already refreshing
        }

        boolean inCache = cache.containsKey(profile);
        Runnable refresh = () -> {
            Exception failure = null;
            try {
                // mark this thread as refreshing to prevent self-deadlock
                THREAD_IS_REFRESHING.set(true);
                long cacheLastUpdated = CACHE_LAST_UPDATED.getOrDefault(profile, 0L);
                long tableLastUpdated = getTableModifiedTimestamp();
                if (!debounce || tableLastUpdated > cacheLastUpdated || PENDING_SETTING_CHECK.contains(profile)) {
                    // on server startup it is not yet cached, so we do not check setting changes
                    refreshCacheFromDataSource(profile, inCache);
                }
            } catch (Exception e) {
                failure = e;
            } finally {
                PROFILE_IS_REFRESHING.remove(profile, future);
                THREAD_IS_REFRESHING.remove();
            }
            // Complete only after the single-flight entry is removed. A waiter that wakes up and
            // evicts the profile must start a new refresh, not get this finished future back.
            if (failure == null) {
                future.complete(null);
            } else {
                future.completeExceptionally(failure);
            }
        };

        // if NOT in cache, refresh synchronously, else asynchronously
        if (!inCache) {
            refresh.run();
        } else {
            CompletableFuture.runAsync(
                    refresh,
                    command -> new PluginThread(command).start()
            );
        }
        return future;
    }

    /**
     * Refresh cache from the datasource
     *
     * @param profile             the profile key
     * @param checkSettingChanges whether to check for setting changes
     * @return the settings that were loaded and cached
     */
    private ConcurrentMap<String, Setting> refreshCacheFromDataSource(String profile, boolean checkSettingChanges) {
        assertProfileNotNull(profile);
        LogUtil.debug(getClass().getName(), "Refreshing setup cache for " + profile);

        Collection<Setting> settings = getSetupDao().find("", null, null, null, null, null);

        // put all rows in a ConcurrentMap to cache
        ConcurrentMap<String, Setting> settingMap = new ConcurrentHashMap<>();
        for (Setting setting : settings) {
            String settingProperty = setting.getProperty();
            settingMap.put(settingProperty, setting);
        }
        cache.put(profile, settingMap);
        if (staleCache != null) {
            staleCache.put(profile, settingMap);
        }
        // update the cached timestamp to now
        long now = System.currentTimeMillis();
        CACHE_LAST_UPDATED.put(profile, now);
        // since we updated cache, reset last checked timer so it will not check again soon
        CACHE_LAST_CHECKED.put(profile, now);

        if (checkSettingChanges) {
            // The helper asks the application context for beans. This runs on a background thread,
            // which must not do that while the context is still starting (#2475): defer the check.
            ApplicationContext context = SecurityUtil.getApplicationContext();
            if (context == null || ApplicationContextState.isRefreshed(context, "Setting change check")) {
                PENDING_SETTING_CHECK.remove(profile);
                getSetupManagerHelper().checkSettingChanges(settingMap);
            } else {
                PENDING_SETTING_CHECK.add(profile);
                if (LogUtil.isDebugEnabled(getClass().getName())) {
                    LogUtil.debug(getClass().getName(), "Application context not ready, setting change check deferred for " + profile);
                }
            }
        }
        return settingMap;
    }

    /**
     * Get value from cache or obtain from database
     *
     * @param property the value of the setting
     * @return a Setting object
     * @throws NullPointerException if property is null
     */
    protected Setting get(String property) {
        if (property == null) {
            throw new NullPointerException("Property must not be null");
        }
        String profile = DynamicDataSourceManager.getCurrentProfile();
        // get settingMap from cache, load from stale and refresh if not exist
        ConcurrentMap<String, Setting> settingMap = cache.get(profile);
        if (settingMap == null) {
            CompletableFuture<Void> refreshed = refreshCache();
            if (staleCache != null) {
                settingMap = staleCache.get(profile);
            }
            // wait synchronously and get refreshed value from cache
            if (settingMap == null) {
                try {
                    refreshed.get(5, TimeUnit.SECONDS);
                } catch (Exception e) {
                    // if current thread is refreshing or timeout, we get it directly from database
                    if (e instanceof TimeoutException || e.getCause() instanceof IllegalThreadStateException) {
                        if (LogUtil.isDebugEnabled(getClass().getName()) || LogUtil.isDebugEnabled(SetupManager.class.getName())) {
                            LogUtil.error(getClass().getName(), e, Thread.currentThread().getName() + " -- error getting property " + property + " for profile " + profile);
                        }
                        Collection<Setting> result = getSetupDao().find("WHERE property = ?",
                                new String[]{property},
                                null, null, null, null);
                        return (result.isEmpty()) ? null : result.iterator().next();
                    } else {
                        throw new RuntimeException(e);
                    }
                }
                settingMap = cache.get(profile);
                if (settingMap == null) {
                    // evicted again since the refresh: load it directly
                    settingMap = refreshCacheFromDataSource(profile, false);
                }
            }
        } else {
            refreshCacheInternal(profile, true);
        }
        Setting s = settingMap.get(property);
        return s == null ? null : s.copy();
    }

    private void updateTableModifiedTimestamp(String profile) {
        assertProfileNotNull(profile);

        Collection<Setting> settings = getSetupDao().find("WHERE property = ?", new String[]{TABLE_LAST_UPDATED_KEY}, null, null, null, null);
        Setting lastUpdated;
        if (settings.isEmpty()) {
            lastUpdated = new Setting();
            lastUpdated.setProperty(TABLE_LAST_UPDATED_KEY);
        } else {
            lastUpdated = settings.iterator().next();
        }
        long now = System.currentTimeMillis();
        lastUpdated.setValue(String.valueOf(now));

        // update database and cache
        getSetupDao().saveOrUpdate(lastUpdated);
        updateCacheInternal(profile, lastUpdated);
        CACHE_LAST_UPDATED.put(profile, now);
    }

    private long getTableModifiedTimestamp() {
        Collection<Setting> settings = getSetupDao().find("WHERE property = ?", new String[]{TABLE_LAST_UPDATED_KEY}, null, null, null, null);
        if (!settings.isEmpty()) {
            Setting setting = settings.iterator().next();
            try {
                return Long.parseLong(setting.getValue());
            } catch (Exception ignored) {}
        }
        return 0;
    }

    private void updateCacheInternal(String profile, Setting setting) {
        assertProfileNotNull(profile);
        ConcurrentMap<String, Setting> settingMap = cache.get(profile);
        if (settingMap == null) {
            try {
                refreshCacheInternal(profile, false).get(5, TimeUnit.SECONDS);
            } catch (Exception e) {
                // if current thread is refreshing or timeout, we refresh it directly from database
                if (e instanceof TimeoutException || e.getCause() instanceof IllegalThreadStateException) {
                    if (LogUtil.isDebugEnabled(getClass().getName()) || LogUtil.isDebugEnabled(SetupManager.class.getName())) {
                        LogUtil.error(getClass().getName(), e, Thread.currentThread().getName() + " -- error updating cache for profile " + profile);
                    }
                    settingMap = refreshCacheFromDataSource(profile, false);
                } else {
                    throw new RuntimeException(e);
                }
            }
            if (settingMap == null) {
                settingMap = cache.get(profile);
            }
            if (settingMap == null) {
                // evicted again since the refresh: load it directly
                settingMap = refreshCacheFromDataSource(profile, false);
            }
        }
        String property = setting.getProperty();
        if (setting.getValue() == null) {
            settingMap.remove(property); // remove to prevent Setting obj with null value
        } else {
            settingMap.put(property, setting);
        }
        cache.put(profile, settingMap);
    }

    /**
     * Method used by system to set cache object
     * @param cacheManager
     */
    public void setCacheManager(CacheManager cacheManager) {
        SetupManagerCache.cacheManager = cacheManager;
        this.cache = cacheManager.getCache("org.joget.cache.LONG_TERM_SETUP_CACHE");
        if (cache != null) {
            LogUtil.info(getClass().getName(), "Initializing setup cache");
        }
        boolean setupStaleCache = Boolean.parseBoolean(System.getProperty(SYSTEM_PROPERTY_SETUP_STALE_CACHE, "true"));
        if (setupStaleCache) {
            this.staleCache = cacheManager.getCache("default");
            if (staleCache != null) {
                LogUtil.info(getClass().getName(), "Initializing setup stale cache");
            }
        }
    }

    /**
     * Lets multi-tenant security code (in the Cloud/Enterprise edition) recognize the platform's
     * own shared {@code CacheManager} without ever handing out a reference to it -- this bean is
     * also reachable as an ordinary Spring bean ({@code cacheManager}), and exposes every other
     * platform cache (including {@code LONG_TERM_SETUP_CACHE}'s live, mutable per-profile
     * {@code Setting} objects -- master-login credentials among them) via {@code getCache}, plus
     * lifecycle methods that never route through any single named {@code Cache}'s own identity
     * check. An identity check that never leaves this class lets a guard recognize and block
     * direct access to the manager itself without exposing it more broadly than it already is.
     * On 9.1 this is a {@code javax.cache.CacheManager} (JSR-107) rather than 8.2's
     * {@code net.sf.ehcache.CacheManager} -- the identity-check shape is unaffected, but
     * {@code MultiTenantPluginAspect}'s pointcut must match the JSR-107 type on this line.
     * @param candidate the object to test
     * @return true if candidate is exactly the platform's own shared CacheManager
     */
    public static boolean isManagedCacheManager(Object candidate) {
        return cacheManager != null && cacheManager == candidate;
    }

    public SetupManagerHelper getSetupManagerHelper() {
        return setupManagerHelper;
    }

    public void setSetupManagerHelper(SetupManagerHelper setupManagerHelper) {
        this.setupManagerHelper = setupManagerHelper;
    }

    public SetupDao getSetupDao() {
        return setupDao;
    }

    public void setSetupDao(SetupDao setupDao) {
        this.setupDao = setupDao;
    }

    private static void assertProfileNotNull(String profile) {
        if (profile == null) {
            throw new NullPointerException("Profile must not be null");
        }
    }
}
