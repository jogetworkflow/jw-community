package org.joget.commons.util;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.aopalliance.aop.Advice;
import org.springframework.aop.Advisor;
import org.springframework.aop.Pointcut;
import org.springframework.aop.aspectj.AspectJPointcutAdvisor;
import org.springframework.aop.framework.AopInfrastructureBean;
import org.springframework.aop.framework.autoproxy.AbstractAdvisorAutoProxyCreator;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryUtils;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.AbstractBeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextRefreshedEvent;

/**
 * Logs an error at startup for every singleton that an AOP advisor applies to but that is
 * registered without its proxy (#2475). The check covers the whole context, i.e. every profile of
 * the node, whatever profile the log line is prefixed with.
 *
 * <p>While the application context is refreshing, Spring 6.2 lets threads other than the
 * refreshing one create singletons without the singleton lock. Two such creations of the same bean
 * can register the raw bean instead of its proxy, so calls to it run without transactions or audit
 * until the node is restarted. This check makes that visible. It only reports: it never creates,
 * replaces or repairs a bean, because other beans already hold the reference.</p>
 *
 * <p>Runs once, when the context it is defined in has refreshed. Beans that are still being created
 * on another thread at that moment are checked again by a short-lived daemon thread.</p>
 */
public class AopProxyStartupCheck implements ApplicationListener<ContextRefreshedEvent>, ApplicationContextAware {

    static final long RECHECK_INTERVAL_MS = 30000L;
    static final int RECHECK_MAX = 20;
    static final String LOG_PREFIX = "AOP proxy check (node-wide, all profiles): ";

