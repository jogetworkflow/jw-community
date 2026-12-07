package org.joget.apps.form.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.cache.Cache;
import org.joget.apps.form.model.FormRowSet;
import org.joget.commons.util.DynamicCacheElement;
import org.joget.plugin.base.HashVariableSupportedMap;
import org.junit.Test;

public class FormOptionsCacheAspectReadThroughTest {

    private static final String KEY = FormOptionsCacheAspect.buildCacheKeyPrefix("default", "app1")
            + "1::org.joget.apps.form.lib.FormOptionsBinder::{\"cacheInterval\":\"60\",\"formDefId\":\"status\"}";
    private static final String MARKER = FormOptionsCacheAspect.LAST_ACTIVE_CACHE_KEY_PREFIX + KEY;

    // a cache backed by a map; one that is down throws on every read and write
    private static Cache cache(final Map<Object, Object> store, final boolean alive) {
        return (Cache) Proxy.newProxyInstance(Cache.class.getClassLoader(), new Class[]{Cache.class}, new InvocationHandler() {
            public Object invoke(Object proxy, Method method, Object[] args) {
                if (!alive) {
                    throw new IllegalStateException("cache is down");
                }
                if (method.getName().equals("get")) {
                    return store.get(args[0]);
                }
                if (method.getName().equals("put")) {
                    store.put(args[0], args[1]);
                    return null;
                }
                throw new UnsupportedOperationException(method.getName());
            }
        });
    }

    private static Cache cache(boolean alive) {
        return cache(new HashMap<Object, Object>(), alive);
    }

    private static FormRowSet cachedRows(Cache cache) {
        DynamicCacheElement element = (DynamicCacheElement) cache.get(KEY);
        return (element != null) ? (FormRowSet) element.getValue() : null;
    }

    private static long cachedSeconds(Cache cache, String key) {
        return ((DynamicCacheElement) cache.get(key)).getExpiry();
    }

    private static Object markerValue(Cache cache) {
        DynamicCacheElement element = (DynamicCacheElement) cache.get(MARKER);
        return (element != null) ? element.getValue() : null;
    }

    // the caller's own load
    private static class Direct implements FormOptionsCacheAspect.OptionsLoad {
        int calls = 0;
        FormRowSet rows = new FormRowSet();

        public FormRowSet load() {
            calls++;
            return rows;
        }
    }

    // the load that fills the cache, as the periodic sync does
    private static class Sync implements Runnable {
        final Cache cache;
        int calls = 0;
        FormRowSet rows = new FormRowSet();

        Sync(Cache cache) {
            this.cache = cache;
        }

        public void run() {
            calls++;
            if (rows != null) {
                FormOptionsCacheAspect.putCachedOptions(cache, KEY, rows, "60");
            }
        }
    }

    @Test(timeout = 5000)
    public void missLoadsThroughTheSyncAtOnceAndTheNextReadIsAHit() throws Throwable {
        Cache cache = cache(true);
        Sync sync = new Sync(cache);
        Direct direct = new Direct();

        long start = System.currentTimeMillis();
        FormRowSet first = FormOptionsCacheAspect.readThrough(cache, KEY, "120", sync, direct);
        long took = System.currentTimeMillis() - start;
        FormRowSet second = FormOptionsCacheAspect.readThrough(cache, KEY, "120", sync, direct);

        assertSame(sync.rows, first);
        assertSame(sync.rows, second);
        assertEquals("the second read is served from the cache", 1, sync.calls);
        assertEquals("the caller's own load is not needed", 0, direct.calls);
        assertTrue("a miss must not wait for the periodic sync, took " + took + " ms", took < 1000);
        assertEquals(60L + FormOptionsCacheAspect.BUFFER_SECONDS, cachedSeconds(cache, KEY));
    }

    @Test
    public void missAndHitBothMarkTheBinderActive() throws Throwable {
        Cache cache = cache(true);
        Sync sync = new Sync(cache);

        FormOptionsCacheAspect.readThrough(cache, KEY, "120", sync, new Direct());
        assertTrue("a miss marks the binder active, so its sync keeps running", markerValue(cache) instanceof Date);
        assertEquals(120L, cachedSeconds(cache, MARKER));

        Thread.sleep(20);
        Date before = (Date) markerValue(cache);
        FormOptionsCacheAspect.readThrough(cache, KEY, "120", sync, new Direct());
        assertTrue("a hit marks the binder active again", ((Date) markerValue(cache)).after(before));
    }

    @Test
    public void callersOwnRowsAreReturnedButNeverCached() throws Throwable {
        // they can depend on the caller's record or form data, which the key does not hold
        Cache cache = cache(true);
        Sync sync = new Sync(cache);
        sync.rows = null;
        Direct direct = new Direct();

        assertSame(direct.rows, FormOptionsCacheAspect.readThrough(cache, KEY, "120", sync, direct));
        assertSame(direct.rows, FormOptionsCacheAspect.readThrough(cache, KEY, "120", sync, direct));

        assertEquals(2, direct.calls);
        assertEquals("each miss tries to fill the cache", 2, sync.calls);
        assertNull(cachedRows(cache));
    }

