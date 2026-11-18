package org.joget.apps.app.service;

import org.joget.apps.app.model.AppDefinition;
import org.joget.commons.util.HostManager;
import org.joget.directory.model.User;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.Ordered;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/**
 * Covers AppServiceImpl's own responsibilities around the process update lock: guarding
 * tryReleaseProcessUpdate() behind the processMigration map, and the processMigration key
 * lookup used to protect versions during cleanup. The underlying file-based lock protocol itself
 * (claim/release/heartbeat/staleness/ticket arbitration) is exercised in isolation by
 * ProcessUpdateLockManagerTest in wflow-core.
 */
public class AppServiceImplTest {

    private AppServiceImpl appService;
    private AppDefinition appDef;
    private Path baseDirectory;
    private String processMigrationPath;
    private static final String TEST_PROFILE = "default";

    @TempDir
    public Path temporaryFolder;

    @BeforeEach
    public void setUp() throws Exception {
        // Set the current profile in the thread to avoid DynamicDataSourceManager.cache
        // NPE
        HostManager.setCurrentProfile(TEST_PROFILE);

        baseDirectory = Files.createDirectories(temporaryFolder.resolve("wflow"));
        appService = new AppServiceImpl(new ProcessUpdateLockManager(baseDirectory));

        appDef = new AppDefinition();
        appDef.setAppId("testApp");
        appDef.setVersion(1L);

        processMigrationPath = baseDirectory.resolve("app_migration").toString() + File.separator;

        // Ensure directory exists
        File dir = new File(processMigrationPath);
        if (!dir.exists()) {
            dir.mkdirs();
        }

        // Clean up any existing lock file before test
        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        Files.deleteIfExists(lockPath);
    }

    @AfterEach
    public void tearDown() throws Exception {
        // Clean up lock file and processMigration map after test
        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        Files.deleteIfExists(lockPath);
        appService.processMigration.clear();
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
        assertTrue(locked, "Should be able to acquire lock initially");

        // 2. Migration starts (Map is populated)
        String migrationKey = TEST_PROFILE + "::" + appDef.getAppId() + "_" + appDef.getVersion() + "::1";
        appService.processMigration.put(migrationKey, "2");

        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        assertTrue(Files.exists(lockPath), "Lock file should exist after locking");

        // 3. Migration finishes (Map is cleared)
        appService.processMigration.remove(migrationKey);

        // 4. tryRelease is called
        appService.tryReleaseProcessUpdate(appDef);

        // Assert: Lock is deleted
        boolean exists = Files.exists(lockPath);
        assertFalse(exists, "Lock file should be deleted after migration completes");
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
        assertTrue(locked, "Lock should be acquired at start of save");

        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        assertTrue(Files.exists(lockPath), "Lock file must exist after acquiring lock");

        // 2. Migration is skipped (Map remains empty)

        // 3. Controller's finally-block calls tryReleaseProcessUpdate()
        appService.tryReleaseProcessUpdate(appDef);

        // Assert: Lock is released
        boolean exists = Files.exists(lockPath);
        assertFalse(exists, "Lock file should be deleted when no migration is running");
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
        assertTrue(exists, "Lock file must remain while processMigration map has an entry for this app");
    }

    /**
     * Verifies cleanup can recognize both sides of an active migration.
     *
     * The production cleanup path receives only a package id and Shark package version, but
     * processMigration stores the source version in the key and the target version in the
     * value. Both versions must be protected from removeUnusedXpdl while migration is active.
     */
    @Test
    public void testProcessMigrationVersionLookup_matchesSourceAndTargetVersions() {
        String migrationKey = TEST_PROFILE + "::" + appDef.getAppId() + "_" + appDef.getVersion() + "::1";
        appService.processMigration.put(migrationKey, "2");

        assertTrue(appService.isPackageVersionInProcessMigration(TEST_PROFILE, appDef.getAppId(), "1"), "Source package version should be recognized as active migration");
        assertTrue(appService.isPackageVersionInProcessMigration(TEST_PROFILE, appDef.getAppId(), "2"), "Target package version should be recognized as active migration");
        assertFalse(appService.isPackageVersionInProcessMigration(TEST_PROFILE, appDef.getAppId(), "3"), "Unrelated package version should not be recognized as active migration");
    }

