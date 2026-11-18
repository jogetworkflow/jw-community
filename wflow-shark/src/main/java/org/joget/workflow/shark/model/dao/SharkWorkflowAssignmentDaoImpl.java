package org.joget.workflow.shark.model.dao;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import javax.cache.Cache;
import jakarta.persistence.PersistenceException;
import org.enhydra.shark.SharkUtil;
import org.hibernate.LockMode;
import org.hibernate.LockOptions;
import org.hibernate.Session;
import org.hibernate.exception.ConstraintViolationException;
import org.hibernate.query.Query;
import org.joget.commons.spring.model.AbstractSpringDao;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.StringUtil;
import org.joget.workflow.model.WorkflowActivity;
import org.joget.workflow.model.WorkflowActivityHeartbeat;
import org.joget.workflow.model.WorkflowAssignment;
import org.joget.workflow.model.WorkflowProcess;
import org.joget.workflow.model.WorkflowProcessLink;
import org.joget.workflow.model.WorkflowVariable;
import org.joget.workflow.model.dao.ProcessMigrationResult;
import org.joget.workflow.model.dao.WorkflowProcessLinkDao;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.shark.SharkWorkflowManager;
import org.joget.workflow.shark.migrate.model.MigrateActivity;
import org.joget.workflow.shark.migrate.model.MigrateAssignment;
import org.joget.workflow.shark.migrate.model.MigrateProcess;
import org.joget.workflow.shark.migrate.model.MigrateProcessDefinition;
import org.joget.workflow.shark.model.SharkActivityHistory;
import org.joget.workflow.shark.model.SharkActivity;
import org.joget.workflow.shark.model.SharkAssignment;
import org.joget.workflow.shark.model.SharkProcess;
import org.joget.workflow.shark.model.SharkProcessHistory;
import org.joget.workflow.util.WorkflowUtil;
import org.joget.workflow.util.WorkflowRecoveryUtil;
import org.json.JSONObject;

/**
 * WorkflowAssignmentDAO implementation for the Enhydra Shark workflow engine.
 */
public class SharkWorkflowAssignmentDaoImpl extends AbstractSpringDao implements SharkWorkflowAssignmentDao {

    //see logMigrationError: throttles the per-instance stack traces a shutdown would otherwise
    //produce for every instance still left in a migration. Kept PER PROFILE: with one shared
    //window, a tenant whose migration is failing continuously holds it closed and another
    //tenant's first genuine failure is counted but never written -- losing exactly the stack
    //trace an operator needs at the moment a second tenant starts failing.
    private final static long MIGRATION_ERROR_LOG_INTERVAL_MS = Long.getLong("wflow.processMigrationErrorLogIntervalMs", 10000L);
    private final static ConcurrentMap<String, MigrationErrorLogWindow> migrationErrorLogWindows = new ConcurrentHashMap<String, MigrationErrorLogWindow>();

    /** Process states an instance can be migrated in: open.running, open.not_running.not_started, open.not_running.suspended. */
    private static final String OPEN_PROCESS_STATES = "1000000, 1000002, 1000004";

    /**
     * One profile's throttle state for {@link #logMigrationError(String, Exception)}.
     */
    private static class MigrationErrorLogWindow {
        private final AtomicLong lastLogTime = new AtomicLong(0);
        private final AtomicLong suppressed = new AtomicLong(0);
    }

    public static final String SYSTEM_PROPERTY_CACHE_ALL_USER_ASSIGNMENTS = "wflow.cacheAllAssignments";
    public final static String HEARTBEAT_ENTITY_NAME = "WorkflowActivityHeartbeat";
    // Caps the size of the IN list used to check recovery markers against the activity table.
    protected final static int ACTIVITY_ID_BATCH_SIZE = 500;

    private WorkflowProcessLinkDao workflowProcessLinkDao;
    // Cached database clock readings, keyed by tenant profile. See getDatabaseCurrentTimeMillis(long).
    private final Map<String, DatabaseClockSample> databaseClockSamples = new ConcurrentHashMap<String, DatabaseClockSample>();

    // How far the database clock and this node's clock may differ before it is reported.
    protected static final long CLOCK_DISAGREEMENT_REPORT_MILLIS = 60000L;

    // Profiles whose clock disagreement has been reported, so the error is logged once per profile.
    private final Set<String> reportedClockDisagreements = ConcurrentHashMap.newKeySet();
    
    @Override
    public Collection<WorkflowProcess> getProcesses(String packageId, String processDefId, String processId, String processName, String version, String recordId, String username, String state, String sort, Boolean desc, Integer start, Integer rows) {
        String customField = ", (select link.originProcessId from WorkflowProcessLink as link where e.processId = link.processId) as recordId";
        
        //required to disable lazy loading 
        String condition = "join e.state s";
        Collection<String> params = new ArrayList<String>();
        
        if (sort != null && !sort.isEmpty()) {
            if (sort.equals("id")) {
                sort = "e.processId";
            } else if (sort.equals("Started") || sort.equals("startedTime")) {
                sort = "e.started";
            } else if (sort.equals("Created") || sort.equals("createdTime")) {
                sort = "e.created";
            } else if (sort.equals("name")) {
                sort = "e.processName";
            } else if (sort.equals("requesterId")) {
                sort = "e.ResourceRequesterId";
            }
        }
        
        condition += " where 1=1";
        
        if (packageId != null || processDefId != null || processId != null || processName != null || version != null || recordId != null || username != null || state != null) {
            if (packageId != null && !packageId.isEmpty()) {
                condition += " and e.processDefId like ?";
                params.add(packageId + "#%");
            }
            
            if (version != null && !version.isEmpty()) {
                condition += " and e.processDefId like ?";
                params.add("%#"+version+"#%");
            }
            
            if (processDefId != null && !processDefId.isEmpty()) {
                condition += " and e.processDefId like ?";
                processDefId = ignoreVersion(processDefId);
                params.add(processDefId);
            }
            
            if (processId != null && !processId.isEmpty()) {
                condition += " and e.processId like ?";
                params.add("%" + processId + "%");
            }
            
            if (processName != null && !processName.isEmpty()) {
                condition += " and e.processName like ?";
                params.add("%" + processName + "%");
            }
            
            if (username != null && !username.isEmpty()) {
                condition += " and e.resourceRequesterId = ?";
                params.add(username);
            }
            
            if (recordId != null && !recordId.isEmpty()) {
                condition += " and ((select link.originProcessId from WorkflowProcessLink as link where e.processId = link.processId) like ? or e.processId like ?)";
                params.add("%" + recordId + "%");
                params.add("%" + recordId + "%");
            }
            
            if (state != null && !state.isEmpty()) {
                if (state.contains(".")) {
                    condition += " and s.name = ?";
                    params.add(state);
                } else {
                    condition += " and s.name like ?";
                    params.add(state + "%");
                }
            }
        }
        Collection shProcess = find(PROCESS_ENTITY_NAME, customField, condition, params.toArray(new String[0]), sort, desc, start, rows);
        
        if ((shProcess == null || shProcess.isEmpty()) && state != null && state.startsWith("close")) {
            return getProcessHistories(packageId, processDefId, processId, processName, version, recordId, username, sort, desc, start, rows);
        } else {
            return transformToWorkflowProcess(shProcess);
        }
    }
    
    @Override
    public long getProcessesSize(String packageId, String processDefId, String processId, String processName, String version, String recordId, String username, String state) {
        //required to disable lazy loading 
        String condition = "";
        String where = "";
        Collection<String> params = new ArrayList<String>();
        
        if (packageId != null || processDefId != null || processId != null || processName != null || version != null || recordId != null || username != null || state != null) {
            
            if (recordId != null && !recordId.isEmpty()) {
                where += " where ((select link.originProcessId from WorkflowProcessLink as link where e.processId = link.processId) like ? or e.processId like ?)";
                params.add("%" + recordId + "%");
                params.add("%" + recordId + "%");
            } else {
                where += " where 1 = 1";
            }
            
            if (packageId != null && !packageId.isEmpty()) {
                where += " and e.processDefId like ?";
                params.add(packageId + "#%");
            }
            
            if (version != null && !version.isEmpty()) {
                where += " and e.processDefId like ?";
                params.add("%#"+version+"#%");
            }
            
            if (processDefId != null && !processDefId.isEmpty()) {
                where += " and e.processDefId like ?";
                processDefId = ignoreVersion(processDefId);
                params.add(processDefId);
            }
            
            if (processId != null && !processId.isEmpty()) {
                where += " and e.processId like ?";
                params.add("%" + processId + "%");
            }
            
            if (processName != null && !processName.isEmpty()) {
                where += " and e.processName like ?";
                params.add("%" + processName + "%");
            }
            
            if (username != null && !username.isEmpty()) {
                where += " and e.resourceRequesterId = ?";
                params.add(username);
            }
            
            if (state != null && !state.isEmpty()) {
                condition += " join e.state s";
                if (state.contains(".")) {
                    where += " and s.name = ?";
                    params.add(state);
                } else {
                    where += " and s.name like ?";
                    params.add(state + "%");
                }
            }
        }
        long result = count(PROCESS_ENTITY_NAME, condition+where, params.toArray(new String[0]));
        if (result == 0 && state != null && state.startsWith("close")) {
            return getProcessHistoriesSize(packageId, processDefId, processId, processName, version, recordId, username);
        } else {
            return result;
        }
    }
    
    /**
     * Returns all the id of running process instances by requester
     * @param packageId
     * @param processDefId
     * @param username
     * @param state
     * @return 
     */
    @Override
    public Collection<String> getProcessIdsByRequester(String packageId, String processDefId, String username, String state) {
        //required to disable lazy loading 
        String condition = "join fetch e.state s";
        Collection<String> params = new ArrayList<String>();
        
        if (packageId != null || processDefId != null || username != null || state != null) {
            condition += " where 1 = 1";
            
            if (packageId != null && !packageId.isEmpty()) {
                condition += " and e.processDefId like ?";
                params.add(packageId + "#%");
            }
            
            if (processDefId != null && !processDefId.isEmpty()) {
                condition += " and e.processDefId like ?";
                processDefId = ignoreVersion(processDefId);
                params.add(processDefId);
            }
            
            if (username != null && !username.isEmpty()) {
                condition += " and e.resourceRequesterId = ?";
                params.add(username);
            }
            
            if (state != null && !state.isEmpty()) {
                if (state.contains(".")) {
                    condition += " and s.name = ?";
                    params.add(state);
                } else {
                    condition += " and s.name <> ? and s.name like ?";
                    params.add("open.not_running.suspended");
                    params.add(state + "%");
                }
            }
        }
        Collection<SharkProcess> shProcess = find(PROCESS_ENTITY_NAME, condition, params.toArray(new String[0]), null, null, null, null);
        Set<String> ids = new HashSet<String>();
        
        if (shProcess != null && !shProcess.isEmpty()) {
            for (SharkProcess s : shProcess) {
                ids.add(s.getProcessId());
            }
        }
        
        return ids;
    };
    
    @Override
    public String getRunningActivityIdByRecordId(String id, String processDefId, String activityDefId, String username) {
        //required to disable lazy loading 
        String condition = "join fetch e.process p join fetch e.activity a  join fetch a.state s";
        Collection<String> params = new ArrayList<String>();
        
        condition += " where e.isValid is true";
        
        Collection<WorkflowProcessLink> links = getWorkflowProcessLinkDao().getLinks(id);
        Set<String> ids = new HashSet<String>();
        
        if (links != null && !links.isEmpty()) {
            condition += " and (";
            int i = 0;
            for (WorkflowProcessLink l : links) {
                if (i % 1000 == 0) {
                    if (i > 0) {
                        condition += " OR ";
                    }
                    condition += "p.processId in (";
                }

                condition += " ?,";
                params.add(l.getProcessId());

                if (i % 1000 == 999 || i == links.size() -1) {
                    condition = condition.substring(0, condition.length() - 1) + ")";
                }
                i++;
            }
            condition += ")";
        }
        
        if (processDefId != null && !processDefId.isEmpty()) {
            condition += " and p.processDefId like ?";
            processDefId = ignoreVersion(processDefId);
            params.add(processDefId);
        }
        
        if (activityDefId != null && !activityDefId.isEmpty()) {
            condition += " and a.activityDefId = ?";
            params.add(activityDefId);
        }
        
        if (username != null && !username.isEmpty()) {
            condition += getUserFilter(params, username);
        }
        
        Collection<SharkAssignment> shAss = find(ENTITY_NAME, condition, params.toArray(new String[0]), null, null, null, null);
        if (shAss != null && !shAss.isEmpty()) {
            for (SharkAssignment s : shAss) {
                return s.getActivity().getActivityId();
            }
        }
        return null;
    }
    
    @Override
    public WorkflowAssignment getAssignmentByRecordId(String id, String processDefId, String activityDefId, String username) {
        //required to disable lazy loading 
        String condition = "join fetch e.process p join fetch e.activity a  join fetch a.state s";
        Collection<String> params = new ArrayList<String>();
        
        condition += " where e.isValid is true";
        
        Collection<WorkflowProcessLink> links = getWorkflowProcessLinkDao().getLinks(id);
        Set<String> ids = new HashSet<String>();
        
        if (links != null && !links.isEmpty()) {
            condition += " and (";
            int i = 0;
            for (WorkflowProcessLink l : links) {
                if (i % 1000 == 0) {
                    if (i > 0) {
                        condition += " OR ";
                    }
                    condition += "p.processId in (";
                }

                condition += " ?,";
                params.add(l.getProcessId());

                if (i % 1000 == 999 || i == links.size() -1) {
                    condition = condition.substring(0, condition.length() - 1) + ")";
                }
                i++;
            }
            condition += ")";
        }
        
        if (processDefId != null && !processDefId.isEmpty()) {
            condition += " and p.processDefId like ?";
            processDefId = ignoreVersion(processDefId);
            params.add(processDefId);
        }
        
        if (activityDefId != null && !activityDefId.isEmpty()) {
            condition += " and a.activityDefId = ?";
            params.add(activityDefId);
        }
        
        if (username != null && !username.isEmpty()) {
            condition += getUserFilter(params, username);
        }
        
        Collection<SharkAssignment> shAss = find(ENTITY_NAME, condition, params.toArray(new String[0]), null, null, null, null);
        if (shAss != null && !shAss.isEmpty()) {
            Collection<WorkflowAssignment> ass = transformToWorkflowAssignment(shAss);
            for (WorkflowAssignment s : ass) {
                return s;
            }
        }
        return null;
    }
    
    @Override
    public Set<String> getAssignmentProcessIds(String packageId, String processDefId, String processId, String activityDefId, String username, String state) {
        
        //required to disable lazy loading 
        String condition = "join e.process p join e.activity a join a.state s";
        Collection<String> params = new ArrayList<>();
        
        condition += " where e.isValid is true";
        
        if (packageId != null || processDefId != null || processId != null || activityDefId != null || username != null || state != null) {
            if (packageId != null && !packageId.isEmpty()) {
                condition += " and p.processDefId like ?";
                params.add(packageId + "#%");
            }
            
            if (processDefId != null && !processDefId.isEmpty()) {
                condition += " and p.processDefId like ?";
                processDefId = ignoreVersion(processDefId);
                params.add(processDefId);
            }
            
            if (processId != null && !processId.isEmpty()) {
                condition += " and p.processId = ?";
                params.add(processId);
            }
            
            if (activityDefId != null && !activityDefId.isEmpty()) {
                condition += " and a.activityDefId = ?";
                params.add(activityDefId);
            }
            
            if (username != null && !username.isEmpty()) {
                condition += getUserFilter(params, username);
            }
            
            if (state != null && !state.isEmpty()) {
                condition += " and s.name <> ? and s.name like ?";
                params.add("open.not_running.suspended");
                params.add(state + "%");
            }
        }
        Collection<String> shAss = findAssignmentProcessIds(condition, params.toArray(new String[0]), null, null, null, null);
        Set<String> ass = new HashSet<>(shAss);        
        return ass;
    }
    
