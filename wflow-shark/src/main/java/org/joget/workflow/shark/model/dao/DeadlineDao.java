package org.joget.workflow.shark.model.dao;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import org.hibernate.query.Query;
import org.hibernate.Session;
import org.enhydra.shark.CustomWfActivityImpl;
import org.joget.commons.spring.model.AbstractSpringDao;
import org.joget.workflow.shark.model.CustomActivityPersistenceObject;
import org.joget.workflow.shark.model.CustomDeadlinePersistenceObject;

public class DeadlineDao extends AbstractSpringDao {
    public final static String ENTITY_NAME="DeadlinePersistenceObject";
    
    public void deleteForActivity(String actId) {
        Collection list = find(ENTITY_NAME, " where e.activity.id = ?", new Object[]{actId}, null, null, null, null);
        if (list != null && !list.isEmpty()) {
            for (Object i : list) {
                delete(ENTITY_NAME, i);
            }
        }
    }
    
    public Map<CustomActivityPersistenceObject, Collection<CustomDeadlinePersistenceObject>> getDeadlines(String processId, Long timeLimitBoundary) {
        // Filter on the deadline's own Process column, which is indexed (with TimeLimit) on SHKDeadlines.
        // A filter on SHKActivities.ProcessId (indexed only by I4_SHKActivities, which older databases may lack)
        // can read the whole SHKDeadlines table.
        // MigrateProcess is the existing uncached mapping of SHKProcesses with its oid.
        String conditions = "where e.processOid = (select p.oid from MigrateProcess p where p.id = ?) and e.activity.state.name like ?";
        
        Collection params = new ArrayList();
        params.add(processId);
        params.add("open.%");
        
        if (timeLimitBoundary != null) {
            conditions += " and e.timeLimit <= ?";
            params.add(timeLimitBoundary);
        }
        
        Collection<CustomDeadlinePersistenceObject> deadlines = find(ENTITY_NAME, conditions, params.toArray(), null, null, null, null);
        
        Map<CustomActivityPersistenceObject, Collection<CustomDeadlinePersistenceObject>> deadlineMaps = new HashMap<CustomActivityPersistenceObject, Collection<CustomDeadlinePersistenceObject>>();
        if (deadlines != null && !deadlines.isEmpty()) {
            for (CustomDeadlinePersistenceObject d : deadlines) {
                Collection<CustomDeadlinePersistenceObject> temp = deadlineMaps.get(d.getActivity());
                if (temp == null) {
                    temp = new ArrayList<>();
                    deadlineMaps.put(d.getActivity(), temp);
                }
                temp.add(d);
            }
        }
        return deadlineMaps;
    }
    
    public Collection<String> getProcessIdsWithDeadlines(Long timeLimitBoundary) {
        Session session = findSession();
        String query = "SELECT distinct e.activity.processId FROM " + ENTITY_NAME + " e where e.activity.state.name like ?1";
        
        if (timeLimitBoundary != null) {
            query += " and e.timeLimit <= ?2";
        }

        // A deadline that already fired is skipped by CustomWfActivityImpl.checkDeadlines when it may
        // only be raised once, so a process whose due deadlines have all fired has nothing to check.
        boolean skipExecuted = isRaiseAsyncDeadlineOnlyOnce();
        int executedPosition = (timeLimitBoundary != null) ? 3 : 2;
        if (skipExecuted) {
            query += " and e.executed = ?" + executedPosition;
        }

        // Not query-cached: the boundary is the current time, so every call would be a new cache entry.
        Query q = session.createQuery(query);
        
        q.setParameter(1, "open.%");
        
        if (timeLimitBoundary != null) {
            q.setParameter(2, timeLimitBoundary);
        }

        if (skipExecuted) {
            q.setParameter(executedPosition, Boolean.FALSE);
        }

        return q.list();
    }

    /**
     * The setting CustomWfActivityImpl.checkDeadlines uses to skip deadlines that already fired.
     */
    protected boolean isRaiseAsyncDeadlineOnlyOnce() {
        return CustomWfActivityImpl.raiseAsyncDeadlineOnlyOnce();
    }
}
