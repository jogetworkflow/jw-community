package org.joget.apps.form.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import javax.cache.Cache;
import javax.cache.CacheManager;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.ProceedingJoinPoint;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.form.model.Element;
import org.joget.apps.form.model.FormBinder;
import org.joget.apps.form.model.FormData;
import org.joget.apps.form.model.FormLoadOptionsBinder;
import org.joget.apps.form.model.FormRow;
import org.joget.apps.form.model.FormRowSet;
import org.joget.commons.util.HostManager;
import org.joget.plugin.base.PluginManager;
import org.joget.workflow.util.WorkflowUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * Drives the options cache through its advice, as the woven web module calls it: a cached binder's
 * load, a save of form data, and another node's save told by the stamp. The application context, the
 * cache and the stamp's table are stand-ins; the schedulers are real, so the background fill, resync
 * and stamp write run as they do on a node.
 */
public class FormOptionsCacheWiringTest {

    // the rows each table holds now, as the binder reads them
    static final Map<String, String> TABLES = new ConcurrentHashMap<String, String>();
    // loads the binder ran, in the background and directly
    static final AtomicInteger LOADS = new AtomicInteger();
    static volatile boolean failing = false;
    // when set, a load waits here until it is let go, after telling HELD it has started
    static volatile java.util.concurrent.CountDownLatch HOLD = null;
    static final java.util.concurrent.Semaphore HELD = new java.util.concurrent.Semaphore(0);

    // a cached options binder that reads the "label" of the table its form maps to
    public static class TableBinder extends FormBinder implements FormLoadOptionsBinder {
        // as given, without the hash variable support a running platform adds
        @Override
        public void setProperties(Map<String, Object> properties) {
            for (Map.Entry<String, Object> property : properties.entrySet()) {
                setProperty(property.getKey(), property.getValue());
            }
        }

