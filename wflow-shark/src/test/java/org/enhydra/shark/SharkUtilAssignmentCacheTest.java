package org.enhydra.shark;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import javax.cache.Cache;
import org.joget.workflow.model.WorkflowAssignment;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.enhydra.shark.AssignmentCacheTestSupport.assignment;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class SharkUtilAssignmentCacheTest {

    private static final String USER = "admin";

    private Cache originalCache;
    private Map<Object, Object> store;

    @BeforeEach
    public void setUp() {
        store = new HashMap<>();
        originalCache = AssignmentCacheTestSupport.useCache(AssignmentCacheTestSupport.mapCache(store));
    }

    @AfterEach
    public void tearDown() {
        AssignmentCacheTestSupport.useCache(originalCache);
    }

    private void loadUser(String... processIds) {
        store.put(SharkUtil.getCacheKeyForUser(USER), new HashSet<>(Arrays.asList(processIds)));
    }

    @SuppressWarnings("unchecked")
    private Collection<String> cachedProcessIds() {
        return (Collection<String>) store.get(SharkUtil.getCacheKeyForUser(USER));
    }

    @SuppressWarnings("unchecked")
    private List<WorkflowAssignment> cachedAssignments(String processId) {
        return (List<WorkflowAssignment>) store.get(SharkUtil.getCacheKeyForAssignments(processId, USER));
    }

    @Test
    public void testAddForUserNotLoadedCachesAssignmentOnly() {
        SharkUtil.addCacheWorkflowAssignment(assignment("p1", "a1"), USER);

        assertNull(cachedProcessIds(), "a user that is not loaded must stay unloaded so that all assignments get loaded");
        assertEquals("a1", cachedAssignments("p1").get(0).getActivityId());
    }

    @Test
    public void testAddWhileUserLoadingKeepsLoadingValue() {
        store.put(SharkUtil.getCacheKeyForUser(USER), Arrays.asList(SharkUtil.CACHE_USER_LOADING));

        SharkUtil.addCacheWorkflowAssignment(assignment("p1", "a1"), USER);

        assertEquals(Arrays.asList(SharkUtil.CACHE_USER_LOADING), cachedProcessIds());
        assertEquals("a1", cachedAssignments("p1").get(0).getActivityId());
    }

    @Test
    public void testAddWhenUserLoaded() {
        loadUser("p0");

        SharkUtil.addCacheWorkflowAssignment(assignment("p1", "a1"), USER);

        assertEquals(new HashSet<>(Arrays.asList("p0", "p1")), new HashSet<>(cachedProcessIds()));
        assertEquals(1, cachedAssignments("p1").size());
        assertEquals("a1", cachedAssignments("p1").get(0).getActivityId());
    }

    @Test
    public void testAddSameActivityKeepsOneEntry() {
        loadUser("p1");

        SharkUtil.addCacheWorkflowAssignment(assignment("p1", "a1"), USER);
        SharkUtil.addCacheWorkflowAssignment(assignment("p1", "a1"), USER);

        assertEquals(1, cachedAssignments("p1").size());
    }

    @Test
    public void testRemoveKeepsOtherActivitiesOfProcess() {
        loadUser("p1");
        SharkUtil.addCacheWorkflowAssignment(assignment("p1", "a1"), USER);
        SharkUtil.addCacheWorkflowAssignment(assignment("p1", "a2"), USER);

        SharkUtil.removeCacheWorkflowAssignment("p1", "a1", USER);

        assertEquals(1, cachedAssignments("p1").size());
        assertEquals("a2", cachedAssignments("p1").get(0).getActivityId());
    }

    @Test
    public void testAddProcessIdsOnlyForLoadedUser() {
        SharkUtil.addLoadedUserProcessIds(USER, Arrays.asList("p1"));
        assertNull(cachedProcessIds());

        store.put(SharkUtil.getCacheKeyForUser(USER), Arrays.asList(SharkUtil.CACHE_USER_LOADING));
        SharkUtil.addLoadedUserProcessIds(USER, Arrays.asList("p1"));
        assertEquals(Arrays.asList(SharkUtil.CACHE_USER_LOADING), cachedProcessIds());

        loadUser("p0");
        SharkUtil.addLoadedUserProcessIds(USER, Arrays.asList("p1", "p2"));
        assertEquals(new HashSet<>(Arrays.asList("p0", "p1", "p2")), new HashSet<>(cachedProcessIds()));
    }

    @Test
    public void testUserLoadedCheck() {
        assertFalse(SharkUtil.isUserAssignmentCacheLoaded(null));
        assertFalse(SharkUtil.isUserAssignmentCacheLoaded(new HashSet<>()));
        assertFalse(SharkUtil.isUserAssignmentCacheLoaded(Arrays.asList(SharkUtil.CACHE_USER_LOADING)));
        assertTrue(SharkUtil.isUserAssignmentCacheLoaded(Arrays.asList("p1")));
    }
}
