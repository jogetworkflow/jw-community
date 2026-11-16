package org.springframework.orm.hibernate5;

import org.hibernate.engine.spi.SessionFactoryImplementor;

/**
 * Stands in for Spring 6's {@code org.springframework.orm.hibernate5.SpringSessionContext}, which
 * Spring 7 moved to {@code org.springframework.orm.jpa.hibernate}, so that plugin settings such as
 * {@code hibernate.current_session_context_class} naming it still work.
 */
public class SpringSessionContext extends org.springframework.orm.jpa.hibernate.SpringSessionContext {

    public SpringSessionContext(SessionFactoryImplementor sessionFactory) {
        super(sessionFactory);
    }
}
