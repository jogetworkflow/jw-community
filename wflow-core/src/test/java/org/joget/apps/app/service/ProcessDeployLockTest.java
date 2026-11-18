package org.joget.apps.app.service;

import org.joget.apps.app.dao.PackageDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.PackageDefinition;
import org.joget.commons.util.HostManager;
import org.joget.directory.model.User;
import org.joget.workflow.model.WorkflowProcess;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers who releases the process update lock around a deploy that moves an app to a new process
 * version, with the real lock manager on a temporary directory: the lock must not be released
 * under a deploy that is about to migrate, and must not outlive a deploy that fails.
 *
 * The migration thread is not run. A test ends a migration as the thread's finally does.
 */
public class ProcessDeployLockTest {

    private static final String PACKAGE = "testApp";

    private Path baseDirectory;
    private Path migrationDirectory;
    private ProcessUpdateLockManager lockManager;
    private DeployService service;
    private boolean failVersionChange = false;

    private static class DeployService extends AppServiceImpl {

        private AppDefinition app;
        private Runnable onRecord;
        private RuntimeException startFailure;
        private final List<String> started = new ArrayList<String>();
        private final List<User> startedAs = new ArrayList<User>();

        DeployService(ProcessUpdateLockManager lockManager) {
            super(lockManager);
        }

        /** the app as it is at this moment, and on the thread afterwards, as the real one does */
        @Override
        public AppDefinition loadAppDefinition(String appId, String version) {
            AppDefinition loaded = null;
            if (app != null) {
                loaded = new AppDefinition();
                loaded.setAppId(app.getAppId());
                loaded.setVersion(app.getVersion());
                loaded.setPackageDefinitionList(app.getPackageDefinitionList());
            }
            AppUtil.setCurrentAppDefinition(loaded);
            return loaded;
        }

        /** right after the deploy has looked at the lock */
        @Override
        protected void recordProcessMigrationIntent(AppDefinition appDef, String packageId, Long fromVersion, Long toVersion, String username) {
            super.recordProcessMigrationIntent(appDef, packageId, fromVersion, toVersion, username);
            if (onRecord != null) {
                Runnable r = onRecord;
                onRecord = null;
                r.run();
            }
        }

        @Override
        protected void startProcessMigrationThread(String profile, AppDefinition appDef, User currentUser, String packageId, Long fromVersion, Long toVersion, String migrationKey) {
            if (startFailure != null) {
                //as the real one fails before its own try, which releases on any later failure itself
                throw startFailure;
            }
            started.add(migrationKey + "->" + toVersion);
            startedAs.add(currentUser);
        }
    }

    @BeforeEach
    public void setUp() throws Exception {
        HostManager.setCurrentProfile("default");
        baseDirectory = Files.createTempDirectory("process-deploy-lock");
        migrationDirectory = baseDirectory.resolve("app_migration");
        lockManager = new ProcessUpdateLockManager(baseDirectory, () -> "node-a", (pid, startTime) -> true);
        service = new DeployService(lockManager);
        service.workflowAssignmentDao = mock(WorkflowAssignmentDao.class);
        service.workflowManager = mock(WorkflowManager.class);
        service.workflowUserManager = mock(WorkflowUserManager.class);
        service.packageDefinitionDao = mock(PackageDefinitionDao.class);
        when(service.workflowManager.getPackageIdFromDefinition(any(byte[].class))).thenReturn(PACKAGE);
        doAnswer(invocation -> {
            if (failVersionChange) {
                failVersionChange = false;
                throw new IllegalStateException("version change failed");
            }
            //the deploy goes on with the row this returns, and with that row's app
            PackageDefinition moved = packageDefinition(invocation.getArgument(1));
            moved.setAppDefinition(AppUtil.getCurrentAppDefinition());
            return moved;
        }).when(service.packageDefinitionDao).updatePackageDefinitionVersion(any(PackageDefinition.class), anyLong());
    }

