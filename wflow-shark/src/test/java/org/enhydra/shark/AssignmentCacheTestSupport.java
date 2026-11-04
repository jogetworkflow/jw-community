package org.enhydra.shark;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import javax.cache.Cache;
import org.joget.workflow.model.WorkflowAssignment;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Helpers for tests of the in-memory workflow assignment cache.
 */
public class AssignmentCacheTestSupport {

    /**
     * Returns a cache backed by a map. Like the in-memory grid, values are copied when stored and
     * when read, so a change to a value read from the cache is lost unless it is put back.
     */
    @SuppressWarnings("unchecked")
    public static Cache mapCache(Map<Object, Object> store) {
        Cache cache = mock(Cache.class);
        when(cache.get(any())).thenAnswer(i -> copy(store.get(i.getArgument(0))));
        doAnswer(i -> store.put(i.getArgument(0), copy(i.getArgument(1)))).when(cache).put(any(), any());
        when(cache.remove(any())).thenAnswer(i -> store.remove(i.getArgument(0)) != null);
        when(cache.getAll(any())).thenAnswer(i -> {
            Map<Object, Object> result = new HashMap<>();
            for (Object key : (Set<Object>) i.getArgument(0)) {
                if (store.containsKey(key)) {
                    result.put(key, copy(store.get(key)));
                }
            }
            return result;
        });
        return cache;
    }

    /**
     * Sets the workflow assignment cache used by SharkUtil.
     * @return the previous cache
     */
    public static Cache useCache(Cache cache) {
        Cache previous = SharkUtil.sharkWorkflowAssignmentCache;
        SharkUtil.sharkWorkflowAssignmentCache = cache;
        return previous;
    }

    public static WorkflowAssignment assignment(String processId, String activityId) {
        WorkflowAssignment assignment = new WorkflowAssignment();
        assignment.setProcessId(processId);
        assignment.setActivityId(activityId);
        return assignment;
    }

    /**
     * Returns a serialized copy of the value.
     */
    public static Object copy(Object value) {
        if (value == null) {
            return null;
        }
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
                out.writeObject(value);
            }
            try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
                return in.readObject();
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
