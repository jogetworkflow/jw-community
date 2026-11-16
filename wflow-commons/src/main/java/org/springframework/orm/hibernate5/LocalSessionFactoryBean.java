package org.springframework.orm.hibernate5;

import java.util.Properties;

/**
 * Class to replicate the same package path as Spring Framework <= 6.2.x as it was renamed in 7.0.
 */
public class LocalSessionFactoryBean extends org.springframework.orm.jpa.hibernate.LocalSessionFactoryBean {

    /**
     * Unlike the hibernate4 shim, adds no defaults: it only replaces a Bitronix JTA platform, which
     * Hibernate 7 no longer has (see
     * {@link org.springframework.orm.hibernate4.LocalSessionFactoryBean#replaceBitronixJtaPlatform}).
     */
    @Override
    public void setHibernateProperties(Properties hibernateProperties) {
        org.springframework.orm.hibernate4.LocalSessionFactoryBean.replaceBitronixJtaPlatform(hibernateProperties, getClass());
        super.setHibernateProperties(hibernateProperties);
    }
}
