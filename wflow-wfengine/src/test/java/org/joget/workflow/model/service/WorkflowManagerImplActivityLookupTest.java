package org.joget.workflow.model.service;

import java.util.Collection;
import org.joget.workflow.model.WorkflowActivity;
import org.junit.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.interceptor.MatchAlwaysTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * The migration reads activity definitions through a method that runs under transaction advice,
 * inside the transaction shared with the rest of the instance's migration. A RuntimeException
 * crossing that advice marks the shared transaction rollback-only, and the migration's commit then
 * fails even though the failure was handled.
 */
public class WorkflowManagerImplActivityLookupTest {

    private static final IllegalStateException FAILURE = new IllegalStateException("definition unreadable");

    /** a definition lookup that fails the way a Shark or database error does */
    private static class FailingLookup extends WorkflowManagerImpl {

        @Override
        protected void loadProcessActivityDefinitionList(String processDefId, Collection<WorkflowActivity> activityList) {
            throw FAILURE;
        }
    }

    /**
     * Commits as Bitronix does: a transaction marked rollback-only fails its commit. The default
     * Spring behaviour would only notice this for a transaction it had marked itself.
     */
    private static class RollbackOnlyRefusingTransactionManager extends AbstractPlatformTransactionManager {

        private static class Tx {
            private boolean rollbackOnly;
        }

        private Tx current;
        private boolean markedRollbackOnly;

        @Override
        protected Object doGetTransaction() {
            return (current != null) ? current : new Tx();
        }

        @Override
        protected boolean isExistingTransaction(Object transaction) {
            return transaction == current;
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            current = (Tx) transaction;
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            Tx tx = (Tx) status.getTransaction();
            current = null;
            if (tx.rollbackOnly) {
                throw new UnexpectedRollbackException("marked rollback-only");
            }
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            current = null;
        }

        @Override
        protected void doSetRollbackOnly(DefaultTransactionStatus status) {
            ((Tx) status.getTransaction()).rollbackOnly = true;
            markedRollbackOnly = true;
        }
    }

    @Test
    public void testLookupFailureIsThrownAsACheckedException() {
        try {
            new FailingLookup().internalGetProcessActivityDefinitionList("app#1#proc");
            fail("the lookup failed");
        } catch (RuntimeException e) {
            fail("a RuntimeException marks the caller's shared transaction rollback-only: " + e);
        } catch (Exception e) {
            assertSame(FAILURE, e.getCause());
        }
    }

    /**
     * The whole shape: a caller handling the failure inside a shared transaction can still commit,
     * through the same advice the application context applies.
     */
    @Test
    public void testHandledLookupFailureLeavesTheSharedTransactionCommittable() {
        RollbackOnlyRefusingTransactionManager transactionManager = new RollbackOnlyRefusingTransactionManager();

        ProxyFactory proxy = new ProxyFactory(new FailingLookup());
        proxy.setProxyTargetClass(false);
        proxy.addInterface(WorkflowManager.class);
        proxy.addAdvice(new TransactionInterceptor(transactionManager, new MatchAlwaysTransactionAttributeSource()));
        WorkflowManager advised = (WorkflowManager) proxy.getProxy();

        Object handled = new TransactionTemplate(transactionManager).execute(status -> {
            try {
                return advised.internalGetProcessActivityDefinitionList("app#1#proc");
            } catch (Exception e) {
                return e;
            }
        });

        assertNotNull(handled);
        assertTrue(handled instanceof Exception);
        assertFalse("the advice must leave the shared transaction alone", transactionManager.markedRollbackOnly);
    }
}
