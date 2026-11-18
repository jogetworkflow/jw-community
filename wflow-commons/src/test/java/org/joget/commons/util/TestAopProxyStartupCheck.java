package org.joget.commons.util;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.MockedStatic;
import org.springframework.aop.Pointcut;
import org.springframework.aop.aspectj.AspectJExpressionPointcut;
import org.springframework.aop.aspectj.AspectJMethodBeforeAdvice;
import org.springframework.aop.aspectj.AspectJPointcutAdvisor;
import org.springframework.aop.aspectj.SingletonAspectInstanceFactory;
import org.springframework.aop.aspectj.autoproxy.AspectJAwareAdvisorAutoProxyCreator;
import org.springframework.aop.config.AopConfigUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.beans.factory.config.SmartInstantiationAwareBeanPostProcessor;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.support.GenericApplicationContext;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

/**
 * #2475: the startup self-check must report an advised singleton that is registered without its
 * proxy, report nothing on a healthy factory, and never create a bean or run an early reference
 * factory itself (doing so on a background thread is exactly how the bad state is produced).
 */
public class TestAopProxyStartupCheck {

    public interface SampleDao {
        String findSample();
    }

    public static class SampleDaoImpl implements SampleDao {
        @Override
        public String findSample() {
            return "raw";
        }
    }

    public static class Unrelated {
    }

    /** Matches SampleDao.findSample only, the way the platform's XML advisors match DAO methods. */
    private static DefaultPointcutAdvisor sampleAdvisor() {
        AspectJExpressionPointcut pointcut = new AspectJExpressionPointcut();
        pointcut.setExpression("execution(* findSample(..))");
        return new DefaultPointcutAdvisor(pointcut, (MethodInterceptor) invocation -> "advised");
    }

    private static DefaultListableBeanFactory factoryWithBeans(DefaultPointcutAdvisor advisor) {
        DefaultListableBeanFactory bf = new DefaultListableBeanFactory();
        bf.registerBeanDefinition("sampleAdvisor",
                BeanDefinitionBuilder.genericBeanDefinition(DefaultPointcutAdvisor.class, () -> advisor).getBeanDefinition());
        bf.registerBeanDefinition("sampleDao", BeanDefinitionBuilder.genericBeanDefinition(SampleDaoImpl.class).getBeanDefinition());
        bf.registerBeanDefinition("unrelated", BeanDefinitionBuilder.genericBeanDefinition(Unrelated.class).getBeanDefinition());
        return bf;
    }

    private static void addAutoProxyCreator(DefaultListableBeanFactory bf) {
        AspectJAwareAdvisorAutoProxyCreator creator = new AspectJAwareAdvisorAutoProxyCreator();
        creator.setBeanFactory(bf);
        bf.addBeanPostProcessor(creator);
    }

    @Test
    public void healthyFactoryReportsNothing() {
        DefaultListableBeanFactory bf = factoryWithBeans(sampleAdvisor());
        addAutoProxyCreator(bf);
        bf.preInstantiateSingletons();

        Assertions.assertTrue(AopUtils.isAopProxy(bf.getSingleton("sampleDao")), "fixture: sampleDao must be proxied");
        AopProxyStartupCheck.Result r = AopProxyStartupCheck.inspect(bf);
        Assertions.assertTrue(r.unproxied.isEmpty(), "no bean may be reported on a healthy factory: " + r.unproxied);
        Assertions.assertTrue(r.proxied >= 1);
        Assertions.assertEquals(3, r.inspected);
        Assertions.assertTrue(r.inCreation.isEmpty());
    }

    /**
     * The state the race leaves behind, produced without threads: the advised bean is created and
     * registered before the auto-proxy creator applies, so the raw object is the registered singleton.
     */
    @Test
    public void rawAdvisedSingletonIsReported() {
        DefaultListableBeanFactory bf = factoryWithBeans(sampleAdvisor());
        Object raw = bf.getBean("sampleDao");
        addAutoProxyCreator(bf);
        bf.preInstantiateSingletons();

        Assertions.assertSame(raw, bf.getSingleton("sampleDao"), "fixture: the raw bean stays registered");
        Assertions.assertFalse(AopUtils.isAopProxy(raw));
        AopProxyStartupCheck.Result r = AopProxyStartupCheck.inspect(bf);
        Assertions.assertEquals(1, r.unproxied.size());
        Assertions.assertEquals("sampleDao (" + SampleDaoImpl.class.getName() + ")", r.unproxied.get(0));
    }

