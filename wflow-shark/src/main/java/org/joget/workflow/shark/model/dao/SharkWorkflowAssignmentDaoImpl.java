package org.joget.workflow.shark.model.dao;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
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
import org.enhydra.shark.SharkUtil;
import org.hibernate.Session;
import org.hibernate.query.Query;
import org.joget.commons.spring.model.AbstractSpringDao;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.StringUtil;
import org.joget.workflow.model.WorkflowActivity;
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
    
    private WorkflowProcessLinkDao workflowProcessLinkDao;
    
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
     * Only stuck tools having "open.running" status during startup
     * @return 
     */
    @Override
    public Collection<Object[]> getStuckTools() {
        Session session = findSession();
        String query = "SELECT e.processDefId, e.processId, e.activityId FROM SharkActivity e LEFT JOIN SharkAssignment a ON a.activity.activityId = e.activityId WHERE e.state.name like ?1 AND e.performer IS NULL AND a.id IS NULL";
        Query q = session.createQuery(query);

        q.setParameter(1, "open.%");
        return q.list();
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
