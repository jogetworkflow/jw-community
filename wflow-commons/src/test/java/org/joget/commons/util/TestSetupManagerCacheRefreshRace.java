package org.joget.commons.util;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.cache.Cache;
import org.joget.commons.spring.model.Setting;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.context.ApplicationContext;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A waiter woken by a finished background reload can evict the profile and read it again straight
 * away. That read must reload the profile, not get the finished reload back and find nothing cached.
 * A cache that drops the entry right after the reload must not leave the caller with nothing either.
 *
 * <p>The background reload is held inside the completion of its future, the point where the waiter
 * has already woken up, so the timing that made this fail now and then on a loaded build server is
 * forced on every run.</p>
 */
public class TestSetupManagerCacheRefreshRace {

    private static final String TABLE_LAST_UPDATED_KEY = "setup_lastUpdated";

    private final String profile = "testRefreshRace_" + System.nanoTime();
    private SetupDao setupDao;
    private SetupManagerCache setupManagerCache;
    private volatile CountDownLatch tableTimestampGate;
    private ApplicationContext previousContext;

    @BeforeEach
    public void setUp() throws Exception {
        previousContext = SecurityUtil.getApplicationContext();
        new SecurityUtil().setApplicationContext(null);
        HostManager.setCurrentProfile(profile);

        setupDao = mock(SetupDao.class);
        when(setupDao.find(eq(""), isNull(), isNull(), isNull(), isNull(), isNull()))
                .thenAnswer(invocation -> new ArrayList<Setting>(Arrays.asList(setting("deadlineCheckerInterval", "10"))));
        when(setupDao.find(eq("WHERE property = ?"), any(Object[].class), isNull(), isNull(), isNull(), isNull()))
                .thenAnswer(invocation -> {
                    CountDownLatch gate = tableTimestampGate;
                    if (gate != null) {
                        Assertions.assertTrue(gate.await(10, TimeUnit.SECONDS), "the test released the reload");
                    }
                    return Arrays.asList(setting(TABLE_LAST_UPDATED_KEY, "1"));
                });

        setupManagerCache = new SetupManagerCache();
        setupManagerCache.setSetupDao(setupDao);
        setupManagerCache.setSetupManagerHelper(new SetupManagerHelper() {
            @Override
            public void checkSettingChanges(Map<String, Setting> settingMap) {
            }

            @Override
            public void auditSettingChange(Setting setting) {
            }
        });
    }

