package org.joget.apps.app.dao;

import java.io.Serializable;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import javax.cache.Cache;
import javax.cache.CacheManager;
import net.sf.ehcache.Element;
import org.joget.apps.app.model.AbstractAppVersionedObject;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.PackageDefinition;
import org.joget.apps.app.service.AppUtil;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.LogUtil;
import org.hibernate.Hibernate;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

public class AppDefCache {
    /**
     * The name of the transactions {@link #loadForSharing} runs: what is loaded in one of them may
     * be shared, like what a DAO loads in a read transaction of its own.
     */
    static final String SHARED_LOAD = AppDefCache.class.getName() + ".loadForSharing";

    private static final int SHARED_LOADS_PER_PROFILE = 4;

    private Cache cache;
    // bounds how many loadForSharing calls run at once, per profile: one tenant with a slow
    // database cannot use up the copies of the others
    private final Map<String, Semaphore> sharedLoads = new ConcurrentHashMap<>();
    // app versions whose loadForSharing is failing, with when the failure was last logged in
    // full: at most once an hour per app version (saving the app does not re-arm it), at debug in
    // between, until a load works again
    private final Map<String, Long> sharingFailures = new ConcurrentHashMap<>();
    private static final long SHARING_FAILURE_LOG_INTERVAL_MS = 60L * 60L * 1000L;
    private static final int MAX_SHARING_FAILURES = 1000;
    
    // #2317: wrap in net.sf.ehcache.Cache (Joget's own JSR-107 shim, matching
    // EhCacheFactoryBean.getObject()) so MultiTenantPluginAspect's guards -- which match by
    // declaring type, not by name -- can see this cache at all; the raw JSR-107 provider object
    // cacheManager.getCache(..) alone returns is a different class the aspect's pointcuts never
    // match. Registered with UNDERSCORE_PREFIX_LONGEST_REAL_PROFILE_MATCH_SCOPE, matching this
    // class's own real key shape (removeAll(..) above: profile+"_"+appId+...) -- NOT the more
    // widely-shared LEGACY_UNDERSCORE_PREFIX_SCOPE (PlatformCacheRegistrar's own intended scope
    // for this cache's dormant "fluCache" bean-based registration path -- that path never fires
    // on 9.1 today because nothing wires this class's cache to that bean, so this class
    // self-registers its own field instead of depending on it): independent review (Sol) found
    // LEGACY_UNDERSCORE_PREFIX_SCOPE unconditionally denies the exemption whenever the CALLING
    // tenant's own profile name contains "_", which is common in practice (a Joget Cloud
    // profile is frequently exactly the tenant's underlying database name, e.g. "customer_eu"
    // -- confirmed via SetupServlet, which writes the admin-typed "Database Name" field straight
    // through with no character restriction beyond SecurityUtil.validateStringInput's
    // permissive regex, which explicitly allows "_") -- this would have newly broken every such
    // tenant's own AppDefCache writes (used directly by real third-party OSGi plugins, e.g.
    // addon_src's ai-designer GenerationPage.java, not just this platform's own code), where
    // before this session's fix (an unwrapped, unguarded raw cache) they always succeeded. See
    // ManagedCacheRegistry.UNDERSCORE_PREFIX_LONGEST_REAL_PROFILE_MATCH_SCOPE's own javadoc for
    // why it does not have this problem. Also registers the alias so
    // AppUtil.getCache("org.joget.cache.FLU_CACHE") returns this SAME governed instance instead
    // of falling through to a separate, ungoverned raw fetch.
    // Independent review (Sol) finding: constructs into a LOCAL variable and registers it BEFORE
    // assigning to the field -- see MultiTenantPluginAspect.appDefAndLongTermCacheSetterGuardCheck
    // and LongTermCache.setCacheManager's identical comment for why.
    public void setCacheManager(CacheManager cacheManager) {
        net.sf.ehcache.Cache wrapped = new net.sf.ehcache.Cache(cacheManager.getCache("org.joget.cache.FLU_CACHE"));
        // Read-scoped (not plain register): a restricted caller reaching this wrapper directly must
        // not read another tenant's app-definition entry. Every real key is "<profile>_<appId>_...",
        // matched by the LONGEST scope, so a tenant's own read passes through and AppDefCache rebuilds
        // from the DB on a redirected miss. Matches the fluCache alias registration in PlatformCacheRegistrar.
        org.joget.commons.util.ManagedCacheRegistry.registerReadScoped(wrapped,
                org.joget.commons.util.ManagedCacheRegistry.UNDERSCORE_PREFIX_LONGEST_REAL_PROFILE_MATCH_SCOPE);
        org.joget.commons.util.PlatformCacheRegistrar.registerAlias(wrapped);
        this.cache = wrapped;
    }
    
