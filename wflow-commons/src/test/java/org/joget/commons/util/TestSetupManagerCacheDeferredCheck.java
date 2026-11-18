package org.joget.commons.util;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.cache.Cache;
import org.joget.commons.spring.model.Setting;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.Lifecycle;
import org.springframework.context.support.GenericApplicationContext;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #2475: a setting-change check that falls due while the application context is still starting
 * is deferred, not dropped. The settings are reloaded as usual, and the next debounced refresh of
 * that profile reloads them again and runs the check, even though the table has not changed since.
 *
 * <p>Drives the real refresh path (debounce, single-flight future, background {@link PluginThread})
 * through the private {@code refreshCacheInternal}, with a mocked {@link SetupDao} and a map-backed
 * cache, so no database is needed. The application context is a real one with the platform's
 * refresh listener: the reloads that fall due while it is starting run from a bean created during
 * its refresh, and the context reference is set there, as early as the platform sets it. The test's
 * profile is set on the thread, so the class runs on its own (no other test needs to have
 * initialised {@link DynamicDataSourceManager} first).</p>
 */
public class TestSetupManagerCacheDeferredCheck {

    private static final String TABLE_LAST_UPDATED_KEY = "setup_lastUpdated";

    private final String profile = "test2475_" + System.nanoTime();
    private final List<Map<String, Setting>> checks = new ArrayList<Map<String, Setting>>();
    private ApplicationContext previousContext;
    private SetupDao setupDao;
    private SetupManagerCache setupManagerCache;
    private long tableLastUpdated;

    @BeforeEach
    public void setUp() throws Exception {
        previousContext = SecurityUtil.getApplicationContext();
        new SecurityUtil().setApplicationContext(null);
        // the background PluginThread captures the current profile; inherited by the test thread
        HostManager.setCurrentProfile(profile);

        setupDao = mock(SetupDao.class);
        Setting interval = setting("deadlineCheckerInterval", "10");
        when(setupDao.find(eq(""), isNull(), isNull(), isNull(), isNull(), isNull()))
                .thenAnswer(invocation -> new ArrayList<Setting>(Arrays.asList(interval)));
        when(setupDao.find(eq("WHERE property = ?"), any(Object[].class), isNull(), isNull(), isNull(), isNull()))
                .thenAnswer(invocation -> Arrays.asList(setting(TABLE_LAST_UPDATED_KEY, String.valueOf(tableLastUpdated))));

        setupManagerCache = new SetupManagerCache();
        setupManagerCache.setSetupDao(setupDao);
        setupManagerCache.setSetupManagerHelper(new SetupManagerHelper() {
            @Override
            public void checkSettingChanges(Map<String, Setting> settingMap) {
                checks.add(settingMap);
            }

            @Override
            public void auditSettingChange(Setting setting) {
            }
        });
        setField(setupManagerCache, "cache", mapBackedCache());
    }

    @AfterEach
    public void tearDown() throws Exception {
        HostManager.resetProfile();
        new SecurityUtil().setApplicationContext(previousContext);
        staticMap("CACHE_LAST_UPDATED").remove(profile);
        staticMap("CACHE_LAST_CHECKED").remove(profile);
        pending().remove(profile);
    }

    /**
     * A context like the platform's: the refresh listener and the bean {@link LogUtil} asks for.
     * Its startup date can be moved back, as for a context that has been starting for that long.
     */
    private static GenericApplicationContext platformContext(final long startedEarlierMs) {
        GenericApplicationContext context = new GenericApplicationContext() {
            @Override
            public long getStartupDate() {
                long startupDate = super.getStartupDate();
                return startupDate > 0 ? startupDate - startedEarlierMs : startupDate;
            }
        };
        context.registerBean("logInfoHelper", LogInfoHelper.class, LogInfoHelperImpl::new);
        context.registerBean("applicationContextStateListener", ApplicationContextState.RefreshListener.class);
        return context;
    }

    /** Registers a bean that, while the context is refreshing, sets the context reference and runs the reloads. */
    private static void duringTheRefresh(final GenericApplicationContext context, final Reloads reloads) {
        context.registerBean("probe", InitializingBean.class, () -> () -> {
            new SecurityUtil().setApplicationContext(context);
            reloads.run();
        });
    }

    private interface Reloads {
        void run() throws Exception;
    }

