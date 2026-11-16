package org.springframework.orm.hibernate5;

import javax.sql.DataSource;
import org.hibernate.HibernateException;
import org.hibernate.boot.MetadataSources;
import org.hibernate.cache.spi.RegionFactory;
import org.hibernate.engine.jdbc.connections.spi.MultiTenantConnectionProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.type.filter.TypeFilter;

/**
 * Stands in for Spring 6's {@code org.springframework.orm.hibernate5.LocalSessionFactoryBuilder}, which
 * Spring 7 moved to {@code org.springframework.orm.jpa.hibernate}, so that plugin code written for
 * Spring 6 still works. The builder methods return this class, as in Spring 6, so that calls compiled
 * against Spring 6 still link. Spring 6's {@code void setCurrentTenantIdentifierResolver} cannot be
 * kept, because Spring 7's returns the builder.
 */
public class LocalSessionFactoryBuilder extends org.springframework.orm.jpa.hibernate.LocalSessionFactoryBuilder {

    public LocalSessionFactoryBuilder(DataSource dataSource) {
        super(dataSource);
    }

    public LocalSessionFactoryBuilder(DataSource dataSource, ClassLoader classLoader) {
        super(dataSource, classLoader);
    }

    public LocalSessionFactoryBuilder(DataSource dataSource, ResourceLoader resourceLoader) {
        super(dataSource, resourceLoader);
    }

    public LocalSessionFactoryBuilder(DataSource dataSource, ResourceLoader resourceLoader, MetadataSources metadataSources) {
        super(dataSource, resourceLoader, metadataSources);
    }

    @Override
    public LocalSessionFactoryBuilder setJtaTransactionManager(Object jtaTransactionManager) {
        super.setJtaTransactionManager(jtaTransactionManager);
        return this;
    }

    @Override
    public LocalSessionFactoryBuilder setBeanContainer(ConfigurableListableBeanFactory beanFactory) {
        super.setBeanContainer(beanFactory);
        return this;
    }

    @Override
    public LocalSessionFactoryBuilder setCacheRegionFactory(RegionFactory cacheRegionFactory) {
        super.setCacheRegionFactory(cacheRegionFactory);
        return this;
    }

    @Override
    public LocalSessionFactoryBuilder setMultiTenantConnectionProvider(MultiTenantConnectionProvider<?> multiTenantConnectionProvider) {
        super.setMultiTenantConnectionProvider(multiTenantConnectionProvider);
        return this;
    }

    @Override
    public LocalSessionFactoryBuilder setEntityTypeFilters(TypeFilter... entityTypeFilters) {
        super.setEntityTypeFilters(entityTypeFilters);
        return this;
    }

    @Override
    public LocalSessionFactoryBuilder addAnnotatedClasses(Class<?>... annotatedClasses) {
        super.addAnnotatedClasses(annotatedClasses);
        return this;
    }

    @Override
    public LocalSessionFactoryBuilder addPackages(String... annotatedPackages) {
        super.addPackages(annotatedPackages);
        return this;
    }

    @Override
    public LocalSessionFactoryBuilder scanPackages(String... packagesToScan) throws HibernateException {
        super.scanPackages(packagesToScan);
        return this;
    }
}