    /**
     * Retrieve Collection of assignment process IDs without populating other object attributes.
     * @param condition
     * @param params
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @return 
     */
    protected Collection<String> findAssignmentProcessIds(final String condition, final Object[] params, final String sort, final Boolean desc, final Integer start, final Integer rows) {
        String newCondition = StringUtil.replaceOrdinalParameters(condition, params);
        Session session = findSession();
        String query = "SELECT p.processId FROM " + ENTITY_NAME + " e " + newCondition;

        if (sort != null && !sort.equals("")) {
            String filteredSort = safeOrderByColumn(sort);
            if (filteredSort != null) {
                query += " ORDER BY " + filteredSort;

                if (desc) {
                    query += " DESC";
                }
            }
        }
        Query q = session.createQuery(query);
        setCacheable(q, null);

        int s = (start == null) ? 0 : start;
        
        //setting this unnecessarily causing performance issue 
        if (s > 0) {
            q.setFirstResult(s);
        }

        if (rows != null && rows > 0) {
            q.setMaxResults(rows);
        }

        if (params != null) {
            int i = 1;
            for (Object param : params) {
                q.setParameter(i, param);
                i++;
            }
        }

        return q.list();
    }    

    @Override
    public Collection<WorkflowAssignment> getAssignmentsByProcessIds(Collection<String> processIds, String username, String state, String sort, Boolean desc, Integer start, Integer rows) {
        // get from in-memory cache
        Cache cache = SharkUtil.getWorkflowAssignmentCache();
        if (cache != null) {
            // find uncached processIds
            Collection<String> uncachedProcessIds = new TreeSet<>(processIds);
            String cacheKeyForUser = SharkUtil.getCacheKeyForUser(username);
            Collection<String> cachedProcessIds = (Collection<String>)cache.get(cacheKeyForUser);

            // check for wflow.cacheAllAssignments system property, defaults to true
            // if true, all assignments for a user will be cached up-front in the background
            boolean cacheAllUserAssignments = "true".equals(System.getProperty(SYSTEM_PROPERTY_CACHE_ALL_USER_ASSIGNMENTS, "true"));
            if (cacheAllUserAssignments) {
                boolean cacheEmpty = (cachedProcessIds == null || cachedProcessIds.isEmpty());
                if (cacheEmpty) {
                    // cache is empty, populate cache with all user assignments in the background, subject to a timeout to avoid blocking too long
                    // put dummy value first to prevent duplicate work
                    cache.put(cacheKeyForUser, Arrays.asList(new String[] {SharkUtil.CACHE_USER_LOADING}));
                    try {
                        long timeout = 5000;
                        WorkflowUtil.executeAsync(()-> {
                            try {
                                // load all user assignments from database
                                LogUtil.info(getClass().getName(), "Loading all process IDs for " + username);
                                Collection<WorkflowAssignment> userAssignments = loadAssignmentsByProcessIds(null, username, state, null, null, null, null);

                                // store assignments in cache
                                Collection<String> newCachedProcessIds = new HashSet<>();
                                Map<String, List<WorkflowAssignment>> processAssignmentMap = userAssignments.stream()
                                    .collect(Collectors.groupingBy(WorkflowAssignment::getProcessId));
                                processAssignmentMap.forEach((processId, assignments) -> {
                                    String key = SharkUtil.getCacheKeyForAssignments(processId, username);
                                    cache.put(key, assignments);
                                    newCachedProcessIds.add(processId);
                                });
                                cache.put(cacheKeyForUser, newCachedProcessIds);
                                LogUtil.info(getClass().getName(), "Completed loading all process IDs for " + username);
                                return null;
                            } catch (Exception e) {
                                // the load can fail after the timeout below, so the loading value must not be left behind
                                clearCacheUserLoading(cache, cacheKeyForUser);
                                throw e;
                            }
                        }, timeout);
                    } catch(TimeoutException e) {
                        // ignore timeout
                    } catch(InterruptedException | ExecutionException e) {
                        // unexpected error, clear the cache
                        cache.remove(cacheKeyForUser);
                        LogUtil.error(getClass().getName(), e, "Error loading user assignments for " + username);
                    }
                }
            } else {
                // determine uncached process IDs
                if (cachedProcessIds != null) {
                    uncachedProcessIds.removeAll(cachedProcessIds);
                }

                if (!uncachedProcessIds.isEmpty()) {
                    // cache process ids for user
                    Collection<String> newCachedProcessIds = (cachedProcessIds != null) ? cachedProcessIds : new HashSet<>();
                    newCachedProcessIds.addAll(processIds);
                    cache.put(cacheKeyForUser, newCachedProcessIds);                

                    // load uncached user assignments from database
                    LogUtil.debug(getClass().getName(), "Loading uncached process IDs " + uncachedProcessIds);
                    loadCacheAssignmentsByProcessIds(cache, uncachedProcessIds, username, state);
                }
            }
            
            // get cache keys based on profile, username and processId
            Set<String> keys = processIds.stream()
                .map(processId -> SharkUtil.getCacheKeyForAssignments(processId, username))
                .collect(Collectors.toSet());
            
            // lookup keys from cache
            Map<String, List<WorkflowAssignment>> assignmentMap = (Map)cache.getAll(keys);
            List<WorkflowAssignment> matchingAssignments = new ArrayList<>();
            assignmentMap.forEach((key, assignments) -> {
                if (keys.contains(key)) {
                    matchingAssignments.addAll(assignments);
                }
            });

            // load the processes missing from the cache, e.g. while the user assignments are still loading,
            // or expired separately from the user process cache
            Collection<String> missingProcessIds = processIds.stream()
                .filter(processId -> !assignmentMap.containsKey(SharkUtil.getCacheKeyForAssignments(processId, username)))
                .collect(Collectors.toCollection(TreeSet::new));
            if (!missingProcessIds.isEmpty()) {
                LogUtil.debug(getClass().getName(), "Loading process IDs missing from cache " + missingProcessIds);
                matchingAssignments.addAll(loadCacheAssignmentsByProcessIds(cache, missingProcessIds, username, state));
                SharkUtil.addLoadedUserProcessIds(username, missingProcessIds);
            }
            return matchingAssignments;
        } else {
            // no cache available, load from database
            return loadAssignmentsByProcessIds(processIds, username, state, sort, desc, start, rows);
        }     
    }

    /**
     * Load the assignments of a user for the process IDs from the database and store them in the cache.
     * An empty list is stored for a process without assignments, so that it is not loaded again.
     * @param cache
     * @param processIds
     * @param username
     * @param state
     * @return the loaded assignments
     */
    protected Collection<WorkflowAssignment> loadCacheAssignmentsByProcessIds(Cache cache, Collection<String> processIds, String username, String state) {
        Collection<WorkflowAssignment> userAssignments = loadAssignmentsByProcessIds(processIds, username, state, null, null, null, null);
        Map<String, List<WorkflowAssignment>> processAssignmentMap = userAssignments.stream()
            .collect(Collectors.groupingBy(WorkflowAssignment::getProcessId));
        for (String processId : processIds) {
            List<WorkflowAssignment> assignments = processAssignmentMap.getOrDefault(processId, new ArrayList<>());
            cache.put(SharkUtil.getCacheKeyForAssignments(processId, username), assignments);
        }
        return userAssignments;
    }

    /**
     * Remove the user process cache if it still holds the loading value.
     * @param cache
     * @param cacheKeyForUser
     */
    protected void clearCacheUserLoading(Cache cache, String cacheKeyForUser) {
        Collection<String> cachedProcessIds = (Collection<String>)cache.get(cacheKeyForUser);
        if (cachedProcessIds != null && cachedProcessIds.contains(SharkUtil.CACHE_USER_LOADING)) {
            cache.remove(cacheKeyForUser);
        }
    }

    @Override
    public Collection<WorkflowAssignment> loadAssignmentsByProcessIds(Collection<String> processIds, String username, String state, String sort, Boolean desc, Integer start, Integer rows) {
        //sorting
        if (sort != null && !sort.isEmpty()) {
            if ("processDefId".equals(sort)) {
                sort = "p.processDefId";
            } else if ("processVersion".equals(sort)) {
                sort = "p.processVersion";
            } else if ("processId".equals(sort)) {
                sort = "p.processId";
            } else if ("processName".equals(sort)) {
                sort = "p.processName";
            } else if ("processRequesterId".equals(sort)) {
                sort = "p.processRequesterId";
            } else if ("activityName".equals(sort)) {
                sort = "a.activityName";
            } else if ("activityDefId".equals(sort)) {
                sort = "a.activityDefId";
            } else if ("dateCreated".equals(sort)) {
                sort = "a.activated";
            } else if ("assigneeName".equals(sort)) {
                sort = "e.assigneeName";
            }
        }

        //required to disable lazy loading 
        String condition = "join fetch e.process p join fetch e.activity a  join fetch a.state s";
        Collection<String> params = new ArrayList<String>();
        
        if (processIds != null || username != null || state != null) {
            condition += " where 1=1";
            
            if (processIds != null && !processIds.isEmpty()) {
                condition += " and p.processId in (?";
                for (int i = 1; i < processIds.size(); i++) {
                    condition += ",?";
                }
                condition += ")";
                params.addAll(processIds);
            }
            
            if (username != null && !username.isEmpty()) {
                condition += getUserFilter(params, username);
            }
            
            if (state != null && !state.isEmpty()) {
                condition += " and s.name like ?";
                params.add(state + "%");
            }
        }
        Collection<SharkAssignment> shAss = find(ENTITY_NAME, condition, params.toArray(new String[0]), sort, desc, start, rows);
        
        return transformToWorkflowAssignment(shAss);
    }
    
    @Override
    public Collection<WorkflowAssignment> getAssignments(String packageId, String processDefId, String processId, String activityDefId, String username, String state, String sort, Boolean desc, Integer start, Integer rows) {
        //sorting
        if (sort != null && !sort.isEmpty()) {
            if ("processDefId".equals(sort)) {
                sort = "p.processDefId";
            } else if ("processVersion".equals(sort)) {
                sort = "p.processVersion";
            } else if ("processId".equals(sort)) {
                sort = "p.processId";
            } else if ("processName".equals(sort)) {
                sort = "p.processName";
            } else if ("processRequesterId".equals(sort)) {
                sort = "p.processRequesterId";
            } else if ("activityName".equals(sort)) {
                sort = "a.activityName";
            } else if ("activityDefId".equals(sort)) {
                sort = "a.activityDefId";
            } else if ("dateCreated".equals(sort)) {
                sort = "a.activated";
            } else if ("assigneeName".equals(sort)) {
                sort = "e.assigneeName";
            }
        }

        //required to disable lazy loading 
        String condition = "join fetch e.process p join fetch e.activity a  join fetch a.state s";
        Collection<String> params = new ArrayList<String>();
        
        condition += " where e.isValid is true";
        
        if (packageId != null || processDefId != null || processId != null || activityDefId != null || username != null || state != null) {
            if (packageId != null && !packageId.isEmpty()) {
                condition += " and p.processDefId like ?";
                params.add(packageId + "#%");
            }
            
            if (processDefId != null && !processDefId.isEmpty()) {
                condition += " and p.processDefId like ?";
                processDefId = ignoreVersion(processDefId);
                params.add(processDefId);
            }
            
            if (processId != null && !processId.isEmpty()) {
                condition += " and p.processId = ?";
                params.add(processId);
            }
            
            if (activityDefId != null && !activityDefId.isEmpty()) {
                condition += " and a.activityDefId = ?";
                params.add(activityDefId);
            }
            
            if (username != null && !username.isEmpty()) {
                condition += getUserFilter(params, username);
            }
            
            if (state != null && !state.isEmpty()) {
                condition += " and s.name <> ? and s.name like ?";
                params.add("open.not_running.suspended");
                params.add(state + "%");
            }
        }
        Collection<SharkAssignment> shAss = find(ENTITY_NAME, condition, params.toArray(new String[0]), sort, desc, start, rows);
        
        return transformToWorkflowAssignment(shAss);
    }
        
    @Override
    public Collection<WorkflowActivity> getClosedActivities(String packageId, String processDefId, String processId, String activityDefId, String username, String state, String sort, Boolean desc, Integer start, Integer rows) {

        //sorting
        if (sort != null && !sort.isEmpty()) {
            if ("processDefId".equals(sort)) {
                sort = "processDefId";
            } else if ("processId".equals(sort)) {
                sort = "processId";
            } else if ("resourceId".equals(sort)) {
                sort = "resourceId";
            } else if ("activityName".equals(sort)) {
                sort = "activityName";
            } else if ("activityDefId".equals(sort)) {
                sort = "activityDefId";
            } else if ("dateCreated".equals(sort)) {
                sort = "activated";
            }
        }

        //required to disable lazy loading 
        String condition = " join e.state s";
        Collection<String> params = new ArrayList<String>();
        condition += " where 1=1";
      
        if (packageId != null || processDefId != null || processId != null || activityDefId != null || username != null || state != null) {           
            if (packageId != null && !packageId.isEmpty()) {
                condition += " and processDefId like ?";                
                params.add(packageId+"#%");
            }
            
            if (processDefId != null && !processDefId.isEmpty()) {
                condition += " and processDefId like ?";
                processDefId = ignoreVersion(processDefId);
                params.add(processDefId);
            }
            
            if (processId != null && !processId.isEmpty()) {
                condition += " and processId = ?";
                params.add(processId);
            }
            
            if (activityDefId != null && !activityDefId.isEmpty()) {
                condition += " and activityDefId = ?";
                params.add(activityDefId);
            }
            if (state != null && !state.isEmpty()) {
                condition += " and s.name like ?";
                params.add("closed."+state);
            }
            if (username != null && !username.isEmpty()) {
                condition += " and resourceId like ?";
                params.add(username);
            }
        }
                                        
        Collection<SharkActivity> shAss = find(ACTIVITY_ENTITY_NAME, condition, params.toArray(new String[0]), sort, desc, start, rows);
        
        return transformToWorkflowActivity(shAss);
    }
    
    @Override
    public Collection<WorkflowActivity> getArchivedActivities(String packageId, String processDefId, String processId, String actDefId, String username, String state, String sort, Boolean desc, Integer start, Integer rows) {

        if (sort != null && !sort.isEmpty()) {
            if (sort.equals("id")) {
                sort = "e.activityId";
            } else if (sort.equals("Started") || sort.equals("startedTime") || sort.equals("dateStarted")) {
                sort = "e.accepted";
            } else if (sort.equals("Created") || sort.equals("createdTime") || sort.equals("dateCreated")) {
                sort = "e.activated";
            } else if (sort.equals("name")) {
                sort = "e.activityName";
            } else if (sort.equals("performer")) {
                sort = "e.performer";
            }
        }
        
        //required to disable lazy loading 
        String condition = " join e.process p where 1=1";
        Collection<String> params = new ArrayList<String>();

        if (packageId != null || processDefId != null || processId != null || actDefId != null || username != null || state != null) {              
            if (packageId != null && !packageId.isEmpty()) {
                condition += " and p.processDefId like ?";          
                params.add(packageId+"#%");
            }
            
            if (processDefId != null && !processDefId.isEmpty()) {
               condition += " and p.processDefId like ?";
                processDefId = ignoreVersion(processDefId);
                params.add(processDefId);
            }
            
            if (actDefId != null && !actDefId.isEmpty()) {
                condition += " and e.activityDefId = ?";
                params.add(actDefId);
            }
            
            if (processId != null && !processId.isEmpty()) {
                condition += " and e.processId = ?";
                params.add(processId);
            }
            
            if (state != null && !state.isEmpty()) {
                condition += " and e.state like ?";
                params.add("closed."+state);
            }
            
            if (username != null && !username.isEmpty()) {
                condition += " and e.performer = ?";
                params.add(username);
            }
        }
                              
        Collection<SharkActivityHistory> shAct = find(ACTIVITY_HISTORY_ENTITY_NAME, condition, params.toArray(new String[0]), sort, desc, start, rows);
        
        return transformHistoryToWorkflowActivity(shAct);
    }

    @Override
    public int getAssignmentSize(String packageId, String processDefId, String processId, String activityDefId, String username, String state) {
        //required to disable lazy loading 
        String condition = "join e.process p join e.activity a join a.state s"; 
        Collection<String> params = new ArrayList<String>();
        
        condition += " where e.isValid is true";
        
        if (packageId != null || processDefId != null || processId != null || activityDefId != null || username != null || state != null) {
            if (packageId != null && !packageId.isEmpty()) {
                condition += " and p.processDefId like ?";
                params.add(packageId + "#%");
            }
            
            if (processDefId != null && !processDefId.isEmpty()) {
                condition += " and p.processDefId like ?";
                processDefId = ignoreVersion(processDefId);
                params.add(processDefId);
            }
            
            if (processId != null && !processId.isEmpty()) {
                condition += " and p.processId = ?";
                params.add(processId);
            }
            
            if (activityDefId != null && !activityDefId.isEmpty()) {
                condition += " and a.activityDefId = ?";
                params.add(activityDefId);
            }
            
            if (username != null && !username.isEmpty()) {
                condition += getUserFilter(params, username);
            }
            
            if (state != null && !state.isEmpty()) {
                condition += " and s.name <> ? and s.name like ?";
                params.add("open.not_running.suspended");
                params.add(state + "%");
             }
        }
        Long total = count(ENTITY_NAME, condition, params.toArray(new String[0]));
        
        if (total != null) {
            return total.intValue();
        }
        return 0;
    }
    
