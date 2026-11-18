package org.joget.apps.app.service;

import org.joget.apps.app.model.AppDefinition;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.SetupManager;
import org.joget.directory.model.User;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

public class AppServiceImplTest {

    private AppServiceImpl appService;
    private AppDefinition appDef;
    private String processMigrationPath;
    private static final String TEST_PROFILE = "default";

    @Before
    public void setUp() throws Exception {
        // Set the current profile in the thread to avoid DynamicDataSourceManager.cache
        // NPE
        HostManager.setCurrentProfile(TEST_PROFILE);

        appService = new AppServiceImpl();

        appDef = new AppDefinition();
        appDef.setAppId("testApp");
        appDef.setVersion(1L);

        processMigrationPath = SetupManager.getBaseDirectory() + "app_migration" + File.separator;

        // Ensure directory exists
        File dir = new File(processMigrationPath);
        if (!dir.exists()) {
            dir.mkdirs();
        }

        // Clean up any existing lock file before test
        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        Files.deleteIfExists(lockPath);
    }

    @After
    public void tearDown() throws Exception {
        // Clean up lock file and processMigration map after test
        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        Files.deleteIfExists(lockPath);
        appService.processMigration.clear();
        // Tests 4 and 5 start a migration, which records a resume intent next to the lock
        appService.clearProcessMigrationIntent(appDef, "1");
        AppUtil.setCurrentAppDefinition(null);
    }

    /**
     * Test 1: Normal flow — lock is created, and released after migration finishes.
     * When tryReleaseProcessUpdate() is called with an empty processMigration map,
     * the lock file should be deleted.
     */
    @Test
    public void testNormalFlow_lockReleasedAfterMigration() throws Exception {

        // 1. Lock acquired
        boolean locked = appService.lockProcessUpdate(appDef);
        assertTrue("Should be able to acquire lock initially", locked);

        // 2. Migration starts (Map is populated)
        String migrationKey = TEST_PROFILE + "::" + appDef.getAppId() + "_" + appDef.getVersion() + "::1";
        appService.processMigration.put(migrationKey, "2");

        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        assertTrue("Lock file should exist after locking", Files.exists(lockPath));

        // 3. Migration finishes (Map is cleared)
        appService.processMigration.remove(migrationKey);

        // 4. tryRelease is called
        appService.tryReleaseProcessUpdate(appDef);

        // Assert: Lock is deleted
        boolean exists = Files.exists(lockPath);
        assertFalse("Lock file should be deleted after migration completes", exists);
    }

    /**
     * Test 2: No-migration flow — when updateRunningProcesses() is not called,
     * the controller still calls tryReleaseProcessUpdate() in its finally block.
     * Since the processMigration map is empty, the lock must be released.
     */
    @Test
    public void testNoMigrationFlow_lockStillReleasedByController() throws Exception {

        // 1. Lock acquired
        boolean locked = appService.lockProcessUpdate(appDef);
        assertTrue("Lock should be acquired at start of save", locked);

        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        assertTrue("Lock file must exist after acquiring lock", Files.exists(lockPath));

        // 2. Migration is skipped (Map remains empty)

        // 3. Controller's finally-block calls tryReleaseProcessUpdate()
        appService.tryReleaseProcessUpdate(appDef);

        // Assert: Lock is released
        boolean exists = Files.exists(lockPath);
        assertFalse("Lock file should be deleted when no migration is running", exists);
    }
    /**
     * Test 3: Concurrency protection — when updateRunningProcesses() is called and
     * adds to the processMigration map, an immediate tryReleaseProcessUpdate() should not
     * delete the lock file (because migration is still running in the background thread).
     */
    @Test
    public void testConcurrencyProtection_lockRemainsWhileMigrationRunning() throws Exception {

        // 1. Lock acquired
        appService.lockProcessUpdate(appDef);

        // 2. Migration starts (Map is populated)
        String migrationKey = TEST_PROFILE + "::" + appDef.getAppId() + "_" + appDef.getVersion() + "::1";
        appService.processMigration.put(migrationKey, "2");

        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");

        // 3. Concurrent save attempt calls tryRelease
        appService.tryReleaseProcessUpdate(appDef);

        // Assert: Lock remains (Migration still running)
        boolean exists = Files.exists(lockPath);
        assertTrue("Lock file must remain while processMigration map has an entry for this app", exists);
    }