    public static class CountingFactoryBean implements FactoryBean<SampleDao> {
        static final AtomicInteger GET_OBJECT_CALLS = new AtomicInteger();

        @Override
        public SampleDao getObject() {
            GET_OBJECT_CALLS.incrementAndGet();
            return new SampleDaoImpl();
        }

        @Override
        public Class<?> getObjectType() {
            return SampleDao.class;
        }
    }

    @Test
    public void neverCreatesABean() {
        DefaultListableBeanFactory bf = factoryWithBeans(sampleAdvisor());
        bf.registerBeanDefinition("lazyDao", BeanDefinitionBuilder.genericBeanDefinition(SampleDaoImpl.class)
                .setLazyInit(true).getBeanDefinition());
        bf.registerBeanDefinition("lazyFactory", BeanDefinitionBuilder.genericBeanDefinition(CountingFactoryBean.class)
                .setLazyInit(true).getBeanDefinition());
        bf.registerBeanDefinition("eagerFactory", BeanDefinitionBuilder.genericBeanDefinition(CountingFactoryBean.class)
                .getBeanDefinition());
        addAutoProxyCreator(bf);
        bf.preInstantiateSingletons();
        int callsBefore = CountingFactoryBean.GET_OBJECT_CALLS.get();

        AopProxyStartupCheck.Result r = AopProxyStartupCheck.inspect(bf);

        Assertions.assertTrue(r.unproxied.isEmpty());
        Assertions.assertFalse(bf.containsSingleton("lazyDao"), "a lazy bean that was never requested must stay uncreated");
        Assertions.assertFalse(bf.containsSingleton("lazyFactory"), "a lazy factory bean that was never requested must stay uncreated");
        Assertions.assertEquals(callsBefore, CountingFactoryBean.GET_OBJECT_CALLS.get(), "no FactoryBean product may be fetched");
    }

    public static class BlockingBean implements InitializingBean {
        static volatile CountDownLatch entered;
        static volatile CountDownLatch release;

        @Override
        public void afterPropertiesSet() throws Exception {
            entered.countDown();
            release.await(30, TimeUnit.SECONDS);
        }
    }

    /**
     * A bean still being created on another thread (past instantiation, so its early reference
     * factory is registered) is listed as "in creation" and its early reference is never built.
     */
    @Test
    @Timeout(value = 60000, unit = TimeUnit.MILLISECONDS)
    public void beanInCreationIsListedAndItsEarlyReferenceIsNotBuilt() throws Exception {
        final DefaultListableBeanFactory bf = factoryWithBeans(sampleAdvisor());
        bf.registerBeanDefinition("blocking", BeanDefinitionBuilder.genericBeanDefinition(BlockingBean.class)
                .setLazyInit(true).getBeanDefinition());
        final AtomicInteger earlyReferences = new AtomicInteger();
        bf.addBeanPostProcessor(new SmartInstantiationAwareBeanPostProcessor() {
            @Override
            public Object getEarlyBeanReference(Object bean, String beanName) {
                earlyReferences.incrementAndGet();
                return bean;
            }
        });
        addAutoProxyCreator(bf);
        bf.preInstantiateSingletons();

        BlockingBean.entered = new CountDownLatch(1);
        BlockingBean.release = new CountDownLatch(1);
        Thread creator = new Thread(() -> bf.getBean("blocking"), "test-2475-creator");
        creator.start();
        try {
            Assertions.assertTrue(BlockingBean.entered.await(10, TimeUnit.SECONDS), "fixture: creation must start");

            long start = System.currentTimeMillis();
            AopProxyStartupCheck.Result r = AopProxyStartupCheck.inspect(bf);
            long took = System.currentTimeMillis() - start;

            Assertions.assertTrue(r.inCreation.contains("blocking"), "listed as in creation: " + r.inCreation);
            Assertions.assertTrue(took < 5000, "must not wait for the creating thread (" + took + " ms)");
            Assertions.assertEquals(0, earlyReferences.get(), "the early reference factory must not run");
            Assertions.assertFalse(bf.containsSingleton("blocking"));
        } finally {
            BlockingBean.release.countDown();
            creator.join(10000);
        }
        Assertions.assertTrue(bf.containsSingleton("blocking"));
        Assertions.assertTrue(AopProxyStartupCheck.inspect(bf).inCreation.isEmpty());
    }

