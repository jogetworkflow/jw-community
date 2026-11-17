package org.joget.apps.app.dao;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import org.hibernate.Hibernate;
import org.hibernate.LockMode;
import org.hibernate.LockOptions;
import org.hibernate.query.Query;
import org.hibernate.Session;
import org.joget.apps.app.model.AbstractAppVersionedObject;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.PackageDefinition;
import org.joget.commons.spring.model.AbstractSpringDao;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.StringUtil;
import org.joget.workflow.model.dao.WorkflowHelper;
import org.joget.workflow.util.WorkflowUtil;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.ClassUtils;

/**
 * DAO to load/store AppVersionedObjects objects
 */
public abstract class AbstractAppVersionedObjectDao<T extends AbstractAppVersionedObject> extends AbstractSpringDao implements AppVersionedObjectDao<T> {
    
    @Transactional
    public T loadById(String id, AppDefinition appDefinition) {
        T result = null;
        Collection<T> results = find("and id=?", new Object[]{id}, appDefinition, null, null, 0, 1);
        if (results != null && !results.isEmpty()) {
            result = results.iterator().next();
        }
        return result;
    }
    
    /**
     * Readies an object loaded here for a cache that other threads read, and says whether it may
     * go there at all. The DAOs in this package pass the result to AppDefCache's put with a shared
     * flag, and call AppDefCache's loadForSharing when it is false; both are package-private.
     * <p>
     * Other threads get the object once its transaction has committed, detached from the loading
     * session together with its app definition (see AppDefCache's put), and load their lazy state
     * through sessions of their own. That is only safe once this thread has stopped using the
     * object: when this call runs in a read transaction of its own, which ends when the call returns. Inside an outer transaction (a form submission, a
     * workflow step) the session is used until that transaction ends, so the object is kept for
     * that transaction only, and a copy is loaded for everyone (AppDefCache's loadForSharing). The
     * app definition proxy is initialised here, by the loading thread: threads initialising a
     * shared proxy at the same time can leave it initialised with nothing behind it, after which
     * every read fails until the cache entry is replaced. (The app definition's own lists guard
     * themselves, see AppDefinition.)
     * </p>
     * <p>
     * "Its own transaction" is recognised by name: any get* or load* method of the same DAO class.
     * Such a method must therefore stop using the session once it has loaded the object; one that
     * loads and then runs further queries would share an object whose session it still uses.
     * </p>
     * @param object the loaded object, or null
     * @return true if the object may be cached for every thread
     */
    protected boolean prepareForSharedCache(T object) {
        // A transaction started for one of this DAO's own methods is named after that method
        // (class name, ".", method name); an outer transaction carries its starter's name or none.
        // Only a read (get*, load*) ends with the load: add, update and delete go on using the
        // session afterwards, and run callbacks that may load through this DAO. A method joining a
        // transaction that is already open keeps that transaction's name, so it counts as outer.
        String name = TransactionSynchronizationManager.getCurrentTransactionName();
        String prefix = ClassUtils.getUserClass(getClass()).getName() + ".";
        boolean ownTransaction = AppDefCache.SHARED_LOAD.equals(name) || (name != null && name.startsWith(prefix)
                && (name.startsWith("get", prefix.length()) || name.startsWith("load", prefix.length())));
        if (ownTransaction && object != null) {
            Hibernate.initialize(object.getAppDefinition());
        }
        return ownTransaction;
    }

    public T loadByIdForUpdate(String id, AppDefinition appDefinition) {
        T result = null;
        
        Session session = findSession();
        
        String conds = generateQueryCondition(appDefinition) + "and id=?";
        List<Object> paramsList = generateQueryParams(appDefinition);
        paramsList.add(id);
        
        String newCondition = StringUtil.replaceOrdinalParameters(conds, paramsList.toArray());
        String query = "SELECT e FROM " + getEntityName() + " e " + newCondition;

        Query q = session.createQuery(query);
        q.setLockOptions(new LockOptions(LockMode.PESSIMISTIC_WRITE));
        q.setFirstResult(0);
        q.setMaxResults(1);
        int i = 1;
        for (Object param : paramsList) {
            q.setParameter(i, param);
            i++;
        }
        Collection<T> results = q.list();
        if (results != null && !results.isEmpty()) {
            result = results.iterator().next();
        }
        if (result != null) {
            session.refresh(result);
        }
        return result;
    }