    protected CacheElement getCacheElement(String key, AppDefinition appDef) {
        Map<String, CacheElement> transactionValues = getTransactionValues(false);
        if (transactionValues != null) {
            CacheElement element = transactionValues.get(key);
            if (element != null && !isStale(element, appDef)) {
                return element;
            }
            transactionValues.remove(key);
        }
        CacheElement element = (CacheElement)cache.get(key);
        if (element != null) {
            if (isStale(element, appDef)) {
                cache.remove(key);
                LogUtil.debug(AppDefCache.class.getName(), key + " need to refresh.");
            } else {
                return element;
            }
        }
        return null;
    }

    private boolean isStale(CacheElement element, AppDefinition appDef) {
        return appDef.getDateModified() != null && element.creationTime < appDef.getDateModified().getTime();
    }
    
    public Object getObject(String key, AppDefinition appDef) {
        Object value = null;
        CacheElement element = getCacheElement(key, appDef);
        if (element != null) {
            value = element.value;
        }
        return value;
    }
    
    public void remove(String key, AppDefinition appDef) {
        Map<String, CacheElement> transactionValues = getTransactionValues(false);
        if (transactionValues != null) {
            transactionValues.remove(key);
        }
        CacheElement element = (CacheElement)cache.get(key);
        if (element != null) {
             cache.remove(key);
             LogUtil.debug(AppDefCache.class.getName(), key + " is removed.");
        }
    }
    
    public void removeAll(AppDefinition appDef) {
        String cacheKey = DynamicDataSourceManager.getCurrentProfile()+"_"+appDef.getAppId()+"_"+appDef.getVersion().toString()+"_";
        Map<String, CacheElement> transactionValues = getTransactionValues(false);
        if (transactionValues != null) {
            for (Iterator<String> i = transactionValues.keySet().iterator(); i.hasNext();) {
                if (i.next().startsWith(cacheKey)) {
                    i.remove();
                }
            }
        }
        for (Iterator i=cache.iterator(); i.hasNext();) {
            Cache.Entry entry = (Cache.Entry)i.next();
            if (entry.getKey().toString().startsWith(cacheKey)) {
                i.remove();
            }
        }
        LogUtil.debug(AppDefCache.class.getName(), "All caches with `"+cacheKey+"` prefix are removed.");
    }
    
    /**
     * Puts a value stamped with an explicit app modified time instead of wall-clock insertion time.
     * <p>
     * {@link #getCacheElement} treats an element as stale once {@code creationTime < dateModified}
     * of the {@link AppDefinition} passed on read. Stamping with {@link System#currentTimeMillis()}
     * (see {@link #put(String, Object, AppDefinition)}) leaves a race: a reader that loaded
     * pre-change data can repopulate the cache <em>after</em> an eviction, stamping the stale value
     * with a wall-clock time newer than the new {@code dateModified}, so it is never detected as
     * stale and outlives the change. Callers that know the modification time of the data actually
     * read should pass it here: a stale value then carries the old {@code dateModified} and is
     * evicted on the next read that sees the newer one.
     * </p>
     * <p>
     * Inside a transaction (other than one of {@link #loadForSharing}) the value is kept for that
     * transaction only, as the DAOs do with what they load there: it may be bound to the
     * transaction's session. A string, number or boolean is shared all the same. Outside a
     * transaction every value is shared with every thread, so it must not be bound to a session
     * that is still in use.
     * </p>
     * @param key cache key
     * @param value value to cache
     * @param appDef app definition the value belongs to
     */
    public void put(String key, Object value, AppDefinition appDef) {
        put(key, value, appDef, !isInOuterTransaction() || isSessionFree(value));
    }