    @Override
    public int getClosedActivitiesSize(String packageId, String processDefId, String processId, String activityDefId, String username, String state) {
        //required to disable lazy loading 
        String condition = " join e.state s";
        Collection<String> params = new ArrayList<String>();
        condition += " where 1=1";
      
        if (packageId != null || processDefId != null || processId != null || activityDefId != null || username != null || state != null) {           
            if (packageId != null && !packageId.isEmpty()) {
                condition += " and processDefId like ?";                
                params.add(packageId+"#%");
            }
            
            if (processDefId != null && !processDefId.isEmpty()) {
                condition += " and processDefId like ?";
                processDefId = ignoreVersion(processDefId);
                params.add(processDefId);
            }
            
            if (processId != null && !processId.isEmpty()) {
                condition += " and processId = ?";
                params.add(processId);
            }
            
            if (activityDefId != null && !activityDefId.isEmpty()) {
                condition += " and activityDefId = ?";
                params.add(activityDefId);
            }
            if (state != null && !state.isEmpty()) {
                condition += " and s.name like ?";
                params.add("closed."+state);
            }
            if (username != null && !username.isEmpty()) {
                condition += " and resourceId like ?";
                params.add(username);
            }
        }
        Long total = count(ACTIVITY_ENTITY_NAME, condition, params.toArray(new String[0]));
        
        if (total != null) {
            return total.intValue();
        }
        return 0;
    }
    
    @Override
    public int getArchivedActivitiesSize(String packageId, String processDefId, String processId, String actDefId, String username, String state) {
        //required to disable lazy loading 
        String condition = " join e.process p where 1=1";
        Collection<String> params = new ArrayList<String>();

        if (packageId != null || processDefId != null || processId != null || actDefId != null || username != null || state != null) {              
            if (packageId != null && !packageId.isEmpty()) {
                condition += " and p.processDefId like ?";          
                params.add(packageId+"#%");
            }
            
            if (processDefId != null && !processDefId.isEmpty()) {
               condition += " and p.processDefId like ?";
                processDefId = ignoreVersion(processDefId);
                params.add(processDefId);
            }
            
            if (actDefId != null && !actDefId.isEmpty()) {
                condition += " and e.activityDefId = ?";
                params.add(actDefId);
            }
            
            if (processId != null && !processId.isEmpty()) {
                condition += " and e.processId = ?";
                params.add(processId);
            }
            
            if (state != null && !state.isEmpty()) {
                condition += " and e.state like ?";
                params.add("closed."+state);
            }
            
            if (username != null && !username.isEmpty()) {
                condition += " and e.performer = ?";
                params.add(username);
            }
        }
        Long total = count(ACTIVITY_HISTORY_ENTITY_NAME, condition, params.toArray(new String[0]));
        
        if (total != null) {
            return total.intValue();
        }
        return 0;
    }
    
    /**
     * Retrieve stale subflow, tools &amp; route which are safe recovery candidates.
     *
     * <p>"Looks stuck" is all this can establish: open, unassigned, and not touched since
     * {@code staleBefore}. A tool that legitimately runs longer than the stale timeout matches that
     * description exactly, so the result is a list of <em>candidates</em>, never a list of activities
     * that may be restarted. Whether an activity is genuinely abandoned is decided by
     * {@link #claimActivityForRecovery(String, String, long, long)}, which consults the execution
     * markers; keeping that check out of this query avoids joining the marker table to Shark's own
     * tables, which their differing collations make unsafe (see {@link #getOpenActivityIds}).
     *
     * @param staleBefore epoch millis; an activity is a candidate only if its last state change is at
     *                    or before this instant. A NULL {@code LastStateTime} also qualifies - the
     *                    column is nullable on Oracle and MSSQL, and a NULL cannot mean "recently
     *                    active", so excluding it would make such rows permanently unrecoverable.
     * @return rows of {@code [processDefId, processId, activityId]}, empty when nothing looks stuck
     */
    @Override
    public Collection<Object[]> getRecoverableStuckTools(long staleBefore) {
        Session session = findSession();
        String query = "SELECT e.processDefId, e.processId, e.activityId FROM SharkActivity e "
                + "LEFT JOIN SharkAssignment a ON a.activity.activityId = e.activityId "
                + "WHERE e.state.name like ?1 AND e.performer IS NULL AND a.id IS NULL "
                // LastStateTime is NOT NULL on MySQL and PostgreSQL but nullable on Oracle and MSSQL.
                // A NULL cannot mean "recently active", so it must not silently make an activity
                // permanently ineligible for recovery the way a bare "<= ?" comparison would.
                + "AND (e.lastStateTime IS NULL OR e.lastStateTime <= ?2)";
        Query q = session.createQuery(query);

        q.setParameter(1, "open.%");
        q.setParameter(2, staleBefore);
        return q.list();
    }

    @Override
    public Collection<Object[]> getRecoverableStuckToolsUsingDatabaseTime(long staleTimeout) {
        return getRecoverableStuckTools(getDatabaseCurrentTimeMillis() - staleTimeout);
    }

    /**
     * Retained only so out-of-tree callers compiled against earlier releases keep working; nothing in
     * this repo calls it apart from the test that pins its continued existence.
     *
     * @deprecated Use {@link #getRecoverableStuckTools(long)} for stale-aware recovery. This overload
     *             passes {@code Long.MAX_VALUE}, so it treats <em>every</em> open unassigned activity
     *             as a candidate - including tools that started a moment ago.
     * @return all open, unassigned tool recovery candidates, regardless of age
     */
    @Override
    @Deprecated
    public Collection<Object[]> getStuckTools() {
        return getRecoverableStuckTools(Long.MAX_VALUE);
    }

    /**
     * Records that this node has begun executing a tool activity, so a recovery scan on any node can
     * tell a live execution from an abandoned one.
     *
     * <p>Written and committed before the tool body runs, then removed by
     * {@link #clearActivityExecutionIfCompleted(String, String)} only after the surrounding workflow
     * transaction has committed Shark's completed activity state. It is refreshed by
     * {@link #heartbeatActivityExecution(String, String, long)} while the tool runs; a marker that
     * stops being refreshed is what lets another node conclude the execution died with its node.
     *
     * <p>Re-marking an activity that already has a marker keeps the original {@code startedTime} and
     * takes over the remaining fields, so a recovery restart of the same activity does not lose when
     * the work first began.
     *
     * <p>The take-over is unconditional on purpose: the caller is about to run the tool body, so it is
     * the execution that is actually live. If it replaces another node's {@code RECOVERING} claim before
     * that node's restart re-check, the re-check sees a marker it no longer owns and stands down. A
     * take-over that lands after the re-check is not detected; that needs the same stale, unmarked
     * activity to be started by the engine and by recovery at once, and was equally possible before.
     * The write is a single UPDATE, falling back to a primary-key INSERT when no row exists, because a
     * read followed by a write is not serialized here - see {@link #updateHeartbeatRows(String, Map)}.
     *
     * @param processDefId
     * @param processId
     * @param activityId the Shark activity id, and the marker's primary key
     * @param activityDefId
     * @param ownerId this node's recovery owner id, from
     *                {@link org.joget.workflow.util.WorkflowRecoveryUtil#getOwnerId()}
     * @param now epoch millis to record as the start and first heartbeat
     */
    @Override
    public void markActivityExecutionStarted(String processDefId, String processId, String activityId, String activityDefId, String ownerId, long now) {
        Map<String, Object> params = new HashMap<String, Object>();
        params.put("id", activityId);
        params.put("type", WorkflowActivityHeartbeat.TYPE_ACTIVITY);
        params.put("processDefId", processDefId);
        params.put("processId", processId);
        params.put("activityDefId", activityDefId);
        params.put("ownerId", ownerId);
        params.put("status", WorkflowActivityHeartbeat.STATUS_RUNNING);
        params.put("now", now);
        String takeOver = "UPDATE " + HEARTBEAT_ENTITY_NAME + " h SET h.type = :type, h.processDefId = :processDefId, "
                + "h.processId = :processId, h.activityDefId = :activityDefId, h.ownerId = :ownerId, "
                + "h.status = :status, h.lastHeartbeatTime = :now WHERE h.id = :id";
        if (updateHeartbeatRows(takeOver, params) > 0) {
            return;
        }

        WorkflowActivityHeartbeat heartbeat = new WorkflowActivityHeartbeat();
        heartbeat.setId(activityId);
        heartbeat.setType(WorkflowActivityHeartbeat.TYPE_ACTIVITY);
        heartbeat.setProcessDefId(processDefId);
        heartbeat.setProcessId(processId);
        heartbeat.setActivityDefId(activityDefId);
        heartbeat.setOwnerId(ownerId);
        heartbeat.setStatus(WorkflowActivityHeartbeat.STATUS_RUNNING);
        heartbeat.setStartedTime(now);
        heartbeat.setLastHeartbeatTime(now);
        try {
            insertHeartbeat(heartbeat);
        } catch (RuntimeException e) {
            // A recovery scan inserted its claim between the UPDATE and the INSERT. This execution is
            // the live one, so take the row over exactly as if it had been there all along.
            if (!isConstraintViolation(e)) {
                throw e;
            }
            findSession().clear();
            if (updateHeartbeatRows(takeOver, params) == 0) {
                throw e;
            }
        }
    }

    /**
     * Production entry point that timestamps the marker with the authoritative database clock.
     */
    @Override
    public void markActivityExecutionStarted(String processDefId, String processId, String activityId,
            String activityDefId, String ownerId) {
        markActivityExecutionStarted(processDefId, processId, activityId, activityDefId, ownerId,
                getDatabaseCurrentTimeMillis());
    }

    /**
     * Refreshes a running execution's marker, which is how this node keeps proving the tool is alive.
     *
     * <p>Only the owning node may refresh, and only while the marker is still {@code RUNNING}: once a
     * recovery scan has moved it to {@code RECOVERING} the original executor has lost the activity and
     * must not be able to claw it back, or two nodes would each believe they own it.
     *
     * @param activityId
     * @param ownerId the node claiming to own the execution; a blank id owns nothing
     * @param now epoch millis to record as the latest heartbeat
     * @return true if the marker was refreshed; false when it is gone, owned by another node, or no
     *         longer {@code RUNNING} - all of which mean this node should stop assuming it is protected
     */
    @Override
    public boolean heartbeatActivityExecution(String activityId, String ownerId, long now) {
        if (isBlank(ownerId)) {
            return false;
        }
        // Owner and status are in the WHERE clause, not checked after a read: a claim that lands
        // between a read and a write would otherwise be overwritten and the lost execution revived.
        Map<String, Object> params = new HashMap<String, Object>();
        params.put("id", activityId);
        params.put("ownerId", ownerId);
        params.put("status", WorkflowActivityHeartbeat.STATUS_RUNNING);
        params.put("now", now);
        return updateHeartbeatRows("UPDATE " + HEARTBEAT_ENTITY_NAME + " h SET h.lastHeartbeatTime = :now "
                + "WHERE h.id = :id AND h.ownerId = :ownerId AND h.status = :status", params) > 0;
    }

    @Override
    public boolean heartbeatActivityExecution(String activityId, String ownerId) {
        return heartbeatActivityExecution(activityId, ownerId, getDatabaseCurrentTimeMillis());
    }

    /**
     * The owner id recorded on an activity's recovery marker, or null when the activity has no marker.
     * Read-only - this is for diagnostics, not for ownership decisions, which must be made by a single
     * conditional statement; see {@link #updateHeartbeatRows(String, Map)}.
     * @param activityId
     * @return the owning node's id, or null when no marker exists
     */
    @Override
    public String getActivityExecutionOwner(String activityId) {
        WorkflowActivityHeartbeat heartbeat = readHeartbeat(activityId);
        return (heartbeat != null) ? heartbeat.getOwnerId() : null;
    }

    /**
     * Releases a recovery claim once its restart attempt is over, leaving any other marker alone.
     *
     * <p>Only a {@code RECOVERING} row owned by {@code ownerId} is removed. When the restart ran the tool again and its transaction rolled back, the tool handler has
     * already replaced the claim with a {@code RUNNING} marker that it deliberately leaves to age into
     * stale recovery; deleting that here would contradict that choice.
     *
     * @param activityId
     * @param ownerId the node that claimed the activity
     * @return true when the claim was removed
     */
    @Override
    public boolean releaseActivityRecoveryClaim(String activityId, String ownerId) {
        return deleteOwnedHeartbeat(activityId, ownerId, WorkflowActivityHeartbeat.STATUS_RECOVERING);
    }

    /**
     * Removes an execution marker only after the activity's completed state is visible in this new
     * transaction. This is called from transaction after-completion, never from the tool handler's
     * finally block, so a rollback cannot expose an unfinished activity without its marker.
     *
     * <p>The completed state is read first and the delete is conditional on owner and {@code RUNNING}
     * status, so a marker another node has claimed in the meantime is never removed. A closed activity
     * cannot reopen, so reading its state before the delete leaves no window that matters.
     *
     * @return true when this owner removed the marker
     */
    @Override
    public boolean clearActivityExecutionIfCompleted(String activityId, String ownerId) {
        if (isBlank(ownerId)) {
            return false;
        }

        // Read by query, not session.get: Shark writes activity state outside Hibernate, so a cached
        // entity can still show an open state after the activity has closed.
        Query q = findSession().createQuery("SELECT e.activityId, s.name FROM SharkActivity e LEFT JOIN e.state s "
                + "WHERE e.activityId = :activityId");
        q.setParameter("activityId", activityId);
        List<Object[]> rows = q.list();
        if (!rows.isEmpty()) {
            String stateName = (String) rows.get(0)[1];
            // Do not infer completion merely from an unfamiliar or temporarily incomplete state.
            // The row may only be cleared when the committed status is explicitly closed. A missing
            // activity is also safe because Shark has already archived/deleted it after completion.
            if (stateName == null || !stateName.startsWith("closed.")) {
                return false;
            }
        }

        return deleteOwnedHeartbeat(activityId, ownerId, WorkflowActivityHeartbeat.STATUS_RUNNING);
    }

    /**
     * The current time on the database server's clock, in epoch millis.
     *
     * <p>The database clock - not the local one - is the timebase for every ownership decision here,
     * because two cluster nodes with skewed clocks must still agree on what "abandoned" means. Reading
     * it from the database on every call put a round trip in front of every marker write and every
     * heartbeat, so a reading is sampled and then advanced locally; see
     * {@link #getDatabaseCurrentTimeMillis(long)} for why that keeps the property intact.
     *
     * @return the database clock in epoch millis
     */
    protected long getDatabaseCurrentTimeMillis() {
        return getDatabaseCurrentTimeMillis(WorkflowRecoveryUtil.getClockSampleIntervalMillis());
    }

    /**
     * Serves the database clock from a cached reading, advanced by the elapsed time since it was taken.
     *
     * <p>What the recovery mechanism actually needs from the database clock is a timebase all nodes
     * <em>share</em>, not a fresh reading: a node whose local clock is an hour off must not decide that
     * another node's heartbeat is stale. Anchoring to one database reading and advancing it locally
     * preserves exactly that, because the anchor - not the local clock's absolute value - is what every
     * node has in common. Only the <em>rate</em> difference between the two clocks accumulates, and it is
     * re-anchored on every refresh; ordinary hardware drifts under 100 ppm, which is tens of milliseconds
     * across a five-minute sample against a stale timeout measured in minutes.
     *
     * <p>Elapsed time comes from {@link System#nanoTime()} and never from
     * {@link System#currentTimeMillis()}: the wall clock can be stepped by NTP or by an operator, and a
     * backwards step would make a marker written moments ago look arbitrarily old - the precise
     * false-positive this mechanism exists to avoid.
     *
     * <p>Cached per tenant profile, because virtual-host profiles are separate databases whose servers
     * can have unrelated clocks; one shared anchor would hand tenant A's timebase to tenant B. Held on
     * the instance rather than statically so the entries cannot outlive the DAO.
     *
     * @param sampleIntervalMillis how long a reading may be reused; 0 or less reads the database every
     *                             time
     * @return the database clock in epoch millis
     */
    protected long getDatabaseCurrentTimeMillis(long sampleIntervalMillis) {
        if (sampleIntervalMillis <= 0) {
            return readDatabaseCurrentTimeMillis();
        }

        String profile = getDatabaseClockCacheKey();
        if (profile == null) {
            // Without a tenant identity there is no safe key: reusing one anchor across profiles would
            // hand one tenant's database timebase to another. Reading every time is the safe fallback.
            return readDatabaseCurrentTimeMillis();
        }
        DatabaseClockSample sample = databaseClockSamples.get(profile);
        if (sample != null && sample.getAgeNanos() < sampleIntervalMillis * 1000000L) {
            return sample.deriveCurrentTimeMillis();
        }

        // Bracket the query and anchor the reading to the midpoint of the round trip. The database
        // produced its timestamp somewhere inside that window, so pairing the reading with either end
        // would bias every derived timestamp by the query latency - in opposite directions.
        long beforeNanos = System.nanoTime();
        long databaseTimeMillis = readDatabaseCurrentTimeMillis();
        long afterNanos = System.nanoTime();
        databaseClockSamples.put(profile, new DatabaseClockSample(databaseTimeMillis,
                beforeNanos + (afterNanos - beforeNanos) / 2));
        reportClockDisagreement(profile, databaseTimeMillis, System.currentTimeMillis());
        return databaseTimeMillis;
    }