    @Test
    @Timeout(value = 60000, unit = TimeUnit.MILLISECONDS)
    public void checkDueDuringStartupIsDeferredAndReplayedOnce() throws Exception {
        // first read of the profile: loaded synchronously, no check (as today)
        refresh(false);
        Assertions.assertEquals(0, checks.size());

        final GenericApplicationContext context = platformContext(0);
        final AtomicReference<String> duringStartup = new AtomicReference<String>();
        duringTheRefresh(context, () -> {
            // another node wrote a setting while this node is still starting
            staticMap("CACHE_LAST_UPDATED").put(profile, 1000L);
            tableLastUpdated = 2000L;
            refresh(true);
            duringStartup.set("checks=" + checks.size() + " pending=" + pending().contains(profile));
        });
        context.refresh();
        try {
            Assertions.assertEquals("checks=0 pending=true", duringStartup.get(), "no check while the context is starting; the check is remembered");
            verify(setupDao, times(2)).find(eq(""), isNull(), isNull(), isNull(), isNull(), isNull());

            // the context has started; Spring's running flag is switched off again, which must not matter
            ((Lifecycle) context.getBean("lifecycleProcessor")).stop();
            // the table has NOT changed since
            refresh(true);
            Assertions.assertEquals(1, checks.size(), "the deferred check runs on the next refresh");
            Assertions.assertEquals("10", checks.get(0).get("deadlineCheckerInterval").getValue());
            Assertions.assertFalse(pending().contains(profile));
            verify(setupDao, times(3)).find(eq(""), isNull(), isNull(), isNull(), isNull(), isNull());

            // and only once: nothing changed, nothing pending
            refresh(true);
            Assertions.assertEquals(1, checks.size());
            verify(setupDao, times(3)).find(eq(""), isNull(), isNull(), isNull(), isNull(), isNull());
        } finally {
            context.close();
        }
    }

    /** A check still held back long after the context began starting is reported once, naming the settings gate. */
    @Test
    @Timeout(value = 60000, unit = TimeUnit.MILLISECONDS)
    public void checkHeldBackLongAfterStartupIsReported() throws Exception {
        refresh(false);
        final GenericApplicationContext context = platformContext(ApplicationContextState.NOT_READY_WARN_AFTER_MS + 60000);
        try (CapturedLogs logs = CapturedLogs.start()) {
            duringTheRefresh(context, () -> {
                staticMap("CACHE_LAST_UPDATED").put(profile, 1000L);
                tableLastUpdated = 2000L;
                refresh(true);
                // held back again: still reported once
                refresh(true);
            });
            context.refresh();
            try {
                Assertions.assertEquals(0, checks.size());
                Assertions.assertTrue(pending().contains(profile));
                // logged on the background reload thread
                Assertions.assertEquals(1, logs.find("WARN", ApplicationContextState.class.getName(), "Setting change check is on hold").size());
            } finally {
                context.close();
            }
        }
    }

    @Test
    @Timeout(value = 60000, unit = TimeUnit.MILLISECONDS)
    public void checkRunsAsBeforeWhenTheContextIsReady() throws Exception {
        GenericApplicationContext context = platformContext(0);
        context.refresh();
        try {
            new SecurityUtil().setApplicationContext(context);
            refresh(false);
            staticMap("CACHE_LAST_UPDATED").put(profile, 1000L);
            tableLastUpdated = 2000L;
            refresh(true);
            Assertions.assertEquals(1, checks.size());
            Assertions.assertFalse(pending().contains(profile));
        } finally {
            context.close();
        }
    }

    @Test
    @Timeout(value = 60000, unit = TimeUnit.MILLISECONDS)
    public void checkRunsAsBeforeWithoutAnApplicationContext() throws Exception {
        new SecurityUtil().setApplicationContext(null);
        refresh(false);
        staticMap("CACHE_LAST_UPDATED").put(profile, 1000L);
        tableLastUpdated = 2000L;
        refresh(true);
        Assertions.assertEquals(1, checks.size());
        Assertions.assertFalse(pending().contains(profile));
    }

