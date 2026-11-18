package org.joget.workflow.model.service;

import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.joget.commons.util.ApplicationContextState;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.SecurityUtil;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;
import org.joget.workflow.util.WorkflowUtil;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #2475: the stuck-activity recovery thread is started while the application context is still
 * starting. It must wait until the context has refreshed (not merely until the reference is set),
 * for as long as the context is starting, and give up only when the context is closed or its
 * startup failed, or when the thread is interrupted.
 */
public class WorkflowManagerImplWaitForContextTest {

    private static final String CONSUMER = "Stuck activity recovery";
    /** Past the 10-minute threshold after which ApplicationContextState reports a gate that stays closed. */
    private static final long LONG_AGO_MS = 11 * 60 * 1000L;

    /** A context that is active and not refreshed (as during its refresh) until "ready" or "closed" is set. */
    private static ConfigurableApplicationContext startingContext(AtomicBoolean ready, AtomicBoolean closed) {
        return startingContext(ready, closed, 0);
    }

    /** The same, its refresh having begun that long ago. */
    private static ConfigurableApplicationContext startingContext(AtomicBoolean ready, AtomicBoolean closed, long startedMsAgo) {
        ConfigurableApplicationContext context = mock(ConfigurableApplicationContext.class);
        when(context.isActive()).thenAnswer(i -> !closed.get());
        when(context.isClosed()).thenAnswer(i -> closed.get());
        when(context.isRunning()).thenAnswer(i -> ready.get());
        when(context.getStartupDate()).thenReturn(System.currentTimeMillis() - startedMsAgo);
        return context;
    }

    @Test(timeout = 30000)
    public void readyAtOnce() {
        GenericApplicationContext context = new GenericApplicationContext();
        context.refresh();
        try {
            AtomicInteger polls = new AtomicInteger();
            Assert.assertTrue(WorkflowManagerImpl.waitForContext(() -> {
                polls.incrementAndGet();
                return context;
            }, 10, CONSUMER));
            Assert.assertEquals(1, polls.get());
        } finally {
            context.close();
        }
    }

    @Test(timeout = 30000)
    public void readyAfterTheReferenceIsSetAndTheRefreshHasEnded() {
        GenericApplicationContext context = new GenericApplicationContext();
        try {
            AtomicInteger polls = new AtomicInteger();
            Assert.assertTrue(WorkflowManagerImpl.waitForContext(() -> {
                int n = polls.incrementAndGet();
                if (n == 1) {
                    return null;            // reference not set yet
                }
                if (n == 3) {
                    context.refresh();      // the refresh has ended by the 3rd look
                }
                return context;
            }, 10, CONSUMER));
            Assert.assertEquals("a set but not yet refreshed context is not enough", 3, polls.get());
        } finally {
            context.close();
        }
    }

    /** No time limit while the context is starting. */
    @Test(timeout = 30000)
    public void waitsAsLongAsTheContextIsStarting() {
        AtomicBoolean ready = new AtomicBoolean(false);
        ConfigurableApplicationContext context = startingContext(ready, new AtomicBoolean(false));
        AtomicInteger polls = new AtomicInteger();
        Assert.assertTrue(WorkflowManagerImpl.waitForContext(() -> {
            if (polls.incrementAndGet() == 200) {
                ready.set(true);
            }
            return context;
        }, 1, CONSUMER));
        Assert.assertEquals(200, polls.get());
    }

    @Test(timeout = 30000)
    public void givesUpWhenTheContextIsClosedBeforeItIsReady() {
        AtomicBoolean closed = new AtomicBoolean(false);
        ConfigurableApplicationContext context = startingContext(new AtomicBoolean(false), closed);
        AtomicInteger polls = new AtomicInteger();
        Assert.assertFalse(WorkflowManagerImpl.waitForContext(() -> {
            if (polls.incrementAndGet() == 3) {
                closed.set(true);
            }
            return context;
        }, 1, CONSUMER));
        Assert.assertEquals(3, polls.get());
    }

    /** A context whose close() has begun has ended, although it stays active while its beans are destroyed. */
    @Test(timeout = 30000)
    public void givesUpWhenTheContextIsClosing() {
        final GenericApplicationContext context = new GenericApplicationContext();
        final AtomicReference<String> seenAtDestroy = new AtomicReference<String>();
        context.registerBean("probe", DisposableBean.class, () -> new DisposableBean() {
            @Override
            public void destroy() {
                AtomicInteger polls = new AtomicInteger();
                try {
                    boolean ready = WorkflowManagerImpl.waitForContext(() -> {
                        if (polls.incrementAndGet() > 100) {
                            throw new IllegalStateException("still waiting");
                        }
                        return context;
                    }, 1, CONSUMER);
                    seenAtDestroy.set("active=" + context.isActive() + " ready=" + ready + " polls=" + polls.get());
                } catch (IllegalStateException e) {
                    seenAtDestroy.set("active=" + context.isActive() + " " + e.getMessage() + " after " + polls.get() + " polls");
                }
            }
        });
        context.refresh();
        context.close();
        Assert.assertEquals("active=true ready=false polls=1", seenAtDestroy.get());
    }

