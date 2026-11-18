package org.joget.workflow.model.service;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicReference;
import org.aopalliance.intercept.MethodInterceptor;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.eventstream.EventStreamManager;
import org.joget.eventstream.EventStreamMessageListener;
import org.joget.workflow.util.WorkflowUtil;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.aop.aspectj.AspectJExpressionPointcut;
import org.springframework.aop.config.AopConfigUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.support.GenericApplicationContext;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #2475: event stream listeners start consuming on their own threads and run workflow code, so
 * they must not be registered while the application context is starting (from the constructor's
 * Shark initialization or an early connect()), only from afterSingletonsInstantiated() or by a
 * first use after the refresh. The callback does nothing when Shark was not initialized (no
 * datasource profile before /setup).
 */
public class WorkflowManagerImplEventStreamStartupTest {

    private interface Body {
        void run(WorkflowManagerImpl workflowManager, EventStreamManager eventStream,
                MockedStatic<WorkflowUtil> util) throws Exception;
    }

    /**
     * A WorkflowManagerImpl constructed without Shark (no datasource profile), with an enabled event
     * stream manager; afterwards Shark counts as initialized, as on a configured installation.
     */
    private static void withWorkflowManager(Body body) throws Exception {
        boolean wasInitialized = WorkflowManagerImpl.initialized;
        WorkflowManagerImpl.initialized = false;
        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class);
                MockedStatic<WorkflowUtil> util = mockStatic(WorkflowUtil.class)) {
            host.when(HostManager::isVirtualHostEnabled).thenReturn(false);
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn(null);

            WorkflowManagerImpl workflowManager = new WorkflowManagerImpl();
            WorkflowManagerImpl.initialized = true;
            EventStreamManager eventStream = mock(EventStreamManager.class);
            when(eventStream.isEnabled()).thenReturn(true);
            Field f = WorkflowManagerImpl.class.getDeclaredField("eventStreamManager");
            f.setAccessible(true);
            f.set(workflowManager, eventStream);

            body.run(workflowManager, eventStream, util);
        } finally {
            WorkflowManagerImpl.initialized = wasInitialized;
        }
    }

    private static void verifyListening(EventStreamManager eventStream, int times) {
        verify(eventStream, times(times)).listen(eq(WorkflowManagerImpl.EVENT_STREAM_TOPIC_PROCESS_START),
                eq(WorkflowManagerImpl.EVENT_STREAM_GROUP_WORKFLOW), any(EventStreamMessageListener.class));
        verify(eventStream, times(times)).listen(eq(WorkflowManagerImpl.EVENT_STREAM_TOPIC_ASSIGNMENT_COMPLETE),
                eq(WorkflowManagerImpl.EVENT_STREAM_GROUP_WORKFLOW), any(EventStreamMessageListener.class));
    }

    @Test
    public void listenersAreRegisteredOnlyAfterStartup() throws Exception {
        final GenericApplicationContext context = new GenericApplicationContext();
        try {
            withWorkflowManager((workflowManager, eventStream, util) -> {
                util.when(WorkflowUtil::getApplicationContext).thenReturn(context);

                // what the constructor (after Shark init) and connect() do while the context is starting
                workflowManager.initEventStreamManager();
                verify(eventStream, never()).listen(anyString(), anyString(), any(EventStreamMessageListener.class));

                // Spring, once every singleton exists
                workflowManager.afterSingletonsInstantiated();
                verifyListening(eventStream, 1);

                // and only once
                workflowManager.afterSingletonsInstantiated();
                workflowManager.initEventStreamManager();
                verifyListening(eventStream, 1);
            });
        } finally {
            context.close();
        }
    }

    /**
     * In the platform's context the workflow manager is advised (WorkflowManager methods) and
     * published as a JDK proxy. Spring calls afterSingletonsInstantiated() on that proxy, which
     * implements SmartInitializingSingleton as well, and the call reaches the manager: the listeners
     * are registered at the end of the refresh and not before.
     */
    @Test
    public void springCallsTheCallbackThroughTheProxy() throws Exception {
        final GenericApplicationContext context = new GenericApplicationContext();
        try {
            withWorkflowManager((workflowManager, eventStream, util) -> {
                util.when(WorkflowUtil::getApplicationContext).thenReturn(context);
                AopConfigUtils.registerAspectJAutoProxyCreatorIfNecessary(context);
                AspectJExpressionPointcut pointcut = new AspectJExpressionPointcut();
                pointcut.setExpression("execution(* org.joget.workflow.model.service.WorkflowManager.*(..))");
                final DefaultPointcutAdvisor advisor = new DefaultPointcutAdvisor(pointcut, (MethodInterceptor) invocation -> invocation.proceed());
                context.registerBean("workflowAdvisor", DefaultPointcutAdvisor.class, () -> advisor);
                context.registerBean("workflowManager", WorkflowManagerImpl.class, () -> workflowManager);
                final AtomicReference<Boolean> listeningDuringTheRefresh = new AtomicReference<Boolean>();
                context.registerBean("laterBean", InitializingBean.class, () -> () -> listeningDuringTheRefresh.set(
                        mockingDetails(eventStream).getInvocations().stream().anyMatch(i -> "listen".equals(i.getMethod().getName()))));

                context.refresh();

                Object bean = context.getBean("workflowManager");
                Assertions.assertTrue(AopUtils.isJdkDynamicProxy(bean), "fixture: published as a JDK proxy");
                Assertions.assertTrue(bean instanceof SmartInitializingSingleton, "fixture: the proxy is what Spring calls back");
                Assertions.assertEquals(Boolean.FALSE, listeningDuringTheRefresh.get(), "no listener while the context is refreshing");
                verifyListening(eventStream, 1);
            });
        } finally {
            context.close();
        }
    }

    /** A workflow manager that Spring did not call back (e.g. created by hand) registers on its first use after the refresh. */
    @Test
    public void listenersAreRegisteredOnFirstUseAfterTheRefresh() throws Exception {
        final GenericApplicationContext context = new GenericApplicationContext();
        context.refresh();
        try {
            withWorkflowManager((workflowManager, eventStream, util) -> {
                util.when(WorkflowUtil::getApplicationContext).thenReturn(context);
                workflowManager.initEventStreamManager();
                verifyListening(eventStream, 1);
            });
        } finally {
            context.close();
        }
    }

    /**
     * Before /setup there is no datasource profile and Shark is not initialized; the callback must
     * not touch the event stream manager then.
     */
    @Test
    public void callbackDoesNothingWhenSharkWasNotInitialized() throws Exception {
        boolean wasInitialized = WorkflowManagerImpl.initialized;
        WorkflowManagerImpl.initialized = false;
        try (MockedStatic<HostManager> host = mockStatic(HostManager.class);
                MockedStatic<DynamicDataSourceManager> ds = mockStatic(DynamicDataSourceManager.class)) {
            host.when(HostManager::isVirtualHostEnabled).thenReturn(false);
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn(null);

            WorkflowManagerImpl workflowManager = new WorkflowManagerImpl();
            Assertions.assertFalse(WorkflowManagerImpl.initialized, "fixture: Shark not initialized");
            EventStreamManager eventStream = mock(EventStreamManager.class);
            when(eventStream.isEnabled()).thenReturn(true);
            Field f = WorkflowManagerImpl.class.getDeclaredField("eventStreamManager");
            f.setAccessible(true);
            f.set(workflowManager, eventStream);

            workflowManager.afterSingletonsInstantiated();

            verify(eventStream, never()).isEnabled();
            verify(eventStream, never()).listen(anyString(), anyString(), any(EventStreamMessageListener.class));
        } finally {
            WorkflowManagerImpl.initialized = wasInitialized;
        }
    }
}
