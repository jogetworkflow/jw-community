package org.joget.workflow.model.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import javax.cache.Cache;
import org.enhydra.shark.AssignmentCacheTestSupport;
import org.enhydra.shark.Shark;
import org.enhydra.shark.SharkUtil;
import org.enhydra.shark.api.client.wfmc.wapi.WMSessionHandle;
import org.enhydra.shark.api.client.wfmodel.WfActivity;
import org.enhydra.shark.api.client.wfmodel.WfAssignment;
import org.enhydra.shark.api.client.wfmodel.WfAssignmentIterator;
import org.enhydra.shark.api.client.wfmodel.WfProcess;
import org.enhydra.shark.api.client.wfmodel.WfResource;
import org.enhydra.shark.api.client.wfservice.SharkConnection;
import org.enhydra.shark.api.common.AssignmentFilterBuilder;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.workflow.model.WorkflowAssignment;
import org.joget.workflow.shark.JSPClientUtilities;
import org.joget.workflow.util.WorkflowUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.mockito.MockedStatic;
import static org.enhydra.shark.AssignmentCacheTestSupport.assignment;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class WorkflowManagerImplReassignCacheTest {

    private Cache originalCache;
    private Map<Object, Object> store;
    private MockedStatic<Shark> shark;
    private MockedStatic<WorkflowUtil> workflowUtil;
    private WorkflowManagerImpl workflowManager;
    private WfAssignment assignment;
    private WfResource admin;

    @BeforeEach
    public void setUp() throws Exception {
        store = new HashMap<>();
        originalCache = AssignmentCacheTestSupport.useCache(AssignmentCacheTestSupport.mapCache(store));

        // create the manager without initializing Shark
        boolean wasInitialized = WorkflowManagerImpl.initialized;
        WorkflowManagerImpl.initialized = false;
        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class);
                MockedStatic<JSPClientUtilities> client = mockStatic(JSPClientUtilities.class)) {
            host.when(HostManager::isVirtualHostEnabled).thenReturn(false);
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn(null);
            workflowManager = spy(new WorkflowManagerImpl());
        } finally {
            WorkflowManagerImpl.initialized = wasInitialized;
        }

        // the assignment of cat for activity a1 of process p1, found by the reassign query
        WfResource cat = mock(WfResource.class);
        when(cat.resource_key()).thenReturn("cat");
        // like Shark, the resource wrapper keeps the username in the case it was requested
        admin = mock(WfResource.class);
        when(admin.resource_key()).thenReturn("ADMIN");
        WfProcess process = mock(WfProcess.class);
        when(process.key()).thenReturn("p1");
        WfActivity activity = mock(WfActivity.class);
        when(activity.container()).thenReturn(process);
        assignment = mock(WfAssignment.class);
        when(assignment.assignee()).thenReturn(cat);
        when(assignment.activity()).thenReturn(activity);

        WfAssignmentIterator iterator = mock(WfAssignmentIterator.class);
        when(iterator.get_next_n_sequence(0)).thenReturn(new WfAssignment[] {assignment});
        SharkConnection connection = mock(SharkConnection.class);
        when(connection.getSessionHandle()).thenReturn(mock(WMSessionHandle.class));
        when(connection.get_iterator_assignment()).thenReturn(iterator);
        // usernames are resolved by Shark regardless of case
        when(connection.getResource("ADMIN")).thenReturn(admin);

        Shark sharkInstance = mock(Shark.class);
        when(sharkInstance.getAssignmentFilterBuilder()).thenReturn(mock(AssignmentFilterBuilder.class, Answers.RETURNS_MOCKS));
        shark = mockStatic(Shark.class);
        shark.when(Shark::getInstance).thenReturn(sharkInstance);
        workflowUtil = mockStatic(WorkflowUtil.class);

        doReturn(connection).when(workflowManager).connect();
        doNothing().when(workflowManager).disconnect(any());
        doReturn(assignment("p1", "a1")).when(workflowManager).getMockAssignment("a1");
    }

    @AfterEach
    public void tearDown() {
        workflowUtil.close();
        shark.close();
        AssignmentCacheTestSupport.useCache(originalCache);
    }

    @SuppressWarnings("unchecked")
    private List<WorkflowAssignment> cachedAssignments(String processId, String username) {
        return (List<WorkflowAssignment>) store.get(SharkUtil.getCacheKeyForAssignments(processId, username));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testReassignMovesCachedAssignmentBetweenResolvedUsers() throws Exception {
        store.put(SharkUtil.getCacheKeyForUser("cat"), new HashSet<>(Arrays.asList("p1")));
        store.put(SharkUtil.getCacheKeyForAssignments("p1", "cat"), new ArrayList<>(Arrays.asList(assignment("p1", "a1"))));
        store.put(SharkUtil.getCacheKeyForUser("admin"), new HashSet<>(Arrays.asList("p0")));

        // the caller passes no process ID, and usernames in a different case than the stored ones
        try (MockedStatic<SharkUtil> sharkUtil = mockStatic(SharkUtil.class, Answers.CALLS_REAL_METHODS)) {
            sharkUtil.when(() -> SharkUtil.getResourceUsername(any(), eq("ADMIN"))).thenReturn("admin");

            workflowManager.assignmentReassign(null, null, "a1", "ADMIN", "CAT");
        }

        verify(assignment).set_assignee(admin);
        assertTrue(cachedAssignments("p1", "cat").isEmpty(), "removed from the replaced user");
        assertEquals("a1", cachedAssignments("p1", "admin").get(0).getActivityId());
        assertEquals(new HashSet<>(Arrays.asList("p0", "p1")), store.get(SharkUtil.getCacheKeyForUser("admin")));
    }

    @Test
    public void testReassignWithoutCacheSkipsCacheWork() throws Exception {
        AssignmentCacheTestSupport.useCache(null);
        try (MockedStatic<SharkUtil> sharkUtil = mockStatic(SharkUtil.class, Answers.CALLS_REAL_METHODS)) {
            sharkUtil.when(SharkUtil::getWorkflowAssignmentCache).thenReturn(null);

            workflowManager.assignmentReassign(null, null, "a1", "ADMIN", "CAT");
        }

        verify(assignment).set_assignee(admin);
        verify(workflowManager, never()).getMockAssignment(any());
    }
}
