package org.springframework.orm.hibernate4;

import java.util.Properties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Hibernate 7 removed its Bitronix JTA platform, so the {@code LocalSessionFactoryBean} shims that
 * plugin Spring XML uses replace a Bitronix value with NoJtaPlatform, and leave every other value,
 * including the other Hibernate 4 names that Hibernate 7 still resolves, as it is.
 */
class LocalSessionFactoryBeanJtaPlatformTest {

    private static final String JTA_PLATFORM = "hibernate.transaction.jta.platform";
    private static final String NO_JTA_PLATFORM = "org.hibernate.engine.transaction.jta.platform.internal.NoJtaPlatform";
    private static final String[] BITRONIX_NAMES = {
        "org.hibernate.service.jta.platform.internal.BitronixJtaPlatform",
        "org.hibernate.engine.transaction.jta.platform.internal.BitronixJtaPlatform",
        "Bitronix"
    };

    @Test
    void hibernate4ShimReplacesEachBitronixName() {
        for (String name : BITRONIX_NAMES) {
            LocalSessionFactoryBean bean = new LocalSessionFactoryBean();
            bean.setHibernateProperties(properties(JTA_PLATFORM, name));
            assertEquals(NO_JTA_PLATFORM, bean.getHibernateProperties().getProperty(JTA_PLATFORM), name);
        }
    }

    @Test
    void hibernate5ShimReplacesEachBitronixName() {
        for (String name : BITRONIX_NAMES) {
            org.springframework.orm.hibernate5.LocalSessionFactoryBean bean = new org.springframework.orm.hibernate5.LocalSessionFactoryBean();
            bean.setHibernateProperties(properties(JTA_PLATFORM, " " + name + " "));
            assertEquals(NO_JTA_PLATFORM, bean.getHibernateProperties().getProperty(JTA_PLATFORM), name);
        }
    }

    @Test
    void otherPlatformNamesAreKept() {
        String[] kept = {
            // a Hibernate 4 name that Hibernate 7 still resolves
            "org.hibernate.service.jta.platform.internal.JBossStandAloneJtaPlatform",
            // a current name
            "org.hibernate.engine.transaction.jta.platform.internal.JBossStandAloneJtaPlatform",
            NO_JTA_PLATFORM
        };
        for (String name : kept) {
            LocalSessionFactoryBean hibernate4 = new LocalSessionFactoryBean();
            hibernate4.setHibernateProperties(properties(JTA_PLATFORM, name));
            assertEquals(name, hibernate4.getHibernateProperties().getProperty(JTA_PLATFORM));

            org.springframework.orm.hibernate5.LocalSessionFactoryBean hibernate5 = new org.springframework.orm.hibernate5.LocalSessionFactoryBean();
            hibernate5.setHibernateProperties(properties(JTA_PLATFORM, name));
            assertEquals(name, hibernate5.getHibernateProperties().getProperty(JTA_PLATFORM));
        }
    }

    @Test
    void hibernate4ShimDefaultsAnAbsentPlatform() {
        LocalSessionFactoryBean bean = new LocalSessionFactoryBean();
        bean.setHibernateProperties(new Properties());

        Properties result = bean.getHibernateProperties();
        assertEquals(NO_JTA_PLATFORM, result.getProperty(JTA_PLATFORM));
        assertEquals("jdbc", result.getProperty("hibernate.transaction.coordinator_class"));
    }

    @Test
    void hibernate5ShimAddsNoDefaults() {
        org.springframework.orm.hibernate5.LocalSessionFactoryBean bean = new org.springframework.orm.hibernate5.LocalSessionFactoryBean();
        bean.setHibernateProperties(properties("hibernate.show_sql", "false"));

        Properties result = bean.getHibernateProperties();
        assertEquals(1, result.size(), result.toString());
        assertNull(result.getProperty(JTA_PLATFORM));

        bean = new org.springframework.orm.hibernate5.LocalSessionFactoryBean();
        bean.setHibernateProperties(properties(JTA_PLATFORM, BITRONIX_NAMES[0]));
        assertEquals(1, bean.getHibernateProperties().size(), "only the platform is replaced, nothing is added");
    }

    private static Properties properties(String key, String value) {
        Properties properties = new Properties();
        properties.setProperty(key, value);
        return properties;
    }
}
