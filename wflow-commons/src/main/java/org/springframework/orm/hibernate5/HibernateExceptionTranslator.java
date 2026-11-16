package org.springframework.orm.hibernate5;

/**
 * Stands in for Spring 6's {@code org.springframework.orm.hibernate5.HibernateExceptionTranslator},
 * which Spring 7 moved to {@code org.springframework.orm.jpa.hibernate}, so that plugin Spring XML and
 * code written for Spring 6 still work.
 */
public class HibernateExceptionTranslator extends org.springframework.orm.jpa.hibernate.HibernateExceptionTranslator {

    public HibernateExceptionTranslator() {
        super();
    }
}
