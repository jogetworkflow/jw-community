package org.springframework.orm.hibernate5;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import javax.sql.DataSource;
import org.hibernate.HibernateException;
import org.hibernate.JDBCException;
import org.hibernate.QueryException;
import org.hibernate.Session;
import org.hibernate.StaleObjectStateException;
import org.hibernate.StaleStateException;
import org.hibernate.UnresolvableObjectException;
import org.hibernate.WrongClassException;
import org.hibernate.boot.MetadataSources;
import org.hibernate.cache.spi.RegionFactory;
import org.hibernate.dialect.lock.OptimisticEntityLockException;
import org.hibernate.engine.jdbc.connections.spi.MultiTenantConnectionProvider;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.resource.beans.container.spi.BeanContainer;
import org.hibernate.resource.beans.container.spi.ContainedBean;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.type.filter.TypeFilter;
import org.springframework.dao.InvalidDataAccessResourceUsageException;
import org.springframework.dao.UncategorizedDataAccessException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.orm.ObjectRetrievalFailureException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The {@code org.springframework.orm.hibernate5} classes Joget keeps for plugins written for Spring 6:
 * each has Spring 6.2's constructors, the subclasses are their Spring 7 counterparts, the bean
 * container delegates to Spring 7's, and the exceptions keep their Spring 6.2 superclasses.
 */
class OrmHibernate5StandInTest {

    @Test
    void standInsAreTheirSpring7Counterparts() {
        assertTrue(org.springframework.orm.jpa.hibernate.HibernateTransactionManager.class.isAssignableFrom(HibernateTransactionManager.class));
        assertTrue(org.springframework.orm.jpa.hibernate.HibernateExceptionTranslator.class.isAssignableFrom(HibernateExceptionTranslator.class));
        assertTrue(org.springframework.orm.jpa.hibernate.SessionHolder.class.isAssignableFrom(SessionHolder.class));
        assertTrue(org.springframework.orm.jpa.hibernate.SpringSessionContext.class.isAssignableFrom(SpringSessionContext.class));
        assertTrue(org.springframework.orm.jpa.hibernate.LocalSessionFactoryBuilder.class.isAssignableFrom(LocalSessionFactoryBuilder.class));
        assertTrue(BeanContainer.class.isAssignableFrom(SpringBeanContainer.class));
    }

    @Test
    void standInsHaveTheSpring62Constructors() throws Exception {
        assertNotNull(HibernateTransactionManager.class.getConstructor());
        assertNotNull(HibernateTransactionManager.class.getConstructor(SessionFactory.class));
        assertNotNull(HibernateExceptionTranslator.class.getConstructor());
        assertNotNull(SessionHolder.class.getConstructor(Session.class));
        assertNotNull(SpringSessionContext.class.getConstructor(SessionFactoryImplementor.class));
        assertNotNull(SpringBeanContainer.class.getConstructor(ConfigurableListableBeanFactory.class));
        assertNotNull(LocalSessionFactoryBuilder.class.getConstructor(DataSource.class));
        assertNotNull(LocalSessionFactoryBuilder.class.getConstructor(DataSource.class, ClassLoader.class));
        assertNotNull(LocalSessionFactoryBuilder.class.getConstructor(DataSource.class, ResourceLoader.class));
        assertNotNull(LocalSessionFactoryBuilder.class.getConstructor(DataSource.class, ResourceLoader.class, MetadataSources.class));
    }

    @Test
    void builderMethodsReturnTheStandInAsInSpring62() throws Exception {
        // a call compiled against Spring 6.2 names this return type, so it links only to these
        assertBuilderMethod("setJtaTransactionManager", Object.class);
        assertBuilderMethod("setBeanContainer", ConfigurableListableBeanFactory.class);
        assertBuilderMethod("setCacheRegionFactory", RegionFactory.class);
        assertBuilderMethod("setMultiTenantConnectionProvider", MultiTenantConnectionProvider.class);
        assertBuilderMethod("setEntityTypeFilters", TypeFilter[].class);
        assertBuilderMethod("addAnnotatedClasses", Class[].class);
        assertBuilderMethod("addPackages", String[].class);
        assertBuilderMethod("scanPackages", String[].class);

        LocalSessionFactoryBuilder builder = new LocalSessionFactoryBuilder(null);
        assertSame(builder, builder.addPackages());
        assertSame(builder, builder.addAnnotatedClasses());
    }

