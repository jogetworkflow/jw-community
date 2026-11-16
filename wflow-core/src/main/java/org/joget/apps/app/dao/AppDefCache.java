package org.joget.apps.app.dao;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import net.sf.ehcache.Cache;
import net.sf.ehcache.Element;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.service.AppUtil;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.LogUtil;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionCallbackWithoutResult;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationAdapter;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.TransactionStatus;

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

    public void setCacheObject(Cache cache) {
        this.cache = cache;
    }

    public Element get(String key, AppDefinition appDef) {
        Map<String, Element> transactionValues = getTransactionValues(false);
        if (transactionValues != null) {
            Element element = transactionValues.get(key);
            if (element != null && !isStale(element, appDef)) {
                return element;
            }
            transactionValues.remove(key);
        }
        Element element = cache.get(key);
        if (element != null && isStale(element, appDef)) {
            cache.remove(key);
            LogUtil.debug(AppDefCache.class.getName(), key + " need to refresh.");
            element = null;
        }
        return element;
    }

    private static boolean isStale(Element element, AppDefinition appDef) {
        return appDef.getDateModified() != null && element.getCreationTime() < appDef.getDateModified().getTime();
    }

    public void remove(String key, AppDefinition appDef) {
        Map<String, Element> transactionValues = getTransactionValues(false);
        if (transactionValues != null) {
            transactionValues.remove(key);
        }
        Element element = cache.get(key);
        if (element != null) {
             cache.remove(key);
             LogUtil.debug(AppDefCache.class.getName(), key + " is removed.");
        }
    }

    public void removeAll(AppDefinition appDef) {
        String cacheKey = DynamicDataSourceManager.getCurrentProfile()+"_"+appDef.getAppId()+"_"+appDef.getVersion().toString()+"_";
        Map<String, Element> transactionValues = getTransactionValues(false);
        if (transactionValues != null) {
            for (Iterator<String> i = transactionValues.keySet().iterator(); i.hasNext();) {
                if (i.next().startsWith(cacheKey)) {
                    i.remove();
                }
            }
        }

        List<String> keys = new ArrayList<String>();
        keys.addAll(cache.getKeys());

        for (String k : keys) {
            if (k.startsWith(cacheKey)) {
                cache.remove(k);
            }
        }
        LogUtil.debug(AppDefCache.class.getName(), "All caches with `"+cacheKey+"` prefix are removed.");
    }

    /**
     * Puts a value. Inside a transaction (other than one of {@link #loadForSharing}) it is kept for
     * that transaction only, as the DAOs do with what they load there: it may be bound to the
     * transaction's session. A string, number or boolean is shared all the same. Outside a
     * transaction every value is shared with every thread, so it must not be bound to a session
     * that is still in use.
     * @param element the value
     * @param appDef app definition the value belongs to
     */
    public void put(Element element, AppDefinition appDef) {
        put(element, appDef, !isInOuterTransaction() || isSessionFree(element.getObjectValue()));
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

    /**
     * Puts a value for every thread, or, when it may not be shared, for the rest of the current
     * transaction only. A value loaded inside a transaction that goes on after the load (a form
     * submission, a workflow step) is bound to that transaction's session, which other threads must
     * not use while it does; keeping it for the transaction still saves loading it again there.
     * The transaction keeps it until it ends, or until it removes it or reads it with an app
     * definition modified later: a remove on another thread does not reach it.
     * @param element the value
     * @param appDef app definition the value belongs to
     * @param shared true if other threads may use the value
     */
    void put(Element element, AppDefinition appDef, boolean shared) {
        Map<String, Element> transactionValues = getTransactionValues(!shared);
        if (shared) {
            if (transactionValues != null) {
                transactionValues.remove(element.getObjectKey());
            }
            cache.put(element);
            LogUtil.debug(AppDefCache.class.getName(), element.getObjectKey() + " is refreshed.");
        } else if (transactionValues != null) {
            transactionValues.put((String) element.getObjectKey(), element);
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
            transaction.execute(new TransactionCallbackWithoutResult() {
                @Override
                protected void doInTransactionWithoutResult(TransactionStatus status) {
                    AppDefinition committed = ((AppDefinitionDao) AppUtil.getApplicationContext().getBean("appDefinitionDao")).loadVersion(appId, version);
                    if (committed != null) {
                        load.accept(committed);
                    }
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
     * The values kept for the current transaction. They are held by a synchronization registered
     * with it, which Spring drops on this thread when the transaction ends, and which is suspended
     * with it: a transaction started inside it has values of its own.
     * @param create true to start keeping values if none are kept yet
     * @return null if none are kept, or there is no transaction to keep them for
     */
    private Map<String, Element> getTransactionValues(boolean create) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return null;
        }
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            if (synchronization instanceof TransactionValues && ((TransactionValues) synchronization).cache == this) {
                return ((TransactionValues) synchronization).values;
            }
        }
        if (!create) {
            return null;
        }
        TransactionValues transactionValues = new TransactionValues(this);
        TransactionSynchronizationManager.registerSynchronization(transactionValues);
        return transactionValues.values;
    }

    private static class TransactionValues extends TransactionSynchronizationAdapter {
        final AppDefCache cache;
        final Map<String, Element> values = new HashMap<>();

        TransactionValues(AppDefCache cache) {
            this.cache = cache;
        }
    }
}