    /** Advisors and advice are never proxied by the creator, even when a pointcut matches every class. */
    @Test
    public void infrastructureBeansAreNotReported() {
        final MethodInterceptor interceptor = invocation -> invocation.proceed();
        final DefaultPointcutAdvisor matchAll = new DefaultPointcutAdvisor(Pointcut.TRUE, interceptor);
        DefaultListableBeanFactory bf = new DefaultListableBeanFactory();
        bf.registerBeanDefinition("matchAllAdvisor",
                BeanDefinitionBuilder.genericBeanDefinition(DefaultPointcutAdvisor.class, () -> matchAll).getBeanDefinition());
        bf.registerBeanDefinition("interceptor",
                BeanDefinitionBuilder.genericBeanDefinition(MethodInterceptor.class, () -> interceptor).getBeanDefinition());
        bf.registerBeanDefinition("sampleDao", BeanDefinitionBuilder.genericBeanDefinition(SampleDaoImpl.class).getBeanDefinition());
        addAutoProxyCreator(bf);
        bf.preInstantiateSingletons();

        AopProxyStartupCheck.Result r = AopProxyStartupCheck.inspect(bf);
        Assertions.assertTrue(r.unproxied.isEmpty(), "infrastructure beans must not be reported: " + r.unproxied);
        Assertions.assertEquals(1, r.proxied);
    }

    /** The auto-proxy creator also applies advisors defined in an ancestor factory (e.g. a plugin context's parent). */
    @Test
    public void advisorsOfAnAncestorFactoryAreApplied() {
        DefaultListableBeanFactory parent = new DefaultListableBeanFactory();
        final DefaultPointcutAdvisor advisor = sampleAdvisor();
        parent.registerBeanDefinition("sampleAdvisor",
                BeanDefinitionBuilder.genericBeanDefinition(DefaultPointcutAdvisor.class, () -> advisor).getBeanDefinition());
        parent.preInstantiateSingletons();
        DefaultListableBeanFactory child = new DefaultListableBeanFactory(parent);
        child.registerBeanDefinition("sampleDao", BeanDefinitionBuilder.genericBeanDefinition(SampleDaoImpl.class).getBeanDefinition());
        Object raw = child.getBean("sampleDao");
        addAutoProxyCreator(child);
        child.preInstantiateSingletons();

        Assertions.assertSame(raw, child.getSingleton("sampleDao"), "fixture: the raw bean stays registered");
        AopProxyStartupCheck.Result r = AopProxyStartupCheck.inspect(child);
        Assertions.assertEquals(Collections.singletonList("sampleDao (" + SampleDaoImpl.class.getName() + ")"), r.unproxied);
    }

    /** Without an advisor auto-proxy creator nothing is ever proxied, so nothing can be missing a proxy. */
    @Test
    public void factoryWithoutAutoProxyCreatorReportsNothing() {
        DefaultListableBeanFactory bf = factoryWithBeans(sampleAdvisor());
        bf.preInstantiateSingletons();
        AopProxyStartupCheck.Result r = AopProxyStartupCheck.inspect(bf);
        Assertions.assertTrue(r.unproxied.isEmpty());
        Assertions.assertTrue(r.skipped, "the check says it was skipped");
    }

