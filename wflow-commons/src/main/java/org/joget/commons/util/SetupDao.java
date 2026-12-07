package org.joget.commons.util;

import org.joget.commons.spring.model.AbstractSpringDao;
import org.joget.commons.spring.model.Setting;
import java.io.Serializable;
import java.util.Collection;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.UnaryOperator;
import javax.persistence.OptimisticLockException;
import javax.transaction.Transactional;
import org.hibernate.Session;
import org.hibernate.StaleStateException;

public class SetupDao extends AbstractSpringDao {

    public static final String ENTITY_NAME = "Setting";

    // tries of updateValue before it gives up
    private static final int WRITE_ATTEMPTS = 5;

    public Long count(String condition, Object[] params) {
        return super.count(ENTITY_NAME, condition, params);
    }

    public void delete(Object obj) {
        super.delete(ENTITY_NAME, obj);
    }

    public Object find(String id) {
        return super.find(ENTITY_NAME, id);
    }

    public Collection<Setting> find(String condition, Object[] params, String sort, Boolean desc, Integer start, Integer rows) {
        Session session = super.findSession();
        
        Collection<Setting> settings =(Collection<Setting>) super.find(ENTITY_NAME, condition, params, sort, desc, start, rows);
        
        for (Setting s : settings) {
            session.evict(s);
        }
        
        return settings;
    }

    public Serializable save(Object obj) {
        try {
            return super.save(ENTITY_NAME, obj);
        } finally {
            super.findSession().evict(obj);
        }
    }

    @Transactional(dontRollbackOn={OptimisticLockException.class, StaleStateException.class})
    public void saveOrUpdate(Object obj) {
        try {
            super.saveOrUpdate(ENTITY_NAME, obj);
            
            super.findSession().evict(obj);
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
     * Reads the value of the setting row with this id straight from the database, for callers that
     * must not be served a cached answer. A primary-key lookup, so it costs the same however many
     * rows the table holds and whether or not the property column is indexed. Returns a scalar, as
     * the other fresh reads do, so a row already loaded in this session is not handed
     * back with old values.
     *
     * @param id the row's id
     * @return the row's value, or an empty collection when there is no such row
     */
    public Collection<String> findFreshValueById(String id) {
        Session session = findSession();
        org.hibernate.query.Query q = session.createQuery(
                "SELECT e.value FROM " + ENTITY_NAME + " e WHERE e.id = ?1");
        q.setParameter(1, id);
        return q.list();
    }

    /**
     * Writes value to the setting row with this id, creating the row when there is none, and tells
     * whether the row held expected before: an empty expected stands for no row. See
     * {@link #updateValue(String, String, UnaryOperator)} for how the row is locked.
     *
     * @param id the row's id
     * @param property the row's property
     * @param expected the value the caller last saw, "" for no row, or null when it saw none
     * @param value the value to write
     * @return true if the row held expected before this write
     */
    public boolean writeIfLastSeen(String id, String property, String expected, String value) {
        String previous = updateValue(id, property, current -> value);
        return expected != null && expected.equals(previous == null ? "" : previous);
    }

    /**
     * Replaces the value of the setting row with this id by update(current value), creating the row
     * when there is none (update is then given null), and returns the value the row held before. The
     * row is locked while it is read and written, in a session and transaction of its own, so two
     * nodes updating it at once never lose one another's change, and a caller's transaction (or an
     * after-commit hook) takes no part. update can be called more than once, when a try fails and is
     * made again, so it must have no other effect.
     *
     * @param id the row's id
     * @param property the row's property, used when the row is created
     * @param update the new value from the current one
     * @return the value the row held before, or null when there was no row
     */
    public String updateValue(String id, String property, UnaryOperator<String> update) {
        for (int attempt = 1; ; attempt++) {
            RuntimeException failure;
            Session session = super.getSessionFactory().openSession();
            session.setCacheMode(org.hibernate.CacheMode.IGNORE);
            org.hibernate.Transaction transaction = null;
            try {
                transaction = session.beginTransaction();
                Setting setting = (Setting) session.get(ENTITY_NAME, id, new org.hibernate.LockOptions(org.hibernate.LockMode.PESSIMISTIC_WRITE));
                String previous;
                if (setting == null) {
                    previous = null;
                    setting = new Setting();
                    setting.setId(id);
                    setting.setProperty(property);
                    setting.setValue(update.apply(null));
                    // 8.2 maps the id with a uuid generator, which persist(..) and save(..) would
                    // use in place of this id; replicate(..) keeps it. EXCEPTION, not IGNORE: a row
                    // another node created meanwhile must fail this write, and so make it try again,
                    // rather than skip it and lose that node's value.
                    session.replicate(ENTITY_NAME, setting, org.hibernate.ReplicationMode.EXCEPTION);
                } else {
                    previous = setting.getValue();
                    setting.setValue(update.apply(previous));
                }
                transaction.commit();
                return previous;
            } catch (RuntimeException e) {
                if (transaction != null && transaction.isActive()) {
                    transaction.rollback();
                }
                failure = e;
            } finally {
                session.close();
            }
            // Another node created the row at the same moment, or the database chose this writer as
            // the victim of a deadlock on the missing row: wait a little, a different time for each
            // writer so they do not collide again, and try again.
            if (attempt >= WRITE_ATTEMPTS) {
                throw failure;
            }
            try {
                Thread.sleep(ThreadLocalRandom.current().nextLong(5, 30) * attempt);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw failure;
            }
        }
    }
}