    /**
     * Logs an error, once per profile, when the database clock and this node's clock are far apart.
     *
     * <p>Markers and leases are timed on the database clock, but Shark stamps an activity's last state
     * change from the node's clock and the candidate query compares the two. A large difference delays
     * recovery or makes fresh activities look old, and nothing else would show why.
     *
     * @param profile the tenant profile the reading belongs to
     * @param databaseTimeMillis the database clock, in epoch millis
     * @param localTimeMillis this node's clock, in epoch millis
     * @return true when the difference was reported by this call
     */
    protected boolean reportClockDisagreement(String profile, long databaseTimeMillis, long localTimeMillis) {
        long difference = databaseTimeMillis - localTimeMillis;
        if (Math.abs(difference) <= CLOCK_DISAGREEMENT_REPORT_MILLIS || !reportedClockDisagreements.add(profile)) {
            return false;
        }
        LogUtil.error(SharkWorkflowAssignmentDaoImpl.class.getName(), null, "The database clock is "
                + Math.abs(difference / 1000) + "s " + (difference > 0 ? "ahead of" : "behind")
                + " this node's clock for profile " + profile + ". Stuck activity recovery compares the two,"
                + " so recovery may be delayed or may consider recent activities stale. Synchronise the clocks.");
        return true;
    }

