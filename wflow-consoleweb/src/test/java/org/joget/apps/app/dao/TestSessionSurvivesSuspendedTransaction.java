package org.joget.apps.app.dao;

import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.joget.apps.app.service.AppUtil;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * A transaction that is suspended for an inner one (PROPAGATION_REQUIRES_NEW: AppDefCache's
 * loadForSharing, the tool activity heartbeat marker, transactionTemplateRequiresNew) must be able
 * to go on using its session afterwards, and what it loaded must stay readable inside the inner
 * one. Spring disconnects the session on suspend and does not reconnect it;
 * ResumableSpringSessionContext does.
 */
@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testAppsApplicationContext.xml"})
public class TestSessionSurvivesSuspendedTransaction {

    private static final String COUNT_APPS = "select count(*) from AppDefinition";

    @Test
    public void outerSessionQueriesAfterAnInnerTransaction() {
        PlatformTransactionManager transactionManager = (PlatformTransactionManager) AppUtil.getApplicationContext().getBean("transactionManager");
        SessionFactory sessionFactory = (SessionFactory) AppUtil.getApplicationContext().getBean("appSessionFactory");
        TransactionTemplate outer = new TransactionTemplate(transactionManager);
        TransactionTemplate inner = new TransactionTemplate(transactionManager);
        inner.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        outer.executeWithoutResult(status -> {
            Session session = sessionFactory.getCurrentSession();
            Long before = session.createQuery(COUNT_APPS, Long.class).getSingleResult();

            // twice: the session must come back from every suspension, not only the first
            for (int i = 0; i < 2; i++) {
                Long[] throughOuter = new Long[1];
                Long inside = inner.execute(s -> {
                    Session innerSession = sessionFactory.getCurrentSession();
                    // what the outer transaction loaded is read inside the inner one too (a lazy
                    // list or proxy of an object the caller holds): its session must still work
                    throughOuter[0] = session.createQuery(COUNT_APPS, Long.class).getSingleResult();
                    return innerSession == session ? null : innerSession.createQuery(COUNT_APPS, Long.class).getSingleResult();
                });
                assertEquals(before, inside, "the inner transaction has a session of its own that works");
                assertEquals(before, throughOuter[0], "the outer session reaches the database while its transaction is suspended");

                assertSame(session, sessionFactory.getCurrentSession(), "the outer transaction keeps its session");
                assertEquals(before, session.createQuery(COUNT_APPS, Long.class).getSingleResult(),
                        "the outer session must still reach the database after an inner transaction");
            }
        });
    }
}