    @Test
    public void withoutCacheTheOptionsLoadNormally() throws Throwable {
        Direct direct = new Direct();
        Sync sync = new Sync(null);
        assertSame(direct.rows, FormOptionsCacheAspect.readThrough(null, KEY, "120", sync, direct));
        assertEquals(1, direct.calls);
        assertEquals(0, sync.calls);
    }

    @Test
    public void cacheFailuresNeverFailTheLoad() throws Throwable {
        Cache down = cache(false);
        try {
            down.get(KEY);
            fail("the cache should be unusable");
        } catch (IllegalStateException expected) {
            // down
        }
        Direct direct = new Direct();
        FormRowSet rows = FormOptionsCacheAspect.readThrough(down, KEY, "120", new Runnable() {
            public void run() {
                // the sync swallows and logs its own failures
            }
        }, direct);
        assertSame(direct.rows, rows);
        assertEquals(1, direct.calls);
    }

    @Test
    public void callersOwnFailureReachesTheCaller() throws Throwable {
        Cache cache = cache(true);
        Sync sync = new Sync(cache);
        sync.rows = null;
        try {
            FormOptionsCacheAspect.readThrough(cache, KEY, "120", sync, new FormOptionsCacheAspect.OptionsLoad() {
                public FormRowSet load() {
                    throw new IllegalArgumentException("bad sql");
                }
            });
            fail("expected the binder's exception");
        } catch (IllegalArgumentException expected) {
            assertEquals("bad sql", expected.getMessage());
        }
        assertNull(cachedRows(cache));
        assertNull("a failed load does not keep the sync alive", markerValue(cache));
    }

    @Test
    public void rowsOfALoadThatASaveAskedToRunAgainAreNotCached() {
        final Cache cache = cache(true);
        final FormRowSet beforeSave = new FormRowSet();
        final FormRowSet afterSave = new FormRowSet();
        final boolean[] cached = new boolean[2];
        FormOptionsCacheAspect.runSync(KEY, new FormOptionsCacheAspect.OptionsSync() {
            int run = 0;

            public FormRowSet load() {
                if (run++ == 0) {
                    // the rows were read, then a save evicts the key before they are cached
                    assertTrue(FormOptionsCacheAspect.rerunIfInFlight(KEY));
                    cached[0] = FormOptionsCacheAspect.publishOptions(cache, KEY, beforeSave, "60");
                    assertNull(cachedRows(cache));
                    return beforeSave;
                }
                cached[1] = FormOptionsCacheAspect.publishOptions(cache, KEY, afterSave, "60");
                return afterSave;
            }
        });
        assertFalse("rows read before the save are dropped", cached[0]);
        assertTrue(cached[1]);
        assertSame(afterSave, cachedRows(cache));
    }

    @Test
    public void hugeIntervalGivesAnEntryLifetimeThatDoesNotOverflow() {
        Cache cache = cache(true);
        FormOptionsCacheAspect.putCachedOptions(cache, KEY, new FormRowSet(), "99999999999999999");
        long seconds = cachedSeconds(cache, KEY);
        assertTrue("lifetime " + seconds, seconds > 1000000 && seconds * 1000L > 0);
    }

    @Test
    public void idlePauseWithSpacesIsStillRead() {
        Cache cache = cache(true);
        FormOptionsCacheAspect.updateLastActive(cache, KEY, " 120 ");
        assertEquals(120L, cachedSeconds(cache, MARKER));
    }

    @Test
    public void rowsOfALoadThatSavedThemItselfAreNotCachedAndTheLoadIsNotRunAgain() {
        final Cache cache = cache(true);
        final FormRowSet readBeforeItsSave = new FormRowSet();
        final FormRowSet nextRun = new FormRowSet();
        final boolean[] cached = new boolean[2];
        final int[] runs = new int[1];
        FormOptionsCacheAspect.OptionsSync saving = new FormOptionsCacheAspect.OptionsSync() {
            public FormRowSet load() {
                runs[0]++;
                FormOptionsCacheAspect.discardInFlight(KEY);
                cached[0] = FormOptionsCacheAspect.publishOptions(cache, KEY, readBeforeItsSave, "60");
                return readBeforeItsSave;
            }
        };
        FormOptionsCacheAspect.runSync(KEY, saving);
        assertFalse(cached[0]);
        assertNull(cachedRows(cache));
        assertEquals("not run again", 1, runs[0]);

        // the mark is the load's own: the next load of the key caches its rows
        FormOptionsCacheAspect.runSync(KEY, new FormOptionsCacheAspect.OptionsSync() {
            public FormRowSet load() {
                cached[1] = FormOptionsCacheAspect.publishOptions(cache, KEY, nextRun, "60");
                return nextRun;
            }
        });
        assertTrue(cached[1]);
        assertSame(nextRun, cachedRows(cache));
    }

