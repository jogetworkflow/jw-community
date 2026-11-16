package org.joget.apps.app.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.joget.apps.form.dao.FormDataDao;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.interceptor.NameMatchTransactionAttributeSource;
import org.springframework.transaction.interceptor.RuleBasedTransactionAttribute;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.SmartTransactionObject;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The form data table dummy loads of the app import go through the transactional formDataDao
 * proxy. A failing load inside the import transaction marks it rollback-only, even though the
 * import catches the failure, and the import then fails at commit after its rows and git writes
 * were made. AppServiceImpl.initFormDataTable therefore runs each load with
 * PROPAGATION_NOT_SUPPORTED. This test wires a formDataDao proxy with the txAdvice attributes
 * (load* = REQUIRED) to a minimal transaction manager that records begin, suspend, resume,
 * commit, rollback and the rollback-only mark, and runs the load inside an outer transaction as
 * the import does.
 */
public class AppServiceImplFormTableTransactionTest {

    /** Records the transaction events; one transaction at a time, suspended ones are handed back by Spring. */
    static class RecordingTransactionManager extends AbstractPlatformTransactionManager {

        static class Transaction implements SmartTransactionObject {
            boolean rollbackOnly;

            @Override
            public boolean isRollbackOnly() {
                return rollbackOnly;
            }

            @Override
            public void flush() {
            }
        }

        Transaction current;
        final List<String> events = new ArrayList<>();

        @Override
        protected Object doGetTransaction() {
            return current != null ? current : new Transaction();
        }

        @Override
        protected boolean isExistingTransaction(Object transaction) {
            return transaction == current;
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            current = (Transaction) transaction;
            events.add("begin");
        }

        @Override
        protected Object doSuspend(Object transaction) {
            events.add("suspend");
            Transaction suspended = current;
            current = null;
            return suspended;
        }

        @Override
        protected void doResume(Object transaction, Object suspendedResources) {
            events.add("resume");
            current = (Transaction) suspendedResources;
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            events.add("commit");
            current = null;
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            events.add("rollback");
            current = null;
        }

        @Override
        protected void doSetRollbackOnly(DefaultTransactionStatus status) {
            events.add("setRollbackOnly");
            ((Transaction) status.getTransaction()).rollbackOnly = true;
        }
    }

    private AppServiceImpl appService;
    private RecordingTransactionManager transactionManager;
    private FormDataDao formDataDao;

    @BeforeEach
    public void setUp() {
        transactionManager = new RecordingTransactionManager();
        formDataDao = mock(FormDataDao.class);
        when(formDataDao.loadWithoutTransaction(anyString(), anyString(), anyString())).thenThrow(new RuntimeException("table error"));
        // the form DAO proxy of appsApplicationContext.xml: txAdvice, load* = REQUIRED
        NameMatchTransactionAttributeSource attributes = new NameMatchTransactionAttributeSource();
        attributes.addTransactionalMethod("load*", new RuleBasedTransactionAttribute());
        ProxyFactory proxyFactory = new ProxyFactory(formDataDao);
        proxyFactory.addInterface(FormDataDao.class);
        proxyFactory.addAdvice(new TransactionInterceptor(transactionManager, attributes));

        appService = new AppServiceImpl();
        appService.formDataDao = (FormDataDao) proxyFactory.getProxy();
        appService.transactionManager = transactionManager;
    }

    @Test
    public void testFailedLoadDoesNotMarkTheImportTransactionRollbackOnly() {
        new TransactionTemplate(transactionManager).execute(status -> {
            try {
                appService.initFormDataTable("custom1");
                fail("the load failure must reach the caller");
            } catch (RuntimeException e) {
                assertEquals("table error", e.getMessage());
            }
            assertFalse(status.isRollbackOnly());
            return null;
        });

        // the import transaction is suspended, the load fails in a transaction of its own
        assertEquals(Arrays.asList("begin", "suspend", "begin", "rollback", "resume", "commit"), transactionManager.events);
        verify(formDataDao).loadWithoutTransaction("custom1", "custom1", "xyz123");
    }

    @Test
    public void testWithoutATransactionManagerTheLoadRunsInTheCallersTransaction() {
        // the fallback of the unit tests, and the behaviour before the wrapper: the failed load
        // marks the caller's transaction rollback-only although the caller catches the failure
        appService.transactionManager = null;

        try {
            new TransactionTemplate(transactionManager).execute(status -> {
                try {
                    appService.initFormDataTable("custom1");
                } catch (RuntimeException e) {
                    // caught, as the import does
                }
                assertTrue(status.isRollbackOnly());
                return null;
            });
            fail("UnexpectedRollbackException expected");
        } catch (UnexpectedRollbackException expected) {
            // the commit of the outer transaction fails
        }

        assertEquals(Arrays.asList("begin", "setRollbackOnly", "rollback"), transactionManager.events);
        verify(formDataDao).loadWithoutTransaction("custom1", "custom1", "xyz123");
    }
}