    long recheckIntervalMs = RECHECK_INTERVAL_MS; // shortened by tests
    private ApplicationContext ownContext;
    private final AtomicBoolean started = new AtomicBoolean(false);

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) {
        // set once, by Spring
        if (this.ownContext == null) {
            this.ownContext = applicationContext;
        }
    }

    @Override
    public void onApplicationEvent(ContextRefreshedEvent event) {
        // only the refresh of the context this bean lives in: child contexts' events reach parent listeners
        if (ownContext == null || event.getApplicationContext() != ownContext
                || !(ownContext instanceof ConfigurableApplicationContext)
                || !started.compareAndSet(false, true)) {
            return;
        }
        try {
            ConfigurableListableBeanFactory bf = ((ConfigurableApplicationContext) ownContext).getBeanFactory();
            Result result = inspect(bf);
            report(result);
            if (!result.inCreation.isEmpty()) {
                startRecheck(bf, result);
            }
        } catch (Throwable t) {
            // the check must never break startup
            LogUtil.warn(getClass().getName(), LOG_PREFIX + "could not run: " + t);
        }
    }

    /**
     * Looks at the registered singletons only: never creates a bean and never runs an early
     * reference factory.
     */
    static Result inspect(ConfigurableListableBeanFactory bf) {
        long start = System.currentTimeMillis();
        Result r = new Result();

        if (!hasAdvisorAutoProxyCreator(bf)) {
            // nothing in this factory is ever proxied by an advisor
            r.skipped = true;
            r.elapsedMs = System.currentTimeMillis() - start;
            return r;
        }

        // the advisors the auto-proxy creator uses: every Advisor bean, as BeanFactoryAdvisorRetrievalHelper finds them
        List<Advisor> advisors = new ArrayList<Advisor>();
        Set<String> aspectNames = new HashSet<String>();
        for (String name : BeanFactoryUtils.beanNamesForTypeIncludingAncestors(bf, Advisor.class, true, false)) {
            Object advisor = registeredSingleton(bf, name);
            if (advisor instanceof Advisor) {
                advisors.add((Advisor) advisor);
                if (advisor instanceof AspectJPointcutAdvisor) {
                    aspectNames.add(((AspectJPointcutAdvisor) advisor).getAspectName());
                }
            }
        }

        for (String name : bf.getBeanDefinitionNames()) {
            // containsSingleton first: getSingleton(name) on a bean in creation would run its early reference factory
            if (!bf.containsSingleton(name)) {
                if (bf.isCurrentlyInCreation(name)) {
                    r.inCreation.add(name);
                }
                continue;
            }
            Object bean = bf.getSingleton(name);
            if (bean == null) {
                continue;
            }
            r.inspected++;
            if (AopUtils.isAopProxy(bean)) {
                r.proxied++;
                continue;
            }
            Class<?> type = bean.getClass();
            if (isSkippedByAutoProxyCreator(name, type, aspectNames)) {
                continue;
            }
            if (!AopUtils.findAdvisorsThatCanApply(advisors, type).isEmpty()) {
                r.unproxied.add(name + " (" + type.getName() + ")");
            }
        }
        r.elapsedMs = System.currentTimeMillis() - start;
        return r;
    }

    /** What the advisor auto-proxy creators never proxy (AbstractAutoProxyCreator and AspectJAwareAdvisorAutoProxyCreator). */
    static boolean isSkippedByAutoProxyCreator(String name, Class<?> type, Set<String> aspectNames) {
        return Advice.class.isAssignableFrom(type)
                || Pointcut.class.isAssignableFrom(type)
                || Advisor.class.isAssignableFrom(type)
                || AopInfrastructureBean.class.isAssignableFrom(type)
                || name.endsWith(AutowireCapableBeanFactory.ORIGINAL_INSTANCE_SUFFIX)
                || aspectNames.contains(name);
    }

    static boolean hasAdvisorAutoProxyCreator(ConfigurableListableBeanFactory bf) {
        if (!(bf instanceof AbstractBeanFactory)) {
            // cannot tell: assume the usual setup
            return true;
        }
        for (BeanPostProcessor bpp : ((AbstractBeanFactory) bf).getBeanPostProcessors()) {
            if (bpp instanceof AbstractAdvisorAutoProxyCreator) {
                return true;
            }
        }
        return false;
    }

    /** The registered singleton of this name in the factory or one of its ancestors, or null. Never creates it. */
    private static Object registeredSingleton(ConfigurableBeanFactory bf, String name) {
        BeanFactory current = bf;
        while (current instanceof ConfigurableBeanFactory) {
            ConfigurableBeanFactory cbf = (ConfigurableBeanFactory) current;
            if (cbf.containsSingleton(name)) {
                return cbf.getSingleton(name);
            }
            current = cbf.getParentBeanFactory();
        }
        return null;
    }

    void report(Result r) {
        if (r.skipped) {
            LogUtil.info(getClass().getName(), LOG_PREFIX + "skipped, this context has no advisor auto-proxy creator");
        } else if (r.unproxied.isEmpty()) {
            LogUtil.info(getClass().getName(), LOG_PREFIX + r.inspected + " beans inspected, "
                    + r.proxied + " proxied, none missing its proxy (" + r.elapsedMs + " ms)"
                    + (r.inCreation.isEmpty() ? "" : "; still in creation, will check again: " + r.inCreation));
        } else {
            LogUtil.error(getClass().getName(), null, LOG_PREFIX + r.unproxied.size() + " bean(s) are registered without their AOP proxy: "
                    + r.unproxied + ". Calls to them run without transactions or audit until this node is restarted.");
        }
    }

    private void startRecheck(final ConfigurableListableBeanFactory bf, final Result first) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                Set<String> reported = new HashSet<String>(first.unproxied);
                Set<String> waiting = new HashSet<String>(first.inCreation);
                try {
                    for (int i = 0; i < RECHECK_MAX && !waiting.isEmpty(); i++) {
                        Thread.sleep(recheckIntervalMs);
                        if (!((ConfigurableApplicationContext) ownContext).isActive()) {
                            return;
                        }
                        Result r = inspect(bf);
                        // report each bean once
                        r.unproxied.removeAll(reported);
                        if (!r.unproxied.isEmpty()) {
                            report(r);
                            reported.addAll(r.unproxied);
                        }
                        waiting.retainAll(r.inCreation);
                    }
                    if (!waiting.isEmpty()) {
                        LogUtil.warn(AopProxyStartupCheck.class.getName(), LOG_PREFIX + "still in creation after "
                                + (RECHECK_MAX * recheckIntervalMs / 1000) + " s, not checked: " + waiting);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (Throwable e) {
                    LogUtil.warn(AopProxyStartupCheck.class.getName(), LOG_PREFIX + "re-check could not run: " + e);
                }
            }
        }, "aop-proxy-check");
        t.setDaemon(true);
        t.start();
    }

    static class Result {
        boolean skipped;
        int inspected;
        int proxied;
        long elapsedMs;
        final List<String> unproxied = new ArrayList<String>();
        final List<String> inCreation = new ArrayList<String>();
    }
}