    /**
     * Migration must not start from afterCommit because higher-priority package-cache eviction
     * callbacks execute during afterCompletion. Keeping the migration marker until the committed
     * completion callback runs prevents both the controller and a fast migration from releasing
     * the Process Builder save lock before that cache fence is complete.
     */
    @Test
    public void testUpdateRunningProcesses_startsOnlyFromCommittedAfterCompletion() {
        RecordingAppServiceImpl service = new RecordingAppServiceImpl(new ProcessUpdateLockManager(baseDirectory));
        service.workflowUserManager = mock(org.joget.workflow.model.service.WorkflowUserManager.class);
        AppUtil.setCurrentAppDefinition(appDef);

        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            service.updateRunningProcesses("testApp", 1L, 2L);

            List<TransactionSynchronization> synchronizations = TransactionSynchronizationManager.getSynchronizations();
            assertEquals(1, synchronizations.size());
            TransactionSynchronization synchronization = synchronizations.get(0);
            assertEquals(Ordered.LOWEST_PRECEDENCE, synchronization.getOrder(),
                    "Migration startup must run after higher-priority cache eviction callbacks");

            synchronization.afterCommit();
            assertEquals(0, service.migrationStarts, "afterCommit is too early to start migration");

            synchronization.afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
            assertEquals(1, service.migrationStarts, "Committed afterCompletion should start migration");
        } finally {
            service.processMigration.clear();
            TransactionSynchronizationManager.setActualTransactionActive(false);
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    /**
     * Race guard (#1825) — updateRunningProcesses() must register the migration in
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
            assertTrue(appService.processMigration.containsKey(migrationKey), "Migration must be registered before the thread runs");

            // 2. Controller's release while migration is pending
            appService.tryReleaseProcessUpdate(appDef);

            // Assert: Lock remains
            assertTrue(Files.exists(lockPath), "Lock must remain while the migration thread has not finished");
        } finally {
            release.countDown();
        }

        // 3. Thread ends -> its finally-block removes the entry and releases the lock
        long deadline = System.currentTimeMillis() + 10000;
        while (Files.exists(lockPath) && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertFalse(appService.processMigration.containsKey(migrationKey), "Thread must remove its migration entry when it ends");
        assertFalse(Files.exists(lockPath), "Lock must be released when the migration thread ends");
    }

    /**
     * Failed thread start (#1825) — if starting the migration thread fails with an Error (e.g.
     * OutOfMemoryError: unable to create new native thread) inside the committed
     * afterCompletion callback, the migration entry must be removed and the lock released.
     * Spring swallows Throwables thrown from afterCompletion, so without this every later save
     * is blocked and /process/builder/json returns 503, with nothing in the log.
     */
    @Test
    public void testUpdateRunningProcesses_threadStartError_lockStillReleased() throws Exception {
        final OutOfMemoryError startFailure = new OutOfMemoryError("unable to create new native thread (test)");
        AppServiceImpl service = new AppServiceImpl(new ProcessUpdateLockManager(baseDirectory)) {
            @Override
            protected void startMigrationThread(Thread thread) {
                throw startFailure;
            }
        };
        service.workflowUserManager = mock(WorkflowUserManager.class);
        AppUtil.setCurrentAppDefinition(appDef);

        String migrationKey = TEST_PROFILE + "::" + appDef.getAppId() + "_" + appDef.getVersion() + "::1";
        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");

        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            // 1. Save takes the lock and deploys; migration start is deferred to afterCompletion
            assertTrue(service.lockProcessUpdate(appDef));
            service.updateRunningProcesses("testApp", 1L, 2L);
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
        assertFalse(service.processMigration.containsKey(migrationKey), "Migration entry must be removed when the thread fails to start");

        // 3. Controller's release
        service.tryReleaseProcessUpdate(appDef);

        // Assert: Lock is released, so the next save is not blocked
        assertFalse(Files.exists(lockPath), "Lock must be released when the migration thread fails to start");
        assertFalse(service.hasProcessUpdate(appDef), "Process Builder must not report an update in progress");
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
        AppServiceImpl service = new AppServiceImpl(new ProcessUpdateLockManager(baseDirectory)) {
            @Override
            protected String captureMigrationUsername() {
                throw captureFailure;
            }
        };
        service.workflowUserManager = mock(WorkflowUserManager.class);
        AppUtil.setCurrentAppDefinition(appDef);

        String migrationKey = TEST_PROFILE + "::" + appDef.getAppId() + "_" + appDef.getVersion() + "::1";
        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");

        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            // 1. Save takes the lock and deploys; migration start is deferred to afterCompletion
            assertTrue(service.lockProcessUpdate(appDef));
            service.updateRunningProcesses("testApp", 1L, 2L);

            // 2. Transaction commits; recording the intent fails before the thread is created
            TransactionSynchronizationManager.getSynchronizations().get(0).afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
            TransactionSynchronizationManager.clearSynchronization();
        }

        // Assert: no migration entry is left behind and the lock is released
        assertFalse(service.processMigration.containsKey(migrationKey), "Migration entry must be removed when the migration cannot start");
        service.tryReleaseProcessUpdate(appDef);
        assertFalse(Files.exists(lockPath), "Lock must be released when the migration cannot start");
    }

    private static class RecordingAppServiceImpl extends AppServiceImpl {
        private int migrationStarts;

        private RecordingAppServiceImpl(ProcessUpdateLockManager processUpdateLockManager) {
            super(processUpdateLockManager);
        }

        @Override
        protected void startProcessMigrationThread(String profile, AppDefinition appDef, User currentUser,
                String packageId, Long fromVersion, Long toVersion, String migrationKey) {
            migrationStarts++;
        }
    }
}