    /** A bean named "&lt;class&gt;.ORIGINAL" is never proxied by the creator, so it is not reported. */
    @Test
    public void originalInstanceBeansAreNotReported() {
        DefaultListableBeanFactory bf = factoryWithBeans(sampleAdvisor());
        String original = SampleDaoImpl.class.getName() + AutowireCapableBeanFactory.ORIGINAL_INSTANCE_SUFFIX;
        bf.registerBeanDefinition(original, BeanDefinitionBuilder.genericBeanDefinition(SampleDaoImpl.class).getBeanDefinition());
        addAutoProxyCreator(bf);
        bf.preInstantiateSingletons();

        Assertions.assertFalse(AopUtils.isAopProxy(bf.getSingleton(original)), "fixture: the creator leaves it raw");
        Assertions.assertTrue(AopUtils.isAopProxy(bf.getSingleton("sampleDao")), "fixture: sampleDao is proxied");
        AopProxyStartupCheck.Result r = AopProxyStartupCheck.inspect(bf);
        Assertions.assertTrue(r.unproxied.isEmpty(), "an .ORIGINAL bean must not be reported: " + r.unproxied);
    }

    /** The aspect bean of an &lt;aop:aspect&gt; is never proxied by the creator, even when its own pointcut matches it. */
    public static class SampleAspect implements SampleDao {
        public void before() {
        }

        @Override
        public String findSample() {
            return "aspect";
        }
    }

    @Test
    public void aspectBeansAreNotReported() throws Exception {
        AspectJExpressionPointcut pointcut = new AspectJExpressionPointcut();
        pointcut.setExpression("execution(* findSample(..))");
        Method before = SampleAspect.class.getMethod("before");
        AspectJMethodBeforeAdvice advice = new AspectJMethodBeforeAdvice(before, pointcut, new SingletonAspectInstanceFactory(new SampleAspect()));
        advice.setAspectName("sampleAspect");
        final AspectJPointcutAdvisor advisor = new AspectJPointcutAdvisor(advice);

        DefaultListableBeanFactory bf = new DefaultListableBeanFactory();
        bf.registerBeanDefinition("aspectAdvisor",
                BeanDefinitionBuilder.genericBeanDefinition(AspectJPointcutAdvisor.class, () -> advisor).getBeanDefinition());
        bf.registerBeanDefinition("sampleAspect", BeanDefinitionBuilder.genericBeanDefinition(SampleAspect.class).getBeanDefinition());
        bf.registerBeanDefinition("sampleDao", BeanDefinitionBuilder.genericBeanDefinition(SampleDaoImpl.class).getBeanDefinition());
        addAutoProxyCreator(bf);
        bf.preInstantiateSingletons();

        Assertions.assertFalse(AopUtils.isAopProxy(bf.getSingleton("sampleAspect")), "fixture: the creator leaves the aspect bean raw");
        Assertions.assertTrue(AopUtils.isAopProxy(bf.getSingleton("sampleDao")), "fixture: sampleDao is proxied");
        AopProxyStartupCheck.Result r = AopProxyStartupCheck.inspect(bf);
        Assertions.assertTrue(r.unproxied.isEmpty(), "the aspect bean must not be reported: " + r.unproxied);
    }

    /** What the operator sees: one ERROR naming the beans, node-wide, without an internal issue number. */
    @Test
    public void reportLogsAnErrorNamingTheUnproxiedBeans() {
        DefaultListableBeanFactory bf = factoryWithBeans(sampleAdvisor());
        bf.getBean("sampleDao");
        addAutoProxyCreator(bf);
        bf.preInstantiateSingletons();
        AopProxyStartupCheck.Result r = AopProxyStartupCheck.inspect(bf);
        String name = AopProxyStartupCheck.class.getName();

        try (MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            new AopProxyStartupCheck().report(r);

            log.verify(() -> LogUtil.error(eq(name), isNull(), contains("1 bean(s) are registered without their AOP proxy: [sampleDao ("
                    + SampleDaoImpl.class.getName() + ")]")), times(1));
            log.verify(() -> LogUtil.error(anyString(), any(), contains(AopProxyStartupCheck.LOG_PREFIX)), times(1));
            log.verify(() -> LogUtil.error(anyString(), any(), contains("#")), never());
            log.verify(() -> LogUtil.info(anyString(), anyString()), never());
        }
    }