    /**
     * True for a JDK value type that no session holds (null, String, Number, Boolean, Character),
     * so every thread may have it whoever put it.
     */
    private static boolean isSessionFree(Object value) {
        return value == null || value instanceof String || value instanceof Number || value instanceof Boolean
                || value instanceof Character;
    }

    /**
     * True if this thread is in a transaction other than a {@link #SHARED_LOAD} one: what it loaded
     * is bound to a session it goes on using, so it may not be shared.
     */
    private static boolean isInOuterTransaction() {
        return TransactionSynchronizationManager.isSynchronizationActive()
                && !SHARED_LOAD.equals(TransactionSynchronizationManager.getCurrentTransactionName());
    }

    private void putShared(String key, Object value, AppDefinition appDef) {
        CacheElement element = new CacheElement(key, value, appDef.getDateModified().getTime());
        Map<String, CacheElement> transactionValues = getTransactionValues(false);
        if (transactionValues != null) {
            transactionValues.remove(key);
        }
        cache.put(key, element);
        LogUtil.debug(AppDefCache.class.getName(), key + " is refreshed.");
    }

    /**
     * Puts a value for every thread, or, when it may not be shared, for the rest of the current
     * transaction only. A value loaded inside a transaction that goes on after the load (a form
     * submission, a workflow step) is bound to that transaction's session, which other threads must
     * not use while it does; keeping it for the transaction still saves loading it again there.
     * The transaction keeps it until it ends, or until it removes it or reads it with an app
     * definition modified later: a remove on another thread does not reach it.
     * <p>
     * A value that may be shared but is put inside a transaction (one of {@link #loadForSharing},
     * or a DAO's own read) reaches the other threads only once that transaction has committed,
     * detached from its session: until then the session is still open, and a thread that loaded
     * the app's lists through it would use it alongside the thread it belongs to. Detached, the
     * lists load through a session of their own (see AppDefinition). Until the commit the
     * transaction keeps the value as its own, and nothing is shared if it rolls back.
     * </p>
     * @param key cache key
     * @param value value to cache
     * @param appDef app definition the value belongs to
     * @param shared true if other threads may use the value
     */
    void put(String key, Object value, AppDefinition appDef, boolean shared) {
        if (shared) {
            TransactionValues transaction = isSessionFree(value) ? null : getTransaction(true);
            if (transaction == null) {
                putShared(key, value, appDef);
            } else {
                transaction.values.put(key, new CacheElement(key, value, appDef.getDateModified().getTime()));
                transaction.shareOnCommit.add(key);
                if (transaction.session == null) {
                    transaction.session = currentSession();
                }
            }
        } else {
            TransactionValues transaction = getTransaction(true);
            if (transaction != null) {
                transaction.values.put(key, new CacheElement(key, value, appDef.getDateModified().getTime()));
                // this value is for the transaction only, whatever was put for the key before
                transaction.shareOnCommit.remove(key);
            }
        }
    }