    @AfterEach
    public void tearDown() throws Exception {
        HostManager.resetProfile();
        AppUtil.setCurrentAppDefinition(null);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
        if (Files.exists(baseDirectory)) {
            try (java.util.stream.Stream<Path> files = Files.walk(baseDirectory)) {
                files.sorted(Collections.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    private static AppDefinition app(Long packageVersion) {
        AppDefinition app = new AppDefinition();
        app.setAppId(PACKAGE);
        app.setVersion(1L);
        app.setPackageDefinitionList(new ArrayList<PackageDefinition>(Arrays.asList(packageDefinition(packageVersion))));
        return app;
    }

    private static PackageDefinition packageDefinition(Long version) {
        PackageDefinition packageDef = new PackageDefinition();
        packageDef.setId(PACKAGE);
        packageDef.setVersion(version);
        return packageDef;
    }

    /** the package version the app is really on, as read after a failed deploy */
    private void appIsOn(Long version) {
        when(service.packageDefinitionDao.getPackageMetadata(PACKAGE, 1L)).thenReturn((version != null) ? new Object[]{version, null} : null);
    }

    private void deploy(long fromVersion, long toVersion) throws Exception {
        deploy(fromVersion, toVersion, true);
    }

    private void deploy(long fromVersion, long toVersion, boolean isGitSync) throws Exception {
        service.app = app(fromVersion);
        when(service.workflowManager.getCurrentPackageVersion(PACKAGE)).thenReturn(String.valueOf(toVersion));
        service.deployWorkflowPackage(PACKAGE, "1", new byte[0], false, isGitSync);
    }

    private void deployFailing(long fromVersion, long toVersion, boolean isGitSync, String message) throws Exception {
        try {
            deploy(fromVersion, toVersion, isGitSync);
            fail("the deploy should have failed");
        } catch (IllegalStateException e) {
            assertEquals(message, e.getMessage());
        }
    }

    /** what the migration thread does in its finally */
    private void endMigration(long fromVersion) {
        service.processMigration.remove("default::testApp_1::" + fromVersion);
        service.tryReleaseProcessUpdate(app(0L));
    }

    private boolean lockHeld() {
        return Files.exists(migrationDirectory.resolve("testApp_1.lock"));
    }

    private boolean peerCanTakeTheLock() {
        return new ProcessUpdateLockManager(baseDirectory, () -> "node-b", (pid, startTime) -> true).lockProcessUpdate(app(0L));
    }

    private Path intent(long fromVersion) {
        return migrationDirectory.resolve("testApp_1_" + fromVersion + ".migration");
    }

    /**
     * A deploy that finds the lock held by this server goes on without it. The holder ending
     * before the deploy has registered its migration must not release the lock from under it.
     */
    @Test
    public void testHolderEndingWhileADeployIsPendingKeepsTheLockForItsMigration() throws Exception {
        deploy(1, 2);
        assertTrue(lockHeld());
        List<Boolean> heldInTheWindow = new ArrayList<Boolean>();
        service.onRecord = () -> {
            endMigration(1);
            heldInTheWindow.add(lockHeld());
        };

        deploy(2, 3);

        assertEquals(Arrays.asList(true), heldInTheWindow, "the first migration ended while the second deploy was pending");
        assertEquals(Arrays.asList("default::testApp_1::1->2", "default::testApp_1::2->3"), service.started);
        assertTrue(service.hasProcessUpdate(app(0L)));
        assertFalse(peerCanTakeTheLock());

        endMigration(2);

        assertFalse(lockHeld(), "released when the second migration ends");
    }

    /**
     * The release the holder could not make is made by the pending deploy when it fails instead.
     */
    @Test
    public void testHolderEndingWhileADeployIsPendingIsReleasedWhenTheDeployFails() throws Exception {
        deploy(1, 2);
        List<Boolean> heldInTheWindow = new ArrayList<Boolean>();
        service.onRecord = () -> {
            endMigration(1);
            heldInTheWindow.add(lockHeld());
        };
        appIsOn(2L);
        failVersionChange = true;

        deployFailing(2, 3, true, "version change failed");

        assertEquals(Arrays.asList(true), heldInTheWindow);
        assertEquals(Arrays.asList("default::testApp_1::1->2"), service.started);
        assertFalse(lockHeld(), "nothing is left to hold it");
        assertTrue(service.processMigration.isEmpty());
    }

    /**
     * A failing deploy that did not take the lock must not release it while the server's own
     * holder, which registered nothing (a Process Builder save holds it around its deploy), is
     * still working. That holder's own release then releases it.
     */
    @Test
    public void testFailingDeployLeavesTheLockToAHolderThatRegisteredNothing() throws Exception {
        assertTrue(service.lockProcessUpdate(app(0L)), "the Process Builder save takes the lock");
        appIsOn(1L);
        failVersionChange = true;

        deployFailing(1, 2, true, "version change failed");

        assertTrue(lockHeld(), "the save still holds it");
        assertFalse(peerCanTakeTheLock());

        service.tryReleaseProcessUpdate(app(0L));

        assertFalse(lockHeld());
    }

    /**
     * Two deploys pending at once, as a git sync inside a deploy's own app lookup does: the holder's
     * release waits for the last of them, and one failing does not make it early.
     */
    @Test
    public void testTwoPendingDeploysOfOneAppVersion() throws Exception {
        deploy(1, 2);
        List<Boolean> held = new ArrayList<Boolean>();
        service.onRecord = () -> {
            //the second deploy, nested inside the first one's window
            service.onRecord = () -> {
                endMigration(1);
                held.add(lockHeld());
            };
            appIsOn(2L);
            failVersionChange = true;
            try {
                deployFailing(2, 4, true, "version change failed");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            held.add(lockHeld());
            service.app = app(2L);
            when(service.workflowManager.getCurrentPackageVersion(PACKAGE)).thenReturn("3");
        };

        deploy(2, 3);

        assertEquals(Arrays.asList(true, true), held, "kept after the first migration ended, and after the nested deploy failed");
        assertEquals(Arrays.asList("default::testApp_1::1->2", "default::testApp_1::2->3"), service.started);
        assertTrue(lockHeld());
        assertFalse(peerCanTakeTheLock());

        endMigration(2);

        assertFalse(lockHeld());
    }

    /**
     * A lock let go by its holder before the deploy's migration registers is taken by that
     * migration, rather than the migration running unlocked. Here another node held it.
     */
    @Test
    public void testLockFreedBeforeTheMigrationRegistersIsTakenForIt() throws Exception {
        ProcessUpdateLockManager peer = new ProcessUpdateLockManager(baseDirectory, () -> "node-b", (pid, startTime) -> true);
        assertTrue(peer.lockProcessUpdate(app(0L)));
        service.onRecord = () -> peer.tryReleaseProcessUpdate(app(0L));

        deploy(1, 2);

        assertEquals(Arrays.asList("default::testApp_1::1->2"), service.started);
        assertTrue(lockHeld(), "taken for the migration");
        assertTrue(service.hasProcessUpdate(app(0L)));
        assertFalse(peerCanTakeTheLock());

        endMigration(1);

        assertFalse(lockHeld(), "and released when it ends");
    }

    /**
     * The release's file work runs outside the bookkeeping's monitor. A release that has passed its
     * checks before a deploy began can still delete the lock after the deploy found it held: the
     * deploy's record and version change then run unlocked, and its migration takes the lock again.
     */
    @Test
    public void testReleaseRacingADeployIsRetakenForItsMigration() throws Exception {
        java.util.concurrent.CountDownLatch inRelease = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch proceed = new java.util.concurrent.CountDownLatch(1);
        ProcessUpdateLockManager slowRelease = new ProcessUpdateLockManager(baseDirectory, () -> "node-a", (pid, startTime) -> true) {
            @Override
            public void tryReleaseProcessUpdate(AppDefinition appDef) {
                inRelease.countDown();
                try {
                    proceed.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                super.tryReleaseProcessUpdate(appDef);
            }
        };
        DeployService racing = new DeployService(slowRelease);
        racing.workflowAssignmentDao = service.workflowAssignmentDao;
        racing.workflowManager = service.workflowManager;
        racing.workflowUserManager = service.workflowUserManager;
        racing.packageDefinitionDao = service.packageDefinitionDao;
        service = racing;

        assertTrue(service.lockProcessUpdate(app(0L)), "a holder that registers nothing, such as a recovery link");
        Thread holder = new Thread(() -> {
            HostManager.setCurrentProfile("default");
            service.tryReleaseProcessUpdate(app(0L));
        });
        holder.start();
        assertTrue(inRelease.await(10, java.util.concurrent.TimeUnit.SECONDS));

        List<Boolean> heldInTheWindow = new ArrayList<Boolean>();
        service.onRecord = () -> {
            proceed.countDown();
            try {
                holder.join(10000);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
            heldInTheWindow.add(lockHeld());
        };
        deploy(1, 2);

        assertEquals(Arrays.asList(false), heldInTheWindow, "the residual window: the deploy's record and version change ran unlocked");
        assertTrue(lockHeld(), "taken again for the migration");
        assertFalse(peerCanTakeTheLock());

        endMigration(1);

        assertFalse(lockHeld());
    }

    /**
     * Likewise for the migration a failed deploy starts when its version change landed.
     */
    @Test
    public void testLockFreedBeforeAFailedDeploysMigrationStartsIsTakenForIt() throws Exception {
        ProcessUpdateLockManager peer = new ProcessUpdateLockManager(baseDirectory, () -> "node-b", (pid, startTime) -> true);
        assertTrue(peer.lockProcessUpdate(app(0L)));
        service.onRecord = () -> peer.tryReleaseProcessUpdate(app(0L));
        appIsOn(2L);
        try (MockedStatic<AppDevUtil> dev = mockStatic(AppDevUtil.class)) {
            dev.when(() -> AppDevUtil.getPackageXpdl(nullable(PackageDefinition.class))).thenThrow(new IllegalStateException("git copy failed"));

            deployFailing(1, 2, false, "git copy failed");
        }

        assertEquals(Arrays.asList("default::testApp_1::1->2"), service.started);
        assertTrue(lockHeld(), "taken for the migration");
        assertFalse(peerCanTakeTheLock());

        endMigration(1);

        assertFalse(lockHeld());
    }

    /**
     * The settle takes the lock for the migration when the deploy found it held by another node and
     * its holder has let go since. If that migration then cannot start, the lock is released: kept,
     * it would carry this server's token, which never expires for its owner, until a restart.
     */
    @Test
    public void testLockTakenForAFailedDeploysMigrationThatCannotStartIsReleased() throws Exception {
        ProcessUpdateLockManager peer = new ProcessUpdateLockManager(baseDirectory, () -> "node-b", (pid, startTime) -> true);
        assertTrue(peer.lockProcessUpdate(app(0L)));
        service.onRecord = () -> peer.tryReleaseProcessUpdate(app(0L));
        service.startFailure = new IllegalStateException("directory lookup failed");
        appIsOn(2L);
        try (MockedStatic<AppDevUtil> dev = mockStatic(AppDevUtil.class)) {
            dev.when(() -> AppDevUtil.getPackageXpdl(nullable(PackageDefinition.class))).thenThrow(new IllegalStateException("git copy failed"));

            deployFailing(1, 2, false, "git copy failed");
        }

        assertTrue(service.started.isEmpty());
        assertTrue(service.processMigration.isEmpty());
        assertTrue(Files.exists(intent(1)), "the record stays for the next start");
        assertFalse(lockHeld(), "the lock the settle took is released");
        assertTrue(peerCanTakeTheLock());
    }

    /**
     * The user lookup can fail once the version change has landed. The deploy still fails, but its
     * instances follow the app, with no user, and the lock is held until that migration ends.
     */
    @Test
    public void testFailedUserLookupAfterTheVersionChangeStillMigrates() throws Exception {
        when(service.workflowUserManager.getCurrentUser()).thenThrow(new IllegalStateException("directory lookup failed"));
        appIsOn(2L);

        deployFailing(1, 2, true, "directory lookup failed");

        assertEquals(Arrays.asList("default::testApp_1::1->2"), service.started);
        assertNull(service.startedAs.get(0));
        assertTrue(service.processMigration.containsKey("default::testApp_1::1"));
        assertTrue(lockHeld());

        endMigration(1);

        assertFalse(lockHeld());
    }

    /**
     * When no migration starts after a failed user lookup, the lock the deploy took does not leak.
     */
    @Test
    public void testFailedUserLookupDoesNotLeakTheLock() throws Exception {
        when(service.workflowUserManager.getCurrentUser()).thenThrow(new IllegalStateException("directory lookup failed"));
        appIsOn(1L);

        deployFailing(1, 2, true, "directory lookup failed");

        assertTrue(service.started.isEmpty());
        assertFalse(Files.exists(intent(1)), "nothing to migrate, so the record goes");
        assertFalse(lockHeld());
        assertTrue(service.lockProcessUpdate(app(0L)));
    }

    /**
     * The git copy fails after the version change landed: the instances follow the app now, not at
     * the next start, and the lock is held until that migration ends.
     */
    @Test
    public void testFailedGitCopyAfterTheVersionChangeStillMigrates() throws Exception {
        appIsOn(2L);
        try (MockedStatic<AppDevUtil> dev = mockStatic(AppDevUtil.class)) {
            dev.when(() -> AppDevUtil.getPackageXpdl(nullable(PackageDefinition.class))).thenThrow(new IllegalStateException("git copy failed"));

            deployFailing(1, 2, false, "git copy failed");
        }

        assertEquals(Arrays.asList("default::testApp_1::1->2"), service.started);
        assertTrue(lockHeld());

        endMigration(1);

        assertFalse(lockHeld());
    }

    /**
     * A version change that failed without landing leaves nothing to migrate: the record goes, and
     * the lock is released.
     */
    @Test
    public void testFailedVersionChangeThatDidNotLandClearsTheRecord() throws Exception {
        appIsOn(1L);
        failVersionChange = true;

        deployFailing(1, 2, true, "version change failed");

        assertTrue(service.started.isEmpty());
        assertFalse(Files.exists(intent(1)));
        assertFalse(lockHeld());
    }

    /**
     * The settle goes by the package row in the database. The app's definition, cached or held by
     * the thread, can still list the row the failed version change built in memory, on a version
     * the database never got: going by it, the migration would start, and its end would remove the
     * record that startup needs to relink the app.
     */
    @Test
    public void testFailedVersionChangeIsSettledByTheDatabaseRowNotTheCachedApp() throws Exception {
        when(service.packageDefinitionDao.loadAppPackageDefinition(PACKAGE, 1L)).thenReturn(packageDefinition(2L));
        appIsOn(null);
        failVersionChange = true;

        deployFailing(1, 2, true, "version change failed");

        assertTrue(service.started.isEmpty());
        assertTrue(Files.exists(intent(1)), "the record stays for startup recovery");
        assertFalse(lockHeld());
    }

    /**
     * With no package row to go by, the record stays for startup recovery to settle, and the lock is
     * released.
     */
    @Test
    public void testFailedVersionChangeThatLeftNoRowKeepsTheRecord() throws Exception {
        appIsOn(null);
        failVersionChange = true;

        deployFailing(1, 2, true, "version change failed");

        assertTrue(service.started.isEmpty());
        assertTrue(Files.exists(intent(1)));
        assertFalse(lockHeld());
    }

    /**
     * Inside a transaction the failed deploy is settled once the transaction is over, since that is
     * when the version it is on is final. The lock is held until then, even when another holder of
     * the server lets go meanwhile (the Process Builder save's own release after its deploy failed).
     */
    @Test
    public void testFailedDeployInATransactionIsSettledAfterIt() throws Exception {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        appIsOn(2L);
        try (MockedStatic<AppDevUtil> dev = mockStatic(AppDevUtil.class)) {
            dev.when(() -> AppDevUtil.getPackageXpdl(nullable(PackageDefinition.class))).thenThrow(new IllegalStateException("git copy failed"));

            deployFailing(1, 2, false, "git copy failed");
        }

        assertTrue(service.started.isEmpty(), "nothing starts before the transaction is over");
        assertTrue(lockHeld());
        service.tryReleaseProcessUpdate(app(0L));
        assertTrue(lockHeld(), "held for the settle");

        complete(TransactionSynchronization.STATUS_ROLLED_BACK);

        assertEquals(Arrays.asList("default::testApp_1::1->2"), service.started);
        assertTrue(lockHeld());

        endMigration(1);

        assertFalse(lockHeld());
    }

    private static void complete(int status) {
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCompletion(status);
        }
    }

    private void writeIntentFile(String name, String appVersion, String packageId, String fromVersion, String toVersion) throws Exception {
        Files.createDirectories(migrationDirectory);
        Files.write(migrationDirectory.resolve(name), ("{\"appId\":\"" + packageId + "\",\"appVersion\":\"" + appVersion + "\",\"packageId\":\"" + packageId + "\","
                + "\"fromVersion\":\"" + fromVersion + "\",\"toVersion\":\"" + toVersion + "\",\"startedAt\":1,\"node\":\"node-a\"}").getBytes(StandardCharsets.UTF_8));
    }

    private void stubCleanup(Collection<Long> packageVersions, String... deployedVersions) {
        Collection<WorkflowProcess> deployed = new ArrayList<WorkflowProcess>();
        for (String version : deployedVersions) {
            WorkflowProcess process = new WorkflowProcess();
            process.setVersion(version);
            deployed.add(process);
        }
        when(service.workflowManager.getProcessList(PACKAGE)).thenReturn(deployed);
        when(service.packageDefinitionDao.getPackageVersions(PACKAGE)).thenReturn(packageVersions);
        when(service.workflowAssignmentDao.getUsedVersion(PACKAGE)).thenReturn(Collections.<String>emptySet());
    }

    /**
     * App version 1's save has deployed version 6 and not moved its package row yet, while app
     * version 2's cleanup runs with its row on 7: version 6 is the target of a recorded migration
     * and stays.
     */
    @Test
    public void testCleanupKeepsAVersionAnotherAppVersionsSaveIsMovingTo() throws Exception {
        writeIntentFile("testApp_1_5.migration", "1", PACKAGE, "5", "6");
        stubCleanup(Arrays.asList(5L, 7L), "4", "5", "6", "7");

        service.removeUnusedXpdl("default", PACKAGE);

        verify(service.workflowManager, times(1)).processDeleteAndUnloadVersion(PACKAGE, "4");
        verify(service.workflowManager, never()).processDeleteAndUnloadVersion(PACKAGE, "6");
    }

    /**
     * Only targets are kept: the version a resumed migration moved off still goes while its record
     * is on disk, as do targets of records that were set aside or are of another package.
     */
    @Test
    public void testCleanupStillRemovesTheVersionAMigrationMovedOff() throws Exception {
        writeIntentFile("testApp_1_3.migration", "1", PACKAGE, "3", "4");
        writeIntentFile("testApp_1_1.migration.failed", "1", PACKAGE, "1", "2");
        writeIntentFile("otherApp_1_0.migration", "1", "otherApp", "0", "1");
        stubCleanup(Arrays.asList(4L), "1", "2", "3", "4");

        service.removeUnusedXpdl("default", PACKAGE);

        verify(service.workflowManager, times(1)).processDeleteAndUnloadVersion(PACKAGE, "1");
        verify(service.workflowManager, times(1)).processDeleteAndUnloadVersion(PACKAGE, "2");
        verify(service.workflowManager, times(1)).processDeleteAndUnloadVersion(PACKAGE, "3");
        verify(service.workflowManager, never()).processDeleteAndUnloadVersion(PACKAGE, "4");
    }
}
