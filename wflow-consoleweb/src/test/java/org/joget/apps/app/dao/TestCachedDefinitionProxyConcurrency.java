package org.joget.apps.app.dao;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.hibernate.CacheMode;
import org.hibernate.Hibernate;
import org.hibernate.SessionFactory;
import org.hibernate.collection.spi.AbstractPersistentCollection;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.EventType;
import org.hibernate.event.spi.InitializeCollectionEventListener;
import org.hibernate.proxy.HibernateProxy;
import org.joget.apps.app.model.AbstractAppVersionedObject;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.PackageDefinition;
import org.joget.apps.app.model.UserviewDefinition;
import org.joget.apps.app.service.AppDevUtil;
import org.joget.apps.app.service.AppUtil;
import org.joget.commons.util.DynamicDataSourceManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Concurrent first reads of a cached definition must not break its app definition for good.
 *
 * <p>{@code UserviewDefinitionDao.loadById} caches the loaded definition in the shared
 * {@link AppDefCache}. Its {@code appDefinition} is a lazy Hibernate proxy, attached to the session
 * of the thread that loaded it, which stays open after that thread's transaction ends. Every thread
 * that reads the cached definition gets the same proxy. If several of them initialise it, they load
 * through one session at once, and the proxy can end up marked initialised
 * with no target: from then on every {@code getAppDefinition().getId()} throws
 * {@code ObjectNotFoundException} until the cache entry is replaced. On a server this is the login
 * page returning 500 for good after a burst of first requests. The app definition's own lazy
 * lists (its package, forms, plugin defaults, ...) are shared the same way and must also survive
 * concurrent first reads: loaded by several threads at once they fail, or corrupt the session they
 * load through and leak its connection.</p>
 *
 * <p>The first test loads the definition inside an outer transaction that stays open and keeps
 * using its session, as a form submission or a workflow step does, while {@link #THREADS} threads
 * read the definition, its app, and the app's package, forms and plugin defaults. A definition
 * loaded there must never reach another thread, since its session is still in use: other threads
 * get a copy loaded for sharing in a transaction of its own. The second only empties the caches and
 * lets the threads race, as a burst of first requests does; it hits the window only sometimes. Each
 * round ends with one more read on its own, which must work. The other tests check, without
 * racing, what those two rely on.</p>
 *
 * <p>Runs with the module's other database tests. For a longer run, raise
 * {@code -DcachedProxyConcurrency.rounds} (default 50) and {@code -DcachedProxyConcurrency.threads}
 * (default 16).</p>
 */
@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testAppsApplicationContext.xml"})
public class TestCachedDefinitionProxyConcurrency {

    private static final String APP_ID = "cachedProxyConcurrencyTest";
    private static final String USERVIEW_ID = "uv1";

    private static final int THREADS = Integer.getInteger("cachedProxyConcurrency.threads", 16);
    private static final int ROUNDS = Integer.getInteger("cachedProxyConcurrency.rounds", 50);

    private AppDefinition appDef;

    private DataSource dataSource() {
        return (DataSource) AppUtil.getApplicationContext().getBean("setupDataSource");
    }

    private AppDefinitionDao appDefinitionDao() {
        return (AppDefinitionDao) AppUtil.getApplicationContext().getBean("appDefinitionDao");
    }

    private UserviewDefinitionDao userviewDefinitionDao() {
        return (UserviewDefinitionDao) AppUtil.getApplicationContext().getBean("userviewDefinitionDao");
    }

    @BeforeEach
    public void seed() throws Exception {
        try (Connection c = dataSource().getConnection()) {
            clean(c);
            Timestamp ts = new Timestamp(System.currentTimeMillis() - 3600000L);
            try (PreparedStatement app = c.prepareStatement(
                        "INSERT INTO app_app (appId, appVersion, name, published, dateCreated, dateModified)"
                        + " VALUES (?, ?, ?, ?, ?, ?)");
                 PreparedStatement userview = c.prepareStatement(
                        "INSERT INTO app_userview (appId, appVersion, id, name, json, dateCreated, dateModified)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)")) {
                app.setString(1, APP_ID); app.setLong(2, 1L); app.setString(3, APP_ID); app.setBoolean(4, true);
                app.setTimestamp(5, ts); app.setTimestamp(6, ts);
                app.executeUpdate();
                userview.setString(1, APP_ID); userview.setLong(2, 1L); userview.setString(3, USERVIEW_ID);
                userview.setString(4, USERVIEW_ID); userview.setString(5, "{}");
                userview.setTimestamp(6, ts); userview.setTimestamp(7, ts);
                userview.executeUpdate();
            }
            try (PreparedStatement pkg = c.prepareStatement(
                        "INSERT INTO app_package (packageId, packageVersion, name, appId, appVersion, dateCreated, dateModified)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)")) {
                pkg.setString(1, APP_ID); pkg.setLong(2, 1L); pkg.setString(3, APP_ID); pkg.setString(4, APP_ID);
                pkg.setLong(5, 1L); pkg.setTimestamp(6, ts); pkg.setTimestamp(7, ts);
                pkg.executeUpdate();
            }
        }
        appDef = ((AppDefinitionDao) AppUtil.getApplicationContext().getBean("appDefinitionDao")).loadVersion(APP_ID, 1L);
    }

    @AfterEach
    public void cleanUp() throws Exception {
        emptyCaches();
        try (Connection c = dataSource().getConnection()) {
            clean(c);
        }
        org.apache.commons.io.FileUtils.deleteQuietly(new java.io.File(org.joget.commons.util.SetupManager.getBaseDirectory(), "app_src/" + APP_ID));
    }

    private void clean(Connection c) throws Exception {
        try (Statement s = c.createStatement()) {
            s.executeUpdate("DELETE FROM wf_audit_trail WHERE appId = '" + APP_ID + "'");
            s.executeUpdate("DELETE FROM app_package WHERE appId = '" + APP_ID + "'");
            s.executeUpdate("DELETE FROM app_userview WHERE appId = '" + APP_ID + "'");
            s.executeUpdate("DELETE FROM app_app WHERE appId = '" + APP_ID + "'");
        }
    }

    private void emptyCaches() {
        if (appDef != null) {
            ((AppDefCache) AppUtil.getApplicationContext().getBean("appFluCache")).removeAll(appDef);
        }
        ((SessionFactory) AppUtil.getApplicationContext().getBean("appSessionFactory")).getCache().evictAllRegions();
    }

    @Test
    public void readsWhileTheLoadingTransactionIsOpenLeaveTheCachedAppDefinitionUsable() throws Exception {
        final TransactionTemplate tx = (TransactionTemplate) AppUtil.getApplicationContext().getBean("transactionTemplate");
        Outcome outcome = new Outcome();
        for (int round = 0; round < ROUNDS; round++) {
            emptyCaches();
            final CountDownLatch loaded = new CountDownLatch(1);
            final CountDownLatch release = new CountDownLatch(1);
            final List<Throwable> loaderFailure = new CopyOnWriteArrayList<Throwable>();
            final AtomicInteger loaderQueries = new AtomicInteger();
            Thread loader = new Thread(() -> {
                try {
                    tx.execute(status -> {
                        userviewDefinitionDao().loadById(USERVIEW_ID, appDef);
                        loaded.countDown();
                        // keep using this transaction's session while the readers run
                        long until = System.currentTimeMillis() + 60000;
                        while (release.getCount() > 0 && System.currentTimeMillis() < until) {
                            appDefinitionDao().loadVersion(APP_ID, 1L);
                            userviewDefinitionDao().getList(appDef, null, null, null, null);
                            loaderQueries.incrementAndGet();
                        }
                        return null;
                    });
                } catch (Throwable e) {
                    loaderFailure.add(e);
                    loaded.countDown();
                }
            });
            loader.setDaemon(true);
            loader.start();
            try {
                assertTrue(loaded.await(60, TimeUnit.SECONDS), "round " + round + ": the loader did not load within 60s");
                assertEquals(Collections.<Throwable>emptyList(), loaderFailure, "round " + round + ": the loader failed");
                assertTrue(awaitQueriesAbove(loaderQueries, 0), "round " + round + ": the loader did not start querying");
                int queriesBefore = loaderQueries.get();
                readConcurrently(round, outcome);
                assertTrue(awaitQueriesAbove(loaderQueries, queriesBefore),
                        "round " + round + ": the loader must keep using its session while the readers run");
            } finally {
                release.countDown();
                loader.join(60000);
            }
            assertFalse(loader.isAlive(), "round " + round + ": the loader did not finish within 60s");
            assertEquals(Collections.<Throwable>emptyList(), loaderFailure, "round " + round + ": the loader failed");
            readAlone(outcome);
        }
        outcome.check("transaction held open");
    }

    @Test
    public void concurrentFirstReadsLeaveTheCachedAppDefinitionUsable() throws Exception {
        Outcome outcome = new Outcome();
        for (int round = 0; round < ROUNDS; round++) {
            emptyCaches();
            readConcurrently(round, outcome);
            readAlone(outcome);
        }
        outcome.check("free race");
    }

    private void readDefinition() {
        AppDefinition app = userviewDefinitionDao().loadById(USERVIEW_ID, appDef).getAppDefinition();
        assertEquals(APP_ID, app.getId());
        assertEquals(APP_ID, app.getPackageDefinition().getId());
        assertEquals(0, app.getFormDefinitionList().size());
        assertEquals(0, app.getPluginDefaultPropertiesList().size());
    }

    @Test
    public void definitionLoadedInsideAnOuterTransactionIsNotShared() {
        final TransactionTemplate tx = (TransactionTemplate) AppUtil.getApplicationContext().getBean("transactionTemplate");
        final AppDefCache cache = (AppDefCache) AppUtil.getApplicationContext().getBean("appFluCache");
        final String key = DynamicDataSourceManager.getCurrentProfile() + "_" + APP_ID + "_" + appDef.getVersion() + "_VIEW_" + USERVIEW_ID;
        final Object[] seenByAnotherThread = new Object[] {"not read"};
        emptyCaches();
        UserviewDefinition inside = tx.execute(status -> {
            UserviewDefinition loaded = userviewDefinitionDao().loadById(USERVIEW_ID, appDef);
            assertSame(loaded, cache.getObject(key, appDef), "the transaction gets its own load back");
            seenByAnotherThread[0] = readOnAnotherThread(cache, key);
            cache.remove(key, appDef);
            assertNull(cache.getObject(key, appDef), "a removed definition is gone for the transaction too");
            assertSame(loaded, userviewDefinitionDao().loadById(USERVIEW_ID, appDef));
            return loaded;
        });
        assertSharedCopy(inside, seenByAnotherThread[0]);
        UserviewDefinition outside = userviewDefinitionDao().loadById(USERVIEW_ID, appDef);
        assertSharedCopy(inside, outside);
        assertSame(outside, userviewDefinitionDao().loadById(USERVIEW_ID, appDef),
                "a definition loaded in its own transaction is cached");
    }

    /**
     * Other threads get a copy loaded for sharing, never the outer transaction's own one, and the
     * copy arrives with its app definition loaded.
     */
    private void assertSharedCopy(Object outerTransactionsOwn, Object shared) {
        assertTrue(shared instanceof AbstractAppVersionedObject, "another thread gets a copy loaded for sharing");
        assertNotSame(outerTransactionsOwn, shared, "another thread must not get the definition an outer transaction loaded");
        assertTrue(Hibernate.isInitialized(((AbstractAppVersionedObject) shared).getAppDefinition()));
    }

    @Test
    public void transactionLayerFollowsItsTransaction() {
        final PlatformTransactionManager manager = (PlatformTransactionManager) AppUtil.getApplicationContext().getBean("transactionManager");
        final AppDefCache cache = (AppDefCache) AppUtil.getApplicationContext().getBean("appFluCache");
        final String prefix = DynamicDataSourceManager.getCurrentProfile() + "_" + APP_ID + "_" + appDef.getVersion();
        final String viewKey = prefix + "_VIEW_" + USERVIEW_ID;
        final String packageKey = prefix + "_PACKAGE";
        TransactionTemplate write = new TransactionTemplate(manager);
        write.setName(UserviewDefinitionDaoImpl.class.getName() + ".add");
        TransactionTemplate inner = new TransactionTemplate(manager);
        inner.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        emptyCaches();
        final PackageDefinition[] packages = new PackageDefinition[1];
        write.execute(status -> {
            UserviewDefinition loaded = userviewDefinitionDao().loadById(USERVIEW_ID, appDef);
            assertSharedCopy(loaded, readOnAnotherThread(cache, viewKey));
            assertSame(loaded, cache.getObject(viewKey, appDef));
            inner.execute(innerStatus -> {
                assertSharedCopy(loaded, cache.getObject(viewKey, appDef));
                return null;
            });
            assertSame(loaded, cache.getObject(viewKey, appDef), "the outer layer is back after the inner transaction");
            cache.removeAll(appDef);
            assertNull(cache.getObject(viewKey, appDef), "removeAll clears the layer");
            userviewDefinitionDao().loadById(USERVIEW_ID, appDef);
            cache.put(viewKey, "replacement", appDef);
            assertEquals("replacement", cache.getObject(viewKey, appDef), "a put replaces the transaction's value");
            assertEquals("replacement", cache.get(viewKey, appDef).getObjectValue());
            cache.remove(viewKey, appDef);

            packages[0] = appDef.getCachedPackageDefinition();
            assertSame(packages[0], cache.getObject(packageKey, appDef), "the package is kept for the transaction");
            Object sharedPackage = readOnAnotherThread(cache, packageKey);
            assertTrue(sharedPackage instanceof PackageDefinition, "another thread gets a package loaded for sharing");
            assertNotSame(packages[0], sharedPackage, "another thread must not get the package an outer transaction loaded");
            return null;
        });
        assertNull(cache.getObject(viewKey, appDef));
        Object sharedPackage = cache.getObject(packageKey, appDef);
        assertNotSame(packages[0], sharedPackage);
        assertTrue(Hibernate.isInitialized(((PackageDefinition) sharedPackage).getAppDefinition()));
    }

    @Test
    public void definitionLoadedInsideAWorkflowTransactionIsNotShared() {
        final AppDefCache cache = (AppDefCache) AppUtil.getApplicationContext().getBean("appFluCache");
        final String viewKey = DynamicDataSourceManager.getCurrentProfile() + "_" + APP_ID + "_" + appDef.getVersion() + "_VIEW_" + USERVIEW_ID;
        TransactionTemplate workflow = new TransactionTemplate((PlatformTransactionManager) AppUtil.getApplicationContext().getBean("transactionManager"));
        workflow.setName("org.joget.workflow.model.service.WorkflowManagerImpl.processStart");
        emptyCaches();
        Object[] loadedAndSeen = workflow.execute(status -> new Object[] {
            userviewDefinitionDao().loadById(USERVIEW_ID, appDef), readOnAnotherThread(cache, viewKey)});
        assertSharedCopy(loadedAndSeen[0], loadedAndSeen[1]);
    }

    /**
     * The XML writers write from a copy: the shared app, read by other threads meanwhile, never
     * has a list or date taken away, not even for a moment.
     */
    @Test
    public void writingTheXmlNeverChangesTheSharedApp() throws Exception {
        final AppDefinition app = (AppDefinition) unproxied(appDef);
        assertEquals(1, app.getUserviewDefinitionList().size());
        final java.util.Date modified = app.getDateModified();
        final AtomicInteger seenChanged = new AtomicInteger();
        final java.util.concurrent.atomic.AtomicBoolean writing = new java.util.concurrent.atomic.AtomicBoolean(true);
        Thread reader = new Thread(() -> {
            while (writing.get()) {
                if (app.getUserviewDefinitionList() == null || app.getDateModified() == null
                        || app.getPackageDefinition() == null || app.getPackageDefinition().getVersion() == null) {
                    seenChanged.incrementAndGet();
                }
            }
        });
        reader.setDaemon(true);
        reader.start();
        try {
            for (int i = 0; i < 200; i++) {
                assertNotNull(AppDevUtil.getAppDefinitionXml(app));
                assertNotNull(AppDevUtil.getAppConfigXml(app));
            }
        } finally {
            writing.set(false);
            reader.join(30000);
        }
        assertEquals(0, seenChanged.get(), "a reader saw the app changed while its XML was written");
        assertSame(modified, app.getDateModified());
        assertEquals(1, app.getUserviewDefinitionList().size());
    }

    /**
     * A list that is loaded is read without the app's lock, so a slow first load of another list
     * (a big app, a stalled database) holds up only the readers of lists not loaded yet. The stall
     * is a listener that runs at the end of the forms list's load, still inside the lock.
     */
    @Test
    public void aLoadedListIsReadWhileAnotherListLoads() throws Exception {
        emptyCaches();
        final AppDefinition app = (AppDefinition) unproxied(appDefinitionDao().loadVersion(APP_ID, 1L));
        assertEquals(1, app.getUserviewDefinitionList().size());
        assertFalse(Hibernate.isInitialized(rawList(app, "formDefinitionList")));
        final CountDownLatch loading = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        Thread slow;
        stallLoadsOf = app;
        stallRole = "formDefinitionList";
        stallStarted = loading;
        stallUntil = release;
        try {
            recordListLoads();
            slow = new Thread(app::getFormDefinitionList);
            slow.setDaemon(true);
            slow.start();
            assertTrue(loading.await(30, TimeUnit.SECONDS), "the slow load must start");
            long start = System.nanoTime();
            assertEquals(1, app.getUserviewDefinitionList().size());
            long waitedMs = (System.nanoTime() - start) / 1000000L;
            assertTrue(waitedMs < 1000, "a loaded list must not wait for another list's load (waited " + waitedMs + " ms)");
            assertTrue(slow.isAlive(), "the slow load is still holding the lock");
        } finally {
            release.countDown();
            stallLoadsOf = null;
        }
        slow.join(30000);
        assertTrue(Hibernate.isInitialized(rawList(app, "formDefinitionList")));
    }

    /**
     * A copy loaded for sharing whose query fails is not shared: before, the failed query became
     * "not found" and that was what every thread then read.
     */
    @Test
    public void aCopyWhoseQueryFailsIsNotShared() {
        final AppDefCache cache = (AppDefCache) AppUtil.getApplicationContext().getBean("appFluCache");
        final String key = DynamicDataSourceManager.getCurrentProfile() + "_" + APP_ID + "_1_FAILED_COPY";
        final UserviewDefinitionDao dao = userviewDefinitionDao();
        // outside a copy, a failed query is "not found", as it always was
        assertNull(dao.find("and noSuchProperty = ?", new Object[] {"x"}, appDef, null, null, 0, 1));
        TransactionTemplate outer = new TransactionTemplate((PlatformTransactionManager) AppUtil.getApplicationContext().getBean("transactionManager"));
        outer.execute(status -> {
            cache.loadForSharing(app -> cache.put(key, dao.find("and noSuchProperty = ?", new Object[] {"x"}, app, null, null, 0, 1), app, true),
                    APP_ID, 1L);
            return null;
        });
        assertNull(cache.get(key, appDef), "the failed copy must not be shared");
    }

    /**
     * The copy is best effort: whatever it throws, an Error included, stays out of the caller's
     * transaction, which goes on and commits.
     */
    @Test
    public void aCopyThatThrowsAnErrorLeavesTheCallersTransactionAlone() {
        final AppDefCache cache = (AppDefCache) AppUtil.getApplicationContext().getBean("appFluCache");
        TransactionTemplate outer = new TransactionTemplate((PlatformTransactionManager) AppUtil.getApplicationContext().getBean("transactionManager"));
        String result = outer.execute(status -> {
            cache.loadForSharing(app -> {
                throw new LinkageError("a plugin class that cannot link");
            }, APP_ID, 1L);
            return appDefinitionDao().loadVersion(APP_ID, 1L).getName();
        });
        assertEquals(APP_ID, result);
    }

    /**
     * Outside any transaction, the caller's package is not shared either: the caller's app may
     * come from a session that is still in use (one that loads several apps, a request's session
     * handed to another thread). A copy loaded for sharing is.
     */
    @Test
    public void packageReadOutsideATransactionIsSharedAsACopy() {
        final AppDefCache cache = (AppDefCache) AppUtil.getApplicationContext().getBean("appFluCache");
        final String packageKey = DynamicDataSourceManager.getCurrentProfile() + "_" + APP_ID + "_" + appDef.getVersion() + "_PACKAGE";
        emptyCaches();
        AppDefinition app = appDefinitionDao().loadVersion(APP_ID, 1L);
        PackageDefinition own = app.getCachedPackageDefinition();
        assertNotNull(own);
        Object shared = cache.getObject(packageKey, app);
        assertTrue(shared instanceof PackageDefinition, "a copy is loaded for sharing");
        assertNotSame(own, shared, "the caller's own package must not be shared");
        assertTrue(Hibernate.isInitialized(((PackageDefinition) shared).getAppDefinition()));
    }

    /**
     * The public put follows the same rule as the DAOs: inside a transaction a value is kept for
     * that transaction, outside one it is shared. A string, which no session holds, is shared
     * either way.
     */
    @Test
    public void publicPutInsideATransactionIsKeptForThatTransaction() {
        final AppDefCache cache = (AppDefCache) AppUtil.getApplicationContext().getBean("appFluCache");
        final String key = DynamicDataSourceManager.getCurrentProfile() + "_" + APP_ID + "_1_PLUGIN_VALUE";
        final String stringKey = key + "_STRING";
        final java.util.ArrayList<String> inside = new java.util.ArrayList<>(Collections.singletonList("inside"));
        final java.util.ArrayList<String> outside = new java.util.ArrayList<>(Collections.singletonList("outside"));
        TransactionTemplate outer = new TransactionTemplate((PlatformTransactionManager) AppUtil.getApplicationContext().getBean("transactionManager"));
        outer.execute(status -> {
            cache.put(key, inside, appDef);
            assertSame(inside, cache.getObject(key, appDef));
            assertNull(readOnAnotherThread(cache, key), "another thread must not get it");
            cache.put(stringKey, "a string", appDef);
            assertEquals("a string", readOnAnotherThread(cache, stringKey), "a string is shared");
            return null;
        });
        assertNull(cache.getObject(key, appDef), "it ends with the transaction");
        cache.put(key, outside, appDef);
        assertEquals(outside, readOnAnotherThread(cache, key));
        cache.remove(key, appDef);
        cache.remove(stringKey, appDef);
    }

    /**
     * A failing app version is logged in full once: saving the app (which removes its entries)
     * does not re-arm the full log, and a load that works again forgets the failure. Copies are
     * limited per profile: one profile using up its permits does not stop another's copy.
     */
    @Test
    public void copyBudgetIsPerProfileAndFailuresAreForgottenOnSuccess() throws Exception {
        final AppDefCache cache = (AppDefCache) AppUtil.getApplicationContext().getBean("appFluCache");
        TransactionTemplate outer = new TransactionTemplate((PlatformTransactionManager) AppUtil.getApplicationContext().getBean("transactionManager"));
        outer.execute(status -> {
            cache.loadForSharing(app -> {
                throw new IllegalStateException("copy fails");
            }, APP_ID, 1L);
            return null;
        });
        java.lang.reflect.Field failuresField = AppDefCache.class.getDeclaredField("sharingFailures");
        failuresField.setAccessible(true);
        Map<?, ?> failures = (Map<?, ?>) failuresField.get(cache);
        String app = DynamicDataSourceManager.getCurrentProfile() + "_" + APP_ID + "_1";
        assertTrue(failures.containsKey(app));
        Object loggedAt = failures.get(app);
        cache.removeAll(appDef);
        assertEquals(loggedAt, failures.get(app), "saving the app must not re-arm the full log");
        outer.execute(status -> {
            cache.loadForSharing(committed -> { }, APP_ID, 1L);
            return null;
        });
        assertFalse(failures.containsKey(app), "a load that works again forgets the failure");

        java.lang.reflect.Field loadsField = AppDefCache.class.getDeclaredField("sharedLoads");
        loadsField.setAccessible(true);
        Map<?, ?> loads = (Map<?, ?>) loadsField.get(cache);
        String profile = DynamicDataSourceManager.getCurrentProfile();
        java.util.concurrent.Semaphore own = (java.util.concurrent.Semaphore) loads.get(profile == null ? "" : profile);
        assertNotNull(own, "the budget is kept per profile");
        int drained = own.drainPermits();
        try {
            final java.util.concurrent.atomic.AtomicInteger ran = new java.util.concurrent.atomic.AtomicInteger();
            outer.execute(status -> {
                cache.loadForSharing(committed -> ran.incrementAndGet(), APP_ID, 1L);
                return null;
            });
            assertEquals(0, ran.get(), "no copy once the profile's permits are used up");
            String other = "otherProfileBudget";
            org.joget.commons.util.HostManager.setCurrentProfile(other);
            try {
                // a profile of its own is not held up by the first one's used-up permits
                ((Map<String, java.util.concurrent.Semaphore>) loads).remove(other);
                cache.loadForSharing(committed -> { }, "noSuchApp", 1L);
                java.util.concurrent.Semaphore otherBudget = (java.util.concurrent.Semaphore) loads.get(other);
                assertNotNull(otherBudget);
                assertNotSame(own, otherBudget, "each profile has its own permits");
                assertEquals(4, otherBudget.availablePermits());
            } finally {
                org.joget.commons.util.HostManager.setCurrentProfile(profile);
                ((Map<String, java.util.concurrent.Semaphore>) loads).remove(other);
            }
        } finally {
            own.release(drained);
        }
    }

    // the cache mode of each load of a list of listLoadsOf while a test records them, and a load of
    // stallRole of stallLoadsOf held until stallUntil; the listener stays registered with each
    // session factory it was added to (Hibernate has no way to remove one), doing nothing between tests
    private static volatile AppDefinition stallLoadsOf;
    private static volatile String stallRole;
    private static volatile CountDownLatch stallStarted;
    private static volatile CountDownLatch stallUntil;
    private static volatile List<CacheMode> listLoads;
    private static volatile AppDefinition listLoadsOf;
    private static final Set<Object> listLoadsRecordedBy = Collections.newSetFromMap(new IdentityHashMap<>());

    private static synchronized void recordListLoads() {
        SessionFactoryImplementor factory = ((SessionFactory) AppUtil.getApplicationContext().getBean("appSessionFactory")).unwrap(SessionFactoryImplementor.class);
        if (listLoadsRecordedBy.add(factory)) {
            factory.getServiceRegistry().getService(EventListenerRegistry.class).getEventListenerGroup(EventType.INIT_COLLECTION)
                    .appendListener((InitializeCollectionEventListener) event -> {
                        List<CacheMode> loads = listLoads;
                        // a list whose session was gone loads through a session that does not
                        // hold its owner: the list itself still knows it
                        Object owner = event.getAffectedOwnerOrNull() != null ? event.getAffectedOwnerOrNull() : event.getCollection().getOwner();
                        if (loads != null && owner == listLoadsOf) {
                            loads.add(event.getSession().getCacheMode());
                        }
                        if (stallLoadsOf != null && owner == stallLoadsOf
                                && event.getCollection().getRole().endsWith("." + stallRole)) {
                            stallStarted.countDown();
                            try {
                                stallUntil.await(30, TimeUnit.SECONDS);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        }
                    });
        }
    }

    private List<CacheMode> listLoads(AppDefinition app, Runnable reads) throws Exception {
        recordListLoads();
        List<CacheMode> loads = new CopyOnWriteArrayList<>();
        listLoadsOf = (AppDefinition) unproxied(app);
        listLoads = loads;
        try {
            reads.run();
        } finally {
            listLoads = null;
            listLoadsOf = null;
        }
        return loads;
    }

    /**
     * A list getter holds the app definition's lock while it loads, so the load must not wait
     * for a lock another transaction holds, which a clustered second-level cache takes on what a
     * transaction reads: the list is loaded from the database, and the session gets its cache
     * mode back.
     */
    @Test
    public void listsLoadFromTheDatabaseNotTheSecondLevelCache() throws Exception {
        emptyCaches();
        AppDefinition app = appDefinitionDao().loadVersion(APP_ID, 1L);
        Collection<?> raw = (Collection<?>) rawList(app, "userviewDefinitionList");
        assertFalse(Hibernate.isInitialized(raw));
        // the loading transaction has ended and its session with it: the list loads through a
        // session opened for the load
        assertNull(((AbstractPersistentCollection<?>) raw).getSession());
        List<CacheMode> loads = listLoads(app, () -> assertEquals(1, app.getUserviewDefinitionList().size()));
        assertEquals(Collections.singletonList(CacheMode.IGNORE), loads, "the list is loaded once, past the second-level cache");
        assertTrue(Hibernate.isInitialized(raw));
        assertNull(((AbstractPersistentCollection<?>) raw).getSession(), "the list is left detached again");
    }

    /**
     * The same inside a transaction, where the list still has its session: the session is used
     * for the load and gets its cache mode back.
     */
    @Test
    public void listsLoadFromTheDatabaseThroughTheirOwnSessionInsideATransaction() throws Exception {
        emptyCaches();
        TransactionTemplate transaction = new TransactionTemplate(
                (PlatformTransactionManager) AppUtil.getApplicationContext().getBean("transactionManager"));
        transaction.executeWithoutResult(status -> {
            try {
                AppDefinition app = appDefinitionDao().loadVersion(APP_ID, 1L);
                Collection<?> raw = (Collection<?>) rawList(app, "userviewDefinitionList");
                assertFalse(Hibernate.isInitialized(raw));
                SharedSessionContractImplementor session = ((AbstractPersistentCollection<?>) raw).getSession();
                assertNotNull(session, "inside the transaction the list has its session");
                CacheMode before = session.getCacheMode();
                List<CacheMode> loads = listLoads(app, () -> assertEquals(1, app.getUserviewDefinitionList().size()));
                assertEquals(Collections.singletonList(CacheMode.IGNORE), loads, "the list is loaded once, past the second-level cache");
                assertEquals(before, session.getCacheMode());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    /**
     * Writing the app's XML holds the same lock, and the XML writer reads the list fields itself:
     * the lists it keeps must be loaded the same way.
     */
    @Test
    public void appXmlLoadsItsListsFromTheDatabase() throws Exception {
        emptyCaches();
        AppDefinition app = appDefinitionDao().loadVersion(APP_ID, 1L);
        List<CacheMode> loads = listLoads(app, () -> assertNotNull(AppDevUtil.getAppDefinitionXml(app)));
        assertFalse(loads.isEmpty(), "the XML loads lists");
        assertEquals(Collections.nCopies(loads.size(), CacheMode.IGNORE), loads, "every list is loaded past the second-level cache");
    }

    /**
     * The same for the app's config XML, which keeps other lists.
     */
    @Test
    public void appConfigXmlLoadsItsListsFromTheDatabase() throws Exception {
        emptyCaches();
        AppDefinition app = appDefinitionDao().loadVersion(APP_ID, 1L);
        List<CacheMode> loads = listLoads(app, () -> assertNotNull(AppDevUtil.getAppConfigXml(app)));
        assertFalse(loads.isEmpty(), "the config XML loads lists");
        assertEquals(Collections.nCopies(loads.size(), CacheMode.IGNORE), loads, "every list is loaded past the second-level cache");
    }

    /**
     * The getters load the lists, so Hibernate must not go through them: saving an app must leave
     * the lists nobody read unloaded.
     */
    @Test
    public void savingAnAppLeavesItsUnreadListsUnloaded() throws Exception {
        emptyCaches();
        TransactionTemplate save = new TransactionTemplate((PlatformTransactionManager) AppUtil.getApplicationContext().getBean("transactionManager"));
        AppDefinition app = save.execute(status -> {
            AppDefinition loaded = appDefinitionDao().loadVersion(APP_ID, 1L);
            loaded.setDescription("saved");
            appDefinitionDao().saveOrUpdate(loaded);
            return loaded;
        });
        for (String list : new String[] {"formDefinitionList", "datalistDefinitionList", "userviewDefinitionList", "builderDefinitionList"}) {
            assertFalse(Hibernate.isInitialized(rawList(app, list)), list + " must stay unloaded");
        }
        assertEquals("saved", appDefinitionDao().loadVersion(APP_ID, 1L).getDescription());
    }

    private static Object unproxied(Object object) {
        return object instanceof HibernateProxy ? ((HibernateProxy) object).getHibernateLazyInitializer().getImplementation() : object;
    }

    private static Object rawList(AppDefinition app, String name) throws Exception {
        java.lang.reflect.Field field = AppDefinition.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(unproxied(app));
    }

    private static boolean awaitQueriesAbove(AtomicInteger queries, int count) throws InterruptedException {
        long until = System.currentTimeMillis() + 30000;
        while (queries.get() <= count && System.currentTimeMillis() < until) {
            Thread.sleep(5);
        }
        return queries.get() > count;
    }

    private Object readOnAnotherThread(final AppDefCache cache, final String key) {
        final Object[] seen = new Object[] {"not read"};
        Thread other = new Thread(() -> seen[0] = cache.getObject(key, appDef));
        other.start();
        try {
            other.join(30000);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return seen[0];
    }

    @Test
    public void aSharedLoadReachesOtherThreadsOnlyOnceCommittedAndDetached() throws Exception {
        final AppDefCache cache = (AppDefCache) AppUtil.getApplicationContext().getBean("appFluCache");
        final String key = DynamicDataSourceManager.getCurrentProfile() + "_" + APP_ID + "_" + appDef.getVersion() + "_VIEW_" + USERVIEW_ID;
        final Object[] seenInside = new Object[] {"not read"};
        final Object[] keptInside = new Object[] {"not read"};
        final Object[] seenAtCommit = new Object[] {"not read"};
        final Object[] listSessionAtCommit = new Object[] {"not read"};
        final boolean[] loadingSessionOpenAtCommit = new boolean[1];
        emptyCaches();
        cache.loadForSharing(committed -> {
            userviewDefinitionDao().loadById(USERVIEW_ID, committed);
            keptInside[0] = cache.getObject(key, committed);
            seenInside[0] = readOnAnotherThread(cache, key);
            final org.hibernate.Session loading = ((SessionFactory) AppUtil.getApplicationContext().getBean("appSessionFactory")).getCurrentSession();
            // registered after the cache's own: runs once the value is shared, before the loading session closes
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    loadingSessionOpenAtCommit[0] = loading.isOpen();
                    seenAtCommit[0] = readOnAnotherThread(cache, key);
                    listSessionAtCommit[0] = seenAtCommit[0] instanceof UserviewDefinition ? packageListSession((UserviewDefinition) seenAtCommit[0]) : "no value";
                }
            });
        }, APP_ID, appDef.getVersion());
        assertNotNull(keptInside[0], "the loading transaction keeps its value until it commits");
        assertNull(seenInside[0], "another thread must not get the value while the transaction that loaded it runs");
        assertTrue(loadingSessionOpenAtCommit[0], "the check below must run while the loading session is still open");
        assertSame(keptInside[0], seenAtCommit[0], "once committed, the value is shared");
        assertNull(listSessionAtCommit[0], "a shared app's lists must not be attached to the session that loaded them");
        assertEquals(APP_ID, ((UserviewDefinition) seenAtCommit[0]).getAppDefinition().getPackageDefinition().getId());
    }

    private static Object packageListSession(UserviewDefinition definition) {
        try {
            AppDefinition app = (AppDefinition) Hibernate.unproxy(definition.getAppDefinition());
            java.lang.reflect.Field field = AppDefinition.class.getDeclaredField("packageDefinitionList");
            field.setAccessible(true);
            Object list = field.get(app);
            if (!(list instanceof AbstractPersistentCollection) || Hibernate.isInitialized(list)) {
                return "the list must still be lazy for this test to show anything";
            }
            return ((AbstractPersistentCollection<?>) list).getSession();
        } catch (ReflectiveOperationException e) {
            return e.toString();
        }
    }

    @Test
    public void cachedDefinitionArrivesWithItsAppDefinitionLoaded() {
        emptyCaches();
        Object app = userviewDefinitionDao().loadById(USERVIEW_ID, appDef).getAppDefinition();
        assertTrue(Hibernate.isInitialized(app), "the app definition must be loaded before the definition is shared");
    }

    private void readConcurrently(int round, final Outcome outcome) throws InterruptedException {
        final CyclicBarrier barrier = new CyclicBarrier(THREADS);
        final CountDownLatch done = new CountDownLatch(THREADS);
        for (int t = 0; t < THREADS; t++) {
            Thread reader = new Thread(() -> {
                try {
                    barrier.await(30, TimeUnit.SECONDS);
                    readDefinition();
                } catch (Throwable e) {
                    outcome.concurrentFailures.add(e);
                } finally {
                    done.countDown();
                }
            });
            reader.setDaemon(true);
            reader.start();
        }
        assertTrue(done.await(60, TimeUnit.SECONDS), "round " + round + " did not finish within 60s");
    }

    private void readAlone(Outcome outcome) {
        try {
            readDefinition();
        } catch (Throwable e) {
            outcome.brokenRounds++;
            if (outcome.firstBroken == null) {
                outcome.firstBroken = e;
            }
        }
    }

    private static class Outcome {
        final List<Throwable> concurrentFailures = new CopyOnWriteArrayList<Throwable>();
        int brokenRounds;
        Throwable firstBroken;

        void check(String test) {
            Map<String, Integer> kinds = new TreeMap<String, Integer>();
            for (Throwable e : concurrentFailures) {
                Throwable root = e;
                while (root.getCause() != null && root.getCause() != root) {
                    root = root.getCause();
                }
                String message = String.valueOf(root.getMessage()).replaceAll("\\(conn=[0-9]+\\) ", "");
                kinds.merge(root.getClass().getName() + ": " + message.substring(0, Math.min(80, message.length())), 1, Integer::sum);
            }
            System.out.println("[cached definition proxy, " + test + "] " + ROUNDS + " rounds x " + THREADS + " threads: "
                    + concurrentFailures.size() + " concurrent reads failed, " + brokenRounds
                    + " rounds left the cached definition broken; failure kinds: " + kinds);
            if (!concurrentFailures.isEmpty()) {
                concurrentFailures.get(0).printStackTrace();
            }
            if (firstBroken != null) {
                firstBroken.printStackTrace();
            }
            assertEquals(0, brokenRounds, "rounds after which a single read of the cached definition still failed");
            assertEquals(0, concurrentFailures.size(), "concurrent reads that failed");
        }
    }
}