    /**
     * Runs a load in a read transaction of its own, so that what it loads can be shared, and
     * leaves the caller's transaction as it was. A DAO uses it after loading inside an outer
     * transaction, whose copy may not be shared: the load reads the app and definition again
     * through a session that nothing uses once it ends. This keeps sessions apart, not data: the
     * app's statements commit one by one, so the load sees what the outer transaction has written so
     * far, as any other reader does. It is skipped, and the value is just not shared yet, when four
     * such loads already run for the current profile or the load fails (a failed query inside it
     * throws, see AbstractAppVersionedObjectDao's find, so a failure is never shared as "not found").
     * @param load loads through the DAO, from the committed app definition it is given
     * @param appId the app
     * @param version the app version
     */
    void loadForSharing(java.util.function.Consumer<AppDefinition> load, String appId, Long version) {
        String profile = DynamicDataSourceManager.getCurrentProfile();
        Semaphore permits = sharedLoads.computeIfAbsent(profile == null ? "" : profile, p -> new Semaphore(SHARED_LOADS_PER_PROFILE));
        if (!permits.tryAcquire()) {
            return;
        }
        try {
            TransactionTemplate transaction = new TransactionTemplate(
                    (PlatformTransactionManager) AppUtil.getApplicationContext().getBean("transactionManager"));
            transaction.setName(SHARED_LOAD);
            transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            transaction.setReadOnly(true);
            transaction.executeWithoutResult(status -> {
                AppDefinition committed = ((AppDefinitionDao) AppUtil.getApplicationContext().getBean("appDefinitionDao")).loadVersion(appId, version);
                if (committed != null) {
                    load.accept(committed);
                }
            });
            if (!sharingFailures.isEmpty()) {
                sharingFailures.remove(profile + "_" + appId + "_" + version);
            }
        } catch (VirtualMachineError | ThreadDeath e) {
            throw e;
        } catch (Throwable e) {
            // best effort: the caller has its own copy, so no failure here (a plugin class that
            // cannot link, a failed query) may reach the caller's transaction
            String app = profile + "_" + appId + "_" + version;
            long now = System.currentTimeMillis();
            Long logged = sharingFailures.get(app);
            if (sharingFailures.size() >= MAX_SHARING_FAILURES && logged == null) {
                // bounded: forgetting when others were logged only logs them in full once more
                sharingFailures.clear();
            }
            if ((logged == null || now - logged >= SHARING_FAILURE_LOG_INTERVAL_MS)
                    && (logged == null ? sharingFailures.putIfAbsent(app, now) == null : sharingFailures.replace(app, logged, now))) {
                LogUtil.error(AppDefCache.class.getName(), e, "Could not load " + app + " for sharing; its definitions stay per transaction. Repeats within an hour are logged at debug.");
            } else {
                LogUtil.debug(AppDefCache.class.getName(), "Could not load " + app + " for sharing: " + e);
            }
        } finally {
            permits.release();
        }
    }

    /**
     * The package of an app, cached. The package is attached to the session the caller's app was
     * loaded in, which may still be in use (an outer transaction, a session that loads several
     * apps, a request's session handed to another thread), so it is shared only when loaded in a
     * {@link #SHARED_LOAD} transaction. Otherwise it is kept for the current transaction, if any,
     * and a copy is loaded for sharing.
     * @param appDef the app
     * @return null if the app has no package
     */
    public PackageDefinition getCachedPackageDefinition(AppDefinition appDef) {
        String cacheKey = DynamicDataSourceManager.getCurrentProfile()+"_"+appDef.getAppId()+"_"+Long.toString(appDef.getVersion())+"_PACKAGE";
        PackageDefinition packageDef = (PackageDefinition) getObject(cacheKey, appDef);
        if (packageDef == null) {
            packageDef = appDef.getPackageDefinition();
            if (packageDef != null) {
                boolean shared = SHARED_LOAD.equals(TransactionSynchronizationManager.getCurrentTransactionName());
                if (shared) {
                    Hibernate.initialize(packageDef.getAppDefinition());
                }
                put(cacheKey, packageDef, appDef, shared);
                if (!shared) {
                    loadForSharing(committed -> getCachedPackageDefinition(committed), appDef.getAppId(), appDef.getVersion());
                }
            }
        }
        return packageDef;
    }