    /**
     * Reads the database server's clock so leases written by different cluster nodes share one timebase.
     *
     * <p>The value is computed by the database as a UTC epoch number. Reading a timestamp instead would
     * pass through the JDBC driver's time zone conversion, which depends on the JVM's default zone and
     * the session's zone, so nodes in different zones would disagree by hours and a repeated daylight
     * saving hour would step the reading back and forth.
     */
    protected long readDatabaseCurrentTimeMillis() {
        Long epochMillis = findSession().doReturningWork(connection -> {
            String sql = getDatabaseEpochMillisSql(connection.getMetaData().getDatabaseProductName());
            if (sql == null) {
                return null;
            }
            try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
                if (rs.next()) {
                    BigDecimal value = rs.getBigDecimal(1);
                    if (value != null) {
                        return value.longValue();
                    }
                }
                return null;
            }
        });
        if (epochMillis != null) {
            return epochMillis;
        }
        return readDatabaseCurrentTimestampMillis();
    }

    /**
     * @param databaseProductName the name reported by the JDBC driver's metadata
     * @return a query returning the database clock as UTC epoch millis in one numeric column, or null
     *         for an engine without one here
     */
    protected String getDatabaseEpochMillisSql(String databaseProductName) {
        String product = databaseProductName != null ? databaseProductName.toLowerCase(Locale.ENGLISH) : "";
        if (product.contains("mysql") || product.contains("mariadb")) {
            return "SELECT TIMESTAMPDIFF(MICROSECOND, '1970-01-01 00:00:00', UTC_TIMESTAMP(6)) DIV 1000";
        }
        if (product.contains("postgresql")) {
            return "SELECT FLOOR(EXTRACT(EPOCH FROM clock_timestamp()) * 1000)";
        }
        if (product.contains("microsoft sql server")) {
            // Whole days plus the millis since midnight: DATEDIFF_BIG needs SQL Server 2016, and a
            // plain DATEDIFF in milliseconds overflows its int result.
            return "SELECT CAST(DATEDIFF(DAY, '1970-01-01', t) AS BIGINT) * 86400000"
                    + " + DATEDIFF(MILLISECOND, CAST(CAST(t AS DATE) AS DATETIME2), t)"
                    + " FROM (SELECT SYSUTCDATETIME() AS t) x";
        }
        if (product.contains("oracle")) {
            return "SELECT EXTRACT(DAY FROM d) * 86400000 + EXTRACT(HOUR FROM d) * 3600000"
                    + " + EXTRACT(MINUTE FROM d) * 60000 + FLOOR(EXTRACT(SECOND FROM d) * 1000)"
                    + " FROM (SELECT SYS_EXTRACT_UTC(SYSTIMESTAMP) - TIMESTAMP '1970-01-01 00:00:00' d FROM DUAL)";
        }
        return null;
    }

    /**
     * Reads the database clock as a timestamp, for engines {@link #getDatabaseEpochMillisSql(String)}
     * does not cover. The result is only correct when the JVM and the database session share a zone.
     */
    protected long readDatabaseCurrentTimestampMillis() {
        Query q = findSession().createQuery("SELECT CURRENT_TIMESTAMP FROM SharkActivityState s");
        q.setMaxResults(1);
        Object value = q.uniqueResult();
        if (value instanceof Date) {
            return ((Date) value).getTime();
        }
        if (value instanceof Calendar) {
            return ((Calendar) value).getTimeInMillis();
        }
        throw new IllegalStateException("Could not read the workflow database clock");
    }

    /**
     * The cache key for a database clock reading: the profile the Hibernate session is actually routed
     * to, which is the one thing that determines <em>which</em> database clock was read.
     *
     * @return the tenant profile, or null when it cannot be determined - which callers must treat as
     *         "do not cache" rather than substituting a default, because a shared key would serve one
     *         tenant's timebase to another
     */
    protected String getDatabaseClockCacheKey() {
        try {
            String profile = DynamicDataSourceManager.getCurrentProfile();
            return (profile == null || profile.trim().isEmpty())
                    ? DynamicDataSourceManager.DEFAULT_PROFILE : profile;
        } catch (Exception e) {
            LogUtil.debug(getClass().getName(), "Could not determine the profile for the database clock cache: " + e.getMessage());
            return null;
        }
    }

    /**
     * One reading of the database clock, paired with the monotonic reading taken alongside it so the
     * database time can be advanced without asking the database again.
     */
    protected static class DatabaseClockSample {

        private final long databaseTimeMillis;
        private final long sampleNanoTime;

        protected DatabaseClockSample(long databaseTimeMillis, long sampleNanoTime) {
            this.databaseTimeMillis = databaseTimeMillis;
            this.sampleNanoTime = sampleNanoTime;
        }

        /**
         * @return how long ago this reading was taken, from the monotonic clock
         */
        protected long getAgeNanos() {
            return System.nanoTime() - sampleNanoTime;
        }

        /**
         * @return the database clock now, in epoch millis
         */
        protected long deriveCurrentTimeMillis() {
            return databaseTimeMillis + (System.nanoTime() - sampleNanoTime) / 1000000L;
        }
    }

    /**
     * Takes the cross-node lock that limits a tenant to one recovery scan at a time.
     *
     * <p>The lock lives in the same table as the execution markers, distinguished by
     * {@link WorkflowActivityHeartbeat#TYPE_RECOVERY_LOCK} and a key prefix, so no extra schema is
     * needed and the database - not a cache or an Ignite member view - arbitrates. That matters because
     * a node can be partitioned from the cluster while still reaching the database.
     *
     * <p>A live lock is honoured; a lock whose owner stopped heartbeating past {@code staleBefore} is
     * stealable, which is what lets recovery continue after the node that held it was killed. The
     * current owner may always re-acquire, so a repeated scan on one node is not blocked by itself.
     * When no lock row exists the primary key decides the race between two nodes inserting at once.
     *
     * @param lockKey profile-scoped lock key from
     *                {@link org.joget.workflow.util.WorkflowRecoveryUtil#getRecoveryLockKey(String)}
     * @param ownerId this node's recovery owner id
     * @param now epoch millis to record as the start and first heartbeat
     * @param staleBefore epoch millis; a lock last heartbeated at or before this is treated as dead
     * @return true if this node now holds the lock and may scan
     */
    @Override
    public boolean acquireRecoveryLock(String lockKey, String ownerId, long now, long staleBefore) {
        if (isBlank(ownerId)) {
            return false;
        }
        String id = getRecoveryLockId(lockKey);
        // A live owner keeps the lock until its heartbeat goes stale; stale locks are stealable. The
        // condition is evaluated by the UPDATE itself, so of several nodes stealing the same stale lock
        // only the first matches: its write makes the row fresh and owned before the next one is
        // evaluated against it.
        Map<String, Object> params = new HashMap<String, Object>();
        params.put("id", id);
        params.put("ownerId", ownerId);
        params.put("status", WorkflowActivityHeartbeat.STATUS_LOCKED);
        params.put("now", now);
        params.put("staleBefore", staleBefore);
        if (updateHeartbeatRows("UPDATE " + HEARTBEAT_ENTITY_NAME + " h SET h.ownerId = :ownerId, "
                + "h.status = :status, h.startedTime = :now, h.lastHeartbeatTime = :now WHERE h.id = :id "
                + "AND (h.ownerId = :ownerId OR h.lastHeartbeatTime IS NULL OR h.lastHeartbeatTime <= :staleBefore)",
                params) > 0) {
            return true;
        }
        if (readHeartbeat(id) != null) {
            // The row exists and the UPDATE did not match it, so a live owner holds the lock.
            return false;
        }

        try {
            WorkflowActivityHeartbeat lock = new WorkflowActivityHeartbeat();
            lock.setId(id);
            lock.setType(WorkflowActivityHeartbeat.TYPE_RECOVERY_LOCK);
            lock.setOwnerId(ownerId);
            lock.setStatus(WorkflowActivityHeartbeat.STATUS_LOCKED);
            lock.setStartedTime(now);
            lock.setLastHeartbeatTime(now);
            // The primary key on wf_activity_heartbeat decides the race when two nodes claim at once.
            insertHeartbeat(lock);
            return true;
        } catch (RuntimeException e) {
            // Catching org.hibernate.exception.ConstraintViolationException alone never matches: save()
            // flushes, and SessionImpl.flush() runs the failure through Hibernate's ExceptionConverter,
            // which wraps it in javax.persistence.PersistenceException. Every losing node then threw
            // instead of reporting the lost race, and a cold cluster start logged N-1 spurious recovery
            // errors during exactly the incident this feature exists for. See issue #1531.
            if (!isConstraintViolation(e)) {
                throw e;
            }
            LogUtil.debug(getClass().getName(), "Unable to acquire workflow recovery lock " + lockKey + ": " + e.getMessage());
            findSession().clear();
            return false;
        }
    }

    @Override
    public boolean acquireRecoveryLock(String lockKey, String ownerId, long staleTimeout) {
        long now = getDatabaseCurrentTimeMillis();
        return acquireRecoveryLock(lockKey, ownerId, now, now - staleTimeout);
    }

    /**
     * Keeps a held recovery lock alive, so a long scan is not mistaken for a dead one.
     *
     * <p>Refusing a non-owner is not merely tidy: if any node could refresh the lock, a node that had
     * already lost it would keep the row looking fresh forever, the real owner's expiry would never be
     * observed, and both nodes would believe they may recover. Pinned by
     * {@code testRecoveryLockHeartbeatRejectedFromAnotherNode}.
     *
     * @param lockKey
     * @param ownerId the node claiming to hold the lock
     * @param now epoch millis to record as the latest heartbeat
     * @return true if the lock was refreshed; false when it is gone or now held by another node, which
     *         tells the caller its scan is no longer authoritative
     */
    @Override
    public boolean heartbeatRecoveryLock(String lockKey, String ownerId, long now) {
        if (isBlank(ownerId)) {
            return false;
        }
        // Only the current owner may refresh the lock, which prevents an old worker from
        // extending a lock that another node has already taken over.
        Map<String, Object> params = new HashMap<String, Object>();
        params.put("id", getRecoveryLockId(lockKey));
        params.put("ownerId", ownerId);
        params.put("now", now);
        return updateHeartbeatRows("UPDATE " + HEARTBEAT_ENTITY_NAME + " h SET h.lastHeartbeatTime = :now "
                + "WHERE h.id = :id AND h.ownerId = :ownerId", params) > 0;
    }

    @Override
    public boolean heartbeatRecoveryLock(String lockKey, String ownerId) {
        return heartbeatRecoveryLock(lockKey, ownerId, getDatabaseCurrentTimeMillis());
    }

    /**
     * Gives up the recovery lock at the end of a scan, so the next scan need not wait out the stale
     * timeout. A no-op when the lock has already been taken over by another node.
     *
     * @param lockKey
     * @param ownerId the node releasing the lock; only its own lock is removed
     */
    @Override
    public void releaseRecoveryLock(String lockKey, String ownerId) {
        deleteOwnedHeartbeat(getRecoveryLockId(lockKey), ownerId, null);
    }

    /**
     * Decides whether one candidate activity is genuinely abandoned, and if so reserves it for this node
     * to restart. This is the single point where a "looks stuck" candidate from
     * {@link #getRecoverableStuckTools(long)} becomes something it is safe to touch.
     *
     * <p>A marker whose heartbeat is still fresh always wins and the claim is refused - including when
     * the fresh marker belongs to this same node, because "my own JVM is running this tool right now" is
     * precisely the case the recovery scan must not act on. Otherwise the marker is moved from
     * {@code RUNNING} to {@code RECOVERING} under this node's ownership, which both reserves the
     * activity and stops the original executor from heartbeating it back to life.
     *
     * <p>An activity with no marker at all is claimed by inserting one. That covers a tool abandoned by
     * a node that died before writing a marker, and an activity stuck for reasons unrelated to tool
     * execution; the primary key resolves two nodes racing to insert.
     *
     * <p>A caller that gets {@code false} must leave the marker completely alone: deleting it would
     * remove the live executor's protection.
     *
     * @param activityId
     * @param ownerId this node's recovery owner id
     * @param now epoch millis to record on the claim
     * @param staleBefore epoch millis; a marker heartbeated after this is considered alive and wins
     * @return true if this node has reserved the activity and may restart it; false if it is still live,
     *         has vanished, or another node won the race
     */
    @Override
    public boolean claimActivityForRecovery(String activityId, String ownerId, long now, long staleBefore) {
        if (isBlank(ownerId)) {
            return false;
        }
        // A fresh heartbeat always wins, even when it belongs to the same JVM owner. Staleness is part
        // of the UPDATE's own WHERE clause, so a heartbeat the live executor commits at any point before
        // this statement makes it match nothing, and once this statement has run the executor's own
        // heartbeat no longer matches (owner and status have changed) - there is no read/write window
        // in which a live execution can be taken over. Moving RUNNING to RECOVERING also reserves the
        // activity: the claim's fresh timestamp stops a second node's identical UPDATE from matching.
        Map<String, Object> params = new HashMap<String, Object>();
        params.put("id", activityId);
        params.put("type", WorkflowActivityHeartbeat.TYPE_ACTIVITY);
        params.put("ownerId", ownerId);
        params.put("status", WorkflowActivityHeartbeat.STATUS_RECOVERING);
        params.put("now", now);
        params.put("staleBefore", staleBefore);
        if (updateHeartbeatRows("UPDATE " + HEARTBEAT_ENTITY_NAME + " h SET h.status = :status, "
                + "h.ownerId = :ownerId, h.lastHeartbeatTime = :now WHERE h.id = :id AND h.type = :type "
                + "AND (h.lastHeartbeatTime IS NULL OR h.lastHeartbeatTime <= :staleBefore)", params) > 0) {
            return true;
        }
        if (readHeartbeat(activityId) != null) {
            // The marker exists and did not match, so it is fresh: someone is executing or recovering it.
            return false;
        }

        SharkActivity activity = getActivity(activityId);
        if (activity == null) {
            return false;
        }

        WorkflowActivityHeartbeat heartbeat;
        try {
            heartbeat = new WorkflowActivityHeartbeat();
            heartbeat.setId(activityId);
            heartbeat.setType(WorkflowActivityHeartbeat.TYPE_ACTIVITY);
            heartbeat.setProcessDefId(activity.getProcessDefId());
            heartbeat.setProcessId(activity.getProcessId());
            heartbeat.setActivityDefId(activity.getActivityDefId());
            heartbeat.setOwnerId(ownerId);
            heartbeat.setStatus(WorkflowActivityHeartbeat.STATUS_RECOVERING);
            heartbeat.setStartedTime(now);
            heartbeat.setLastHeartbeatTime(now);
            // An activity with no heartbeat row was never claimed; the primary key decides the race
            // if another node is claiming the same activity at the same time.
            insertHeartbeat(heartbeat);
            return true;
        } catch (RuntimeException e) {
            // See acquireRecoveryLock: the violation arrives wrapped in a PersistenceException, so only
            // an unwrapping check can tell "another node claimed this first" from a real failure.
            if (!isConstraintViolation(e)) {
                throw e;
            }
            LogUtil.debug(getClass().getName(), "Unable to claim activity " + activityId + " for recovery: " + e.getMessage());
            findSession().clear();
            return false;
        }
    }

    /**
     * Whether a failed insert failed because another node had already inserted the same primary key.
     *
     * <p>Only a constraint violation means "someone else won the race"; a lock wait timeout, a missing
     * table or a connection failure must propagate rather than be reported as a lost race, or a node
     * would silently skip recovery believing another node had taken it.
     *
     * <p>The cause chain has to be walked because Hibernate reports a violation raised inside
     * {@code flush()} as a {@link PersistenceException} wrapping
     * {@link ConstraintViolationException}, while a violation raised outside the flush arrives as the
     * native type. Spring's {@code SQLExceptionTranslator} can add a further layer.
     *
     * @param t the throwable caught around the insert; may be null
     * @return true when the throwable, or anything it wraps, is a constraint violation
     */
    protected boolean isConstraintViolation(Throwable t) {
        Throwable cause = t;
        // Bounded because a malformed cause chain can be cyclic, and this runs on the recovery path.
        for (int depth = 0; cause != null && depth < 20; depth++) {
            if (cause instanceof ConstraintViolationException
                    || cause instanceof org.springframework.dao.DataIntegrityViolationException
                    || cause instanceof java.sql.SQLIntegrityConstraintViolationException) {
                return true;
            }
            if (cause == cause.getCause()) {
                break;
            }
            cause = cause.getCause();
        }
        return false;
    }

    /**
     * Renews the tenant recovery lease and, only if that succeeded, claims one activity.
     *
     * <p>The renewal is a single conditional UPDATE that matches only while this node still owns a
     * fresh lease, so a worker that resumes after its lease was stolen cannot claim new work. The two
     * statements are not one atomic unit, and do not need to be: the lease only keeps nodes from
     * scanning the same tenant at the same time, while the guarantee that one activity is restarted at
     * most once comes from the claim itself, which is atomic on its own row.
     *
     * <p>The renewal doubles as the scan's per-candidate lease check, so a lost lease is reported as
     * such rather than as an unclaimable activity, and the caller stops the scan.
     */
    @Override
    public RecoveryClaim claimActivityForRecoveryIfLockOwned(String lockKey, String activityId,
            String ownerId, long staleTimeout) {
        if (isBlank(ownerId)) {
            return RecoveryClaim.LEASE_LOST;
        }
        long now = getDatabaseCurrentTimeMillis();
        long staleBefore = now - staleTimeout;
        Map<String, Object> params = new HashMap<String, Object>();
        params.put("id", getRecoveryLockId(lockKey));
        params.put("ownerId", ownerId);
        params.put("status", WorkflowActivityHeartbeat.STATUS_LOCKED);
        params.put("now", now);
        params.put("staleBefore", staleBefore);
        if (updateHeartbeatRows("UPDATE " + HEARTBEAT_ENTITY_NAME + " h SET h.lastHeartbeatTime = :now "
                + "WHERE h.id = :id AND h.ownerId = :ownerId AND h.status = :status "
                + "AND h.lastHeartbeatTime > :staleBefore", params) == 0) {
            return RecoveryClaim.LEASE_LOST;
        }
        return claimActivityForRecovery(activityId, ownerId, now, staleBefore)
                ? RecoveryClaim.CLAIMED : RecoveryClaim.NOT_CLAIMABLE;
    }

    /**
     * Re-checks, inside the restart transaction, that a claimed activity is still worth restarting.
     *
     * <p>{@link #getRecoverableStuckTools(long)} reads a batch of candidates and the batch is then
     * worked through one at a time, so by the time an activity's turn comes it may have been completed,
     * assigned, or resumed. This confirms both halves again in one place: Shark still shows the activity
     * open and unassigned, <em>and</em> the marker is still this node's fresh {@code RECOVERING} claim.
     *
     * <p>The staleness predicate here is deliberately identical to the one in
     * {@link #getRecoverableStuckTools(long)}, including its treatment of a NULL {@code LastStateTime}.
     * If the two ever diverge, an activity the scan selects can be rejected here on every pass and so
     * never recovered at all.
     *
     * <p>The process and activity rows are requested with {@code PESSIMISTIC_WRITE} in the engine's
     * order, but under the product-wide {@code coordinator_class=jdbc} configuration those locks are not
     * held past the statement, so nothing here relies on them for exclusion. What keeps a live execution
     * safe is the marker: the claim this method re-reads was taken atomically, and the original executor
     * can neither heartbeat it back nor be overtaken while it heartbeats. The lock order is kept so it
     * stays correct if the transaction configuration is ever fixed.
     *
     * @param processId the owning process, locked first to keep this in step with the engine's lock
     *                  order; may be null only for callers that have no process context, which then
     *                  accept the deadlock risk described below
     * @param activityId
     * @param ownerId this node's recovery owner id; the claim must belong to it
     * @param staleBefore epoch millis, the same value used to select the candidate
     * @return true if the restart should go ahead
     */
    @Override
    public boolean isActivityRecoverableForOwner(String processId, String activityId, String ownerId, long staleBefore) {
        Session session = findSession();
        // LOCK ORDER: process row, then activity row - the same order Shark takes them in, because
        // CustomWfActivityWrapper loads the process before the activity. Taking the activity row first
        // (as this method originally did) has recovery and normal engine traffic contending in opposite
        // directions, so InnoDB breaks the cycle by killing one of them - and the victim can be the
        // user's own workflow transaction, which surfaces as a visible failure. Recovery is a background
        // safety net that can wait or retry on the next scan, so it is the side that must queue. Do not
        // reorder these two locks. See issue #1531.
        if (processId != null && !processId.trim().isEmpty() && getProcessForUpdate(processId) == null) {
            // No owning process row means there is nothing coherent left to restart.
            return false;
        }
        // Requested in the engine's order (see the method javadoc for why the lock itself is not relied on).
        SharkActivity activity = getActivityForUpdate(activityId);
        if (activity == null || activity.getState() == null || activity.getState().getName() == null
                || !activity.getState().getName().startsWith("open.")
                || activity.getPerformer() != null
                || (activity.getLastStateTime() != null && activity.getLastStateTime() > staleBefore)) {
            return false;
        }

        Query assignmentQuery = session.createQuery(
                "SELECT COUNT(a.id) FROM SharkAssignment a WHERE a.activity.activityId = ?1");
        assignmentQuery.setParameter(1, activityId);
        if (((Long) assignmentQuery.uniqueResult()) > 0) {
            return false;
        }

        WorkflowActivityHeartbeat heartbeat = readHeartbeat(activityId);
        return heartbeat != null
                && isOwnedBy(heartbeat, ownerId)
                && WorkflowActivityHeartbeat.STATUS_RECOVERING.equals(heartbeat.getStatus())
                && getLastHeartbeatTime(heartbeat) > staleBefore;
    }

    @Override
    public boolean isActivityRecoverableForOwnerUsingDatabaseTime(String processId, String activityId,
            String ownerId, long staleTimeout) {
        long now = getDatabaseCurrentTimeMillis();
        return isActivityRecoverableForOwner(processId, activityId, ownerId, now - staleTimeout);
    }

    /**
     * Removes activity heartbeat rows whose Shark activity is gone or no longer open.
     *
     * <p>Markers are normally removed by the code that wrote them, but a node killed mid-execution
     * leaves its markers behind - and a marker on an activity that has since closed is worse than
     * useless: it is stale metadata that a later claim decision has to reason about. Run at the start of
     * every scan so those rows cannot accumulate for the lifetime of the install.
     *
     * <p>Only {@link WorkflowActivityHeartbeat#TYPE_ACTIVITY} rows are considered; the recovery lock is
     * managed by its own acquire/release pair and must not be swept away here.
     *
     * @return number of heartbeat rows removed
     */
    @Override
    public int cleanupOrphanedActivityRecoveryMarkers() {
        Session session = findSession();
        Query markersQuery = session.createQuery("FROM WorkflowActivityHeartbeat h WHERE h.type = ?1");
        markersQuery.setParameter(1, WorkflowActivityHeartbeat.TYPE_ACTIVITY);
        List<WorkflowActivityHeartbeat> markers = markersQuery.list();
        if (markers == null || markers.isEmpty()) {
            return 0;
        }

        Set<String> openActivityIds = getOpenActivityIds(markers);
        List<String> orphanIds = new ArrayList<String>();
        for (WorkflowActivityHeartbeat marker : markers) {
            if (marker.getId() != null && !openActivityIds.contains(marker.getId())) {
                orphanIds.add(marker.getId());
            }
        }
        // Bulk conditional deletes rather than per-entity deletes: an owner's own after-commit clear can
        // remove a row between this listing and the delete, and an entity delete that then matches no row
        // fails the flush and abandons the rest of the sweep. A missing row simply isn't counted here.
        // Only stale markers are removed: a tool's marker is committed in its own transaction before the
        // engine's transaction that created the activity row commits, so a fresh marker whose activity is
        // not visible yet belongs to a live execution. Deleting it would leave that tool unprotected. A
        // genuinely orphaned fresh marker is removed by a later sweep once it has gone stale.
        long staleBefore = getDatabaseCurrentTimeMillis() - WorkflowRecoveryUtil.getStaleTimeoutMillis();
        int cleared = 0;
        for (int start = 0; start < orphanIds.size(); start += ACTIVITY_ID_BATCH_SIZE) {
            Query delete = session.createQuery("DELETE FROM " + HEARTBEAT_ENTITY_NAME
                    + " h WHERE h.type = :type AND h.id IN (:ids)"
                    + " AND (h.lastHeartbeatTime IS NULL OR h.lastHeartbeatTime <= :staleBefore)");
            delete.setParameter("type", WorkflowActivityHeartbeat.TYPE_ACTIVITY);
            delete.setParameter("staleBefore", staleBefore);
            delete.setParameterList("ids", orphanIds.subList(start, Math.min(start + ACTIVITY_ID_BATCH_SIZE, orphanIds.size())));
            cleared += delete.executeUpdate();
        }
        return cleared;
    }

    /**
     * Of the activities the given markers point at, returns the ids that are still open.
     *
     * <p>The activity ids are passed as BIND PARAMETERS instead of joining SHKActivities.Id directly to
     * wf_activity_heartbeat.id, because the two tables can carry different collations: the heartbeat
     * table is created by hbm2ddl on upgraded installs without an explicit collation, so it inherits
     * the database default (utf8mb4_0900_ai_ci on MySQL 8) while every shipped Joget table is pinned
     * to utf8mb4_unicode_ci. A column-to-column comparison across the two then fails with
     * "Illegal mix of collations", whereas a parameter is coerced to the column's own collation.
     * Getting this wrong disables the orphan sweep at every startup, silently and permanently; pinned by
     * {@code testCleanupWorksWhenHeartbeatTableCollationDiffersFromActivityTable}.
     *
     * <p>Batched at {@link #ACTIVITY_ID_BATCH_SIZE} because the IN list is as long as the number of live
     * markers, which on a busy cluster is the number of concurrently running tools.
     *
     * @param markers the markers whose activities should be checked
     * @return the subset of those activity ids that are still in an {@code open.*} state
     */
    protected Set<String> getOpenActivityIds(Collection<WorkflowActivityHeartbeat> markers) {
        Set<String> activityIds = new HashSet<String>();
        for (WorkflowActivityHeartbeat marker : markers) {
            if (marker.getId() != null) {
                activityIds.add(marker.getId());
            }
        }

        Set<String> openActivityIds = new HashSet<String>();
        List<String> batch = new ArrayList<String>(activityIds);
        Session session = findSession();
        for (int start = 0; start < batch.size(); start += ACTIVITY_ID_BATCH_SIZE) {
            List<String> ids = batch.subList(start, Math.min(start + ACTIVITY_ID_BATCH_SIZE, batch.size()));
            Query q = session.createQuery("SELECT e.activityId FROM SharkActivity e JOIN e.state s "
                    + "WHERE e.activityId IN (:activityIds) AND s.name like :openState");
            q.setParameterList("activityIds", ids);
            q.setParameter("openState", "open.%");
            openActivityIds.addAll(q.list());
        }
        return openActivityIds;
    }

    /**
     * @param activityId
     * @return the Shark activity, or null when it no longer exists
     */
    protected SharkActivity getActivity(String activityId) {
        return (SharkActivity) findSession().get(ACTIVITY_ENTITY_NAME, activityId);
    }

    protected SharkActivity getActivityForUpdate(String activityId) {
        Session session = findSession();
        SharkActivity activity = (SharkActivity) session.get(ACTIVITY_ENTITY_NAME, activityId);
        if (activity != null) {
            session.refresh(activity, new LockOptions(LockMode.PESSIMISTIC_WRITE));
        }
        return activity;
    }

    /**
     * Loads a process row with a {@code PESSIMISTIC_WRITE} request. Recovery asks for this <em>before</em>
     * {@link #getActivityForUpdate(String)} so that, if the locks are ever held, it contends with normal
     * engine traffic in the same direction rather than deadlocking against it. Under the current
     * {@code coordinator_class=jdbc} configuration the lock is released when the statement ends; see
     * {@link #isActivityRecoverableForOwner(String, String, String, long)}.
     *
     * @param processId
     * @return the locked process, or null when it no longer exists
     */
    protected SharkProcess getProcessForUpdate(String processId) {
        Session session = findSession();
        SharkProcess process = (SharkProcess) session.get(PROCESS_ENTITY_NAME, processId);
        if (process != null) {
            session.refresh(process, new LockOptions(LockMode.PESSIMISTIC_WRITE));
        }
        return process;
    }

    /**
     * Reads a marker or recovery lock row straight from the database.
     *
     * <p>A scalar projection rather than {@code session.get} or an entity query: the conditional UPDATE
     * and DELETE statements in this class bypass the session, so a managed copy of the row can be out of
     * date, and an entity query would hand that stale managed copy back. The returned object is
     * detached and always reflects the row as the database has it now.
     *
     * @param id an activity id, or a prefixed recovery lock id from {@link #getRecoveryLockId(String)}
     * @return a detached copy of the row, or null when it does not exist
     */
    protected WorkflowActivityHeartbeat readHeartbeat(String id) {
        Query q = findSession().createQuery("SELECT h.type, h.processDefId, h.processId, h.activityDefId, "
                + "h.ownerId, h.status, h.startedTime, h.lastHeartbeatTime FROM " + HEARTBEAT_ENTITY_NAME
                + " h WHERE h.id = :id");
        q.setParameter("id", id);
        List<Object[]> rows = q.list();
        if (rows == null || rows.isEmpty()) {
            return null;
        }
        Object[] row = rows.get(0);
        WorkflowActivityHeartbeat heartbeat = new WorkflowActivityHeartbeat();
        heartbeat.setId(id);
        heartbeat.setType((String) row[0]);
        heartbeat.setProcessDefId((String) row[1]);
        heartbeat.setProcessId((String) row[2]);
        heartbeat.setActivityDefId((String) row[3]);
        heartbeat.setOwnerId((String) row[4]);
        heartbeat.setStatus((String) row[5]);
        heartbeat.setStartedTime((Long) row[6]);
        heartbeat.setLastHeartbeatTime((Long) row[7]);
        return heartbeat;
    }

    /**
     * Runs one conditional UPDATE or DELETE on wf_activity_heartbeat and returns how many rows matched.
     *
     * <p>This is how every ownership transition in this class is made. Every Joget session factory runs
     * with {@code hibernate.transaction.coordinator_class=jdbc} under {@code JtaTransactionManager}, so
     * the connection stays in autocommit and a {@code SELECT ... FOR UPDATE} lock is gone as soon as the
     * statement ends: a read followed by a write is never serialized with another node doing the same.
     * A single statement whose WHERE clause states the expected current owner, status or staleness is,
     * on every supported database - the row is re-evaluated against its latest committed version before
     * it is changed - so exactly one of several racing callers sees a row count of one.
     *
     * @param hql an UPDATE or DELETE against {@link #HEARTBEAT_ENTITY_NAME}
     * @param params named parameters
     * @return the number of rows changed
     */
    protected int updateHeartbeatRows(String hql, Map<String, Object> params) {
        Session session = findSession();
        Query q = session.createQuery(hql);
        for (Map.Entry<String, Object> param : params.entrySet()) {
            q.setParameter(param.getKey(), param.getValue());
        }
        // No session.clear() afterwards: it would detach every entity the caller's session holds, not just
        // this row. Nothing here reads a marker back as a managed entity - see readHeartbeat(String).
        return q.executeUpdate();
    }

    /**
     * Deletes a marker or lock row only if it belongs to the given owner, and optionally only in the
     * given status, as one conditional statement.
     *
     * @param id the row id
     * @param ownerId the owner that must still hold the row; a blank owner deletes nothing
     * @param status the status the row must still be in, or null for any status
     * @return true when the row was deleted
     */
    protected boolean deleteOwnedHeartbeat(String id, String ownerId, String status) {
        if (isBlank(ownerId)) {
            return false;
        }
        Map<String, Object> params = new HashMap<String, Object>();
        params.put("id", id);
        params.put("ownerId", ownerId);
        String hql = "DELETE FROM " + HEARTBEAT_ENTITY_NAME + " h WHERE h.id = :id AND h.ownerId = :ownerId";
        if (status != null) {
            params.put("status", status);
            hql += " AND h.status = :status";
        }
        return updateHeartbeatRows(hql, params) > 0;
    }

    protected boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    /**
     * Inserts a marker or recovery lock row, and only ever inserts.
     *
     * <p>Deliberately not {@code AbstractSpringDao.save}, which merges: a merge of a row another node
     * has already committed silently turns into an UPDATE, so both nodes would believe they won the
     * race the primary key is supposed to arbitrate. {@code persist} always emits the INSERT, so the
     * loser gets the constraint violation that {@link #isConstraintViolation(Throwable)} expects.
     *
     * @param heartbeat a new row whose id has been assigned
     */
    protected void insertHeartbeat(WorkflowActivityHeartbeat heartbeat) {
        Session session = findSession();
        session.persist(HEARTBEAT_ENTITY_NAME, heartbeat);
        session.flush();
    }

    /**
     * Whether the given node owns the given marker.
     *
     * <p>A blank owner id can never own anything: it would otherwise match every other node that also
     * has no owner id, turning each ownership guard in this class into a no-op. Owner ids come from
     * {@link org.joget.workflow.util.WorkflowRecoveryUtil#getOwnerId()}, which never returns blank,
     * so this only rejects rows written by an older release or by a caller passing an empty value.
     * Recovery ownership used to be {@code ServerUtil.getServerName()}, which is the empty string
     * whenever the optional {@code wflow.name} property is unset - hence the guard. See issue #1531.
     *
     * @param heartbeat may be null
     * @param ownerId may be null or blank, neither of which owns anything
     * @return true only if the marker exists and records exactly this owner
     */
    protected boolean isOwnedBy(WorkflowActivityHeartbeat heartbeat, String ownerId) {
        return heartbeat != null && ownerId != null && !ownerId.trim().isEmpty()
                && heartbeat.getOwnerId() != null && heartbeat.getOwnerId().equals(ownerId);
    }

    /**
     * @param heartbeat may be null
     * @return the last heartbeat in epoch millis, or 0 when unknown - which reads as "infinitely stale"
     *         to every freshness comparison, the safe direction for a row with no usable timestamp
     */
    protected long getLastHeartbeatTime(WorkflowActivityHeartbeat heartbeat) {
        return (heartbeat != null && heartbeat.getLastHeartbeatTime() != null) ? heartbeat.getLastHeartbeatTime() : 0L;
    }

    /**
     * Namespaces a recovery lock so it cannot collide with an activity id in the shared primary key.
     *
     * @param lockKey profile-scoped lock key
     * @return the row id to store the lock under
     */
    protected String getRecoveryLockId(String lockKey) {
        return WorkflowActivityHeartbeat.RECOVERY_LOCK_ID_PREFIX + lockKey;
    }

    @Override
    public Collection<String> getPackageDefIds(String packageId) {
        Session session = findSession();
        String query = "SELECT distinct e.processDefId FROM SharkProcess e WHERE e.processDefId like ?1";
        Query q = session.createQuery(query);
        setCacheable(q, null);
        
        q.setParameter(1, packageId + "#%");

        return q.list();
    }
    
    protected Collection find(final String entityName, final String customField, final String condition, final Object[] params, final String sort, final Boolean desc, final Integer start, final Integer rows) {
        Session session = findSession();
        String query = "SELECT e.processId, e.processDefId, e.processName, e.resourceRequesterId, s.name";
        String newCondition = StringUtil.replaceOrdinalParameters(condition, params);
        query += customField + " FROM " + entityName + " e " + newCondition;

        if (sort != null && !sort.equals("")) {
            String filteredSort = safeOrderByColumn(sort);
            if (filteredSort != null) {
                query += " ORDER BY " + filteredSort;

                if (desc) {
                    query += " DESC";
                }
            }
        }
        Query q = session.createQuery(query);
        setCacheable(q, null);

        int s = (start == null) ? 0 : start;
        
        //setting this unnecessarily causing performance issue 
        if (s > 0) {
            q.setFirstResult(s);
        }

        if (rows != null && rows > 0) {
            q.setMaxResults(rows);
        }

        if (params != null) {
            int i = 1;
            for (Object param : params) {
                q.setParameter(i, param);
                i++;
            }
        }

        return q.list();
    }
    
    protected Collection<WorkflowAssignment> transformToWorkflowAssignment(Collection<SharkAssignment> shAss) {
        Collection<WorkflowAssignment> ass = new ArrayList<WorkflowAssignment>();
        
        Map<String, Long> limits = new HashMap<String, Long>();
        WorkflowManager wm = (WorkflowManager) WorkflowUtil.getApplicationContext().getBean("workflowManager");
        
        //transform to WorkflowAssignment
        if (shAss != null && !shAss.isEmpty()) {
            for (SharkAssignment s : shAss) {
                WorkflowAssignment a = new WorkflowAssignment();
                a.setActivityId(s.getActivity().getActivityId());
                a.setActivityDefId(s.getActivity().getActivityDefId());
                a.setActivityName(s.getActivity().getActivityName());
                a.setProcessDefId(s.getProcess().getProcessDefId());
                a.setProcessId(s.getProcess().getProcessId());
                a.setProcessName(s.getProcess().getProcessName());
                a.setProcessRequesterId((s.getProcess().getProcessRequesterId() != null)?s.getProcess().getProcessRequesterId():s.getProcess().getResourceRequesterId());
                a.setProcessVersion(s.getProcess().getProcessVersion());
                a.setAssigneeName(s.getAssigneeName());
                a.setAccepted(s.getIsAccepted());
                
                Date dateCreated = new Date(s.getActivity().getActivated());
                a.setDateCreated(dateCreated);
                
                //get duedate & service level value
                Long limit = limits.get(a.getProcessDefId() + "|" + a.getActivityDefId());
                if (limit == null) {
                    limit = wm.getActivityLimit(a.getProcessDefId(), a.getActivityDefId());
                    limits.put(a.getProcessDefId() + "|" + a.getActivityDefId(), limit);
                }
                
                if (limit > 0) {
                    Date dueDate = wm.getDueDateProceedByPlugin(a.getProcessId(), a.getActivityDefId(), limit, dateCreated, dateCreated);
                    a.setDueDate(dueDate);
                    
                    a.setServiceLevelValue(wm.getServiceLevelValue(dateCreated, null, dueDate));
                } else {
                    a.setServiceLevelValue(-1);
                }
                
                //subflow
                if (s.getProcess().getProcessRequesterId() != null && !s.getProcess().getProcessRequesterId().isEmpty()) {
                    a.setSubflow(true);
                    if (workflowProcessLinkDao.getWorkflowProcessLink(a.getProcessId()) == null) {
                        workflowProcessLinkDao.addWorkflowProcessLink(s.getProcess().getProcessRequesterId(), a.getProcessId());
                    }
                }
                
                if (WorkflowUtil.containsHashVariable(a.getProcessName())) {
                    a.setProcessName(WorkflowUtil.processVariable(a.getProcessName(), null, a));
                }
                
                ass.add(a);
            }
        }
        return ass;
    }
    
    protected Collection<WorkflowProcess> transformToWorkflowProcess(Collection shProcess) {
        Collection<WorkflowProcess> processes = new ArrayList<WorkflowProcess>();
        WorkflowManager workflowManager = (WorkflowManager) WorkflowUtil.getApplicationContext().getBean("workflowManager");
        
        if (shProcess != null && !shProcess.isEmpty()) {
            for (Object o : shProcess) {
                Object[] temp = (Object[]) o;
                String processId = (String) temp[0];
                String processDefId = (String) temp[1];
                String processName = (String) temp[2];
                String resourceRequesterId = (String) temp[3];
                String state = (String) temp[4];
                String recordId = (String) temp[5];
                if (recordId == null) {
                    recordId = processId;
                }
                
                WorkflowProcess workflowProcess = new WorkflowProcess();
                workflowProcess.setRecordId(recordId);
                workflowProcess.setId(processDefId);
                workflowProcess.setInstanceId(processId);
                workflowProcess.setName(processName);
                workflowProcess.setState(state);
                workflowProcess.setPackageId(WorkflowUtil.getProcessDefPackageId(processDefId));
                workflowProcess.setVersion(WorkflowUtil.getProcessDefVersion(processDefId));
                workflowProcess.setRequesterId(resourceRequesterId);
                
                WorkflowProcess trackWflowProcess = workflowManager.getRunningProcessInfo(processId);
                workflowProcess.setStartedTime(trackWflowProcess.getStartedTime());
                workflowProcess.setFinishTime(trackWflowProcess.getFinishTime());
                workflowProcess.setDue(trackWflowProcess.getDue());
                processes.add(workflowProcess);
            }
        }
        
        return processes;
    }

    protected Collection<WorkflowActivity> transformToWorkflowActivity(Collection<SharkActivity> shActivity) {
        Collection<WorkflowActivity> activity = new ArrayList<>();
        if (shActivity != null && !shActivity.isEmpty()) {
            for (SharkActivity shAct : shActivity) {
                WorkflowActivity wfActivity = new WorkflowActivity();         
                wfActivity.setId(shAct.getActivityId());
                wfActivity.setName(shAct.getActivityName());
                wfActivity.setActivityDefId(shAct.getActivityDefId());
                wfActivity.setState(shAct.getState().getName());              
                wfActivity.setProcessId(shAct.getProcessId());
                wfActivity.setProcessDefId(shAct.getProcessDefId());
                wfActivity.setPerformer(shAct.getResourceId());               
                activity.add(wfActivity);
            }
        }
        return activity;
    }
    
    private String ignoreVersion(String processDefId) {
        processDefId = processDefId.replaceAll("#[0-9]+#", "#%#");
        return processDefId;
    }

    @Override
    public WorkflowProcessLinkDao getWorkflowProcessLinkDao() {
        return workflowProcessLinkDao;
    }

    @Override
    public void setWorkflowProcessLinkDao(WorkflowProcessLinkDao workflowProcessLinkDao) {
        this.workflowProcessLinkDao = workflowProcessLinkDao;
    }
    
    protected String getUserFilter(Collection<String> params, String username) {
        String condition = "";
                
        Map<String, Collection<String>> replacementUsers = WorkflowUtil.getReplacementUsers(username);

        if (replacementUsers == null || replacementUsers.isEmpty()) {
            condition += " and e.assigneeName = ?";
            params.add(username);
        } else {
            condition += " and (e.assigneeName = ?";
            params.add(username);
            
            for (String u : replacementUsers.keySet()) {
                Collection<String> processes = replacementUsers.get(u);
                condition += " or (e.assigneeName = ?";
                params.add(u);
                
                if (processes != null && !processes.isEmpty()) {
                    condition += " and (";
                    String processCond = "";
                    for (String p : processes) {
                        String[] temp = p.split(":");
                        if (temp.length > 0 && !temp[0].isEmpty()) {
                            String processDefId = temp[0] + "#%";
                            if (temp.length > 1 && !temp[1].isEmpty()) {
                                processDefId += "#" + temp[1];
                            }
                            if (!processCond.isEmpty()) {
                                processCond += " or ";
                            }
                            
                            processCond += "p.processDefId like ?";
                            params.add(processDefId);                            
                        }
                    }
                    condition += processCond + ")";
                }
                
                condition += ")";
            }

            condition += ")";
        }
        
        return condition;  
    }
    
    /**
     * Migrate the process instance from one version to another version
     * @param packageId 
     * @return  
     */
    @Override
    public Collection<String> getMigrateProcessInstances(String packageId){
        Session session = findSession();
        String query = "SELECT e.id" + " FROM MigrateProcess e WHERE e.name like ?1 escape '!' and e.state in (1000000, 1000002, 1000004) ORDER BY e.oid";

        Query q = session.createQuery(query);
        setCacheable(q, null);
        
        //escaped: unescaped, the '_' in "my_app" would also select myXapp's instances, which the
        //migration would then abort for having no definition in this package
        q.setParameter(1, escapeLikePattern(packageId) + "#%");

        return q.list();
    }
    
    @Override
    public MigrateActivity getActivityProcessDefId(String actId) {
        return (MigrateActivity) find("MigrateActivity", actId);
    }
    
    @Override
    public Set<String> getUsedVersion(String packageId) {
        Session session = findSession();
        String pattern = escapeLikePattern(packageId) + "#%";
        String query = "SELECT e.processDefId" + " FROM MigrateActivity e WHERE e.processDefId like ?1 escape '!'";

        Query q = session.createQuery(query);
        setCacheable(q, null);
        
        q.setParameter(1, pattern);

        Set<String> usedVersions = new HashSet<String>(q.list());

        //Process rows count too. A migrating instance has its process row written last, so one
        //interrupted part way through has its activities on the new version while its process row
        //still names the old one. Removing a version terminates and deletes every process on it,
        //so the old version must still count as used until that instance is migrated.
        Query processQuery = session.createQuery("SELECT DISTINCT e.name FROM MigrateProcess e WHERE e.name like ?1 escape '!'");
        setCacheable(processQuery, null);
        processQuery.setParameter(1, pattern);
        usedVersions.addAll(processQuery.list());

        return usedVersions;
    }
    
    /**
     * Migrate the process instance from one version to another version
     * @param processId
     * @param newVersion
     * @return true only when the instance runs on the new version. A false result does not say
     *      whether the instance cannot be migrated or whether an error prevented the attempt;
     *      callers that need to tell those apart, such as one deciding whether to abort the
     *      instance, must use {@link #migrateProcessInstanceWithResult(String, String)} instead.
     */
    @Override
    public boolean migrateProcessInstance(String processId, String newVersion){
        return ProcessMigrationResult.MIGRATED.equals(migrateProcessInstanceWithResult(processId, newVersion));
    }

    /**
     * Migrate the process instance from one version to another version, reporting why the
     * migration did not happen when it does not.
     * <p>
     * Only an {@link ProcessMigrationResult#isAbortable() abortable} outcome means the instance
     * genuinely cannot exist in the new version. {@link ProcessMigrationResult#ERROR} covers
     * transient conditions, such as the Hibernate session being closed by a server shutdown, so
     * the instance must be left on its current version and retried rather than aborted.
     * </p>
     * <p>
     * The platform's DAO writes are not transactional (each statement commits as it runs), so an
     * interruption can land between any two of the writes below. They are ordered so that every
     * such state is retried and completed: see the comment above the writes. Only the columns the
     * migration owns are written (the rows' process definition), never a whole row read earlier, so
     * whatever the engine changes in a row meanwhile is kept.
     * </p>
     * <p>
     * Keep the "migrate" prefix on this name. The tx advice in wfsharkApplicationContext.xml
     * marks get*&#47;load* methods read-only, so renaming this to getX or loadX would silently
     * discard the writes it performs.
     * </p>
     *
     * @param processId
     * @param newVersion
     * @return the outcome of the migration attempt
     */
    @Override
    public ProcessMigrationResult migrateProcessInstanceWithResult(String processId, String newVersion){
        if (processId == null || processId.isEmpty()) {
            return ProcessMigrationResult.ERROR;
        }

        try {
            //get running process for migration
            ArrayList<MigrateProcess> processes = (ArrayList<MigrateProcess>) find("MigrateProcess", "where e.id = ? and e.state in (1000000, 1000002, 1000004)", new String[]{processId}, null, null, null, null);

            if (processes.isEmpty()) {
                //the instance closed between the work list being queried and this point, which is
                //common during a long migration. Nothing to migrate, and nothing to abort either.
                return ProcessMigrationResult.NOT_RUNNING;
            }

            MigrateProcess process = processes.get(0);

            String processDefId = process.getName().replaceAll("#[0-9]+#", "#" + newVersion + "#");

            if (process.getName().equalsIgnoreCase(processDefId)) {
                return ProcessMigrationResult.MIGRATED;
            }

            ArrayList<MigrateProcessDefinition> definitions = (ArrayList<MigrateProcessDefinition>) find("MigrateProcessDefinition", "where e.name = ?", new String[]{processDefId}, null, null, null, null);

            if (definitions.isEmpty()) {
                //the process was removed or renamed in the new package version, so this instance
                //has nowhere to go. This is permanent, not transient: a closed session raises an
                //exception rather than returning an empty definition list.
                return ProcessMigrationResult.MISSING_PROCESS_DEFINITION;
            }

            MigrateProcessDefinition definition = definitions.get(0);

            //get running activity for migration
            Collection<MigrateActivity> acts = find("MigrateActivity", "where e.processId = ? and e.state in (1000001, 1000003, 1000005)", new String[]{processId}, null, null, null, null);

            if (acts.isEmpty()) {
                //a running instance with no running activity has nothing to carry over
                return ProcessMigrationResult.MISSING_ACTIVITY;
            }

            boolean hasMissingActivity = false;

            WorkflowManager wm = (WorkflowManager) WorkflowUtil.getApplicationContext().getBean("workflowManager");

            //the throwing variant: getProcessActivityDefinitionList swallows a failure into an empty
            //or partial list, which would read below as activities missing from the new version
            //and get a healthy instance aborted
            Map<String, WorkflowActivity> currentActivities = new HashMap<String, WorkflowActivity>();
            Collection<WorkflowActivity> currentActivityList = ((SharkWorkflowManager) wm).internalGetProcessActivityDefinitionList(process.getName());
            for (WorkflowActivity act : currentActivityList) {
                currentActivities.put(act.getId(), act);
            }
            Map<String, WorkflowActivity> activities = new HashMap<String, WorkflowActivity>();
            Collection<WorkflowActivity> activityList = ((SharkWorkflowManager) wm).internalGetProcessActivityDefinitionList(processDefId);
            for (WorkflowActivity act : activityList) {
                activities.put(act.getId(), act);
            }

            //a process this instance is running always has activities, so an empty list means the
            //definition did not read properly rather than that the activities are gone, and that
            //is not a reason to abort
            if (currentActivityList.isEmpty() || activityList.isEmpty()) {
                LogUtil.warn(SharkWorkflowAssignmentDaoImpl.class.getName(), "No activity definitions found for " + (currentActivityList.isEmpty() ? process.getName() : processDefId) + " while migrating Process Instance ID " + processId + "; leaving it on its current version.");
                return ProcessMigrationResult.ERROR;
            }

            for (MigrateActivity a : acts) {
                WorkflowActivity cAct = currentActivities.get(a.getDefId());
                WorkflowActivity nAct = activities.get(a.getDefId());

                if (cAct != null && nAct != null && cAct.getType().equals(nAct.getType())) {
                    if (a.getPerformer() != null && nAct.getType().equals(WorkflowActivity.TYPE_SUBFLOW)) {
                        ProcessMigrationResult subflowResult = migrateProcessInstanceWithResult(a.getPerformer(), newVersion);
                        if (ProcessMigrationResult.ERROR.equals(subflowResult)) {
                            //a transient subflow failure does not make the parent unmigratable;
                            //retry both in a later migration rather than abort a healthy parent
                            return ProcessMigrationResult.ERROR;
                        } else if (subflowResult.isAbortable()) {
                            //a child that genuinely cannot exist in the new version blocks its
                            //parent too, since the parent's subflow activity is waiting on it.
                            hasMissingActivity = true;
                            break;
                        }
                        //MIGRATED, or NOT_RUNNING: a child that has already closed needs no
                        //migration and leaves nothing that stops the parent from moving
                    }
                } else {
                    hasMissingActivity = true;
                    break;
                }
            }

            if (hasMissingActivity) {
                return ProcessMigrationResult.MISSING_ACTIVITY;
            }

            //Written in this order on purpose: activities, assignments, then the process row. Each
            //write commits on its own, so an interruption can land between any two of them. The
            //process row's name is what getMigrateProcessInstances selects instances by: while it
            //still names the old version the instance is picked up again and these idempotent
            //writes are repeated, and once it names the new version every other row has already
            //moved. getUsedVersion counts process rows for the same reason.

            //Only the columns the migration owns are written, never a whole row: the rows above were read
            //before the definitions were, and the engine keeps working meanwhile. Written back whole, an
            //activity it closed in between would be running again.
            Collection<MigrateActivity> allActs = find("MigrateActivity", "where e.processId = ?", new String[]{processId}, null, null, null, null);
            for (MigrateActivity a : allActs) {
                if (activities.containsKey(a.getDefId())) {
                    updateActivityProcessDefId(a.getId(), processDefId);
                }
            }

            Collection<MigrateAssignment> assignments = find("MigrateAssignment", "where e.processId = ?", new String[]{processId}, null, null, null, null);
            for (MigrateAssignment a : assignments) {
                updateAssignmentProcessDefId(a.getOid(), processDefId);
            }

            String fromProcessDefId = process.getName();
            if (updateProcessDefinition(processId, fromProcessDefId, processDefId, definition.getOid()) == 0) {
                //closed, removed or moved by someone else since it was read
                Object[] now = readProcessNameAndState(processId);
                if (now == null || !isOpenProcessState((Long) now[1])) {
                    return ProcessMigrationResult.NOT_RUNNING;
                }
                if (processDefId.equalsIgnoreCase((String) now[0])) {
                    //another migration moved it here, and ran the engine step for it
                    return ProcessMigrationResult.MIGRATED;
                }
                LogUtil.warn(SharkWorkflowAssignmentDaoImpl.class.getName(), "Process Instance ID " + processId + " moved from " + fromProcessDefId + " to " + now[0] + " while it was being migrated to " + processDefId + "; leaving it there.");
                return ProcessMigrationResult.ERROR;
            }

            //after the process row: the engine loads the instance's definition from it. It gets a copy, so
            //the row this session loaded is never changed and nothing is left for a later flush to write
            //back. This step reports its own failures only to the log, so an interruption inside it leaves
            //the instance on the new version without the new version's added variables, or with its
            //deadlines deleted and not re-created.
            MigrateProcess migrated = new MigrateProcess();
            migrated.setId(process.getId());
            migrated.setOid(process.getOid());
            migrated.setState(process.getState());
            migrated.setName(processDefId);
            migrated.setProcessDefinition(definition.getOid());
            ((SharkWorkflowManager) wm).internalUpdateMigratedProcess(migrated, acts);

            return ProcessMigrationResult.MIGRATED;
        } catch (Exception e) {
            logMigrationError(processId, e);
            discardPendingChanges();
            return ProcessMigrationResult.ERROR;
        }
    }

    /**
     * Moves one activity row to a process definition. Only that column is written.
     *
     * @param activityId
     * @param processDefId
     * @return the number of rows updated
     */
    protected int updateActivityProcessDefId(String activityId, String processDefId) {
        Query q = findSession().createQuery("update MigrateActivity e set e.processDefId = ?1 where e.id = ?2");
        q.setParameter(1, processDefId);
        q.setParameter(2, activityId);
        return q.executeUpdate();
    }

    /**
     * Moves one assignment row to a process definition. Only that column is written.
     *
     * @param assignmentOid
     * @param processDefId
     * @return the number of rows updated
     */
    protected int updateAssignmentProcessDefId(Long assignmentOid, String processDefId) {
        Query q = findSession().createQuery("update MigrateAssignment e set e.processDefId = ?1 where e.oid = ?2");
        q.setParameter(1, processDefId);
        q.setParameter(2, assignmentOid);
        return q.executeUpdate();
    }

    /**
     * Moves the process row. Only while it is still open and still on the definition it was read on.
     *
     * @param processId
     * @param fromProcessDefId the definition the row was read on
     * @param toProcessDefId
     * @param definitionOid the oid of the target definition
     * @return the number of rows updated: 0 when the row closed, went or moved since it was read
     */
    protected int updateProcessDefinition(String processId, String fromProcessDefId, String toProcessDefId, Long definitionOid) {
        Query q = findSession().createQuery("update MigrateProcess e set e.name = ?1, e.processDefinition = ?2 where e.id = ?3 and e.name = ?4 and e.state in (" + OPEN_PROCESS_STATES + ")");
        q.setParameter(1, toProcessDefId);
        q.setParameter(2, definitionOid);
        q.setParameter(3, processId);
        q.setParameter(4, fromProcessDefId);
        return q.executeUpdate();
    }

    /**
     * The process row's definition name and state as the database has them now, not as this session
     * loaded them.
     *
     * @param processId
     * @return {name, state}, or null when there is no row
     */
    protected Object[] readProcessNameAndState(String processId) {
        Query q = findSession().createQuery("select e.name, e.state from MigrateProcess e where e.id = ?1");
        q.setParameter(1, processId);
        List rows = q.list();
        return (rows == null || rows.isEmpty()) ? null : (Object[]) rows.get(0);
    }

    private static boolean isOpenProcessState(Long state) {
        return state != null && (state == 1000000L || state == 1000002L || state == 1000004L);
    }

    /**
     * Drop whatever the failed attempt changed but did not get written, such as a row it modified
     * just before its write failed. Left in the session, a later flush (at the latest when the call
     * completes) could still write it, out of the order the migration relies on.
     */
    private void discardPendingChanges() {
        try {
            findSession().clear();
        } catch (Exception e) {
            //no usable session, so nothing pending in it either
        }
    }

    /**
     * Whether any process definition of the given package version is deployed in the workflow
     * engine.
     * <p>
     * Reads the same table the per-instance migration decision reads, so the two cannot disagree:
     * a migration guarded by this never reaches an instance only to find its target definition
     * missing. Unlike WorkflowManager.getProcessList, a failure propagates instead of being
     * swallowed into an empty result, so a caller can tell "not deployed" from "could not check".
     * </p>
     * <p>
     * The package id is escaped before it goes into the LIKE pattern: '_' and '%' are wildcards,
     * so an unescaped "my_app" would also match "myXapp" and report a version that does not exist
     * for this package -- after which the migration would find no definition for every instance
     * and abort all of them. '!' is the escape character rather than a backslash, which MySQL
     * reads as a string-literal escape.
     * </p>
     *
     * @param packageId
     * @param version
     * @return true when at least one process definition of that package version exists
     */
    @Override
    public boolean isProcessVersionDeployed(String packageId, String version) {
        String pattern = escapeLikePattern(packageId) + "#" + escapeLikePattern(version) + "#%";
        Long matches = count("MigrateProcessDefinition", "where e.name like ? escape '!'", new Object[]{pattern});
        return matches != null && matches > 0;
    }

    /**
     * Escape a value for a LIKE pattern that declares '!' as its escape character.
     *
     * @param value
     * @return the value with '!', '%' and '_' escaped
     */
    static String escapeLikePattern(String value) {
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    /**
     * Log a migration failure, collapsing repeats.
     * <p>
     * A server shutdown tears the Hibernate session out from under every instance still left in
     * a migration, so an unthrottled log here emits one full stack trace per remaining instance
     * -- tens of thousands of them, competing for the log lock while the server is trying to
     * exit. Emit one stack trace per interval and count the rest. The window is time based so it
     * recovers on its own, without the DAO needing to know where a migration batch begins.
     * </p>
     *
     * @param processId
     * @param e
     */
    protected void logMigrationError(String processId, Exception e) {
        long suppressed = claimMigrationErrorLogWindow(currentProfileForLogging(), System.currentTimeMillis());
        if (suppressed < 0) {
            return;
        }

        String message = processId;
        if (suppressed > 0) {
            message = processId + " (and " + suppressed + " further migration errors not logged)";
        }
        LogUtil.error(SharkWorkflowAssignmentDaoImpl.class.getName(), e, message);
    }

    /**
     * Decide, for one profile, whether a migration error may be logged now.
     * <p>
     * compareAndSet so exactly one of several concurrent migrations claims the window: a plain
     * read-then-write lets two of them both log, and lets the getAndSet below discard a count the
     * other one had just taken.
     * </p>
     *
     * @param profile the profile the error belongs to
     * @param now the current time in milliseconds
     * @return -1 when this error should be suppressed (it is counted instead), otherwise the number
     *      of errors suppressed in this profile since the last one logged, to report with this one
     */
    static long claimMigrationErrorLogWindow(String profile, long now) {
        MigrationErrorLogWindow window = migrationErrorLogWindows.get(profile);
        if (window == null) {
            migrationErrorLogWindows.putIfAbsent(profile, new MigrationErrorLogWindow());
            window = migrationErrorLogWindows.get(profile);
        }

        long last = window.lastLogTime.get();
        if (now - last >= MIGRATION_ERROR_LOG_INTERVAL_MS && window.lastLogTime.compareAndSet(last, now)) {
            return window.suppressed.getAndSet(0);
        }
        window.suppressed.incrementAndGet();
        return -1;
    }

    /**
     * The profile this thread is working on, for keying the error-log throttle.
     *
     * @return the current profile, or an empty string when none is set
     */
    private static String currentProfileForLogging() {
        String profile;
        try {
            profile = DynamicDataSourceManager.getCurrentProfile();
        } catch (Exception e) {
            profile = null;
        }
        return (profile == null) ? "" : profile;
    }
    
    public void saveProcessHistory(SharkProcessHistory history) {
        super.saveOrUpdate(PROCESS_HISTORY_ENTITY_NAME, history);
    }
    
    @Override
    public void saveActivityHistory(SharkActivityHistory history) {
        super.saveOrUpdate(ACTIVITY_HISTORY_ENTITY_NAME, history);
    }
    
    /**
     * Used to check is there any completed process in shark table
     * @return 
     */
    @Override
    public boolean hasNonHistoryCompletedProcess() {
        //required to disable lazy loading 
        String condition = "join e.state s";
        Collection<String> params = new ArrayList<String>();
        
        condition += " where 1=1";
        condition += " and s.name like ?";
        params.add("closed.%");
        Collection shProcess = find(PROCESS_ENTITY_NAME, "", condition, params.toArray(new String[0]), null, null, 0, 1);
        
        return !shProcess.isEmpty();
    }
    
    @Override
    public Collection<WorkflowProcess> getProcessHistories(String packageId, String processDefId, String processId, String processName, String version, String recordId, String username, String sort, Boolean desc, Integer start, Integer rows) {
        //required to disable lazy loading 
        String condition = "join fetch e.link link";
        Collection<String> params = new ArrayList<String>();
        
        if (sort != null && !sort.isEmpty()) {
            if (sort.equals("id")) {
                sort = "e.processId";
            } else if (sort.equals("Started") || sort.equals("startedTime") || sort.equals("dateStarted")) {
                sort = "e.started";
            } else if (sort.equals("Created") || sort.equals("createdTime") || sort.equals("dateCreated")) {
                sort = "e.created";
            } else if (sort.equals("name")) {
                sort = "e.processName";
            } else if (sort.equals("requesterId")) {
                sort = "e.resourceRequesterId";
            }
        }
        
        condition += " where 1=1";
        
        if (packageId != null || processDefId != null || processId != null || processName != null || version != null || recordId != null || username != null) {
            if (packageId != null && !packageId.isEmpty()) {
                condition += " and e.processDefId like ?";
                params.add(packageId + "#%");
            }
            
            if (version != null && !version.isEmpty()) {
                condition += " and e.processDefId like ?";
                params.add("%#"+version+"#%");
            }
            
            if (processDefId != null && !processDefId.isEmpty()) {
                condition += " and e.processDefId like ?";
                processDefId = ignoreVersion(processDefId);
                params.add(processDefId);
            }
            
            if (processId != null && !processId.isEmpty()) {
                condition += " and e.processId like ?";
                params.add("%" + processId + "%");
            }
            
            if (processName != null && !processName.isEmpty()) {
                condition += " and e.processName like ?";
                params.add("%" + processName + "%");
            }
            
            if (username != null && !username.isEmpty()) {
                condition += " and e.resourceRequesterId = ?";
                params.add(username);
            }
            
            if (recordId != null && !recordId.isEmpty()) {
                condition += " and (link.originProcessId like ? or e.processId like ?)";
                params.add("%" + recordId + "%");
                params.add("%" + recordId + "%");
            }
        }
        Collection<SharkProcessHistory> shProcess = find(PROCESS_HISTORY_ENTITY_NAME, condition, params.toArray(new String[0]), sort, desc, start, rows);
        return transformHistoryToWorkflowProcess(shProcess);
    }
    
    @Override
    public long getProcessHistoriesSize(String packageId, String processDefId, String processId, String processName, String version, String recordId, String username) {
        String condition = "";
        String where = "";
        Collection<String> params = new ArrayList<String>();
        
        if (packageId != null || processDefId != null || processId != null || processName != null || version != null || recordId != null || username != null) {
            
            if (recordId != null && !recordId.isEmpty()) {
                condition += " join e.link link";
                where += " where (link.originProcessId like ? or e.processId like ?)";
                params.add("%" + recordId + "%");
                params.add("%" + recordId + "%");
            } else {
                where += " where 1 = 1";
            }
            
            if (packageId != null && !packageId.isEmpty()) {
                where += " and e.processDefId like ?";
                params.add(packageId + "#%");
            }
            
            if (version != null && !version.isEmpty()) {
                where += " and e.processDefId like ?";
                params.add("%#"+version+"#%");
            }
            
            if (processDefId != null && !processDefId.isEmpty()) {
                where += " and e.processDefId like ?";
                processDefId = ignoreVersion(processDefId);
                params.add(processDefId);
            }
            
            if (processId != null && !processId.isEmpty()) {
                where += " and e.processId like ?";
                params.add("%" + processId + "%");
            }
            
            if (processName != null && !processName.isEmpty()) {
                where += " and e.processName like ?";
                params.add("%" + processName + "%");
            }
            
            if (username != null && !username.isEmpty()) {
                where += " and e.resourceRequesterId = ?";
                params.add(username);
            }
        }
        return count(PROCESS_HISTORY_ENTITY_NAME, condition+where, params.toArray(new String[0]));
    }
    
    @Override
    public Collection<WorkflowActivity> getActivityHistories(String processId, String actDefId, String username, String sort, Boolean desc, Integer start, Integer rows) {
        String condition = " join fetch e.process p";
        Collection<String> params = new ArrayList<String>();
        
        if (sort != null && !sort.isEmpty()) {
            if (sort.equals("id")) {
                sort = "e.activityId";
            } else if (sort.equals("Started") || sort.equals("startedTime") || sort.equals("dateStarted")) {
                sort = "e.accepted";
            } else if (sort.equals("Created") || sort.equals("createdTime") || sort.equals("dateCreated")) {
                sort = "e.activated";
            } else if (sort.equals("name")) {
                sort = "e.activityName";
            } else if (sort.equals("performer")) {
                sort = "e.performer";
            }
        }
        
        condition += " where 1=1";
        
        if (processId != null || actDefId != null || username != null) {
            if (processId != null && !processId.isEmpty()) {
                condition += " and p.processId = ?";
                params.add(processId);
            }
            
            if (actDefId != null && !actDefId.isEmpty()) {
                condition += " and e.activityDefId = ?";
                params.add(actDefId);
            }
            
            if (username != null && !username.isEmpty()) {
                condition += " and e.performer = ?";
                params.add(username);
            }
        }
        Collection<SharkActivityHistory> shAct = find(ACTIVITY_HISTORY_ENTITY_NAME, condition, params.toArray(new String[0]), sort, desc, start, rows);
        return transformHistoryToWorkflowActivity(shAct);
    }
    
    @Override
    public long getActivityHistoriesSize(String processId, String actDefId, String username) {
        String condition = " join e.process p where 1=1";
        Collection<String> params = new ArrayList<String>();
        
        if (processId != null || actDefId != null || username != null) {
            if (processId != null && !processId.isEmpty()) {
                condition += " and p.processId = ?";
                params.add(processId);
            }
            
            if (actDefId != null && !actDefId.isEmpty()) {
                condition += " and e.activityDefId = ?";
                params.add(actDefId);
            }
            
            if (username != null && !username.isEmpty()) {
                condition += " and e.performer = ?";
                params.add(username);
            }
        }
        return count(ACTIVITY_HISTORY_ENTITY_NAME, condition, params.toArray(new String[0]));
    }
    
    @Override
    public WorkflowProcess getProcessHistoryById(String processId) {
        SharkProcessHistory shProcess = (SharkProcessHistory) find(PROCESS_HISTORY_ENTITY_NAME, processId);
        if (shProcess != null) {
            return transformHistoryToWorkflowProcess(shProcess);
        }
        return null;
    }
    
    @Override
    public WorkflowActivity getActivityHistoryById(String activityId) {
        SharkActivityHistory shAct = (SharkActivityHistory) find(ACTIVITY_HISTORY_ENTITY_NAME, activityId);
        if (shAct != null) {
            return transformHistoryToWorkflowActivity(shAct);
        }
        return null;
    }
    
    @Override
    public void deleteProcessHistory(String processId) {
        String condition = " join e.process p";
        Collection<String> params = new ArrayList<String>();
        condition += " where p.processId = ?";
        params.add(processId);
        Collection<SharkActivityHistory> shAct = find(ACTIVITY_HISTORY_ENTITY_NAME, condition, params.toArray(new String[0]), null, null, null, null);
        for (SharkActivityHistory a : shAct) {
            delete(ACTIVITY_HISTORY_ENTITY_NAME, a);
        }
        
        SharkProcessHistory shProcess = (SharkProcessHistory) find(PROCESS_HISTORY_ENTITY_NAME, processId);
        delete(PROCESS_HISTORY_ENTITY_NAME, shProcess);
    }
    
    protected Collection<WorkflowProcess> transformHistoryToWorkflowProcess(Collection<SharkProcessHistory> shProcess) {
        Collection<WorkflowProcess> processes = new ArrayList<WorkflowProcess>();
        
        if (shProcess != null && !shProcess.isEmpty()) {
            for (SharkProcessHistory o : shProcess) {
                processes.add(transformHistoryToWorkflowProcess(o));
            }
        }
        
        return processes;
    }
    
    protected WorkflowProcess transformHistoryToWorkflowProcess(SharkProcessHistory shProcess) {
        WorkflowProcess workflowProcess = new WorkflowProcess();
        workflowProcess.setRecordId((shProcess.getLink() != null)? shProcess.getLink().getOriginProcessId():shProcess.getProcessId());
        workflowProcess.setId(shProcess.getProcessDefId());
        workflowProcess.setInstanceId(shProcess.getProcessId());
        workflowProcess.setName(shProcess.getProcessName());
        workflowProcess.setState(shProcess.getState());
        workflowProcess.setPackageId(WorkflowUtil.getProcessDefPackageId(shProcess.getProcessDefId()));
        workflowProcess.setVersion(WorkflowUtil.getProcessDefVersion(shProcess.getProcessDefId()));
        workflowProcess.setRequesterId(shProcess.getResourceRequesterId());
        workflowProcess.setLimit(shProcess.getLimit());
        workflowProcess.setDue(shProcess.getDue());
        
        Calendar startedCal = Calendar.getInstance();
        startedCal.setTimeInMillis(shProcess.getStarted());
        workflowProcess.setStartedTime(startedCal.getTime());
        
        Calendar createdCal = Calendar.getInstance();
        createdCal.setTimeInMillis(shProcess.getCreated());
        workflowProcess.setCreatedTime(createdCal.getTime());
        
        Calendar completionCal = Calendar.getInstance();
        completionCal.setTimeInMillis(shProcess.getLastStateTime());
        workflowProcess.setFinishTime(completionCal.getTime());
        
        workflowProcess.setLimit(shProcess.getLimit());
        workflowProcess.setDue(shProcess.getDue());
        
        if (workflowProcess.getDue() != null && workflowProcess.getFinishTime().after(workflowProcess.getDue())) {
            Calendar dueCal = Calendar.getInstance();
            dueCal.setTime(workflowProcess.getDue());
            long delayInMilliseconds = completionCal.getTimeInMillis() - dueCal.getTimeInMillis();
            long delayInSeconds = (long) delayInMilliseconds / 1000;
            workflowProcess.setDelayInSeconds(delayInSeconds);
            workflowProcess.setDelay(convertTimeInSecondsToString(delayInSeconds));
        }
        
        //time taken for completion from date started
        long timeTakenInMilliSeconds = (workflowProcess.getFinishTime() != null && workflowProcess.getStartedTime() != null) ? workflowProcess.getFinishTime().getTime() - workflowProcess.getStartedTime().getTime() : 0;
        long timeTakenInSeconds = (long) timeTakenInMilliSeconds / 1000;

        workflowProcess.setTimeConsumingFromDateStartedInSeconds(timeTakenInSeconds);
        workflowProcess.setTimeConsumingFromDateStarted(convertTimeInSecondsToString(timeTakenInSeconds));

        //time taken for completion from date created
        timeTakenInMilliSeconds = (workflowProcess.getFinishTime() != null && workflowProcess.getCreatedTime() != null) ? workflowProcess.getFinishTime().getTime() - workflowProcess.getCreatedTime().getTime() : 0;
        timeTakenInSeconds = (long) timeTakenInMilliSeconds / 1000;

        workflowProcess.setTimeConsumingFromDateCreatedInSeconds(timeTakenInSeconds);
        workflowProcess.setTimeConsumingFromDateCreated(convertTimeInSecondsToString(timeTakenInSeconds));
        
        //workflow variable
        Collection<WorkflowVariable> workflowVariable = new ArrayList<WorkflowVariable>();
        if (shProcess.getVariables() != null && !shProcess.getVariables().isEmpty()) {
            try {
                JSONObject obj = new JSONObject(shProcess.getVariables());
                Iterator keys = obj.keys();
                while (keys.hasNext()) {
                    String key = (String) keys.next();
                    WorkflowVariable v = new WorkflowVariable();
                    v.setId(key);
                    v.setName(key);
                    v.setVal(obj.getString(key));
                    workflowVariable.add(v);
                }
            } catch (Exception e) {
                LogUtil.error(SharkWorkflowAssignmentDaoImpl.class.getName(), e, "");
            }
        }
        workflowProcess.setVariableList(workflowVariable);
        
        return workflowProcess;
    }
    
    protected Collection<WorkflowActivity> transformHistoryToWorkflowActivity(Collection<SharkActivityHistory> shAct) {
        Collection<WorkflowActivity> activities = new ArrayList<WorkflowActivity>();
        
        if (shAct != null && !shAct.isEmpty()) {
            for (SharkActivityHistory o : shAct) {
                activities.add(transformHistoryToWorkflowActivity(o));
            }
        }
        
        return activities;
    }
    
    protected WorkflowActivity transformHistoryToWorkflowActivity(SharkActivityHistory shAct) {
        WorkflowActivity workflowActivity = new WorkflowActivity();
        
        workflowActivity.setId(shAct.getActivityId());
        workflowActivity.setActivityDefId(shAct.getActivityDefId());
        workflowActivity.setName(shAct.getActivityName());
        workflowActivity.setState(shAct.getState());
        workflowActivity.setProcessDefId(shAct.getProcess().getProcessDefId());
        workflowActivity.setProcessId(shAct.getProcess().getProcessId());
        workflowActivity.setProcessName(shAct.getProcess().getProcessName());
        workflowActivity.setProcessVersion(shAct.getProcess().getVersion());
        workflowActivity.setProcessStatus(shAct.getProcess().getState());
        workflowActivity.setType(shAct.getType());
        workflowActivity.setNameOfAcceptedUser(shAct.getPerformer());
        workflowActivity.setPerformer(shAct.getParticipantId());
        if (shAct.getAssignmentUsers() != null) {
            workflowActivity.setAssignmentUsers(shAct.getAssignmentUsers().split(";"));
        } else {
            workflowActivity.setAssignmentUsers(new String[0]);
        }
        
        Calendar startedCal = Calendar.getInstance();
        startedCal.setTimeInMillis(shAct.getAccepted());
        workflowActivity.setStartedTime(startedCal.getTime());
        
        Calendar createdCal = Calendar.getInstance();
        createdCal.setTimeInMillis(shAct.getActivated());
        workflowActivity.setCreatedTime(createdCal.getTime());
        
        Calendar completionCal = Calendar.getInstance();
        completionCal.setTimeInMillis(shAct.getLastStateTime());
        workflowActivity.setFinishTime(completionCal.getTime());
        
        workflowActivity.setLimit(shAct.getLimit());
        workflowActivity.setDue(shAct.getDue());
        
        if (workflowActivity.getDue() != null && workflowActivity.getFinishTime().after(workflowActivity.getDue())) {
            Calendar dueCal = Calendar.getInstance();
            dueCal.setTime(workflowActivity.getDue());
            long delayInMilliseconds = completionCal.getTimeInMillis() - dueCal.getTimeInMillis();
            long delayInSeconds = (long) delayInMilliseconds / 1000;
            workflowActivity.setDelayInSeconds(delayInSeconds);
            workflowActivity.setDelay(convertTimeInSecondsToString(delayInSeconds));
        }
        
        //time taken for completion from date started
        long timeTakenInMilliSeconds = (workflowActivity.getFinishTime() != null && workflowActivity.getStartedTime() != null) ? workflowActivity.getFinishTime().getTime() - workflowActivity.getStartedTime().getTime() : 0;
        long timeTakenInSeconds = (long) timeTakenInMilliSeconds / 1000;

        workflowActivity.setTimeConsumingFromDateStartedInSeconds(timeTakenInSeconds);
        workflowActivity.setTimeConsumingFromDateStarted(convertTimeInSecondsToString(timeTakenInSeconds));

        //time taken for completion from date created
        timeTakenInMilliSeconds = (workflowActivity.getFinishTime() != null && workflowActivity.getCreatedTime() != null) ? workflowActivity.getFinishTime().getTime() - workflowActivity.getCreatedTime().getTime() : 0;
        timeTakenInSeconds = (long) timeTakenInMilliSeconds / 1000;

        workflowActivity.setTimeConsumingFromDateCreatedInSeconds(timeTakenInSeconds);
        workflowActivity.setTimeConsumingFromDateCreated(convertTimeInSecondsToString(timeTakenInSeconds));
        
        //workflow variable
        Collection<WorkflowVariable> workflowVariable = new ArrayList<WorkflowVariable>();
        if (shAct.getVariables() != null && !shAct.getVariables().isEmpty()) {
            try {
                JSONObject obj = new JSONObject(shAct.getVariables());
                Iterator keys = obj.keys();
                while (keys.hasNext()) {
                    String key = (String) keys.next();
                    WorkflowVariable v = new WorkflowVariable();
                    v.setId(key);
                    v.setName(key);
                    v.setVal(obj.getString(key));
                    workflowVariable.add(v);
                }
            } catch (Exception e) {
                LogUtil.error(SharkWorkflowAssignmentDaoImpl.class.getName(), e, "");
            }
        }
        workflowActivity.setVariableList(workflowVariable);
        
        return workflowActivity;
    }
    
    protected String convertTimeInSecondsToString(long timeInSeconds) {
        long timeInMinutes = (long) timeInSeconds / 60;
        long timeInHours = (long) timeInMinutes / 60;
        long timeInDays = (long) timeInHours / 24;
                    
        String temp = "";
        
        if (timeInSeconds < 60) {
            temp = timeInSeconds + " second(s)";
        } else if (timeInSeconds >= 60 && timeInMinutes < 60) {
            temp = timeInMinutes + " minutes(s) " + (timeInSeconds % 60) + " second(s)";
        } else if (timeInMinutes >= 60 && timeInHours < 24) {
            temp = timeInHours + " hour(s) " + (timeInMinutes % 60) + " minute(s) " + (timeInSeconds % 60) + " second(s)";
        } else if (timeInHours >= 24) {
            temp = timeInDays + " day(s) " + (timeInHours % 24) + " hour(s) " + (timeInMinutes % 60) + " minutes(s) " + (timeInSeconds % 60) + " second(s)";
        }
        
        return temp;
    }
}