    /**
     * Caching an internal setting (a cluster lock row, which skips the setting-change side effects)
     * while the context is starting neither runs a deferred check nor drops it, whether the profile is
     * still cached or has to be reloaded first; once the context has started the check runs once.
     */
    @Test
    @Timeout(value = 60000, unit = TimeUnit.MILLISECONDS)
    public void cachingAnInternalSettingKeepsTheDeferredCheck() throws Exception {
        refresh(false);
        final GenericApplicationContext context = platformContext(0);
        final AtomicReference<String> duringStartup = new AtomicReference<String>();
        duringTheRefresh(context, () -> {
            staticMap("CACHE_LAST_UPDATED").put(profile, 1000L);
            tableLastUpdated = 2000L;
            refresh(true);
            // the profile is cached: only its cached settings change
            setupManagerCache.cacheSetting(setting("lockRow", "1"));
            String cached = cachedValue("lockRow");
            // the profile is no longer cached: its settings are reloaded first, without a check
            setupManagerCache.clearCache();
            setupManagerCache.cacheSetting(setting("lockRow", "2"));
            duringStartup.set("checks=" + checks.size() + " pending=" + pending().contains(profile)
                    + " cached=" + cached + "," + cachedValue("lockRow"));
        });
        context.refresh();
        try {
            Assertions.assertEquals("checks=0 pending=true cached=1,2", duringStartup.get());
            // the first read, the deferred reload and the reload after the eviction
            verify(setupDao, times(3)).find(eq(""), isNull(), isNull(), isNull(), isNull(), isNull());

            // the table has not changed since
            refresh(true);
            Assertions.assertEquals(1, checks.size(), "the deferred check runs on the next refresh");
            Assertions.assertFalse(pending().contains(profile));

            // and only once
            setupManagerCache.cacheSetting(setting("lockRow", "3"));
            refresh(true);
            Assertions.assertEquals(1, checks.size());
            Assertions.assertEquals("3", cachedValue("lockRow"));
            verify(setupDao, times(4)).find(eq(""), isNull(), isNull(), isNull(), isNull(), isNull());
        } finally {
            context.close();
        }
    }

    /** One refresh as SetupManagerCache.get(..) triggers it, waiting for the background reload. */
    @SuppressWarnings("unchecked")
    private void refresh(boolean debounce) throws Exception {
        if (debounce) {
            // let the debounce pass, as 20 to 25 s later
            staticMap("CACHE_LAST_CHECKED").put(profile, 0L);
        }
        Method m = SetupManagerCache.class.getDeclaredMethod("refreshCacheInternal", String.class, boolean.class);
        m.setAccessible(true);
        CompletableFuture<Void> future = (CompletableFuture<Void>) m.invoke(setupManagerCache, profile, debounce);
        future.get(10, TimeUnit.SECONDS);
    }

    private static Setting setting(String property, String value) {
        Setting s = new Setting();
        s.setProperty(property);
        s.setValue(value);
        return s;
    }

    @SuppressWarnings("unchecked")
    private String cachedValue(String property) throws Exception {
        Field f = SetupManagerCache.class.getDeclaredField("cache");
        f.setAccessible(true);
        Map<String, Setting> settings = ((Cache<String, ConcurrentMap<String, Setting>>) f.get(setupManagerCache)).get(profile);
        Setting setting = settings == null ? null : settings.get(property);
        return setting == null ? null : setting.getValue();
    }

    @SuppressWarnings("unchecked")
    private static Cache<String, ConcurrentMap<String, Setting>> mapBackedCache() {
        final Map<String, ConcurrentMap<String, Setting>> map = new ConcurrentHashMap<String, ConcurrentMap<String, Setting>>();
        Cache<String, ConcurrentMap<String, Setting>> cache = mock(Cache.class);
        when(cache.containsKey(anyString())).thenAnswer(i -> map.containsKey(i.getArgument(0)));
        when(cache.get(anyString())).thenAnswer(i -> map.get(i.getArgument(0)));
        when(cache.remove(anyString())).thenAnswer(i -> map.remove(i.getArgument(0)) != null);
        org.mockito.Mockito.doAnswer(i -> {
            map.put(i.getArgument(0), i.getArgument(1));
            return null;
        }).when(cache).put(anyString(), any());
        return cache;
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = SetupManagerCache.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    @SuppressWarnings("unchecked")
    private static ConcurrentMap<String, Long> staticMap(String name) throws Exception {
        Field f = SetupManagerCache.class.getDeclaredField(name);
        f.setAccessible(true);
        return (ConcurrentMap<String, Long>) f.get(null);
    }

    @SuppressWarnings("unchecked")
    private static Set<String> pending() throws Exception {
        Field f = SetupManagerCache.class.getDeclaredField("PENDING_SETTING_CHECK");
        f.setAccessible(true);
        return (Set<String>) f.get(null);
    }
}
