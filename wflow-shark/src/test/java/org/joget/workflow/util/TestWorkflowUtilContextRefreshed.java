package org.joget.workflow.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.context.support.GenericApplicationContext;

/**
 * WorkflowUtil.isApplicationContextRefreshed() is what background workers started during startup (stuck activity
 * recovery) wait for before they look up beans: it must stay false while the platform context is still creating its
 * singletons, and only the platform context's own refresh may set it.
 */
public class TestWorkflowUtilContextRefreshed {

    /** Records the flag while the context is still creating its singletons. */
    public static class DuringRefresh {
        static Boolean refreshedWhileCreating;

        public DuringRefresh() {
            refreshedWhileCreating = WorkflowUtil.isApplicationContextRefreshed();
        }
    }

    private ApplicationContext saved;
    private ApplicationContext savedRefreshed;

    @BeforeEach
    public void save() {
        saved = WorkflowUtil.appContext;
        savedRefreshed = WorkflowUtil.refreshedContext;
        DuringRefresh.refreshedWhileCreating = null;
    }

    @AfterEach
    public void restore() {
        WorkflowUtil.appContext = saved;
        WorkflowUtil.refreshedContext = savedRefreshed;
    }

    private static GenericApplicationContext platformContext() {
        GenericApplicationContext ctx = new GenericApplicationContext();
        ctx.registerBean("workflowUtil", WorkflowUtil.class);
        ctx.registerBean("duringRefresh", DuringRefresh.class);
        return ctx;
    }

    @Test
    public void testFalseWhileSingletonsAreCreatedAndTrueAfterRefresh() {
        GenericApplicationContext ctx = platformContext();
        try {
            ctx.refresh();
            Assertions.assertSame(ctx, WorkflowUtil.getApplicationContext(), "the context exists during its refresh");
            Assertions.assertEquals(Boolean.FALSE, DuringRefresh.refreshedWhileCreating,
                    "not refreshed while singletons are still being created");
            Assertions.assertTrue(WorkflowUtil.isApplicationContextRefreshed(), "refreshed once the refresh completed");
        } finally {
            ctx.close();
        }
    }

    @Test
    public void testOnlyThePlatformContextsOwnRefreshCounts() {
        GenericApplicationContext platform = platformContext();
        try {
            platform.refresh();
            // a child context (a DispatcherServlet's) refreshing does not stand for the platform context
            GenericApplicationContext child = new GenericApplicationContext(platform);
            try {
                GenericApplicationContext other = new GenericApplicationContext();
                WorkflowUtil.appContext = other; // a new platform context, not yet refreshed
                child.refresh(); // its event reaches the parent's WorkflowUtil listener
                Assertions.assertFalse(WorkflowUtil.isApplicationContextRefreshed(),
                        "a refresh of another context does not mark the current platform context refreshed");
            } finally {
                child.close();
            }
        } finally {
            platform.close();
        }
    }

    @Test
    public void testFalseWithoutAContext() {
        WorkflowUtil.appContext = null;
        Assertions.assertFalse(WorkflowUtil.isApplicationContextRefreshed());
    }

    @Test
    public void testFalseOnceTheContextIsClosed() {
        GenericApplicationContext ctx = platformContext();
        ctx.refresh();
        Assertions.assertTrue(WorkflowUtil.isApplicationContextRefreshed());
        Assertions.assertTrue(WorkflowUtil.isApplicationContextActive(ctx));
        ctx.close();
        Assertions.assertFalse(WorkflowUtil.isApplicationContextRefreshed(), "a closed context is not ready");
        Assertions.assertFalse(WorkflowUtil.isApplicationContextActive(ctx));
    }
}
