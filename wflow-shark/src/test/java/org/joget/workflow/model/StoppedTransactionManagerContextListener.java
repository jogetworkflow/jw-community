package org.joget.workflow.model;

import bitronix.tm.TransactionManagerServices;
import org.springframework.test.annotation.DirtiesContext.HierarchyMode;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.support.AbstractTestExecutionListener;

/**
 * Reloads the cached Spring test context when the Bitronix transaction manager behind it has been shut
 * down.
 *
 * <p>The transaction manager is a JVM-wide singleton, and a test class that starts one stops it when it
 * finishes so that the next context can configure its own. {@code TestWorkflowManager} stops it without
 * closing its Spring context. Spring caches a context by its configuration, so the next class with the
 * same configuration would be handed that cached context, whose transaction manager no longer starts
 * transactions ("JTA failure on begin"). This replaces such a context before the class uses it.
 *
 * <p>It only ever replaces a context that is already unusable; it never stops a running transaction
 * manager.
 */
public class StoppedTransactionManagerContextListener extends AbstractTestExecutionListener {

    /** Before dependency injection, which is what loads the context. */
    @Override
    public int getOrder() {
        return 1000;
    }

    @Override
    public void beforeTestClass(TestContext testContext) {
        if (!TransactionManagerServices.isTransactionManagerRunning()) {
            testContext.markApplicationContextDirty(HierarchyMode.EXHAUSTIVE);
        }
    }
}
