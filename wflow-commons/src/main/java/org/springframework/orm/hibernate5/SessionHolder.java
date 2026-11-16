package org.springframework.orm.hibernate5;

import org.hibernate.Session;

/**
 * Stands in for Spring 6's {@code org.springframework.orm.hibernate5.SessionHolder}, which Spring 7
 * moved to {@code org.springframework.orm.jpa.hibernate}, so that plugin code written for Spring 6
 * still links. Spring 7's transaction manager binds its own {@code SessionHolder}, not this one, and
 * Spring 6's {@code getTransaction}, {@code setTransaction}, {@code getPreviousFlushMode} and
 * {@code setPreviousFlushMode} are not provided.
 */
public class SessionHolder extends org.springframework.orm.jpa.hibernate.SessionHolder {

    public SessionHolder(Session session) {
        super(session);
    }
}
