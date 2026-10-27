package org.joget.commons.util;

import org.joget.commons.spring.model.AbstractSpringDao;
import org.joget.commons.spring.model.Setting;
import java.io.Serializable;
import java.util.Collection;
import jakarta.persistence.OptimisticLockException;
import jakarta.transaction.Transactional;
import org.hibernate.CacheMode;
import org.hibernate.LockMode;
import org.hibernate.LockOptions;
import org.hibernate.ReplicationMode;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.StaleStateException;
import org.hibernate.Transaction;

public class SetupDao extends AbstractSpringDao {

    public static final String ENTITY_NAME = "Setting";
    private static final ThreadLocal<Session> SETTING_LOCK_SESSION = new ThreadLocal<Session>();

    /**
     * Work to run inside a setting-row lock transaction.
     */
    public static interface SettingLockCallback {
        void execute() throws Exception;
    }

    @Override
    public Session findSession() {
        Session session = SETTING_LOCK_SESSION.get();
        if (session != null) {
            return session;
        }
        return super.findSession();
    }

    public Long count(String condition, Object[] params) {
        return super.count(ENTITY_NAME, condition, params);
    }

    public void delete(Object obj) {
        super.delete(ENTITY_NAME, obj);
    }

    public void delete(String property) {
        Collection<Setting> result = find("WHERE property = ?", new String[]{ property }, null, null, null, null);
        Setting setting = (result.isEmpty()) ? null : result.iterator().next();
        if (setting != null) {
            super.delete(ENTITY_NAME, setting);
        }
    }

    public Object find(String id) {
        return super.find(ENTITY_NAME, id);
    }

    public Collection<Setting> find(String condition, Object[] params, String sort, Boolean desc, Integer start, Integer rows) {
        Session session = findSession();

        Collection<Setting> settings =(Collection<Setting>) super.find(ENTITY_NAME, condition, params, sort, desc, start, rows);
        return settings;
    }

    /**
     * Reads one setting's value by property, for callers that must not be served a cached answer.
     *
     * <p>Returns a SCALAR rather than a {@code Setting}, and that is the load-bearing detail: an
     * entity query is resolved through the session's persistence context, so a row already managed
     * in this session is handed back with its OLD field values and the freshly read columns are
     * discarded. That is Hibernate's first-level cache, it is always on, and no cache setting
     * affects it. A scalar projection never touches the identity map.</p>
     *
     * <p>It also builds its own query instead of calling
     * {@link #find(String, Object[], String, Boolean, Integer, Integer)}, which routes through
     * {@code AbstractSpringDao.setCacheable} and therefore opts every other query in this DAO into
     * the Hibernate query cache. Nothing here opts in, so the read is not query-cached; the
     * second-level entity and query caches are otherwise left to invalidate themselves as normal.</p>
     *
     * <p><b>Returns EVERY matching row, and that is deliberate.</b> {@code wf_setup.property} is not
     * unique, and {@code SetupManager.updateSetting} resolves the existing row through the debounced
     * setup cache — so two nodes creating a given setting for the first time can both miss and insert
     * their own UUID row. An earlier version applied {@code setMaxResults(1)} with no {@code ORDER
     * BY}, which picks an arbitrary one of the duplicates and can therefore keep returning a row that
     * has stopped being updated. Handing back all of them lets the caller resolve the conflict with
     * knowledge this DAO does not have — see {@code LongTermCache.getLastClearTimeFresh}, which takes
     * the MAXIMUM because a CACHE_LAST_CLEAR_ value only ever moves forward.</p>
     *
     * <p>Callers must throttle: this is an indexed lookup, but it is a database round trip every
     * call.</p>
     *
     * @param property the setting property key
     * @return every value stored under that property; empty if absent
     */
    public Collection<String> findFreshValues(String property) {
        Session session = findSession();
        org.hibernate.query.Query q = session.createQuery(
                "SELECT e.value FROM " + ENTITY_NAME + " e WHERE e.property = ?1");
        q.setParameter(1, property);
        return q.list();
    }

    public Serializable save(Object obj) {
        try {
            Setting setting = (Setting)obj;
            if (setting.getId() == null) {
                setting.setId(UuidGenerator.getInstance().getUuid());
            }
            return super.save(ENTITY_NAME, obj);
        } finally {
            findSession().evict(obj);
        }
    }

    @Transactional(dontRollbackOn={OptimisticLockException.class, StaleStateException.class})
    public void saveOrUpdate(Object obj) {
        try {
            Setting setting = (Setting)obj;
            if (setting.getId() == null) {
                setting.setId(UuidGenerator.getInstance().getUuid());
            }
            super.saveOrUpdate(ENTITY_NAME, obj);
            
            findSession().evict(obj);
        } catch (OptimisticLockException | StaleStateException e) {
            //ignore exception when trying to update a setting which deleted by another cluster node 
            if (!(e.getMessage().contains("Batch update returned unexpected row count from update [0]; actual row count: 0; expected: 1")
                    || e.getMessage().contains("Row was updated or deleted by another transaction (or unsaved-value mapping was incorrect"))) {
                throw e;
            } else {
                
            }
        }
    }