    /** A wait that lasts long after the startup began is reported once, naming the waiting work. */
    @Test(timeout = 30000)
    public void reportsAContextThatStaysUnreadyLongAfterStartup() {
        AtomicBoolean ready = new AtomicBoolean(false);
        ConfigurableApplicationContext context = startingContext(ready, new AtomicBoolean(false), LONG_AGO_MS);
        AtomicInteger polls = new AtomicInteger();
        try (MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            Assert.assertTrue(WorkflowManagerImpl.waitForContext(() -> {
                if (polls.incrementAndGet() == 5) {
                    ready.set(true);
                }
                return context;
            }, 1, "Some background work"));
            log.verify(() -> LogUtil.warn(eq(ApplicationContextState.class.getName()), contains("Some background work is on hold")), times(1));
            log.verify(() -> LogUtil.warn(anyString(), anyString()), times(1));
        }
    }

    @Test(timeout = 30000)
    public void givesUpWhenTheStartupHasFailed() {
        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean("failing", InitializingBean.class, () -> () -> {
            throw new IllegalStateException("test: startup fails");
        });
        try {
            context.refresh();
            Assert.fail("fixture: the refresh must fail");
        } catch (Exception expected) {
            // the context is inactive now, and not closed
        }
        Assert.assertFalse("fixture", context.isActive());
        AtomicInteger polls = new AtomicInteger();
        Assert.assertFalse(WorkflowManagerImpl.waitForContext(() -> {
            polls.incrementAndGet();
            return context;
        }, 1, CONSUMER));
        Assert.assertEquals(1, polls.get());
    }

    @Test(timeout = 30000)
    public void stopsWhenInterrupted() {
        Thread.currentThread().interrupt();
        try {
            Assert.assertFalse(WorkflowManagerImpl.waitForContext(() -> null, 10000, CONSUMER));
            Assert.assertTrue("the interrupt is kept for the caller", Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    /**
     * The recovery thread itself waits: nothing is recovered while the context is starting. A wait
     * that lasts long after the startup began is reported once, as stuck activity recovery.
     */
    @Test(timeout = 60000)
    public void recoveryThreadWaitsForTheContextBeforeRecovering() throws Exception {
        boolean wasInitialized = WorkflowManagerImpl.initialized;
        ApplicationContext previous = WorkflowUtil.getApplicationContext();
        ApplicationContext previousSecurityUtil = SecurityUtil.getApplicationContext();
        AtomicBoolean ready = new AtomicBoolean(false);
        TransactionTemplate transactionTemplate = mock(TransactionTemplate.class);
        // what the recovery thread logs (on its own thread, where a static mock of LogUtil does not apply)
        new SecurityUtil().setApplicationContext(null);
        try (CapturedLogs logs = CapturedLogs.start()) {
            WorkflowManagerImpl workflowManager;
            WorkflowManagerImpl.initialized = false;
            try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                    MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class)) {
                host.when(HostManager::isVirtualHostEnabled).thenReturn(false);
                ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn(null);
                // no datasource profile: Shark is not initialized
                workflowManager = new WorkflowManagerImpl();

                WorkflowAssignmentDao dao = mock(WorkflowAssignmentDao.class);
                when(dao.getStuckTools()).thenReturn(Collections.singletonList(new Object[]{"process", "activityDef", "activity"}));
                workflowManager.setWorkflowAssignmentDao(dao);
                workflowManager.transactionTemplate = transactionTemplate;
                workflowManager.stuckRecoveryPollMs = 10;

                // the recovery thread runs on its own thread, where static mocks do not apply: use the real holder
                new WorkflowUtil().setApplicationContext(startingContext(ready, new AtomicBoolean(false), LONG_AGO_MS));
                ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn("default");
                workflowManager.internalRecoverStuckToolActivities();
            }

            Thread.sleep(300);
            verify(transactionTemplate, never()).execute(any(TransactionCallback.class));
            Assert.assertEquals("reported once, as the recovery", 1,
                    logs.find("WARN", ApplicationContextState.class.getName(), "Stuck activity recovery is on hold").size());

            ready.set(true);
            verify(transactionTemplate, timeout(10000)).execute(any(TransactionCallback.class));
            Assert.assertEquals(1, logs.find("WARN", ApplicationContextState.class.getName(), " is on hold").size());
        } finally {
            WorkflowManagerImpl.initialized = wasInitialized;
            new WorkflowUtil().setApplicationContext(previous);
            new SecurityUtil().setApplicationContext(previousSecurityUtil);
        }
    }
}
