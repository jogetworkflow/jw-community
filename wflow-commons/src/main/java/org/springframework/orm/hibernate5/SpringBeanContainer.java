package org.springframework.orm.hibernate5;

import org.hibernate.resource.beans.container.spi.BeanContainer;
import org.hibernate.resource.beans.container.spi.ContainedBean;
import org.hibernate.resource.beans.spi.BeanInstanceProducer;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;

/**
 * Stands in for Spring 6's {@code org.springframework.orm.hibernate5.SpringBeanContainer}, which
 * Spring 7 moved to {@code org.springframework.orm.jpa.hibernate}, so that plugin code written for
 * Spring 6 still works. Both classes are final, so this one delegates to Spring 7's.
 */
public final class SpringBeanContainer implements BeanContainer {

    private final org.springframework.orm.jpa.hibernate.SpringBeanContainer delegate;

    public SpringBeanContainer(ConfigurableListableBeanFactory beanFactory) {
        this.delegate = new org.springframework.orm.jpa.hibernate.SpringBeanContainer(beanFactory);
    }

    @Override
    public <B> ContainedBean<B> getBean(Class<B> beanType, LifecycleOptions lifecycleOptions, BeanInstanceProducer fallbackProducer) {
        return delegate.getBean(beanType, lifecycleOptions, fallbackProducer);
    }

    @Override
    public <B> ContainedBean<B> getBean(String name, Class<B> beanType, LifecycleOptions lifecycleOptions, BeanInstanceProducer fallbackProducer) {
        return delegate.getBean(name, beanType, lifecycleOptions, fallbackProducer);
    }

    @Override
    public void stop() {
        delegate.stop();
    }
}