    /**
     * The values kept for the current transaction. They are held by a synchronization registered
     * with it, which Spring drops on this thread when the transaction ends, and which is suspended
     * with it: a transaction started inside it has values of its own.
     * @param create true to start keeping values if none are kept yet
     * @return null if none are kept, or there is no transaction to keep them for
     */
    private Map<String, CacheElement> getTransactionValues(boolean create) {
        TransactionValues transaction = getTransaction(create);
        return transaction != null ? transaction.values : null;
    }

    private TransactionValues getTransaction(boolean create) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return null;
        }
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            if (synchronization instanceof TransactionValues && ((TransactionValues) synchronization).cache == this) {
                return (TransactionValues) synchronization;
            }
        }
        if (!create) {
            return null;
        }
        TransactionValues transactionValues = new TransactionValues(this);
        TransactionSynchronizationManager.registerSynchronization(transactionValues);
        return transactionValues;
    }

    private static class TransactionValues implements TransactionSynchronization {
        final AppDefCache cache;
        final Map<String, CacheElement> values = new HashMap<>();
        // keys of values to share once the transaction has committed, see put
        final Set<String> shareOnCommit = new LinkedHashSet<>();
        // the session they were loaded in: by the commit it is no longer bound to the thread
        Session session;

        TransactionValues(AppDefCache cache) {
            this.cache = cache;
        }

        @Override
        public void afterCommit() {
            if (shareOnCommit.isEmpty()) {
                return;
            }
            for (String key : shareOnCommit) {
                CacheElement element = values.get(key);
                if (element == null) {
                    // removed, or found stale, by the transaction itself
                    continue;
                }
                detach(session, element.value);
                cache.cache.put(key, element);
                LogUtil.debug(AppDefCache.class.getName(), key + " is refreshed.");
            }
        }
    }

    /**
     * The app session of the current transaction, which the DAOs load through; null if there is
     * none (no application context, a unit test).
     */
    private static Session currentSession() {
        try {
            return ((SessionFactory) AppUtil.getApplicationContext().getBean("appSessionFactory")).getCurrentSession();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Detaches a value about to be shared, and the app definition it belongs to, from the
     * session that loaded it, so that no other thread can reach that session through them.
     * Covers what the DAOs share: a definition, a package, an app resource, or a map of them.
     */
    private static void detach(Session session, Object value) {
        if (session == null || value == null) {
            return;
        }
        if (value instanceof Map) {
            for (Object entry : ((Map<?, ?>) value).values()) {
                detach(session, entry);
            }
            return;
        }
        Object app = null;
        if (value instanceof AbstractAppVersionedObject) {
            app = ((AbstractAppVersionedObject) value).getAppDefinition();
        } else if (value instanceof PackageDefinition) {
            app = ((PackageDefinition) value).getAppDefinition();
        }
        detachEntity(session, value);
        if (app != null) {
            detachEntity(session, app);
        }
    }

    private static void detachEntity(Session session, Object entity) {
        try {
            if (session.contains(entity)) {
                session.detach(entity);
            }
        } catch (RuntimeException e) {
            // not an entity, or already gone: nothing of it is held by the session
            LogUtil.debug(AppDefCache.class.getName(), "Not detached before sharing: " + e);
        }
    }

    class CacheElement {
        String key;
        Object value;
        long creationTime;
        
        public CacheElement(String key, Object value, long creationTime) {
            this.key = key;
            this.value = value;
            this.creationTime = creationTime;
        }
    }

    /**
     * Backward compatible method to get a cache element
     * @param key
     * @param appDef
     * @return 
     */
    public Element get(String key, AppDefinition appDef) {
        CacheElement element = getCacheElement(key, appDef);
        if (element != null) {
            if (element.value instanceof Element) {
                return (Element) element.value;
            } else {
                Element newValue = new Element(key, (Serializable) element.value);
                return newValue;
            }
        }
        return null;
    }
    
    /**
     * Backward compatible method to put a cache element
     * @param value
     * @param appDef 
     */
    public void put(Element value, AppDefinition appDef) {
        put(value.getKey(), value.getObjectValue(), appDef);
    }
}