    @Test
    public void reportLogsOneInfoLineOnAHealthyOrSkippedCheck() {
        DefaultListableBeanFactory healthy = factoryWithBeans(sampleAdvisor());
        addAutoProxyCreator(healthy);
        healthy.preInstantiateSingletons();
        DefaultListableBeanFactory withoutCreator = factoryWithBeans(sampleAdvisor());
        withoutCreator.preInstantiateSingletons();
        String name = AopProxyStartupCheck.class.getName();

        try (MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            new AopProxyStartupCheck().report(AopProxyStartupCheck.inspect(healthy));
            log.verify(() -> LogUtil.info(eq(name), contains(AopProxyStartupCheck.LOG_PREFIX + "3 beans inspected, 1 proxied, none missing its proxy")), times(1));

            new AopProxyStartupCheck().report(AopProxyStartupCheck.inspect(withoutCreator));
            log.verify(() -> LogUtil.info(eq(name), eq(AopProxyStartupCheck.LOG_PREFIX + "skipped, this context has no advisor auto-proxy creator")), times(1));
            log.verify(() -> LogUtil.info(anyString(), contains("0 beans inspected")), never());
            log.verify(() -> LogUtil.error(anyString(), any(), anyString()), never());
        }
    }

    /**
     * While it is being created, registers a raw advised singleton (as a lenient creation on another
     * thread would) and then waits. Registering needs the singleton lock, which its creating thread holds.
     */
    public static class RegisteringBean implements InitializingBean {
        static volatile DefaultListableBeanFactory factory;
        static volatile CountDownLatch entered;
        static volatile CountDownLatch register;
        static volatile CountDownLatch registered;
        static volatile CountDownLatch release;

        @Override
        public void afterPropertiesSet() throws Exception {
            entered.countDown();
            if (register.await(30, TimeUnit.SECONDS)) {
                factory.registerSingleton("lateDao", new SampleDaoImpl());
                registered.countDown();
            }
            release.await(30, TimeUnit.SECONDS);
        }
    }

    /**
     * A bean still in creation at the refresh event is checked again later on the "aop-proxy-check"
     * thread, and a raw advised bean found then is reported.
     */
    @Test
    @Timeout(value = 60000, unit = TimeUnit.MILLISECONDS)
    public void beansInCreationAreCheckedAgainLater() throws Exception {
        final DefaultListableBeanFactory bf = factoryWithBeans(sampleAdvisor());
        bf.registerBeanDefinition("registering", BeanDefinitionBuilder.genericBeanDefinition(RegisteringBean.class)
                .setLazyInit(true).getBeanDefinition());
        bf.registerBeanDefinition("lateDao", BeanDefinitionBuilder.genericBeanDefinition(SampleDaoImpl.class)
                .setLazyInit(true).getBeanDefinition());
        addAutoProxyCreator(bf);
        bf.preInstantiateSingletons();
        ConfigurableApplicationContext context = mock(ConfigurableApplicationContext.class);
        when(context.getBeanFactory()).thenReturn(bf);
        when(context.isActive()).thenReturn(true);

        RegisteringBean.factory = bf;
        RegisteringBean.entered = new CountDownLatch(1);
        RegisteringBean.register = new CountDownLatch(1);
        RegisteringBean.registered = new CountDownLatch(1);
        RegisteringBean.release = new CountDownLatch(1);
        Thread creator = new Thread(() -> bf.getBean("registering"), "test-2475-creator");
        creator.start();
        try {
            Assertions.assertTrue(RegisteringBean.entered.await(10, TimeUnit.SECONDS), "fixture: creation must start");
            RecordingCheck check = new RecordingCheck();
            check.recheckIntervalMs = 100;
            check.setApplicationContext(context);
            check.onApplicationEvent(new ContextRefreshedEvent(context));
            Assertions.assertEquals(1, check.reports.size());
            Assertions.assertEquals(Collections.singletonList("registering"), check.reports.get(0).inCreation);
            Assertions.assertTrue(check.reports.get(0).unproxied.isEmpty());

            // meanwhile, an advised bean ends up registered without its proxy
            RegisteringBean.register.countDown();
            Assertions.assertTrue(RegisteringBean.registered.await(10, TimeUnit.SECONDS), "fixture: lateDao registered");

            for (int i = 0; i < 500 && check.reports.size() < 2; i++) {
                Thread.sleep(20);
            }
            Assertions.assertEquals(2, check.reports.size(), "the re-check reported the raw bean");
            Assertions.assertEquals(Collections.singletonList("lateDao (" + SampleDaoImpl.class.getName() + ")"), check.reports.get(1).unproxied);
        } finally {
            RegisteringBean.register.countDown();
            RegisteringBean.release.countDown();
            creator.join(10000);
        }
    }

