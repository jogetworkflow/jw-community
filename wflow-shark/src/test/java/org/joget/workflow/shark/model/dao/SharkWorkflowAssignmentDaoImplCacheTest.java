package org.joget.workflow.shark.model.dao;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import javax.cache.Cache;
import org.enhydra.shark.AssignmentCacheTestSupport;
import org.enhydra.shark.SharkUtil;
import org.joget.workflow.model.WorkflowAssignment;
import org.joget.workflow.util.WorkflowUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import static org.enhydra.shark.AssignmentCacheTestSupport.assignment;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.notNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

public class SharkWorkflowAssignmentDaoImplCacheTest {

    private static final String USER = "admin";

    private Cache originalCache;
    private Map<Object, Object> store;
    private MockedStatic<WorkflowUtil> workflowUtil;
    private SharkWorkflowAssignmentDaoImpl dao;

    // assignments committed in the database
    private List<WorkflowAssignment> database;
    private boolean databaseFailsForLoadAll;

    @BeforeEach
    public void setUp() {
        store = new HashMap<>();
        originalCache = AssignmentCacheTestSupport.useCache(AssignmentCacheTestSupport.mapCache(store));
        workflowUtil = mockStatic(WorkflowUtil.class);
        database = new ArrayList<>();

        dao = spy(new SharkWorkflowAssignmentDaoImpl());
        doAnswer(i -> {
            Collection<String> processIds = i.getArgument(0);
            if (processIds == null && databaseFailsForLoadAll) {
                throw new IllegalStateException("database unavailable");
            }
            return database.stream()
                    .filter(a -> processIds == null || processIds.contains(a.getProcessId()))
                    .collect(Collectors.toList());
        }).when(dao).loadAssignmentsByProcessIds(any(), eq(USER), any(), any(), any(), any(), any());
    }

    @AfterEach
    public void tearDown() {
        workflowUtil.close();
        AssignmentCacheTestSupport.useCache(originalCache);
    }

    private void loadInSameThread() {
        workflowUtil.when(() -> WorkflowUtil.executeAsync(any(Callable.class), anyLong()))
                .thenAnswer(i -> ((Callable<?>) i.getArgument(0)).call());
    }

    private Collection<WorkflowAssignment> lookup(String... processIds) {
        return dao.getAssignmentsByProcessIds(Arrays.asList(processIds), USER, null, null, null, null, null);
    }

    private Set<String> processIdsOf(Collection<WorkflowAssignment> assignments) {
        return assignments.stream().map(WorkflowAssignment::getProcessId).collect(Collectors.toSet());
    }

    private Set<String> set(String... values) {
        return new HashSet<>(Arrays.asList(values));
    }

    @Test
    public void testNewAssignmentForUserNotLoadedKeepsOtherAssignments() {
        database.addAll(Arrays.asList(assignment("p1", "a1"), assignment("p2", "a2"), assignment("p3", "a3")));
        loadInSameThread();
        // an assignment created before the user has loaded the cache
        SharkUtil.addCacheWorkflowAssignment(assignment("p3", "a3"), USER);

        assertEquals(set("p1", "p2", "p3"), processIdsOf(lookup("p1", "p2", "p3")));
    }

    @Test
    public void testAssignmentAddedDuringLoadIsKept() {
        database.add(assignment("p1", "a1"));
        // the assignment is created while the user assignments are loading, and is not committed yet when they are read
        workflowUtil.when(() -> WorkflowUtil.executeAsync(any(Callable.class), anyLong())).thenAnswer(i -> {
            SharkUtil.addCacheWorkflowAssignment(assignment("pNew", "aNew"), USER);
            return ((Callable<?>) i.getArgument(0)).call();
        });

        lookup("p1");

        assertEquals(set("p1", "pNew"), processIdsOf(lookup("p1", "pNew")));
    }

    @Test
    public void testLookupWhileLoadingReturnsAssignments() {
        database.addAll(Arrays.asList(assignment("p1", "a1"), assignment("p2", "a2")));
        // the load of all user assignments takes longer than the timeout
        workflowUtil.when(() -> WorkflowUtil.executeAsync(any(Callable.class), anyLong())).thenThrow(new TimeoutException());

        Collection<WorkflowAssignment> first = lookup("p1", "p2");
        Collection<WorkflowAssignment> concurrent = lookup("p1", "p2");

        assertEquals(set("p1", "p2"), processIdsOf(first));
        assertEquals(set("p1", "p2"), processIdsOf(concurrent));
        assertEquals(Arrays.asList(SharkUtil.CACHE_USER_LOADING), store.get(SharkUtil.getCacheKeyForUser(USER)));
    }

    @Test
    public void testLateLoadFailureClearsLoadingValue() {
        database.add(assignment("p1", "a1"));
        databaseFailsForLoadAll = true;
        // the load fails after the timeout has already been reported
        workflowUtil.when(() -> WorkflowUtil.executeAsync(any(Callable.class), anyLong())).thenAnswer(i -> {
            try {
                ((Callable<?>) i.getArgument(0)).call();
            } catch (Exception e) {
                // failure after the caller stopped waiting
            }
            throw new TimeoutException();
        });

        Collection<WorkflowAssignment> result = lookup("p1");

        assertEquals(set("p1"), processIdsOf(result));
        assertFalse(store.containsKey(SharkUtil.getCacheKeyForUser(USER)), "loading value removed so the next lookup loads again");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testMissingProcessIsLoadedOnce() {
        database.addAll(Arrays.asList(assignment("p1", "a1"), assignment("p2", "a2")));
        store.put(SharkUtil.getCacheKeyForUser(USER), set("p1", "p2", "p3"));
        store.put(SharkUtil.getCacheKeyForAssignments("p1", USER), new ArrayList<>(Arrays.asList(assignment("p1", "a1"))));

        Collection<WorkflowAssignment> first = lookup("p1", "p2", "p3");
        Collection<WorkflowAssignment> second = lookup("p1", "p2", "p3");

        assertEquals(set("p1", "p2"), processIdsOf(first));
        assertEquals(set("p1", "p2"), processIdsOf(second));
        assertTrue(((List<WorkflowAssignment>) store.get(SharkUtil.getCacheKeyForAssignments("p3", USER))).isEmpty(), "process without assignments cached as empty");
        verify(dao, times(1)).loadAssignmentsByProcessIds(notNull(), eq(USER), any(), any(), any(), any(), any());
        verify(dao, times(0)).loadAssignmentsByProcessIds(isNull(), eq(USER), any(), any(), any(), any(), any());
    }
}