        public FormRowSet load(Element element, String primaryKey, FormData formData) {
            LOADS.incrementAndGet();
            java.util.concurrent.CountDownLatch hold = HOLD;
            if (hold != null) {
                HELD.release();
                try {
                    hold.await(10, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (failing) {
                throw new IllegalStateException("query failed");
            }
            FormRowSet rows = new FormRowSet();
            FormRow row = new FormRow();
            row.setProperty("label", String.valueOf(TABLES.get("app_fd_" + getPropertyString("formDefId"))));
            rows.add(row);
            return rows;
        }

        public String getName() {
            return "TableBinder";
        }

        public String getVersion() {
            return "1";
        }

        public String getDescription() {
            return "";
        }

        public String getLabel() {
            return "TableBinder";
        }

        public String getClassName() {
            return TableBinder.class.getName();
        }

        public String getPropertyOptions() {
            return "";
        }
    }

    private final Map<Object, Object> entries = new ConcurrentHashMap<Object, Object>();
    private final Rows rows = new Rows();
    private ThreadPoolTaskScheduler optionsExecutor;
    private ThreadPoolTaskScheduler stampExecutor;
    private ApplicationContext previousContext;
    private AppDefinition appDef;
    private final FormOptionsCacheAspect aspect = new FormOptionsCacheAspect();

    // the stamp's table, shared with "another node"
    static class Rows implements FormOptionsAppStamp.Store {
        final Map<String, String> values = new ConcurrentHashMap<String, String>();
        final AtomicInteger reads = new AtomicInteger();
        final AtomicInteger writes = new AtomicInteger();

        // a thread whose reads are refused, as a reader with plugin code on its stack is on Cloud
        volatile Thread denied = null;
        // while set, other threads' reads wait for it to open
        volatile java.util.concurrent.CountDownLatch gate = null;

        public Collection<String> read(String id) {
            if (Thread.currentThread() == denied) {
                throw new SecurityException("not allowed here");
            }
            java.util.concurrent.CountDownLatch waitFor = gate;
            if (waitFor != null) {
                try {
                    waitFor.await(10, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            reads.incrementAndGet();
            String value = values.get(id);
            return (value != null) ? Collections.singletonList(value) : Collections.<String>emptyList();
        }

        public synchronized String update(String id, String property, UnaryOperator<String> update) {
            writes.incrementAndGet();
            String before = values.get(id);
            values.put(id, update.apply(before));
            return before;
        }
    }

    @BeforeEach
    public void setUp() {
        TABLES.clear();
        LOADS.set(0);
        failing = false;
        HOLD = null;
        HELD.drainPermits();
        HostManager.setCurrentProfile("default");
        FormOptionsAppStamp.reset(rows, 0, 0);
        FormOptionsCacheAspect.resetFillsBusy();

        optionsExecutor = scheduler("options");
        stampExecutor = scheduler("stamp");
        AppService appService = mock(AppService.class);
        when(appService.getFormTableName(any(AppDefinition.class), anyString())).thenAnswer(i -> "app_fd_" + i.getArgument(1));
        PluginManager pluginManager = mock(PluginManager.class);
        when(pluginManager.getPlugin(TableBinder.class.getName())).thenAnswer(i -> new TableBinder());
        CacheManager cacheManager = mock(CacheManager.class);
        Cache cache = cache(entries);
        when(cacheManager.getCache("org.joget.cache.FORM_OPTIONS_CACHE")).thenReturn(cache);

        ApplicationContext context = mock(ApplicationContext.class);
        when(context.getBean("formOptionsCacheExecutor")).thenReturn(optionsExecutor);
        when(context.getBean(FormOptionsCacheAspect.STAMP_EXECUTOR)).thenReturn(stampExecutor);
        when(context.getBean("appService")).thenReturn(appService);
        when(context.getBean("pluginManager")).thenReturn(pluginManager);
        when(context.getBean("cacheManager")).thenReturn(cacheManager);
        previousContext = AppUtil.getApplicationContext();
        new AppUtil().setApplicationContext(context);
        new WorkflowUtil().setApplicationContext(context);

        appDef = new AppDefinition();
        appDef.setAppId("wiring" + System.nanoTime());
        appDef.setVersion(1L);
        AppUtil.setCurrentAppDefinition(appDef);
    }

    @AfterEach
    public void tearDown() {
        for (java.util.concurrent.ScheduledFuture future : quiet) {
            future.cancel(false);
        }
        optionsExecutor.shutdown();
        stampExecutor.shutdown();
        AppUtil.setCurrentAppDefinition(null);
        new AppUtil().setApplicationContext(previousContext);
        new WorkflowUtil().setApplicationContext(previousContext);
        FormOptionsAppStamp.reset(null, FormOptionsAppStamp.CHECK_MILLIS, FormOptionsAppStamp.WRITE_MILLIS);
        HostManager.resetProfile();
    }

    private static ThreadPoolTaskScheduler scheduler(String name) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(4);
        scheduler.setThreadNamePrefix("wiring-" + name + "-");
        scheduler.initialize();
        return scheduler;
    }

    private static TableBinder binder(String formDefId) {
        TableBinder binder = new TableBinder();
        binder.setProperty("formDefId", formDefId);
        binder.setProperty("cacheInterval", "60");
        binder.setProperty("cacheIdlePause", "120");
        return binder;
    }

    // a read of the binder's options through the load advice; directLoads counts the reader's own loads
    private String read(final TableBinder binder, final AtomicInteger directLoads) throws Throwable {
        ProceedingJoinPoint pjp = mock(ProceedingJoinPoint.class);
        when(pjp.getThis()).thenReturn(binder);
        when(pjp.proceed()).thenAnswer(i -> {
            directLoads.incrementAndGet();
            return binder.load(null, null, null);
        });
        FormRowSet result = (FormRowSet) aspect.load(pjp);
        return (result == null || result.isEmpty()) ? null : result.get(0).getProperty("label");
    }

    private String read(TableBinder binder) throws Throwable {
        return read(binder, new AtomicInteger());
    }

    // a save of the form's data on this node, through the save advice
    private void save(String formDefId, String label) {
        TABLES.put("app_fd_" + formDefId, label);
        JoinPoint jp = mock(JoinPoint.class);
        when(jp.getArgs()).thenReturn(new Object[]{formDefId, "app_fd_" + formDefId, new FormRowSet(), "1"});
        aspect.afterStoreFormData(jp, new FormRowSet());
    }

    // The binder's periodic sync is taken as running, and never runs: its first run would load at a
    // moment of its own, and the tests that count loads must not depend on when.
    private final List<java.util.concurrent.ScheduledFuture> quiet = new ArrayList<java.util.concurrent.ScheduledFuture>();

    private TableBinder quietSync(TableBinder binder) {
        FormOptionsCacheAspect.scheduleUnlessRunning(key(binder), () -> {
            java.util.concurrent.ScheduledFuture future = optionsExecutor.schedule(() -> { }, new java.util.Date(System.currentTimeMillis() + 3600000L));
            quiet.add(future);
            return future;
        });
        return binder;
    }

    private String key(TableBinder binder) {
        return FormOptionsCacheAspect.getCacheKey(binder);
    }

    private void putEntry(String key) {
        entries.put(key, new org.joget.commons.util.DynamicCacheElement(new FormRowSet(), 60L));
    }

    private boolean hasEntry(String key) {
        return entries.containsKey(key);
    }

    private boolean cached(TableBinder binder) {
        return entries.containsKey(key(binder));
    }

    private static void waitFor(String what, Check check) throws Exception {
        long until = System.currentTimeMillis() + 10000;
        while (!check.ok()) {
            if (System.currentTimeMillis() > until) {
                throw new AssertionError("timed out waiting for " + what);
            }
            Thread.sleep(20);
        }
    }

    interface Check {
        boolean ok() throws Exception;
    }

    // no timeout: it would run the test on a thread without the app and profile set up here
    @Test
    public void missIsFilledInTheBackgroundAndTheNextReadIsServedFromTheCache() throws Throwable {
        TABLES.put("app_fd_status", "Open");
        TableBinder binder = quietSync(binder("status"));
        AtomicInteger direct = new AtomicInteger();
        assertEquals("Open", read(binder, direct));
        assertEquals(0, direct.get(), "the reader waited for the background load");
        assertTrue(cached(binder));
        int loads = LOADS.get();
        assertEquals("Open", read(binder, direct));
        assertEquals("Open", read(binder, direct));
        assertEquals(0, direct.get());
        assertEquals(loads, LOADS.get(), "served from the cache");
    }

    // no timeout: it would run the test on a thread without the app and profile set up here
    @Test
    public void readStartsTheBindersSync() throws Throwable {
        TABLES.put("app_fd_status", "Open");
        TableBinder binder = binder("status");
        read(binder);
        assertTrue(FormOptionsCacheAspect.isSyncScheduled(key(binder)));
    }

    // no timeout: it would run the test on a thread without the app and profile set up here
    @Test
    public void saveEvictsTheFormsOptionsReloadsThemAndWritesTheStamp() throws Throwable {
        TABLES.put("app_fd_status", "Open");
        TableBinder status = binder("status");
        TableBinder item = binder("item");
        TABLES.put("app_fd_item", "Pen");
        read(status);
        read(item);
        // the reload after the save waits until let go, so what the save itself evicted shows
        HOLD = new java.util.concurrent.CountDownLatch(1);
        save("status", "Closed");
        assertFalse(cached(status));
        HOLD.countDown();
        // the saving node shows the new label at once
        assertEquals("Closed", read(status));
        // the other form's options stay cached
        assertTrue(cached(item));
        final String row = FormOptionsAppStamp.rowId(FormOptionsCacheAspect.getCacheKeyPrefix());
        waitFor("the stamp write", () -> rows.values.containsKey(row));
        List<FormOptionsAppStamp.Line> lines = FormOptionsAppStamp.parse(rows.values.get(row));
        assertEquals(1, lines.size());
        assertEquals(Collections.singletonList(new FormOptionsAppStamp.Save("status", "app_fd_status")), lines.get(0).saves);
    }

    // no timeout: it would run the test on a thread without the app and profile set up here
    @Test
    public void saveOnAnotherNodeEvictsOnlyWhatItAffects() throws Throwable {
        TABLES.put("app_fd_status", "Open");
        TABLES.put("app_fd_item", "Pen");
        TableBinder status = quietSync(binder("status"));
        TableBinder item = quietSync(binder("item"));
        read(status);
        read(item);
        assertTrue(cached(status));
        assertTrue(cached(item));
        // another node saves the status form, and adds it to the app's stamp
        TABLES.put("app_fd_status", "Closed");
        final String row = FormOptionsAppStamp.rowId(FormOptionsCacheAspect.getCacheKeyPrefix());
        rows.update(row, FormOptionsAppStamp.property(FormOptionsCacheAspect.getCacheKeyPrefix()), current ->
                FormOptionsAppStamp.append(current, FormOptionsAppStamp.line("other", Collections.singleton(new FormOptionsAppStamp.Save("status", "app_fd_status")))));
        int loads = LOADS.get();
        // the next read looks at the stamp: the item options are still served from the cache
        assertEquals("Pen", read(item));
        assertEquals(loads, LOADS.get());
        assertFalse(cached(status));
        assertEquals("Closed", read(status));
        assertTrue(cached(item));
    }

    // no timeout: it would run the test on a thread without the app and profile set up here
    @Test
    public void readerThatMayNotReadTheStampHasTheStampThreadsCheckIt() throws Throwable {
        TABLES.put("app_fd_status", "Open");
        TableBinder status = quietSync(binder("status"));
        read(status);
        assertTrue(cached(status));
        // another node saves the status form
        final String app = FormOptionsCacheAspect.getCacheKeyPrefix();
        rows.update(FormOptionsAppStamp.rowId(app), FormOptionsAppStamp.property(app), current ->
                FormOptionsAppStamp.append(current, FormOptionsAppStamp.line("other", Collections.singleton(new FormOptionsAppStamp.Save("status", "app_fd_status")))));
        TABLES.put("app_fd_status", "Closed");
        // this reader may not read the stamp: it is served what is cached, and the stamp threads check.
        // Their read waits until the reader has been served, or they could evict first and the reader
        // load the new options itself
        rows.denied = Thread.currentThread();
        rows.gate = new java.util.concurrent.CountDownLatch(1);
        try {
            assertEquals("Open", read(status));
        } finally {
            rows.gate.countDown();
            rows.gate = null;
        }
        waitFor("the stamp threads' eviction", () -> !cached(status));
        assertFalse(FormOptionsCacheAspect.STAMP_HANDOFFS.contains(app));
        rows.denied = null;
        assertEquals("Closed", read(status));
    }

    // no timeout: it would run the test on a thread without the app and profile set up here
    @Test
    public void saveOnAnotherNodeEvictsTheKeysOfOtherVersions() throws Throwable {
        String app = FormOptionsCacheAspect.getCacheKeyPrefix();
        String otherVersion = app + "2::" + TableBinder.class.getName() + "::{\"formDefId\":\"item\"}";
        String sameVersionOtherForm = app + "1::" + TableBinder.class.getName() + "::{\"formDefId\":\"item\"}";
        putEntry(otherVersion);
        putEntry(sameVersionOtherForm);
        // another version may map the item form to the saved table
        FormOptionsCacheAspect.evictSavedElsewhere(AppUtil.getCache("org.joget.cache.FORM_OPTIONS_CACHE"), appDef,
                Collections.singleton(new FormOptionsAppStamp.Save("status", "focr_status")));
        assertFalse(hasEntry(otherVersion));
        assertTrue(hasEntry(sameVersionOtherForm));
    }

    // no timeout: it would run the test on a thread without the app and profile set up here
    @Test
    public void loadRunningWhenAnotherNodeSavesRunsAgain() throws Throwable {
        TableBinder status = binder("status");
        final String key = key(status);
        final java.util.concurrent.CountDownLatch loading = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch letGo = new java.util.concurrent.CountDownLatch(1);
        final AtomicInteger runs = new AtomicInteger();
        Thread loader = new Thread(() -> FormOptionsCacheAspect.runSync(key, () -> {
            if (runs.incrementAndGet() == 1) {
                loading.countDown();
                letGo.await(10, java.util.concurrent.TimeUnit.SECONDS);
            }
            return null;
        }));
        loader.start();
        assertTrue(loading.await(10, java.util.concurrent.TimeUnit.SECONDS));
        // the load may have read the rows before another node saved them
        FormOptionsCacheAspect.evictSavedElsewhere(AppUtil.getCache("org.joget.cache.FORM_OPTIONS_CACHE"), appDef,
                Collections.singleton(new FormOptionsAppStamp.Save("status", "focr_status")));
        letGo.countDown();
        loader.join(10000);
        assertEquals(2, runs.get());
    }

    // no timeout: it would run the test on a thread without the app and profile set up here
    @Test
    public void nodeNotInAClusterNeitherReadsNorWritesTheStamp() throws Throwable {
        FormOptionsAppStamp.force(Boolean.FALSE);
        TABLES.put("app_fd_status", "Open");
        TableBinder status = binder("status");
        read(status);
        save("status", "Closed");
        assertEquals("Closed", read(status));
        // the stamp thread has nothing to write; give it a moment to show it would have
        Thread.sleep(300);
        assertEquals(0, rows.reads.get());
        assertEquals(0, rows.writes.get());
    }

    // no timeout: it would run the test on a thread without the app and profile set up here
    @Test
    public void firstLoadOnANodeReadsTheStampOnceAndIsNotRunAgainByTheFirstCheck() throws Throwable {
        TABLES.put("app_fd_status", "Open");
        // another node has saved this app before
        final String app = FormOptionsCacheAspect.getCacheKeyPrefix();
        rows.update(FormOptionsAppStamp.rowId(app), FormOptionsAppStamp.property(app), current -> FormOptionsAppStamp.line("earlier", null));
        TableBinder status = quietSync(binder("status"));
        AtomicInteger direct = new AtomicInteger();
        assertEquals("Open", read(status, direct));
        assertEquals(0, direct.get());
        int loads = LOADS.get();
        read(status);
        read(status);
        assertEquals(loads, LOADS.get(), "no load ran again");
    }

    // no timeout: it would run the test on a thread without the app and profile set up here
    @Test
    public void optionsLoadedBeforeTheNodesFirstLookAtTheStampAreKept() throws Throwable {
        TABLES.put("app_fd_status", "Open");
        // another node has saved this app before
        final String app = FormOptionsCacheAspect.getCacheKeyPrefix();
        rows.update(FormOptionsAppStamp.rowId(app), FormOptionsAppStamp.property(app), current -> FormOptionsAppStamp.line("earlier", null));
        TableBinder status = quietSync(binder("status"));
        // the binder's sync loads first, as the one started when the binder is given its properties does
        FormOptionsCacheAspect.syncOptionsCache(key(status));
        assertTrue(cached(status));
        int loads = LOADS.get();
        // the node's first look at the stamp does not take those options for ones of unknown age
        AtomicInteger direct = new AtomicInteger();
        assertEquals("Open", read(status, direct));
        assertEquals(loads, LOADS.get());
        assertEquals(0, direct.get());
    }

    // no timeout: it would run the test on a thread without the app and profile set up here
    @Test
    public void firstLookDropsOptionsOfUnknownAgeButKeepsThoseLoadedFromTheStamp() throws Throwable {
        TABLES.put("app_fd_status", "Open");
        final String app = FormOptionsCacheAspect.getCacheKeyPrefix();
        // options cached while the node did not follow the stamp, such as before it joined the cluster
        String older = app + "1::" + TableBinder.class.getName() + "::{\"formDefId\":\"item\"}";
        putEntry(older);
        // another node has saved since
        rows.update(FormOptionsAppStamp.rowId(app), FormOptionsAppStamp.property(app), current -> FormOptionsAppStamp.line("other", null));
        // a sync of one binder loads from the stamp as it is now
        TableBinder status = quietSync(binder("status"));
        FormOptionsCacheAspect.syncOptionsCache(key(status));
        int loads = LOADS.get();
        // the node's first look: the older options go, the ones just loaded stay
        assertEquals("Open", read(status));
        assertFalse(hasEntry(older));
        assertEquals(loads, LOADS.get());
    }

    // no timeout: it would run the test on a thread without the app and profile set up here
    @Test
    public void loadRunningFromTheStampIsNotRunAgainByTheFirstLook() throws Throwable {
        TABLES.put("app_fd_status", "Open");
        final String app = FormOptionsCacheAspect.getCacheKeyPrefix();
        rows.update(FormOptionsAppStamp.rowId(app), FormOptionsAppStamp.property(app), current -> FormOptionsAppStamp.line("other", null));
        final TableBinder status = quietSync(binder("status"));
        final String key = key(status);
        HOLD = new java.util.concurrent.CountDownLatch(1);
        Thread loader = new Thread(() -> {
            HostManager.setCurrentProfile("default");
            AppUtil.setCurrentAppDefinition(appDef);
            FormOptionsCacheAspect.syncOptionsCache(key);
        });
        loader.start();
        assertTrue(HELD.tryAcquire(10, java.util.concurrent.TimeUnit.SECONDS));
        // the node's first look happens while that load runs
        FormOptionsAppStamp.check(app, new FormOptionsAppStamp.Evictor() {
            public void evictAll(boolean rerunLoading) {
                throw new AssertionError("not a first look");
            }

            public void evictSaved(Collection<FormOptionsAppStamp.Save> saves) {
                throw new AssertionError("not a first look");
            }

            public void evictUnlessFrom(String latest) {
                FormOptionsCacheAspect.evictUnlessLoadedFrom(AppUtil.getCache("org.joget.cache.FORM_OPTIONS_CACHE"), app, latest);
            }
        }, true);
        HOLD.countDown();
        loader.join(10000);
        assertEquals(1, LOADS.get(), "the load ran once");
        assertTrue(cached(status));
    }

    // no timeout: it would run the test on a thread without the app and profile set up here
    @Test
    public void binderThatCannotLoadShowsNoOptionsAndDoesNotFailThePage() throws Throwable {
        failing = true;
        TableBinder status = binder("status");
        AtomicInteger direct = new AtomicInteger();
        assertNull(read(status, direct));
        assertEquals(1, direct.get(), "the reader tried its own load");
    }

    // no timeout: it would run the test on a thread without the app and profile set up here
    @Test
    public void givingABinderItsPropertiesStartsItsSync() throws Throwable {
        TableBinder status = binder("status");
        ProceedingJoinPoint pjp = mock(ProceedingJoinPoint.class);
        when(pjp.getThis()).thenReturn(status);
        aspect.setProperties(pjp);
        final String key = key(status);
        waitFor("the sync to start", () -> FormOptionsCacheAspect.isSyncScheduled(key));
    }

    // no timeout: it would run the test on a thread without the app and profile set up here
    @Test
    public void stampTaskLeavesNoAppOnItsThread() throws Throwable {
        final String app = FormOptionsCacheAspect.getCacheKeyPrefix();
        FormOptionsAppStamp.changed(app, new FormOptionsAppStamp.Save("status", "app_fd_status"), true);
        FormOptionsCacheTask.forStampWrite(app).run();
        assertNull(AppUtil.getCurrentAppDefinition());
        assertEquals(1, rows.writes.get());
        AppUtil.setCurrentAppDefinition(appDef);
        FormOptionsCacheTask.forStampCheck(app, appDef).run();
        assertNull(AppUtil.getCurrentAppDefinition());
        AppUtil.setCurrentAppDefinition(appDef);
    }

    // a cache backed by a concurrent map
    static Cache cache(final Map<Object, Object> store) {
        return (Cache) Proxy.newProxyInstance(Cache.class.getClassLoader(), new Class[]{Cache.class}, new InvocationHandler() {
            public Object invoke(Object proxy, Method method, Object[] args) {
                String name = method.getName();
                if (name.equals("get")) {
                    return store.get(args[0]);
                }
                if (name.equals("put")) {
                    store.put(args[0], args[1]);
                    return null;
                }
                if (name.equals("remove") && args.length == 1) {
                    return store.remove(args[0]) != null;
                }
                if (name.equals("containsKey")) {
                    return store.containsKey(args[0]);
                }
                if (name.equals("iterator")) {
                    List<Cache.Entry> list = new ArrayList<Cache.Entry>();
                    for (final Map.Entry<Object, Object> e : store.entrySet()) {
                        list.add(entry(e.getKey(), e.getValue()));
                    }
                    return list.iterator();
                }
                if (name.equals("getName")) {
                    return "org.joget.cache.FORM_OPTIONS_CACHE";
                }
                if (name.equals("toString")) {
                    return "test cache";
                }
                if (name.equals("hashCode")) {
                    return System.identityHashCode(proxy);
                }
                if (name.equals("equals")) {
                    return proxy == args[0];
                }
                throw new UnsupportedOperationException(name);
            }
        });
    }

    private static Cache.Entry entry(final Object key, final Object value) {
        return (Cache.Entry) Proxy.newProxyInstance(Cache.Entry.class.getClassLoader(), new Class[]{Cache.Entry.class}, new InvocationHandler() {
            public Object invoke(Object proxy, Method method, Object[] args) {
                if (method.getName().equals("getKey")) {
                    return key;
                }
                if (method.getName().equals("getValue")) {
                    return value;
                }
                throw new UnsupportedOperationException(method.getName());
            }
        });
    }
}
