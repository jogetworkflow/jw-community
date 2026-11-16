package org.springframework.orm.hibernate4;

import java.util.Properties;
import org.joget.commons.util.LogUtil;

/**
 * Adapter for Hibernate 4 LocalSessionFactoryBean to provide backward compatibility for plugins using Hibernate 4
 */
public class LocalSessionFactoryBean extends org.springframework.orm.jpa.hibernate.LocalSessionFactoryBean {

    private static final String JTA_PLATFORM = "hibernate.transaction.jta.platform";
    private static final String NO_JTA_PLATFORM = "org.hibernate.engine.transaction.jta.platform.internal.NoJtaPlatform";

    @Override
    public void setHibernateProperties(Properties hibernateProperties) {

        // set properties required for hibernate 6
        if (!hibernateProperties.containsKey("hibernate.enable_lazy_load_no_trans")) {
            hibernateProperties.setProperty("hibernate.enable_lazy_load_no_trans", "true");
        }
        if (!hibernateProperties.containsKey("hibernate.allow_update_outside_transaction")) {
            hibernateProperties.setProperty("hibernate.allow_update_outside_transaction", "true");
        }
        if (!hibernateProperties.containsKey("hibernate.transaction.coordinator_class")) {
            hibernateProperties.setProperty("hibernate.transaction.coordinator_class", "jdbc");
        }
        if (!hibernateProperties.containsKey(JTA_PLATFORM)) {
            hibernateProperties.setProperty(JTA_PLATFORM, NO_JTA_PLATFORM);
        }
        if (!hibernateProperties.containsKey("hibernate.connection.release_mode")) {
            hibernateProperties.setProperty("hibernate.connection.release_mode", "after_transaction");
        }
        replaceBitronixJtaPlatform(hibernateProperties, getClass());

        super.setHibernateProperties(hibernateProperties);
    }

    /**
     * Hibernate 7 removed its Bitronix JTA platform, so a Bitronix value from plugin XML written for
     * Hibernate 4 to 6 cannot be resolved. Replaces it with NoJtaPlatform, which the platform's own
     * session factories use with the jdbc transaction coordinator. Every other value, including the
     * other Hibernate 4 names that Hibernate 7 still resolves, is left as it is. Shared with
     * {@code org.springframework.orm.hibernate5.LocalSessionFactoryBean}.
     *
     * @param hibernateProperties the properties to check, changed in place
     * @param caller the shim class, for the log message
     * @return true if the value was replaced
     */
    public static boolean replaceBitronixJtaPlatform(Properties hibernateProperties, Class<?> caller) {
        Object value = hibernateProperties.get(JTA_PLATFORM);
        if (value instanceof String) {
            String platform = ((String) value).trim();
            if ("org.hibernate.service.jta.platform.internal.BitronixJtaPlatform".equals(platform)
                    || "org.hibernate.engine.transaction.jta.platform.internal.BitronixJtaPlatform".equals(platform)
                    || "Bitronix".equals(platform)) {
                hibernateProperties.setProperty(JTA_PLATFORM, NO_JTA_PLATFORM);
                LogUtil.debug(caller.getName(), JTA_PLATFORM + " " + platform + " replaced with " + NO_JTA_PLATFORM
                        + ": Hibernate 7 has no Bitronix JTA platform");
                return true;
            }
        }
        return false;
    }
}