    @AfterEach
    @SuppressWarnings("unchecked")
    public void tearDown() throws Exception {
        HostManager.resetProfile();
        new SecurityUtil().setApplicationContext(previousContext);
        staticMap("CACHE_LAST_UPDATED").remove(profile);
        staticMap("CACHE_LAST_CHECKED").remove(profile);
        staticMap("PROFILE_IS_REFRESHING").remove(profile);
        Field pending = SetupManagerCache.class.getDeclaredField("PENDING_SETTING_CHECK");
        pending.setAccessible(true);
        ((Set<String>) pending.get(null)).remove(profile);
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    public void cachingASettingRightAfterAReloadAndAnEvictionReloadsTheProfile() throws Exception {
        setField("cache", mapBackedCache(false));
        afterAReloadWakesItsWaiter(reload -> {
            setupManagerCache.clearCache();
            setupManagerCache.cacheSetting(setting("lockRow", "1"));
        });
        Assertions.assertEquals("1", setupManagerCache.get("lockRow").getValue());
        Assertions.assertEquals("10", setupManagerCache.get("deadlineCheckerInterval").getValue());
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    public void readingASettingRightAfterAReloadAndAnEvictionReloadsTheProfile() throws Exception {
        setField("cache", mapBackedCache(false));
        final String[] value = new String[1];
        afterAReloadWakesItsWaiter(reload -> {
            setupManagerCache.clearCache();
            value[0] = setupManagerCache.get("deadlineCheckerInterval").getValue();
        });
        Assertions.assertEquals("10", value[0]);
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    public void aCacheThatDropsTheEntryStillGivesTheLoadedSettings() throws Exception {
        setField("cache", mapBackedCache(true));
        Assertions.assertEquals("10", setupManagerCache.get("deadlineCheckerInterval").getValue());
        setupManagerCache.cacheSetting(setting("lockRow", "1"));
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    public void aRefreshAskedForAfterTheWaiterWakesIsANewOne() throws Exception {
        setField("cache", mapBackedCache(false));
        afterAReloadWakesItsWaiter(reload -> {
            setupManagerCache.clearCache();
            CompletableFuture<Void> next = refreshCacheInternal();
            Assertions.assertNotSame(reload, next, "the finished reload is not handed out again");
            next.get(10, TimeUnit.SECONDS);
            Assertions.assertNotNull(setupManagerCache.get("deadlineCheckerInterval"));
        });
    }

    private interface Action {
        void run(CompletableFuture<Void> reload) throws Exception;
    }

    /**
     * Loads the profile, starts a background reload, and runs the action on this thread while the
     * reload thread is inside the completion of its future: the future is done, the reload thread has
     * not returned yet.
     */
    @SuppressWarnings("unchecked")
    private void afterAReloadWakesItsWaiter(Action action) throws Exception {
        // first read: loaded on this thread
        refreshCacheInternal().get(10, TimeUnit.SECONDS);

        tableTimestampGate = new CountDownLatch(1);
        final CountDownLatch woken = new CountDownLatch(1);
        final CountDownLatch actionDone = new CountDownLatch(1);
        // cached: the reload runs on a background thread, held at the table timestamp read
        CompletableFuture<Void> reload = refreshCacheInternal();
        Assertions.assertFalse(reload.isDone());
        final Thread[] reloadThread = new Thread[1];
        // runs on the reload thread when it completes the future
        reload.thenRun(() -> {
            reloadThread[0] = Thread.currentThread();
            woken.countDown();
            try {
                actionDone.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        CountDownLatch gate = tableTimestampGate;
        tableTimestampGate = null;
        gate.countDown();
        Assertions.assertTrue(woken.await(10, TimeUnit.SECONDS), "the reload completed");
        try {
            action.run(reload);
        } finally {
            actionDone.countDown();
            reloadThread[0].join(10000);
        }
    }

    @SuppressWarnings("unchecked")
    private CompletableFuture<Void> refreshCacheInternal() throws Exception {
        Method m = SetupManagerCache.class.getDeclaredMethod("refreshCacheInternal", String.class, boolean.class);
        m.setAccessible(true);
        return (CompletableFuture<Void>) m.invoke(setupManagerCache, profile, false);
    }

    private static Setting setting(String property, String value) {
        Setting s = new Setting();
        s.setProperty(property);
        s.setValue(value);
        return s;
    }

    /** A cache backed by a map; one that drops every entry stands for an entry evicted at once. */
    @SuppressWarnings("unchecked")
    private static Cache<String, ConcurrentMap<String, Setting>> mapBackedCache(final boolean dropsEntries) {
        final Map<String, ConcurrentMap<String, Setting>> map = new ConcurrentHashMap<String, ConcurrentMap<String, Setting>>();
        Cache<String, ConcurrentMap<String, Setting>> cache = mock(Cache.class);
        when(cache.containsKey(anyString())).thenAnswer(i -> map.containsKey(i.getArgument(0)));
        when(cache.get(anyString())).thenAnswer(i -> map.get(i.getArgument(0)));
        when(cache.remove(anyString())).thenAnswer(i -> map.remove(i.getArgument(0)) != null);
        org.mockito.Mockito.doAnswer(i -> {
            if (!dropsEntries) {
                map.put(i.getArgument(0), i.getArgument(1));
            }
            return null;
        }).when(cache).put(anyString(), any());
        return cache;
    }

    private void setField(String name, Object value) throws Exception {
        Field f = SetupManagerCache.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(setupManagerCache, value);
    }

    @SuppressWarnings("unchecked")
    private static ConcurrentMap<String, Object> staticMap(String name) throws Exception {
        Field f = SetupManagerCache.class.getDeclaredField(name);
        f.setAccessible(true);
        return (ConcurrentMap<String, Object>) f.get(null);
    }
}