    @Test
    void transactionManagerAcceptsTheRemovedResultAccessSetting() throws Exception {
        Method setter = HibernateTransactionManager.class.getMethod("setAllowResultAccessAfterCompletion", boolean.class);
        assertTrue(Modifier.isPublic(setter.getModifiers()));
        new HibernateTransactionManager().setAllowResultAccessAfterCompletion(true);
    }

    @Test
    void beanContainerDelegatesToSpring7() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        Probe probe = new Probe();
        beanFactory.registerSingleton("probe", probe);
        BeanContainer.LifecycleOptions options = mock(BeanContainer.LifecycleOptions.class);
        when(options.canUseCachedReferences()).thenReturn(true);
        when(options.useJpaCompliantCreation()).thenReturn(false);

        SpringBeanContainer container = new SpringBeanContainer(beanFactory);
        ContainedBean<Probe> byType = container.getBean(Probe.class, options, null);
        ContainedBean<Probe> byName = container.getBean("probe", Probe.class, options, null);

        assertSame(probe, byType.getBeanInstance());
        assertSame(probe, byName.getBeanInstance());
        container.stop();
    }

    @Test
    void exceptionsKeepTheirSpring62Superclasses() {
        HibernateSystemException system = new HibernateSystemException(new HibernateException("system"));
        assertTrue(system instanceof UncategorizedDataAccessException);
        assertEquals("system", system.getMessage());

        HibernateJdbcException jdbc = new HibernateJdbcException(
                new JDBCException("jdbc", new java.sql.SQLException("boom", "42000", 1064), "select 1"));
        assertTrue(jdbc instanceof UncategorizedDataAccessException);
        assertEquals("select 1", jdbc.getSql());

        assertTrue(new HibernateObjectRetrievalFailureException(new UnresolvableObjectException("id1", "Entity"))
                instanceof ObjectRetrievalFailureException);
        assertTrue(new HibernateObjectRetrievalFailureException(new WrongClassException("wrong", "id1", "Entity"))
                instanceof ObjectRetrievalFailureException);

        assertTrue(new HibernateOptimisticLockingFailureException(new StaleObjectStateException("Entity", "id1"))
                instanceof ObjectOptimisticLockingFailureException);
        assertTrue(new HibernateOptimisticLockingFailureException(new StaleStateException("stale"))
                instanceof ObjectOptimisticLockingFailureException);
        assertTrue(new HibernateOptimisticLockingFailureException(new OptimisticEntityLockException("Entity", "lock"))
                instanceof ObjectOptimisticLockingFailureException);

        HibernateQueryException query = new HibernateQueryException(new QueryException("bad", "from Nothing"));
        assertTrue(query instanceof InvalidDataAccessResourceUsageException);
        assertEquals("from Nothing", query.getQueryString());

        HibernateCallback<String> callback = session -> "done";
        assertEquals("done", callback.doInHibernate(null));
    }

    private static void assertBuilderMethod(String name, Class<?>... parameterTypes) {
        for (Method m : LocalSessionFactoryBuilder.class.getDeclaredMethods()) {
            if (m.getName().equals(name) && java.util.Arrays.equals(m.getParameterTypes(), parameterTypes)
                    && m.getReturnType() == LocalSessionFactoryBuilder.class) {
                return;
            }
        }
        throw new AssertionError("no " + name + " returning " + LocalSessionFactoryBuilder.class.getName());
    }

    public static class Probe {
    }
}
