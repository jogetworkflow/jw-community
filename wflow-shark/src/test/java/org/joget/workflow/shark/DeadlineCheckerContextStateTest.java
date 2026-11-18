package org.joget.workflow.shark;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.joget.commons.util.ApplicationContextState;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.LogUtil;
import org.joget.workflow.util.WorkflowUtil;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

/**
 * #2475: a deadline checker is started while the application context is still starting. A pass of
 * its loop must skip the check (and not touch the context) until the context has refreshed.
 */
public class DeadlineCheckerContextStateTest {

    static class CountingChecker extends DeadlineChecker {
        final AtomicInteger runs = new AtomicInteger();
        volatile boolean ended;

        CountingChecker(long delay) {
            super(new ArrayList(), delay, 1, 1, false);
            // the loop of run() catches every Exception and never ends: an Error ends the test's thread
            setUncaughtExceptionHandler((t, e) -> {
                if (!(e instanceof EndOfTest)) {
                    e.printStackTrace();
                }
            });
        }

        @Override
        void runOnce() {
            if (ended) {
                throw new EndOfTest();
            }
            super.runOnce();
        }

        @Override
        protected void runMe() {
            if (ended) {
                throw new EndOfTest();
            }
            runs.incrementAndGet();
        }
    }

    static class EndOfTest extends Error {
        EndOfTest() {
            super("end of test");
        }
    }

    /** Constructed with its profile mocked, so the class does not depend on other tests having set up profiles. */
    private static CountingChecker newChecker(long delay) {
        try (MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class)) {
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn("default");
            return new CountingChecker(delay);
        }
    }

    @Test
    public void skipsUntilTheContextHasRefreshed() {
        GenericApplicationContext context = new GenericApplicationContext();
        CountingChecker checker = newChecker(10000L);
        checker.stopped = false; // as after startChecker(), without starting the thread
        try (MockedStatic<WorkflowUtil> util = mockStatic(WorkflowUtil.class)) {
            util.when(WorkflowUtil::getApplicationContext).thenReturn(null);

            checker.runOnce();
            Assert.assertEquals("no context yet", 0, checker.runs.get());

            util.when(WorkflowUtil::getApplicationContext).thenReturn(context);
            checker.runOnce();
            checker.runOnce();
            Assert.assertEquals("context still refreshing", 0, checker.runs.get());

            context.refresh();
            checker.runOnce();
            Assert.assertEquals("context refreshed", 1, checker.runs.get());

            checker.stopChecker();
            checker.runOnce();
            Assert.assertEquals("a stopped checker does not run", 1, checker.runs.get());
        } finally {
            context.close();
        }
    }

    /** The thread's own loop goes through the same gate: run() calls runOnce(), not runMe(). */
    @Test(timeout = 60000)
    public void theCheckerThreadSkipsUntilTheContextHasRefreshed() throws Exception {
        ApplicationContext previous = WorkflowUtil.getApplicationContext();
        GenericApplicationContext context = new GenericApplicationContext();
        CountingChecker checker = newChecker(10L);
        try {
            // the checker runs on its own thread, where static mocks do not apply: use the real holder
            new WorkflowUtil().setApplicationContext(context);
            checker.startChecker();
            Thread.sleep(300);
            Assert.assertEquals("about 30 passes while the context is not refreshed", 0, checker.runs.get());

            context.refresh();
            for (int i = 0; i < 500 && checker.runs.get() == 0; i++) {
                Thread.sleep(10);
            }
            Assert.assertTrue("runs once the context has refreshed", checker.runs.get() > 0);
        } finally {
            checker.ended = true;
            checker.join(10000);
            new WorkflowUtil().setApplicationContext(previous);
            context.close();
        }
        Assert.assertFalse("the test's checker thread has ended", checker.isAlive());
    }

    /** A deadline check still held back long after the context began starting is reported once, naming the deadline gate. */
    @Test
    public void reportsAContextThatStaysUnreadyLongAfterStartup() {
        ConfigurableApplicationContext context = mock(ConfigurableApplicationContext.class);
        when(context.isActive()).thenReturn(true);
        // past the 10-minute threshold of ApplicationContextState
        when(context.getStartupDate()).thenReturn(System.currentTimeMillis() - 11 * 60 * 1000L);
        CountingChecker checker = newChecker(10000L);
        checker.stopped = false;
        try (MockedStatic<WorkflowUtil> util = mockStatic(WorkflowUtil.class);
                MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            util.when(WorkflowUtil::getApplicationContext).thenReturn(context);
            checker.runOnce();
            checker.runOnce();
            Assert.assertEquals("still not ready", 0, checker.runs.get());
            log.verify(() -> LogUtil.warn(eq(ApplicationContextState.class.getName()), contains("Deadline check is on hold")), times(1));
            log.verify(() -> LogUtil.warn(anyString(), anyString()), times(1));
        }
    }
}