    /** Starts the self-check on a context whose bean "registering" is still being created on another thread. */
    private static Thread startCheckWithABeanInCreation(DefaultListableBeanFactory bf, ConfigurableApplicationContext context,
            RecordingCheck check, long recheckIntervalMs) throws Exception {
        RegisteringBean.factory = bf;
        RegisteringBean.entered = new CountDownLatch(1);
        RegisteringBean.register = new CountDownLatch(1);
        RegisteringBean.registered = new CountDownLatch(1);
        RegisteringBean.release = new CountDownLatch(1);
        Thread creator = new Thread(() -> bf.getBean("registering"), "test-2475-creator");
        creator.start();
        Assertions.assertTrue(RegisteringBean.entered.await(10, TimeUnit.SECONDS), "fixture: creation must start");
        check.recheckIntervalMs = recheckIntervalMs;
        check.setApplicationContext(context);
        check.onApplicationEvent(new ContextRefreshedEvent(context));
        Assertions.assertEquals(Collections.singletonList("registering"), check.reports.get(0).inCreation);
        return creator;
    }

    private static DefaultListableBeanFactory factoryWithABeanToBeCreated() {
        DefaultListableBeanFactory bf = factoryWithBeans(sampleAdvisor());
        bf.registerBeanDefinition("registering", BeanDefinitionBuilder.genericBeanDefinition(RegisteringBean.class)
                .setLazyInit(true).getBeanDefinition());
        bf.registerBeanDefinition("lateDao", BeanDefinitionBuilder.genericBeanDefinition(SampleDaoImpl.class)
                .setLazyInit(true).getBeanDefinition());
        addAutoProxyCreator(bf);
        bf.preInstantiateSingletons();
        return bf;
    }