    @Test
    public void rowsAreCachedOutsideAnyRunningLoadToo() {
        Cache cache = cache(true);
        FormRowSet rows = new FormRowSet();
        assertTrue(FormOptionsCacheAspect.publishOptions(cache, KEY, rows, "60"));
        assertSame(rows, cachedRows(cache));
    }

    @Test
    public void onlyAPositiveNumericIntervalEnablesCaching() {
        assertTrue(FormOptionsCacheAspect.isCachingEnabled("60"));
        assertTrue(FormOptionsCacheAspect.isCachingEnabled("1"));
        assertFalse("nothing syncs an interval of 0", FormOptionsCacheAspect.isCachingEnabled("0"));
        assertFalse(FormOptionsCacheAspect.isCachingEnabled(""));
        assertFalse(FormOptionsCacheAspect.isCachingEnabled(null));
        assertFalse(FormOptionsCacheAspect.isCachingEnabled("abc"));
        assertFalse(FormOptionsCacheAspect.isCachingEnabled("-5"));
        assertTrue("spaces around the number are ignored", FormOptionsCacheAspect.isCachingEnabled(" 60 "));
        assertTrue("a huge interval is capped, not dropped", FormOptionsCacheAspect.isCachingEnabled("99999999999999999"));
    }

    // values move into the map as they are read, as plugin properties do
    private static class LazyMap extends HashVariableSupportedMap<String, Object> {
        LazyMap(Map<String, Object> values) {
            super(values);
        }

        @Override
        protected Object getProcessedValue(Object value) {
            return value;
        }
    }

    private static Map<String, Object> jdbcBinderProperties() {
        Map<String, Object> props = new LinkedHashMap<String, Object>();
        props.put("jdbcDatasource", "default");
        props.put("useAjax", "");
        props.put("addEmpty", "true");
        props.put("emptyLabel", "Pick one");
        props.put("cacheInterval", "60");
        props.put("cacheIdlePause", "120");
        props.put("sql", "SELECT id, c_status_name FROM app_fd_status");
        return props;
    }

    @Test
    public void keyDoesNotDependOnTheOrderPropertiesWereRead() {
        // cacheInterval and jdbcDatasource share a hash bucket, so their order follows the reads
        Map<String, Object> intervalFirst = new LazyMap(jdbcBinderProperties());
        intervalFirst.get("cacheInterval");
        Map<String, Object> datasourceFirst = new LazyMap(jdbcBinderProperties());
        datasourceFirst.get("jdbcDatasource");
        datasourceFirst.get("cacheInterval");

        String json = FormOptionsCacheAspect.canonicalJson(intervalFirst);
        assertEquals(json, FormOptionsCacheAspect.canonicalJson(datasourceFirst));
        assertEquals(json, FormOptionsCacheAspect.canonicalJson(jdbcBinderProperties()));
        assertTrue(json, json.contains("\"sql\":\"SELECT id, c_status_name FROM app_fd_status\""));
        assertEquals("every property is in the key", 7, new org.json.JSONObject(json).length());
    }

    @Test
    public void keyDoesNotDependOnTheOrderOfNestedProperties() {
        Map<String, Object> a = new LinkedHashMap<String, Object>();
        a.put("jdbcDatasource", "x");
        a.put("cacheInterval", "y");
        Map<String, Object> b = new LinkedHashMap<String, Object>();
        b.put("cacheInterval", "y");
        b.put("jdbcDatasource", "x");

        Map<String, Object> first = new HashMap<String, Object>();
        first.put("rows", new Object[]{a, "v"});
        first.put("list", new ArrayList<Object>(Arrays.<Object>asList(a)));
        Map<String, Object> second = new HashMap<String, Object>();
        second.put("rows", new Object[]{b, "v"});
        second.put("list", new ArrayList<Object>(Arrays.<Object>asList(b)));

        String json = FormOptionsCacheAspect.canonicalJson(first);
        assertEquals(json, FormOptionsCacheAspect.canonicalJson(second));
        assertTrue(json, json.contains("\"rows\":[{"));
    }

    @Test
    public void syncOnlyLoadsInTheAppAndVersionOfItsKey() {
        String[] params = KEY.split("::", 6);
        assertEquals("org.joget.apps.form.lib.FormOptionsBinder", params[4]);
        assertTrue(FormOptionsCacheAspect.isKeyOfApp(params, "default", "app1", 1L));
        assertFalse("no current app", FormOptionsCacheAspect.isKeyOfApp(params, "default", null, null));
        assertFalse("another app", FormOptionsCacheAspect.isKeyOfApp(params, "default", "app2", 1L));
        assertFalse("another version", FormOptionsCacheAspect.isKeyOfApp(params, "default", "app1", 2L));
        assertFalse("another tenant's profile", FormOptionsCacheAspect.isKeyOfApp(params, "tenant2", "app1", 1L));
    }

    @Test
    public void describedKeyLeavesOutTheProperties() {
        List<String> parts = Arrays.asList(FormOptionsCacheAspect.describeKey(KEY).split("::"));
        assertEquals(Arrays.asList("default", "app1", "1", "org.joget.apps.form.lib.FormOptionsBinder"), parts);
    }
}
