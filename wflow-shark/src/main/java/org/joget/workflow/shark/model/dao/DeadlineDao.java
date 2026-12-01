package org.joget.workflow.shark.model.dao;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.hibernate.query.Query;
import org.hibernate.Session;
import org.enhydra.shark.CustomWfActivityImpl;
import org.joget.commons.spring.model.AbstractSpringDao;
import org.joget.commons.util.SetupDao;
import org.joget.workflow.shark.model.CustomActivityPersistenceObject;
import org.joget.workflow.shark.model.CustomDeadlinePersistenceObject;
import org.joget.workflow.util.WorkflowUtil;

public class DeadlineDao extends AbstractSpringDao {
    public final static String ENTITY_NAME="DeadlinePersistenceObject";
    private static final int PROCESS_ID_PARAMETER_CHUNK_SIZE = 500;
    private static final String DEADLINE_CHECKER_LOCK_ID = "deadline_checker_lock";
    private static final String DEADLINE_CHECKER_LOCK_PROPERTY = "deadlineCheckerLock";
    private static final ThreadLocal<Boolean> DEADLINE_CHECKER_LOCK_HELD = new ThreadLocal<Boolean>();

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
        return getProcessIdsWithDeadlines(timeLimitBoundary, null, null);
    }

    /**
     * Returns due process instance ids that have active deadlines.
     *
     * @param timeLimitBoundary only include deadlines due at or before this timestamp
     * @param excludedProcessIds process ids already claimed or processed by this checker run
     * @param rows optional maximum number of process ids to return
     * @return due process instance ids ordered by earliest deadline
     */
    public Collection<String> getProcessIdsWithDeadlines(Long timeLimitBoundary, Collection<String> excludedProcessIds, Integer rows) {
        Collection<DeadlineProcess> deadlineProcesses = getDeadlineProcessesWithDeadlines(timeLimitBoundary, excludedProcessIds, rows, null, null);
        Collection<String> processIds = new ArrayList<String>();
        for (DeadlineProcess deadlineProcess : deadlineProcesses) {
            processIds.add(deadlineProcess.getProcessId());
        }
        return processIds;
    }

    /**
     * Returns due process instance ids and their earliest active deadline, ordered for cursor paging.
     *
     * @param timeLimitBoundary only include deadlines due at or before this timestamp
     * @param excludedProcessIds process ids already claimed by other checker nodes
     * @param rows optional maximum number of process ids to return
     * @param afterTimeLimit earliest deadline cursor from the previous batch
     * @param afterProcessId process id cursor from the previous batch
     * @return due process candidates ordered by earliest deadline and process id
     */
    public Collection<DeadlineProcess> getDeadlineProcessesWithDeadlines(Long timeLimitBoundary, Collection<String> excludedProcessIds, Integer rows, Long afterTimeLimit, String afterProcessId) {
        Session session = findSession();
        List<Collection<String>> excludedProcessIdChunks = chunkProcessIds(excludedProcessIds);
        String query = "SELECT e.activity.processId, min(e.timeLimit) FROM " + ENTITY_NAME + " e where e.activity.state.name like :state";

        if (timeLimitBoundary != null) {
            query += " and e.timeLimit <= :timeLimit";
        }

        // A deadline that already fired is skipped by CustomWfActivityImpl.checkDeadlines when it may
        // only be raised once, so a process whose due deadlines have all fired has nothing to check.
        boolean skipExecuted = isRaiseAsyncDeadlineOnlyOnce();
        if (skipExecuted) {
            query += " and e.executed = :executed";
        }

        for (int i = 0; i < excludedProcessIdChunks.size(); i++) {
            query += " and e.activity.processId not in (:excludedProcessIds" + i + ")";
        }

        query += " group by e.activity.processId";

        if (afterTimeLimit != null && afterProcessId != null) {
            query += " having (min(e.timeLimit) > :afterTimeLimit or (min(e.timeLimit) = :afterTimeLimit and e.activity.processId > :afterProcessId))";
        }

        query += " order by min(e.timeLimit), e.activity.processId";

        // Not query-cached: the candidates decide which deadlines are claimed, so a result cached before
        // another node executed and released a process must not be used.
        Query q = session.createQuery(query);

        q.setParameter("state", "open.%");

        if (timeLimitBoundary != null) {
            q.setParameter("timeLimit", timeLimitBoundary);
        }

        if (skipExecuted) {
            q.setParameter("executed", Boolean.FALSE);
        }

        for (int i = 0; i < excludedProcessIdChunks.size(); i++) {
            q.setParameterList("excludedProcessIds" + i, excludedProcessIdChunks.get(i));
        }

        if (afterTimeLimit != null && afterProcessId != null) {
            q.setParameter("afterTimeLimit", afterTimeLimit);
            q.setParameter("afterProcessId", afterProcessId);
        }

        if (rows != null && rows > 0) {
            q.setMaxResults(rows);
        }

        Collection results = q.list();
        Collection<DeadlineProcess> deadlineProcesses = new ArrayList<DeadlineProcess>();
        for (Object result : results) {
            Object[] row = (Object[]) result;
            Number timeLimit = (Number) row[1];
            deadlineProcesses.add(new DeadlineProcess((String) row[0], timeLimit == null ? null : Long.valueOf(timeLimit.longValue())));
        }
        return deadlineProcesses;
    }

    /**
     * The setting CustomWfActivityImpl.checkDeadlines uses to skip deadlines that already fired.
     */
    protected boolean isRaiseAsyncDeadlineOnlyOnce() {
        return CustomWfActivityImpl.raiseAsyncDeadlineOnlyOnce();
    }

    private List<Collection<String>> chunkProcessIds(Collection<String> processIds) {
        List<Collection<String>> chunks = new ArrayList<Collection<String>>();
        if (processIds == null || processIds.isEmpty()) {
            return chunks;
        }

        Collection<String> chunk = new ArrayList<String>();
        for (String processId : processIds) {
            chunk.add(processId);
            if (chunk.size() >= PROCESS_ID_PARAMETER_CHUNK_SIZE) {
                chunks.add(chunk);
                chunk = new ArrayList<String>();
            }
        }

        if (!chunk.isEmpty()) {
            chunks.add(chunk);
        }
        return chunks;
    }

    /**
     * Executes a callback while holding the cluster-wide deadline marker lock.
     * <p>
     * The lock is used only for short marker-row claim/release work. Deadline execution itself should
     * happen outside this lock so other cluster nodes can claim different batches.
     *
     * @param callback marker update work to execute while the setup lock is held
     */
    public void executeWithDeadlineCheckerLock(final SetupDao.SettingLockCallback callback) {
        // Avoid self-deadlock if a deadline helper is called while this thread already holds the lock.
        // MySQL row locks are re-entrant only on the same DB connection, while this helper opens a
        // dedicated session/connection for the setup lock.
        if (Boolean.TRUE.equals(DEADLINE_CHECKER_LOCK_HELD.get())) {
            try {
                callback.execute();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            return;
        }

        SetupDao setupDao = (SetupDao) WorkflowUtil.getApplicationContext().getBean("setupDao");
        setupDao.executeWithSettingLock(DEADLINE_CHECKER_LOCK_ID, DEADLINE_CHECKER_LOCK_PROPERTY, "1", new SetupDao.SettingLockCallback() {
            public void execute() throws Exception {
                DEADLINE_CHECKER_LOCK_HELD.set(Boolean.TRUE);
                try {
                    callback.execute();
                } finally {
                    DEADLINE_CHECKER_LOCK_HELD.remove();
                }
            }
        });
    }

    public static class DeadlineProcess {

        private final String processId;
        private final Long timeLimit;

        public DeadlineProcess(String processId, Long timeLimit) {
            this.processId = processId;
            this.timeLimit = timeLimit;
        }

        public String getProcessId() {
            return processId;
        }

        public Long getTimeLimit() {
            return timeLimit;
        }
    }

}