    /** The "aop-proxy-check" thread started since the snapshot, or null when it has already ended. */
    private static Thread recheckThreadSince(Set<Thread> before) {
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if ("aop-proxy-check".equals(t.getName()) && !before.contains(t)) {
                return t;
            }
        }
        return null;
    }

    /** Once the context is closed, the re-check thread ends at its next pass and checks nothing more. */
    @Test
    @Timeout(value = 60000, unit = TimeUnit.MILLISECONDS)
    public void recheckEndsWhenTheContextIsClosed() throws Exception {
        final DefaultListableBeanFactory bf = factoryWithABeanToBeCreated();
        final AtomicBoolean active = new AtomicBoolean(true);
        ConfigurableApplicationContext context = mock(ConfigurableApplicationContext.class);
        when(context.getBeanFactory()).thenReturn(bf);
        when(context.isActive()).thenAnswer(i -> active.get());
        RecordingCheck check = new RecordingCheck();
        Set<Thread> before = new HashSet<Thread>(Thread.getAllStackTraces().keySet());
        Thread creator = startCheckWithABeanInCreation(bf, context, check, 500);
        try {
            Thread recheck = recheckThreadSince(before);
            Assertions.assertNotNull(recheck, "fixture: the re-check thread runs");

            active.set(false);
            recheck.join(3000);
            Assertions.assertFalse(recheck.isAlive(), "the re-check ends at its next pass after the close");

            // a raw advised bean registered afterwards is not reported: nothing checks any more
            RegisteringBean.register.countDown();
            Assertions.assertTrue(RegisteringBean.registered.await(10, TimeUnit.SECONDS), "fixture: lateDao registered");
            Thread.sleep(1500);
            Assertions.assertEquals(1, check.reports.size(), "nothing reported after the close");
        } finally {
            RegisteringBean.register.countDown();
            RegisteringBean.release.countDown();
            creator.join(10000);
        }
    }

    /** A bean that stays in creation is not waited for forever: the re-check gives up after its last pass and says so. */
    @Test
    @Timeout(value = 60000, unit = TimeUnit.MILLISECONDS)
    public void recheckGivesUpAfterItsLastPass() throws Exception {
        final DefaultListableBeanFactory bf = factoryWithABeanToBeCreated();
        ConfigurableApplicationContext context = mock(ConfigurableApplicationContext.class);
        when(context.getBeanFactory()).thenReturn(bf);
        when(context.isActive()).thenReturn(true);
        RecordingCheck check = new RecordingCheck();
        Set<Thread> before = new HashSet<Thread>(Thread.getAllStackTraces().keySet());
        try (CapturedLogs logs = CapturedLogs.start()) {
            Thread creator = startCheckWithABeanInCreation(bf, context, check, 20);
            try {
                Thread recheck = recheckThreadSince(before);
                String gaveUp = AopProxyStartupCheck.LOG_PREFIX + "still in creation after";
                // the last of its passes ends after about 20 x 20 ms
                for (int i = 0; i < 2000 && logs.find("WARN", AopProxyStartupCheck.class.getName(), gaveUp).isEmpty(); i++) {
                    Thread.sleep(10);
                }
                Assertions.assertEquals(1, logs.find("WARN", AopProxyStartupCheck.class.getName(), gaveUp).size(), "the re-check has given up");
                Assertions.assertEquals(1, logs.find("WARN", AopProxyStartupCheck.class.getName(), "not checked: [registering]").size());
                if (recheck != null) {
                    recheck.join(10000);
                    Assertions.assertFalse(recheck.isAlive(), "the re-check thread has ended");
                }
                Assertions.assertFalse(bf.containsSingleton("registering"), "fixture: the bean is still in creation");
            } finally {
                RegisteringBean.register.countDown();
                RegisteringBean.release.countDown();
                creator.join(10000);
            }
        }
    }

    static class RecordingCheck extends AopProxyStartupCheck {
        final List<Result> reports = Collections.synchronizedList(new ArrayList<Result>());

        @Override
        void report(Result r) {
            reports.add(r);
        }
    }

    @Test
    public void listenerRunsOnceAndOnlyForItsOwnContext() {
        GenericApplicationContext own = new GenericApplicationContext();
        GenericApplicationContext other = new GenericApplicationContext();
        own.refresh();
        other.refresh();
        try {
            RecordingCheck check = new RecordingCheck();
            check.setApplicationContext(own);
            check.setApplicationContext(other); // ignored: the context is set once

            check.onApplicationEvent(new ContextRefreshedEvent(other));
            Assertions.assertEquals(0, check.reports.size(), "an event for another context must be ignored");

            check.onApplicationEvent(new ContextRefreshedEvent(own));
            Assertions.assertEquals(1, check.reports.size());

            check.onApplicationEvent(new ContextRefreshedEvent(own));
            Assertions.assertEquals(1, check.reports.size(), "a second event must be ignored");
        } finally {
            own.close();
            other.close();
        }
    }

    /** End to end: the bean in a refreshed context with the platform's kind of AOP setup reports a healthy start. */
    @Test
    public void healthyRefreshReportsOnceWithNothingMissing() {
        GenericApplicationContext context = new GenericApplicationContext();
        AopConfigUtils.registerAspectJAutoProxyCreatorIfNecessary(context);
        final DefaultPointcutAdvisor advisor = sampleAdvisor();
        context.registerBean("sampleAdvisor", DefaultPointcutAdvisor.class, () -> advisor);
        context.registerBean("sampleDao", SampleDaoImpl.class);
        final RecordingCheck check = new RecordingCheck();
        context.registerBean("aopProxyStartupCheck", RecordingCheck.class, () -> check);
        context.refresh();
        try {
            Assertions.assertTrue(AopUtils.isAopProxy(context.getBean("sampleDao")));
            Assertions.assertEquals(1, check.reports.size());
            AopProxyStartupCheck.Result r = check.reports.get(0);
            Assertions.assertTrue(r.unproxied.isEmpty());
            Assertions.assertTrue(r.inCreation.isEmpty());
            Assertions.assertTrue(r.proxied >= 1);
        } finally {
            context.close();
        }
    }
}