    /**
     * Executes a callback while holding a pessimistic database lock on a single {@link Setting} row.
     * <p>
     * This intentionally follows the manual {@code openSession()/beginTransaction()} pattern used by
     * other cluster-safe counters in the codebase, so the row lock remains held for the full callback.
     * The lock-row existence check uses the existing {@link SetupManager} profile-aware cache to avoid
     * an extra insert transaction once the row has already been seen for the current profile.
     *
     * @param id stable setting id used as the lock row primary key
     * @param property setting property to use if the lock row needs to be created
     * @param value setting value to use if the lock row needs to be created
     * @param callback work to execute while the row lock is held
     */
    public void executeWithSettingLock(String id, String property, String value, SettingLockCallback callback) {
        Setting cachedSetting = getCachedSettingByProperty(property);
        // A property match is not enough: validate the id so this helper only skips creation for the intended row.
        boolean cacheMiss = cachedSetting == null || !id.equals(cachedSetting.getId());
        if (cacheMiss) {
            Setting createdSetting = createSettingIfAbsent(id, property, value);
            cacheSetting(createdSetting);
            // If creation lost a concurrent race, warm the cache after the locked read proves the row exists.
            cacheMiss = createdSetting == null;
        }

        SessionFactory sf = super.getSessionFactory();
        Session session = sf.openSession();
        // Reads inside the callback must see what other nodes committed before this lock was granted.
        // find() opts queries into the Hibernate query cache, which under Ignite can serve a result
        // cached before the lock, so bypass the second-level and query caches for this session.
        session.setCacheMode(CacheMode.IGNORE);
        Session previousSession = SETTING_LOCK_SESSION.get();
        Transaction transaction = null;
        try {
            transaction = session.beginTransaction();
            Setting setting = (Setting) session.get(ENTITY_NAME, id, new LockOptions(LockMode.PESSIMISTIC_WRITE));
            if (setting == null) {
                throw new IllegalStateException("Unable to create or find setting to lock: " + id);
            }
            if (cacheMiss) {
                cacheSetting(setting);
            }

            SETTING_LOCK_SESSION.set(session);
            callback.execute();
            session.flush();
            transaction.commit();
        } catch (RuntimeException e) {
            if (transaction != null) {
                transaction.rollback();
            }
            throw e;
        } catch (Exception e) {
            if (transaction != null) {
                transaction.rollback();
            }
            throw new RuntimeException(e);
        } finally {
            if (previousSession != null) {
                SETTING_LOCK_SESSION.set(previousSession);
            } else {
                SETTING_LOCK_SESSION.remove();
            }
            session.close();
        }
    }

    /**
     * Creates the lock row before the locking transaction starts.
     * <p>
     * This is isolated in its own transaction so a concurrent duplicate-key insert from another cluster
     * node cannot poison the caller's ambient transaction.
     */
    private Setting createSettingIfAbsent(String id, String property, String value) {
        SessionFactory sf = super.getSessionFactory();
        Session session = sf.openSession();
        Transaction transaction = null;
        Setting setting = new Setting();
        setting.setId(id);
        setting.setProperty(property);
        setting.setValue(value);
        try {
            transaction = session.beginTransaction();
            session.replicate(ENTITY_NAME, setting, ReplicationMode.IGNORE);
            transaction.commit();
            return setting;
        } catch (Exception e) {
            if (transaction != null) {
                transaction.rollback();
            }
            LogUtil.debug(SetupDao.class.getName(), "Unable to create setting lock row " + id + ": " + e.getMessage());
            return null;
        } finally {
            session.close();
        }
    }

    /**
     * Retrieves the setting through {@link SetupManager#getSettingByProperty(String)} so the lock row
     * existence check can reuse the normal profile-aware setup cache.
     *
     * @param property setting property used by the lock row
     * @return the cached setting, or {@code null} if it is absent or the setup manager is unavailable
     */
    private Setting getCachedSettingByProperty(String property) {
        SetupManager setupManager = getSetupManager();
        if (setupManager != null) {
            return setupManager.getSettingByProperty(property);
        }
        return null;
    }

    /**
     * Updates only the in-memory setup cache for an internally managed lock row.
     * <p>
     * This intentionally does not call {@link SetupManager#saveSetting(Setting)} because lock row
     * initialization must not trigger setting audits, setting-change callbacks, or setup timestamp churn.
     *
     * @param setting the setting to cache; ignored when {@code null}
     */
    private void cacheSetting(Setting setting) {
        SetupManager setupManager = getSetupManager();
        if (setupManager != null) {
            setupManager.cacheSetting(setting);
        }
    }

    /**
     * Resolves the setup manager lazily from the application context.
     *
     * @return the setup manager, or {@code null} when this DAO is used before the application context is ready
     */
    private SetupManager getSetupManager() {
        try {
            if (SecurityUtil.getApplicationContext() != null) {
                return (SetupManager) SecurityUtil.getApplicationContext().getBean("setupManager");
            }
        } catch (Exception e) {
            LogUtil.debug(SetupDao.class.getName(), "Unable to access setup manager cache: " + e.getMessage());
        }
        return null;
    }
}