    /**
     * Test 4: Race guard (#1825) — updateRunningProcesses() must register the migration in
     * processMigration BEFORE the background thread runs. The thread is held at its first
     * step, so if the registration moves back inside run(), the controller's
     * tryReleaseProcessUpdate() would delete the lock while migration is still pending.
     */
    @Test
    public void testUpdateRunningProcesses_registersMigrationBeforeThreadRuns() throws Exception {
        final CountDownLatch release = new CountDownLatch(1);
        WorkflowUserManager workflowUserManager = mock(WorkflowUserManager.class);
        // Hold the migration thread at its start, then end it without touching any DAO
        doAnswer(invocation -> {
            release.await(10, TimeUnit.SECONDS);
            throw new RuntimeException("migration thread stopped by test");
        }).when(workflowUserManager).setCurrentThreadUser(nullable(User.class));
        appService.workflowUserManager = workflowUserManager;
        AppUtil.setCurrentAppDefinition(appDef);

        String migrationKey = TEST_PROFILE + "::" + appDef.getAppId() + "_" + appDef.getVersion() + "::1";
        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");

        try {
            // 1. Save takes the lock and deploys, which starts the migration
            assertTrue(appService.lockProcessUpdate(appDef));
            appService.updateRunningProcesses("testApp", 1L, 2L);

            // Assert: migration is registered although the thread has not run yet
            assertTrue("Migration must be registered before the thread runs", appService.processMigration.containsKey(migrationKey));

            // 2. Controller's finally-block calls tryRelease while migration is pending
            appService.tryReleaseProcessUpdate(appDef);

            // Assert: Lock remains
            assertTrue("Lock must remain while the migration thread has not finished", Files.exists(lockPath));
        } finally {
            release.countDown();
        }

        // 3. Thread ends -> its finally-block removes the entry and releases the lock
        long deadline = System.currentTimeMillis() + 10000;
        while (Files.exists(lockPath) && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertFalse("Thread must remove its migration entry when it ends", appService.processMigration.containsKey(migrationKey));
        assertFalse("Lock must be released when the migration thread ends", Files.exists(lockPath));
    }

    /**
     * Test 5: Failed thread start (#1825) — if starting the migration thread fails with an
     * Error (e.g. OutOfMemoryError: unable to create new native thread) inside the committed
     * afterCompletion callback, the migration entry must be removed and the lock released.
     * A Process Builder save is transactional, so this is the path a real save takes, and
     * Spring swallows Throwables thrown from afterCompletion. Without this every later save is
     * blocked with "process migration is in progress", with nothing in the log.
     */
    @Test
    public void testUpdateRunningProcesses_threadStartError_lockStillReleased() throws Exception {
        final OutOfMemoryError startFailure = new OutOfMemoryError("unable to create new native thread (test)");
        appService = new AppServiceImpl() {
            @Override
            protected void startMigrationThread(Thread thread) {
                throw startFailure;
            }
        };
        appService.workflowUserManager = mock(WorkflowUserManager.class);
        AppUtil.setCurrentAppDefinition(appDef);

        String migrationKey = TEST_PROFILE + "::" + appDef.getAppId() + "_" + appDef.getVersion() + "::1";
        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");

        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            // 1. Save takes the lock and deploys; migration start is deferred to afterCompletion
            assertTrue(appService.lockProcessUpdate(appDef));
            appService.updateRunningProcesses("testApp", 1L, 2L);
            TransactionSynchronization synchronization = TransactionSynchronizationManager.getSynchronizations().get(0);

            // 2. Transaction commits; the migration thread fails to start
            try {
                synchronization.afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
                fail("The Error must not be swallowed");
            } catch (OutOfMemoryError e) {
                assertSame(startFailure, e);
            }
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
            TransactionSynchronizationManager.clearSynchronization();
        }

        // Assert: no migration entry is left behind
        assertFalse("Migration entry must be removed when the thread fails to start", appService.processMigration.containsKey(migrationKey));

        // On 8.2 the controller's own release ran inside the transaction, before commit, and was
        // skipped while the migration was recorded; nothing else releases after a failed start
        // Assert: Lock is released, so the next save is not blocked
        assertFalse("Lock must be released when the migration thread fails to start", Files.exists(lockPath));
        assertFalse("Process Builder must not report an update in progress", appService.hasProcessUpdate(appDef));
    }

    /**
     * Failure before the thread is created (#1825) — the migration intent (#2277) is recorded
     * inside afterCompletion just before the thread starts. A failure there must also remove the
     * migration entry and release the lock; otherwise Spring swallows it and the save lock is
     * stuck, the same way as a failed thread start.
     */
    @Test
    public void testUpdateRunningProcesses_intentRecordingFailure_lockStillReleased() throws Exception {
        final RuntimeException captureFailure = new RuntimeException("cannot capture migration user (test)");
        appService = new AppServiceImpl() {
            @Override
            protected String captureMigrationUsername() {
                throw captureFailure;
            }
        };
        appService.workflowUserManager = mock(WorkflowUserManager.class);
        AppUtil.setCurrentAppDefinition(appDef);

        String migrationKey = TEST_PROFILE + "::" + appDef.getAppId() + "_" + appDef.getVersion() + "::1";
        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");

        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            // 1. Save takes the lock and deploys; migration start is deferred to afterCompletion
            assertTrue(appService.lockProcessUpdate(appDef));
            appService.updateRunningProcesses("testApp", 1L, 2L);

            // 2. Transaction commits; recording the intent fails before the thread is created
            TransactionSynchronizationManager.getSynchronizations().get(0).afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
            TransactionSynchronizationManager.clearSynchronization();
        }

        // Assert: no migration entry is left behind and the lock is released
        assertFalse("Migration entry must be removed when the migration cannot start", appService.processMigration.containsKey(migrationKey));
        assertFalse("Lock must be released when the migration cannot start", Files.exists(lockPath));
    }
}
