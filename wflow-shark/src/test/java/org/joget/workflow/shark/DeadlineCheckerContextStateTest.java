package org.joget.workflow.shark;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.workflow.util.WorkflowUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.MockedStatic;
import org.springframework.context.support.GenericApplicationContext;

import static org.mockito.Mockito.mockStatic;

/**
 * A deadline checker is started while the application context is still starting. A pass of its loop
 * must skip the deadline check and the stuck activity recovery tick (and not touch the context) until
 * the platform context has finished its refresh, as WorkflowUtil.isApplicationContextRefreshed reports it.
 */
public class DeadlineCheckerContextStateTest {

    static class CountingChecker extends DeadlineChecker {
        final AtomicInteger runs = new AtomicInteger();
        final AtomicInteger recoveryTicks = new AtomicInteger();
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

        @Override
        protected void recoverStuckActivitiesIfDue() {
            recoveryTicks.incrementAndGet();
        }
    }

    static class EndOfTest extends Error {
        EndOfTest() {
            super("end of test");
        }
    }

    private Object savedContext;
    private Object savedRefreshed;

    private static Field holder(String name) throws Exception {
        Field f = WorkflowUtil.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    @BeforeEach
    public void save() throws Exception {
        savedContext = holder("appContext").get(null);
        savedRefreshed = holder("refreshedContext").get(null);
    }

    @AfterEach
    public void restore() throws Exception {
        holder("appContext").set(null, savedContext);
        holder("refreshedContext").set(null, savedRefreshed);
    }

    /** A platform context as at startup: WorkflowUtil is one of its beans and records its refresh. */
    private static GenericApplicationContext platformContext() {
        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean("workflowUtil", WorkflowUtil.class);
        return context;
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
        GenericApplicationContext context = platformContext();
        CountingChecker checker = newChecker(10000L);
        checker.stopped = false; // as after startChecker(), without starting the thread
        try {
            new WorkflowUtil().setApplicationContext(null);
            checker.runOnce();
            Assertions.assertEquals(0, checker.runs.get(), "no context yet");

            // the holder is set while the context is still creating its singletons
            new WorkflowUtil().setApplicationContext(context);
            checker.runOnce();
            checker.runOnce();
            Assertions.assertEquals(0, checker.runs.get(), "context still refreshing");
            Assertions.assertEquals(0, checker.recoveryTicks.get(), "no recovery tick before the refresh either");

            context.refresh();
            checker.runOnce();
            Assertions.assertEquals(1, checker.runs.get(), "context refreshed");
            Assertions.assertEquals(1, checker.recoveryTicks.get(), "recovery tick runs with the deadline check");

            checker.stopChecker();
            checker.runOnce();
            Assertions.assertEquals(1, checker.runs.get(), "a stopped checker does not run");

            checker.stopped = false;
            context.close();
            checker.runOnce();
            Assertions.assertEquals(1, checker.runs.get(), "a closed context is not used");
        } finally {
            context.close();
        }
    }

    /** The thread's own loop goes through the same gate: run() calls runOnce(), not runMe(). */
    @Test
    @Timeout(value = 60000, unit = TimeUnit.MILLISECONDS)
    public void theCheckerThreadSkipsUntilTheContextHasRefreshed() throws Exception {
        GenericApplicationContext context = platformContext();
        CountingChecker checker = newChecker(10L);
        try {
            // the checker runs on its own thread, where static mocks do not apply: use the real holder
            new WorkflowUtil().setApplicationContext(context);
            checker.startChecker();
            Thread.sleep(300);
            Assertions.assertEquals(0, checker.runs.get(), "about 30 passes while the context is not refreshed");

            context.refresh();
            for (int i = 0; i < 500 && checker.runs.get() == 0; i++) {
                Thread.sleep(10);
            }
            Assertions.assertTrue(checker.runs.get() > 0, "runs once the context has refreshed");
        } finally {
            checker.ended = true;
            checker.join(10000);
            context.close();
        }
        Assertions.assertFalse(checker.isAlive(), "the test's checker thread has ended");
    }
}
