package org.springframework.orm.hibernate5;

import org.hibernate.SessionFactory;
import org.joget.commons.util.LogUtil;

/**
 * Stands in for Spring 6's {@code org.springframework.orm.hibernate5.HibernateTransactionManager}, which
 * Spring 7 moved to {@code org.springframework.orm.jpa.hibernate}, so that plugin Spring XML and code
 * written for Spring 6 still work.
 */
public class HibernateTransactionManager extends org.springframework.orm.jpa.hibernate.HibernateTransactionManager {

    public HibernateTransactionManager() {
        super();
    }

    public HibernateTransactionManager(SessionFactory sessionFactory) {
        super(sessionFactory);
    }

    /**
     * Spring 7 removed this setting. It is accepted and ignored, so that plugin Spring XML setting
     * it still loads; the behaviour is that of Spring 6's default ({@code false}).
     *
     * @param allowResultAccessAfterCompletion ignored
     */
    public void setAllowResultAccessAfterCompletion(boolean allowResultAccessAfterCompletion) {
        LogUtil.debug(HibernateTransactionManager.class.getName(), "allowResultAccessAfterCompletion="
                + allowResultAccessAfterCompletion + " ignored: Spring 7 has no such setting");
    }
}