    public boolean add(T object) {
        try {
            save(getEntityName(), object);
            
            clearDeadlineCache(object);
            
            return true;
        } catch (Exception e) {
            LogUtil.error(getClass().getName(), e, "");
        }
        return false;
    }

    public boolean update(T object) {
        try {
            merge(getEntityName(), object);
            
            clearDeadlineCache(object);
            
            return true;
        } catch (Exception e) {
            LogUtil.error(getClass().getName(), e, "");
        }
        return false;
    }

    public boolean delete(String id, AppDefinition appDefinition) {
        try {
            T object = loadById(id, appDefinition);
            if (object != null) {
                delete(getEntityName(), object);
                
                clearDeadlineCache(object);
            }
            return true;
        } catch (Exception e) {
            LogUtil.error(getClass().getName(), e, "");
        }
        return false;
    }

    public Collection<T> getList(AppDefinition appDefinition, String sort, Boolean desc, Integer start, Integer rows) {
        return find(null, null, appDefinition, sort, desc, start, rows);
    }

    public Long getCount(AppDefinition appDefinition) {
        return count(null, null, appDefinition);
    }

    public Collection<T> find(String condition, Object[] params, AppDefinition appDefinition, String sort, Boolean desc, Integer start, Integer rows) {
        String conds = generateQueryCondition(appDefinition);
        List<Object> paramsList = generateQueryParams(appDefinition);

        if (condition != null && !condition.trim().isEmpty()) {
            conds += condition;
        }
        if (params != null && params.length > 0) {
            paramsList.addAll(Arrays.asList(params));
        }

        try {
            return find(getEntityName(), conds, paramsList.toArray(), sort, desc, start, rows);
        } catch (Exception e) {
            if (AppDefCache.SHARED_LOAD.equals(TransactionSynchronizationManager.getCurrentTransactionName())) {
                // a copy loaded for sharing: AppDefCache's loadForSharing must see the failure,
                // or the null below would be shared with every thread as "not found"
                throw e instanceof RuntimeException ? (RuntimeException) e : new IllegalStateException(e);
            }
            LogUtil.error(getClass().getName(), e, "");
        }

        return null;
    }

    public Long count(String condition, Object[] params, AppDefinition appDefinition) {
        String conds = generateQueryCondition(appDefinition);
        List<Object> paramsList = generateQueryParams(appDefinition);

        if (condition != null && !condition.trim().isEmpty()) {
            conds += condition;
        }
        if (params != null && params.length > 0) {
            paramsList.addAll(Arrays.asList(params));
        }

        try {
            return count(getEntityName(), conds, paramsList.toArray());
        } catch (Exception e) {
            LogUtil.error(getClass().getName(), e, "");
        }

        return 0L;
    }

    protected String generateQueryCondition(AppDefinition appDefinition) {
        // formulate query and parameters
        String query = " where 1=1";
        if (appDefinition != null) {
            query += " and appId=? and appVersion=? ";
        }
        return query;
    }

    protected List<Object> generateQueryParams(AppDefinition appDefinition) {
        // formulate query and parameters
        List<Object> paramList = new ArrayList<Object>();
        if (appDefinition != null) {
            paramList.add(appDefinition.getId());
            paramList.add(appDefinition.getVersion());
        }
        return paramList;
    }
    
    protected void clearDeadlineCache(T object) {
        AppDefinition appDef = object.getAppDefinition();
        if (appDef != null && appDef.getPackageDefinition() != null) {
            PackageDefinition packageDef = appDef.getPackageDefinition();
            WorkflowHelper appWorkflowHelper = (WorkflowHelper) WorkflowUtil.getApplicationContext().getBean("workflowHelper");
            appWorkflowHelper.cleanDeadlineAppDefinitionCache(packageDef.getId(), packageDef.getVersion().toString());
        }
    }
}
