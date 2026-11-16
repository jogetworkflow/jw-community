package org.joget.apps.app.dao;

import java.lang.reflect.Field;
import java.util.Date;
import javax.cache.Cache;
import javax.cache.CacheManager;
import org.joget.apps.app.model.AppDefinition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Freshness of {@link AppDefCache} entries is decided by comparing an element's creation time
 * against the {@link AppDefinition#getDateModified()} seen on read. Stamping an entry with
 * wall-clock insertion time leaves a race: a reader holding pre-change data can repopulate the
 * cache <em>after</em> an eviction and stamp the stale value with a wall-clock time newer than the
 * post-change dateModified, so it is never detected as stale again (T8086 / #2196). Stamping with
 * the modification time of the data actually read closes that window.
 */
public class AppDefCacheTest {

    private Cache cache;
    private AppDefCache appDefCache;

    @BeforeEach
    public void setUp() throws Exception {
        cache = mock(Cache.class);
        appDefCache = new AppDefCache();
        Field cacheField = AppDefCache.class.getDeclaredField("cache");
        cacheField.setAccessible(true);
        cacheField.set(appDefCache, cache);
    }

    private AppDefinition appDef(long dateModifiedMillis) {
        AppDefinition appDef = new AppDefinition();
        appDef.setAppId("t8086");
        appDef.setVersion(1L);
        appDef.setDateModified(new Date(dateModifiedMillis));
        return appDef;
    }

    @Test
    public void testPutWithExplicitCreationTime_usesThatTimeNotWallClock() {
        AppDefinition appDef = appDef(5_000L);
        appDefCache.put("key", "value", appDef);

        ArgumentCaptor<AppDefCache.CacheElement> captor = ArgumentCaptor.forClass(AppDefCache.CacheElement.class);
        verify(cache).put(eq("key"), captor.capture());
        assertEquals(appDef.getDateModified().getTime(), captor.getValue().creationTime, "The entry must be stamped with the supplied modification time");
    }

    /**
     * A value stamped with an older modification time (e.g. a stale entry repopulated after an
     * eviction) must be evicted once a read observes a newer dateModified.
     */
    @Test
    public void testGetObject_evictsEntryStampedBeforeDateModified() {
        when(cache.get("key")).thenReturn(appDefCache.new CacheElement("key", "stale", 1_000L));

        Object result = appDefCache.getObject("key", appDef(2_000L));

        assertNull(result, "A stale-stamped entry must be treated as a miss");
        verify(cache).remove("key");
    }

    @Test
    public void testGetObject_keepsEntryStampedAtOrAfterDateModified() {
        when(cache.get("key")).thenReturn(appDefCache.new CacheElement("key", "fresh", 2_000L));

        Object result = appDefCache.getObject("key", appDef(2_000L));

        assertEquals("fresh", result, "An entry as new as the data must be served");
        verify(cache, never()).remove("key");
    }

    /**
     * #2317: setCacheManager(..) used to assign the raw JSR-107 provider object
     * (cacheManager.getCache(..)) directly, which is NOT an instance of net.sf.ehcache.Cache --
     * the type MultiTenantPluginAspect's cache guards match by declaring class. On 9.1 this
     * silently left AppDefCache's FLU_CACHE entirely unguarded for every non-admin tenant.
     * Confirms the fix: the field now holds a net.sf.ehcache.Cache wrapper, and is registered
     * with ManagedCacheRegistry (which the guard's isSelfScopedPlatformCacheKeyMutation checks),
     * so a caller with genuinely no tenant frame on the stack for this cache still resolves to
     * "unmanaged" the same way it always did if the wrapper were ever bypassed -- but a real
     * managed lookup now succeeds.
     */
    @Test
    public void testSetCacheManager_wrapsRawProviderCacheAndRegistersIt() throws Exception {
        CacheManager cacheManager = mock(CacheManager.class);
        Cache<?, ?> rawProviderCache = mock(Cache.class);
        when(cacheManager.getCache(anyString())).thenReturn((Cache) rawProviderCache);

        AppDefCache freshAppDefCache = new AppDefCache();
        freshAppDefCache.setCacheManager(cacheManager);

        Field cacheField = AppDefCache.class.getDeclaredField("cache");
        cacheField.setAccessible(true);
        Object wired = cacheField.get(freshAppDefCache);

        assertTrue(wired instanceof net.sf.ehcache.Cache,
                "setCacheManager(..) must wrap the raw provider cache in net.sf.ehcache.Cache "
                        + "so MultiTenantPluginAspect's guards can see it");
        assertTrue(org.joget.commons.util.ManagedCacheRegistry.isManaged(wired),
                "the wrapped cache must be registered with ManagedCacheRegistry so the "
                        + "self-scoped mutation exemption check recognizes it");
    }
}
