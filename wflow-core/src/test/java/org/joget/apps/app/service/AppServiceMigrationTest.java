package org.joget.apps.app.service;

import org.joget.apps.app.dao.PackageDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.directory.model.User;
import org.joget.commons.util.HostManager;
import org.joget.workflow.model.WorkflowProcess;
import org.joget.workflow.model.dao.ProcessMigrationResult;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.joget.apps.app.model.PackageDefinition;
import org.joget.commons.util.LogUtil;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers how a migration batch acts on each instance's outcome, and when it reports itself
 * finished.
 *
 * Only an abortable outcome may abort. A transient failure, such as the Hibernate session being
 * closed by a server shutdown, must leave the instance on its current version and the migration
 * unfinished, so that it is retried rather than destroying a healthy instance.
 */
public class AppServiceMigrationTest {

    private static final String TEST_PROFILE = "default";
    private static final String TO_VERSION = "2";

    private AppServiceImpl appService;
    private Path baseDirectory;

    /**
     * Lets a test drive the shutdown check without touching ServerUtil's one-way static flag,
     * which would leak into every other test sharing this JVM fork.
     */
    private static class TestAppServiceImpl extends AppServiceImpl {

        private boolean shuttingDown = false;
        private int maxConsecutiveErrors = 10;
        private long heartbeatIntervalMs = Long.MAX_VALUE;
        private int heartbeats = 0;
        private boolean lockGranted = true;
        private int locks = 0;
        private int locksWhenRecorded = -1;
        private int releases = 0;
        private final List<String> started = new ArrayList<String>();
        private final List<String> recorded = new ArrayList<String>();
        private final List<String> cleared = new ArrayList<String>();
        private Long currentPackageVersion;
        private RuntimeException packageVersionFailure;
        private RuntimeException startFailure;
        private AppDefinition loadedApp;

        TestAppServiceImpl(ProcessUpdateLockManager lockManager) {
            super(lockManager);
        }

        @Override
        public AppDefinition loadAppDefinition(String appId, String version) {
            return loadedApp;
        }

        @Override
        protected void recordProcessMigrationIntent(AppDefinition appDef, String packageId, Long fromVersion, Long toVersion, String username) {
            recorded.add(fromVersion + "->" + toVersion);
            locksWhenRecorded = locks;
        }

        @Override
        protected void clearProcessMigrationIntent(AppDefinition appDef, String fromVersion) {
            cleared.add(fromVersion);
        }

        @Override
        protected Long loadCurrentPackageVersion(AppDefinition appDef) {
            if (packageVersionFailure != null) {
                throw packageVersionFailure;
            }
            return currentPackageVersion;
        }

        @Override
        protected boolean isServerShuttingDown() {
            return shuttingDown;
        }

        @Override
        protected int getMaxConsecutiveMigrationErrors() {
            return maxConsecutiveErrors;
        }

        @Override
        protected long getMigrationHeartbeatIntervalMs() {
            return heartbeatIntervalMs;
        }

        @Override
        protected void touchProcessUpdateLock(AppDefinition appDef) {
            heartbeats++;
        }

        @Override
        public boolean lockProcessUpdate(AppDefinition appDef) {
            locks++;
            return lockGranted;
        }

        @Override
        public void tryReleaseProcessUpdate(AppDefinition appDef) {
            releases++;
        }

        @Override
        protected void startProcessMigrationThread(String profile, AppDefinition appDef, User currentUser, String packageId, Long fromVersion, Long toVersion, String migrationKey) {
            if (startFailure != null) {
                //as the real one fails before its own try, which releases on any later failure itself
                throw startFailure;
            }
            started.add(packageId + ":" + fromVersion + "->" + toVersion);
        }
    }

    private TestAppServiceImpl fixture() {
        return (TestAppServiceImpl) appService;
    }

    @BeforeEach
    public void setUp() throws Exception {
        // avoids a DynamicDataSourceManager.cache NPE outside a Spring context
        HostManager.setCurrentProfile(TEST_PROFILE);

        //the default lock manager works in wflow.home, which in a developer's build is that developer's
        //own data: its migration records would change what removeUnusedXpdl keeps
        baseDirectory = Files.createTempDirectory("app-service-migration");
        appService = new TestAppServiceImpl(new ProcessUpdateLockManager(baseDirectory));
        appService.workflowAssignmentDao = mock(WorkflowAssignmentDao.class);
        appService.workflowManager = mock(WorkflowManager.class);
        appService.workflowUserManager = mock(WorkflowUserManager.class);
        // the target version is deployed unless a test says otherwise; the real
        // isPackageVersionDeployed runs, and only the DAO underneath it is stubbed
        when(appService.workflowAssignmentDao.isProcessVersionDeployed(anyString(), anyString())).thenReturn(true);

        AppDefinition appDef = new AppDefinition();
        appDef.setAppId("testApp");
        appDef.setVersion(1L);
        AppUtil.setCurrentAppDefinition(appDef);
    }

    @AfterEach
    public void tearDown() throws Exception {
        // the profile is a ThreadLocal; leaving it set leaks into other tests in this fork
        HostManager.resetProfile();
        AppUtil.setCurrentAppDefinition(null);
        appService.processMigration.clear();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
        if (baseDirectory != null && Files.exists(baseDirectory)) {
            try (java.util.stream.Stream<Path> files = Files.walk(baseDirectory)) {
                files.sorted(Collections.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    private void stubResult(String processId, ProcessMigrationResult result) {
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(eq(processId), anyString()))
                .thenReturn(result);
    }

    private void migrate(String... processIds) {
        appService.migrateProcessInstance(Arrays.asList(processIds), TEST_PROFILE, "testApp", "1", TO_VERSION);
    }

    /**
     * An error must never abort the instance.
     */
    @Test
    public void testErrorResultDoesNotAbortProcessInstance() throws Exception {
        stubResult("proc-error", ProcessMigrationResult.ERROR);

        migrate("proc-error");

        verify(appService.workflowManager, never()).processAbort(anyString());
    }

    /**
     * An instance that closed on its own while the migration was running is left alone. It is
     * not abortable, and the completion path has already handled its cleanup.
     */
    @Test
    public void testNotRunningResultDoesNotAbortProcessInstance() throws Exception {
        stubResult("proc-closed", ProcessMigrationResult.NOT_RUNNING);

        migrate("proc-closed");

        verify(appService.workflowManager, never()).processAbort(anyString());
    }

    /**
     * A genuinely unmigratable instance is still aborted, as before.
     */
    @Test
    public void testMissingActivityResultAbortsProcessInstance() throws Exception {
        stubResult("proc-missing", ProcessMigrationResult.MISSING_ACTIVITY);
        when(appService.workflowManager.processAbort("proc-missing")).thenReturn(true);

        migrate("proc-missing");

        verify(appService.workflowManager, times(1)).processAbort("proc-missing");
    }

    /**
     * A process deleted from the new package version is permanently unmigratable, so it is
     * aborted just as a missing activity is. Locks in the decision not to treat this as
     * transient, which would strand the instance on its old version forever.
     */
    @Test
    public void testMissingProcessDefinitionResultAbortsProcessInstance() throws Exception {
        stubResult("proc-nodef", ProcessMigrationResult.MISSING_PROCESS_DEFINITION);
        when(appService.workflowManager.processAbort("proc-nodef")).thenReturn(true);

        migrate("proc-nodef");

        verify(appService.workflowManager, times(1)).processAbort("proc-nodef");
    }

    /**
     * A successfully migrated instance is left alone.
     */
    @Test
    public void testMigratedResultDoesNotAbortProcessInstance() throws Exception {
        stubResult("proc-ok", ProcessMigrationResult.MIGRATED);

        migrate("proc-ok");

        verify(appService.workflowManager, never()).processAbort(anyString());
    }

    /**
     * In a mixed batch only the unmigratable instances are aborted, and an error partway
     * through does not stop the remaining instances from being attempted.
     */
    @Test
    public void testMixedBatchAbortsOnlyUnmigratableInstances() throws Exception {
        stubResult("proc-ok", ProcessMigrationResult.MIGRATED);
        stubResult("proc-error", ProcessMigrationResult.ERROR);
        stubResult("proc-closed", ProcessMigrationResult.NOT_RUNNING);
        stubResult("proc-missing", ProcessMigrationResult.MISSING_ACTIVITY);
        when(appService.workflowManager.processAbort("proc-missing")).thenReturn(true);

        migrate("proc-ok", "proc-error", "proc-closed", "proc-missing");

        verify(appService.workflowManager, times(1)).processAbort("proc-missing");
        verify(appService.workflowManager, never()).processAbort("proc-ok");
        verify(appService.workflowManager, never()).processAbort("proc-error");
        verify(appService.workflowManager, never()).processAbort("proc-closed");

        // every instance was attempted despite the error in the middle, and the one that errored
        // once more at the end of the batch
        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-ok", TO_VERSION);
        verify(appService.workflowAssignmentDao, times(2)).migrateProcessInstanceWithResult("proc-error", TO_VERSION);
        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-closed", TO_VERSION);
        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-missing", TO_VERSION);
    }

    /**
     * An instance whose abort fails is not retried and does not derail the batch. The failure
     * is counted as skipped rather than reported as an abort.
     */
    @Test
    public void testFailedAbortIsAttemptedOnceAndDoesNotStopTheBatch() throws Exception {
        stubResult("proc-missing", ProcessMigrationResult.MISSING_ACTIVITY);
        when(appService.workflowManager.processAbort("proc-missing")).thenReturn(false);
        stubResult("proc-ok", ProcessMigrationResult.MIGRATED);

        migrate("proc-missing", "proc-ok");

        verify(appService.workflowManager, times(1)).processAbort("proc-missing");
        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-ok", TO_VERSION);
    }

    /**
     * Once the datasource goes, every remaining instance fails the same way. The batch must
     * stop instead of grinding through the rest producing noise; what is left stays on its
     * current version for a later migration to retry.
     */
    @Test
    public void testConsecutiveErrorsStopTheBatch() throws Exception {
        // driven through the seam so the test does not depend on the configured default
        fixture().maxConsecutiveErrors = 10;

        List<String> ids = new ArrayList<String>();
        for (int i = 0; i < 15; i++) {
            String id = "proc-" + i;
            ids.add(id);
            stubResult(id, ProcessMigrationResult.ERROR);
        }

        appService.migrateProcessInstance(ids, TEST_PROFILE, "testApp", "1", TO_VERSION);

        // nothing was aborted, and the tail was never attempted
        verify(appService.workflowManager, never()).processAbort(anyString());
        verify(appService.workflowAssignmentDao, never()).migrateProcessInstanceWithResult("proc-14", TO_VERSION);
        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-0", TO_VERSION);
    }

    /**
     * A run of errors that is broken by a success does not trip the breaker.
     */
    @Test
    public void testErrorRunResetsOnSuccess() throws Exception {
        fixture().maxConsecutiveErrors = 10;

        List<String> ids = new ArrayList<String>();
        for (int i = 0; i < 15; i++) {
            String id = "proc-" + i;
            ids.add(id);
            // a success every 5th instance keeps the consecutive count below the threshold
            stubResult(id, (i % 5 == 0) ? ProcessMigrationResult.MIGRATED : ProcessMigrationResult.ERROR);
        }

        appService.migrateProcessInstance(ids, TEST_PROFILE, "testApp", "1", TO_VERSION);

        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-14", TO_VERSION);
        verify(appService.workflowManager, never()).processAbort(anyString());
    }

    /**
     * A shutdown stops the batch at the next instance boundary rather than letting every
     * remaining instance fail against a closing datasource.
     */
    @Test
    public void testShutdownStopsTheBatch() throws Exception {
        fixture().shuttingDown = true;
        stubResult("proc-ok", ProcessMigrationResult.MIGRATED);

        boolean completed = appService.migrateProcessInstance(Arrays.asList("proc-ok"), TEST_PROFILE, "testApp", "1", TO_VERSION);

        assertFalse(completed);
        verify(appService.workflowAssignmentDao, never()).migrateProcessInstanceWithResult(anyString(), anyString());
        verify(appService.workflowManager, never()).processAbort(anyString());
        // not even the deployment check: once shutdown has begun the datasource is closing, and the
        // review pass after a stopped batch would otherwise query it and log a false "not deployed"
        verify(appService.workflowAssignmentDao, never()).isProcessVersionDeployed(anyString(), anyString());
    }

    /**
     * A null id must never reach the DAO or be aborted. The re-review pass can queue one when
     * the package version changes before any instance has migrated.
     */
    @Test
    public void testNullProcessIdIsSkipped() throws Exception {
        stubResult("proc-ok", ProcessMigrationResult.MIGRATED);

        appService.migrateProcessInstance(Arrays.asList(null, "", "proc-ok"), TEST_PROFILE, "testApp", "1", TO_VERSION);

        verify(appService.workflowManager, never()).processAbort(anyString());
        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-ok", TO_VERSION);
        verify(appService.workflowAssignmentDao, never()).migrateProcessInstanceWithResult(eq((String) null), anyString());
    }

    /**
     * The guard that keeps a migration whose target version was never deployed from aborting every
     * instance it looks at. Reachable when a package save rolls back after the migration has been
     * recorded, and when such a migration is later resumed -- in both cases every instance would
     * otherwise report MISSING_PROCESS_DEFINITION and be aborted.
     */
    @Test
    public void testUndeployedTargetVersionMigratesNothingAndAbortsNothing() throws Exception {
        when(appService.workflowAssignmentDao.isProcessVersionDeployed("testApp", TO_VERSION)).thenReturn(false);
        stubResult("proc-a", ProcessMigrationResult.MISSING_PROCESS_DEFINITION);
        stubResult("proc-b", ProcessMigrationResult.MISSING_PROCESS_DEFINITION);

        migrate("proc-a", "proc-b");

        verify(appService.workflowManager, never()).processAbort(anyString());
        verify(appService.workflowAssignmentDao, never()).migrateProcessInstanceWithResult(anyString(), anyString());
    }

    /**
     * An undeployed target must report the batch as unfinished, so the recorded migration is kept
     * and retried rather than treated as done.
     */
    @Test
    public void testUndeployedTargetVersionReportsNotCompleted() throws Exception {
        when(appService.workflowAssignmentDao.isProcessVersionDeployed("testApp", TO_VERSION)).thenReturn(false);

        assertFalse(appService.migrateProcessInstance(Arrays.asList("proc-a"), TEST_PROFILE, "testApp", "1", TO_VERSION));
    }

    /**
     * A deployment check that fails is "could not verify", which must behave like "not deployed":
     * migrate nothing, abort nothing, and report the batch unfinished so it is retried.
     */
    @Test
    public void testFailedDeploymentCheckMigratesNothingAndAbortsNothing() throws Exception {
        when(appService.workflowAssignmentDao.isProcessVersionDeployed("testApp", TO_VERSION)).thenThrow(new IllegalStateException("Session is closed"));
        stubResult("proc-a", ProcessMigrationResult.MISSING_PROCESS_DEFINITION);

        boolean completed = appService.migrateProcessInstance(Arrays.asList("proc-a"), TEST_PROFILE, "testApp", "1", TO_VERSION);

        assertFalse(completed);
        verify(appService.workflowManager, never()).processAbort(anyString());
        verify(appService.workflowAssignmentDao, never()).migrateProcessInstanceWithResult(anyString(), anyString());
    }

    /**
     * The check asks about the exact package and version being migrated to.
     */
    @Test
    public void testDeploymentCheckAsksAboutTheTargetVersion() throws Exception {
        stubResult("proc-ok", ProcessMigrationResult.MIGRATED);

        migrate("proc-ok");

        verify(appService.workflowAssignmentDao, times(1)).isProcessVersionDeployed("testApp", TO_VERSION);
    }

    /**
     * No version is never deployed, and needs no query to say so.
     */
    @Test
    public void testMissingVersionIsNotDeployed() throws Exception {
        assertFalse(appService.isPackageVersionDeployed("testApp", null));
        assertFalse(appService.isPackageVersionDeployed("testApp", ""));
        verify(appService.workflowAssignmentDao, never()).isProcessVersionDeployed(anyString(), anyString());
    }

    /**
     * A failing check propagates out of isPackageVersionDeployed, so callers can tell it from a
     * version that is genuinely absent.
     */
    @Test
    public void testFailedDeploymentCheckPropagates() throws Exception {
        when(appService.workflowAssignmentDao.isProcessVersionDeployed("testApp", TO_VERSION)).thenThrow(new IllegalStateException("Session is closed"));

        assertThrows(IllegalStateException.class, () -> appService.isPackageVersionDeployed("testApp", TO_VERSION));
    }

    /**
     * An instance that closed while the migration ran is left entirely to whatever closed it:
     * nothing is aborted, and its completion bookkeeping is not repeated. Repeating it would fire
     * processCompleted a second time, as it would for an instance aborted through processAbort,
     * which has already run it.
     */
    @Test
    public void testClosedInstanceGetsNoAbortAndNoCompletionBookkeeping() throws Exception {
        stubResult("proc-closed", ProcessMigrationResult.NOT_RUNNING);

        boolean completed = appService.migrateProcessInstance(Arrays.asList("proc-closed"), TEST_PROFILE, "testApp", "1", TO_VERSION);

        assertTrue(completed);
        verify(appService.workflowManager, never()).processAbort(anyString());
        verify(appService.workflowManager, never()).internalRemoveProcessOnComplete(anyString());
    }

    /**
     * Removing unused package versions leaves alone the versions a migration of the app is moving
     * between, the source in its key and the target in its value; others still go.
     */
    @Test
    public void testUnusedVersionRemovalSparesVersionsInMigration() throws Exception {
        Collection<WorkflowProcess> deployed = new ArrayList<WorkflowProcess>();
        for (String version : Arrays.asList("2", "3", "4", "5")) {
            WorkflowProcess process = new WorkflowProcess();
            process.setVersion(version);
            deployed.add(process);
        }
        when(appService.workflowManager.getProcessList("testApp")).thenReturn(deployed);
        appService.packageDefinitionDao = mock(PackageDefinitionDao.class);
        when(appService.packageDefinitionDao.getPackageVersions("testApp")).thenReturn(Arrays.asList(5L));
        when(appService.workflowAssignmentDao.getUsedVersion("testApp")).thenReturn(Collections.<String>emptySet());
        appService.processMigration.put(TEST_PROFILE + "::testApp_1::3", "4");

        appService.removeUnusedXpdl(TEST_PROFILE, "testApp");

        verify(appService.workflowManager, times(1)).processDeleteAndUnloadVersion("testApp", "2");
        verify(appService.workflowManager, never()).processDeleteAndUnloadVersion("testApp", "3");
        verify(appService.workflowManager, never()).processDeleteAndUnloadVersion("testApp", "4");
        verify(appService.workflowManager, never()).processDeleteAndUnloadVersion("testApp", "5");
    }

    /**
     * A version newer than every app package belongs to a deploy that has not moved its app
     * package yet, so it stays, while an unused version behind the app package still goes.
     */
    @Test
    public void testUnusedVersionRemovalSparesAVersionAheadOfThePackage() throws Exception {
        stubUnusedVersionRemoval(Arrays.asList(3L), "2", "3", "4", "5");

        appService.removeUnusedXpdl(TEST_PROFILE, "testApp");

        verify(appService.workflowManager, times(1)).processDeleteAndUnloadVersion("testApp", "2");
        verify(appService.workflowManager, never()).processDeleteAndUnloadVersion("testApp", "3");
        verify(appService.workflowManager, never()).processDeleteAndUnloadVersion("testApp", "4");
        verify(appService.workflowManager, never()).processDeleteAndUnloadVersion("testApp", "5");
    }

    /**
     * The app package row is deleted and inserted again when it moves to a new version, and a
     * cleanup landing between the two sees no row at all: nothing can be told to be unused then.
     */
    @Test
    public void testUnusedVersionRemovalRemovesNothingWithoutAPackageRow() throws Exception {
        stubUnusedVersionRemoval(Collections.<Long>emptyList(), "2", "3", "4");

        appService.removeUnusedXpdl(TEST_PROFILE, "testApp");

        verify(appService.workflowManager, never()).processDeleteAndUnloadVersion(anyString(), anyString());
    }

    /**
     * Only the app package furthest ahead decides: another app version on a newer version makes
     * this one removable, as it does a version an unfinished deploy left behind once the app
     * package has moved past it.
     */
    @Test
    public void testUnusedVersionRemovalGoesByTheNewestPackage() throws Exception {
        stubUnusedVersionRemoval(Arrays.asList(2L, 5L), "2", "3", "4", "5", "6");

        appService.removeUnusedXpdl(TEST_PROFILE, "testApp");

        verify(appService.workflowManager, times(1)).processDeleteAndUnloadVersion("testApp", "3");
        verify(appService.workflowManager, times(1)).processDeleteAndUnloadVersion("testApp", "4");
        verify(appService.workflowManager, never()).processDeleteAndUnloadVersion("testApp", "6");
    }

    /**
     * A version that is not a number cannot be compared with the app packages, so it stays.
     */
    @Test
    public void testUnusedVersionRemovalSparesAVersionThatIsNotANumber() throws Exception {
        stubUnusedVersionRemoval(Arrays.asList(5L), "2", "draft");

        appService.removeUnusedXpdl(TEST_PROFILE, "testApp");

        verify(appService.workflowManager, times(1)).processDeleteAndUnloadVersion("testApp", "2");
        verify(appService.workflowManager, never()).processDeleteAndUnloadVersion("testApp", "draft");
    }

    private void stubUnusedVersionRemoval(Collection<Long> packageVersions, String... deployedVersions) {
        Collection<WorkflowProcess> deployed = new ArrayList<WorkflowProcess>();
        for (String version : deployedVersions) {
            WorkflowProcess process = new WorkflowProcess();
            process.setVersion(version);
            deployed.add(process);
        }
        when(appService.workflowManager.getProcessList("testApp")).thenReturn(deployed);
        appService.packageDefinitionDao = mock(PackageDefinitionDao.class);
        when(appService.packageDefinitionDao.getPackageVersions("testApp")).thenReturn(packageVersions);
        when(appService.workflowAssignmentDao.getUsedVersion("testApp")).thenReturn(Collections.<String>emptySet());
    }

    /**
     * The lock is touched before the first instance, so even a batch too small or too slow to
     * reach a heartbeat keeps its lock from being reclaimed by another node.
     */
    @Test
    public void testLockIsTouchedBeforeTheBatch() throws Exception {
        stubResult("proc-a", ProcessMigrationResult.MIGRATED);
        stubResult("proc-b", ProcessMigrationResult.MIGRATED);
        stubResult("proc-c", ProcessMigrationResult.MIGRATED);

        migrate("proc-a", "proc-b", "proc-c");

        assertEquals(1, fixture().heartbeats, "one touch before the loop, none within the interval");
    }

    /**
     * The lock is touched again whenever the heartbeat interval has elapsed, however many instances
     * that took.
     */
    @Test
    public void testLockIsTouchedOnElapsedTime() throws Exception {
        fixture().heartbeatIntervalMs = 0;
        stubResult("proc-a", ProcessMigrationResult.MIGRATED);
        stubResult("proc-b", ProcessMigrationResult.MIGRATED);
        stubResult("proc-c", ProcessMigrationResult.MIGRATED);

        migrate("proc-a", "proc-b", "proc-c");

        assertEquals(4, fixture().heartbeats, "one before the loop plus one per instance");
    }

    /**
     * The heartbeat is derived from the lock expiry, so the two cannot drift apart.
     */
    @Test
    public void testHeartbeatIntervalIsDerivedFromLockExpiry() throws Exception {
        assertEquals(Math.max(1000L, ProcessUpdateLockManager.getProcessUpdateLockExpiryMs() / 4),
                new AppServiceImpl().getMigrationHeartbeatIntervalMs());
    }

    /**
     * A real user is carried onto the resumed migration.
     */
    @Test
    public void testMigrationUsernameKeepsARealUser() throws Exception {
        when(appService.workflowUserManager.captureUsernameForPluginThreadPropagation()).thenReturn("admin");

        assertEquals("admin", appService.captureMigrationUsername());
    }

    /**
     * The system and anonymous sentinels are not usernames: replayed through setCurrentThreadUser
     * on resume they would resolve as directory users that do not exist.
     */
    @Test
    public void testMigrationUsernameDropsSentinels() throws Exception {
        String[] notUsers = {null, "", WorkflowUserManager.ROLE_SYSTEM, WorkflowUserManager.ROLE_ANONYMOUS};
        for (String value : notUsers) {
            when(appService.workflowUserManager.captureUsernameForPluginThreadPropagation()).thenReturn(value);
            assertNull(appService.captureMigrationUsername(), "must not record '" + value + "' as a username");
        }
        // and the sentinel-returning getCurrentUsername is not what is consulted
        verify(appService.workflowUserManager, never()).getCurrentUsername();
    }

    /**
     * Inside a package save transaction the migration waits for the outcome: started earlier, it
     * could run against a package version the save goes on to fail before adopting.
     */
    @Test
    public void testMigrationWaitsForTheSaveToCommit() throws Exception {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        appService.updateRunningProcesses("testApp", 1L, 2L);

        assertTrue(fixture().started.isEmpty(), "nothing may start before the save commits");
        assertFalse(appService.processMigration.isEmpty(), "the save lock marker is held while the save is pending");

        complete(TransactionSynchronization.STATUS_COMMITTED);

        assertEquals(Arrays.asList("testApp:1->2"), fixture().started);
    }

    private void failSave() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        appService.updateRunningProcesses("testApp", 1L, 2L);
        complete(TransactionSynchronization.STATUS_ROLLED_BACK);
    }

    /**
     * The version change commits on its own, so it usually outlives the transaction of a save that
     * fails later, such as on a mapping the database refuses. The app is then on the new version,
     * and its instances must follow it.
     */
    @Test
    public void testFailedSaveWhoseVersionChangeLandedStillMigrates() throws Exception {
        fixture().currentPackageVersion = 2L;

        failSave();

        assertEquals(Arrays.asList("testApp:1->2"), fixture().started);
        assertTrue(fixture().cleared.isEmpty());
        assertEquals(0, fixture().releases, "the migration releases the lock when it finishes");
    }

    /**
     * A save that failed before changing the version has nothing to migrate to: its record goes,
     * and the lock is released.
     */
    @Test
    public void testFailedSaveThatDidNotChangeTheVersionClearsItsRecord() throws Exception {
        fixture().currentPackageVersion = 1L;

        failSave();

        assertTrue(fixture().started.isEmpty());
        assertEquals(Arrays.asList("1"), fixture().cleared);
        assertTrue(appService.processMigration.isEmpty());
        assertEquals(1, fixture().releases);
    }

    /**
     * Any other version, or none, is for startup recovery to settle. The record stays, since the
     * instances may still have to move.
     */
    @Test
    public void testFailedSaveOnAnUnexpectedVersionKeepsItsRecord() throws Exception {
        for (Long version : Arrays.asList(null, 3L)) {
            fixture().currentPackageVersion = version;
            fixture().releases = 0;

            failSave();

            assertTrue(fixture().started.isEmpty());
            assertTrue(fixture().cleared.isEmpty());
            assertTrue(appService.processMigration.isEmpty());
            assertEquals(1, fixture().releases);
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    /**
     * Likewise when the version cannot be read at all. The lock must still be released.
     */
    @Test
    public void testFailedSaveThatCannotBeCheckedKeepsItsRecord() throws Exception {
        fixture().packageVersionFailure = new IllegalStateException("database gone");

        failSave();

        assertTrue(fixture().started.isEmpty());
        assertTrue(fixture().cleared.isEmpty());
        assertTrue(appService.processMigration.isEmpty());
        assertEquals(1, fixture().releases);
    }

    /**
     * A failed save whose version change landed but whose migration then cannot start releases the
     * lock once, whether the settle took the lock for that migration or found it held already. A
     * second release could delete the lock of a holder that took it in between.
     */
    @Test
    public void testFailedSaveWhoseMigrationCannotStartReleasesTheLockOnce() throws Exception {
        fixture().currentPackageVersion = 2L;
        fixture().startFailure = new IllegalStateException("directory lookup failed");
        for (boolean lockFreeAtTheSettle : new boolean[]{true, false}) {
            fixture().lockGranted = lockFreeAtTheSettle;
            fixture().releases = 0;

            failSave();

            assertTrue(fixture().started.isEmpty());
            assertTrue(fixture().cleared.isEmpty(), "the record stays for the next start");
            assertTrue(appService.processMigration.isEmpty());
            assertEquals(1, fixture().releases, "lock free at the settle: " + lockFreeAtTheSettle);
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    /** a deploy of a new XPDL for an app whose package row is on the given version, up to the version change */
    private void deployOverPackageVersion(Long packageVersion, String deployedVersion) throws Exception {
        appService.packageDefinitionDao = mock(PackageDefinitionDao.class);
        when(appService.workflowManager.getPackageIdFromDefinition(any(byte[].class))).thenReturn("testApp");
        when(appService.workflowManager.getCurrentPackageVersion("testApp")).thenReturn(deployedVersion);

        fixture().loadedApp = new AppDefinition();
        fixture().loadedApp.setAppId("testApp");
        fixture().loadedApp.setVersion(1L);
        if (packageVersion != null) {
            PackageDefinition packageDef = new PackageDefinition();
            packageDef.setVersion(packageVersion);
            fixture().loadedApp.setPackageDefinitionList(new ArrayList<PackageDefinition>(Arrays.asList(packageDef)));
        }
    }

    /**
     * The version change commits on its own, so the record has to exist before it does: a kill
     * right after it would otherwise leave the instances on the old version with nothing to say
     * they should move. A version change that then fails leaves the record for startup to settle.
     */
    @Test
    public void testIntentIsRecordedBeforeTheVersionChanges() throws Exception {
        deployOverPackageVersion(1L, "2");
        List<String> recordedAtTheChange = new ArrayList<String>();
        doAnswer(invocation -> {
            recordedAtTheChange.addAll(fixture().recorded);
            throw new IllegalStateException("killed here");
        }).when(appService.packageDefinitionDao).updatePackageDefinitionVersion(any(PackageDefinition.class), anyLong());

        try {
            appService.deployWorkflowPackage("testApp", "1", new byte[0], false);
            fail("the version change failed");
        } catch (IllegalStateException e) {
            assertEquals("killed here", e.getMessage());
        }

        assertEquals(Arrays.asList("1->2"), recordedAtTheChange);
    }

    /**
     * A deploy that moves the app to a new version holds the process update lock from before its
     * record, and leaves it held for its migration to release, as a Process Builder save does: a
     * cluster node starting meanwhile then leaves that migration alone instead of resuming it too.
     * Deploys that take the lock this way are those that do not go through the Process Builder,
     * such as an XPDL upload, an app import or a git sync.
     */
    @Test
    public void testDeployHoldsTheLockForItsMigration() throws Exception {
        deployOverPackageVersion(1L, "2");

        appService.deployWorkflowPackage("testApp", "1", new byte[0], false, true);

        assertEquals(1, fixture().locksWhenRecorded, "taken before the record");
        assertEquals(Arrays.asList("testApp:1->2"), fixture().started);
        assertEquals(0, fixture().releases, "released by the migration when it ends, not by the deploy");
    }

    /**
     * A deploy that fails before its migration starts gives the lock back: nothing else would.
     */
    @Test
    public void testDeployThatFailsBeforeItsMigrationReleasesTheLock() throws Exception {
        deployOverPackageVersion(1L, "2");
        doThrow(new IllegalStateException("killed here")).when(appService.packageDefinitionDao).updatePackageDefinitionVersion(any(PackageDefinition.class), anyLong());

        try {
            appService.deployWorkflowPackage("testApp", "1", new byte[0], false);
            fail("the version change failed");
        } catch (IllegalStateException e) {
            assertEquals("killed here", e.getMessage());
        }

        assertEquals(1, fixture().locks);
        assertEquals(1, fixture().releases);
        assertTrue(fixture().started.isEmpty());
    }

    /**
     * A lock held already, by a Process Builder save or another node, does not stop the deploy or
     * its migration: the version is deployed regardless. Its holder releases it, not this deploy.
     */
    @Test
    public void testDeployFindingTheLockHeldStillMigratesAndReleasesNothing() throws Exception {
        deployOverPackageVersion(1L, "2");
        fixture().lockGranted = false;

        appService.deployWorkflowPackage("testApp", "1", new byte[0], false, true);

        assertEquals(Arrays.asList("1->2"), fixture().recorded);
        assertEquals(Arrays.asList("testApp:1->2"), fixture().started);

        doThrow(new IllegalStateException("killed here")).when(appService.packageDefinitionDao).updatePackageDefinitionVersion(any(PackageDefinition.class), anyLong());
        try {
            appService.deployWorkflowPackage("testApp", "1", new byte[0], false);
            fail("the version change failed");
        } catch (IllegalStateException e) {
            assertEquals(0, fixture().releases, "a lock this did not take is not released");
        }
    }

    /**
     * Saving the same version again moves nothing, and has nothing to record.
     */
    @Test
    public void testUnchangedVersionRecordsNoIntent() throws Exception {
        deployOverPackageVersion(2L, "2");
        doAnswer(invocation -> {
            throw new IllegalStateException("stop here");
        }).when(appService.packageDefinitionDao).updatePackageDefinitionVersion(any(PackageDefinition.class), anyLong());

        try {
            appService.deployWorkflowPackage("testApp", "1", new byte[0], false);
            fail("the version change failed");
        } catch (IllegalStateException e) {
            assertTrue(fixture().recorded.isEmpty());
            assertEquals(0, fixture().locks, "nothing to migrate, so nothing to lock");
        }
    }

    /**
     * A first deploy has no earlier version for any instance to be on.
     */
    @Test
    public void testFirstDeployRecordsNoIntent() throws Exception {
        deployOverPackageVersion(null, "1");
        when(appService.packageDefinitionDao.createPackageDefinition(any(AppDefinition.class), anyLong()))
                .thenThrow(new IllegalStateException("stop here"));

        try {
            appService.deployWorkflowPackage("testApp", "1", new byte[0], false);
            fail("creating the package failed");
        } catch (IllegalStateException e) {
            assertTrue(fixture().recorded.isEmpty());
            assertEquals(0, fixture().locks, "nothing to migrate, so nothing to lock");
        }
    }

    /**
     * A deploy made while a batch runs re-targets it, but only to a version that is deployed:
     * otherwise every instance left would come back MISSING_PROCESS_DEFINITION and be aborted. The
     * batch stops instead, unfinished, so that it is tried again.
     */
    @Test
    public void testReTargetToAnUndeployedVersionStopsTheBatch() throws Exception {
        when(appService.workflowAssignmentDao.isProcessVersionDeployed("testApp", "3")).thenReturn(false);
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString())).thenAnswer(invocation -> {
            // a deploy from version 2 to 3 lands while the batch is running
            appService.processMigration.put(TEST_PROFILE + "::testApp_1::" + TO_VERSION, "3");
            return ProcessMigrationResult.MIGRATED;
        });

        boolean completed = appService.migrateProcessInstance(Arrays.asList("proc-a", "proc-b"), TEST_PROFILE, "testApp", "1", TO_VERSION);

        assertFalse(completed);
        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-a", TO_VERSION);
        verify(appService.workflowAssignmentDao, never()).migrateProcessInstanceWithResult(eq("proc-b"), anyString());
        verify(appService.workflowManager, never()).processAbort(anyString());
    }

    /**
     * A shared transaction marked rollback-only surfaces after the DAO has already returned, even
     * when the instance did move. It says nothing about the instance's design, so it must never
     * abort anything, and the batch must not call itself finished.
     */
    @Test
    public void testUnexpectedRollbackIsAnErrorAndAbortsNothing() throws Exception {
        when(appService.workflowAssignmentDao.getMigrateProcessInstances(anyString())).thenReturn(Arrays.asList("proc-a"));
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenThrow(new UnexpectedRollbackException("marked rollback-only"));

        boolean completed = appService.migrateProcessInstance(Arrays.asList("proc-a", "proc-b"), TEST_PROFILE, "testApp", "1", TO_VERSION);

        assertFalse(completed);
        verify(appService.workflowManager, never()).processAbort(anyString());
        // attempted, and retried once at the end of the batch
        verify(appService.workflowAssignmentDao, times(2)).migrateProcessInstanceWithResult("proc-b", TO_VERSION);
    }

    /**
     * What fails for one instance usually fails for them all, so a batch logs one stack trace.
     */
    @Test
    public void testExceptionsAreLoggedInFullOncePerBatch() throws Exception {
        // the retry at the end of the batch succeeds, so only the batch's own failures are logged
        UnexpectedRollbackException rollback = new UnexpectedRollbackException("marked rollback-only");
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenThrow(rollback, rollback, rollback).thenReturn(ProcessMigrationResult.MIGRATED);

        try (MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            migrate("proc-a", "proc-b", "proc-c");

            log.verify(() -> LogUtil.error(anyString(), any(Throwable.class), anyString()), times(1));
            log.verify(() -> LogUtil.debug(anyString(), eq("Error updating Process Instance ID proc-b: marked rollback-only")), times(1));
            log.verify(() -> LogUtil.debug(anyString(), eq("Error updating Process Instance ID proc-c: marked rollback-only")), times(1));
            log.verify(() -> LogUtil.info(anyString(), org.mockito.ArgumentMatchers.contains("3 skipped (3 with errors)")), times(1));
        }
    }

    /**
     * An error can leave an instance part way moved. It is tried once more at the end of the batch,
     * and a success then finishes the batch.
     */
    @Test
    public void testInstanceThatErrorsOnceIsRetriedInTheSameBatch() throws Exception {
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult("proc-a", TO_VERSION))
                .thenReturn(ProcessMigrationResult.ERROR, ProcessMigrationResult.MIGRATED);
        stubResult("proc-b", ProcessMigrationResult.MIGRATED);

        assertTrue(appService.migrateProcessInstance(Arrays.asList("proc-a", "proc-b"), TEST_PROFILE, "testApp", "1", TO_VERSION));

        verify(appService.workflowAssignmentDao, times(2)).migrateProcessInstanceWithResult("proc-a", TO_VERSION);
        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-b", TO_VERSION);
    }

    /**
     * Likewise for a call that throws.
     */
    @Test
    public void testInstanceThatThrowsOnceIsRetriedInTheSameBatch() throws Exception {
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult("proc-a", TO_VERSION))
                .thenThrow(new UnexpectedRollbackException("marked rollback-only"))
                .thenReturn(ProcessMigrationResult.MIGRATED);

        assertTrue(appService.migrateProcessInstance(Arrays.asList("proc-a"), TEST_PROFILE, "testApp", "1", TO_VERSION));

        verify(appService.workflowAssignmentDao, times(2)).migrateProcessInstanceWithResult("proc-a", TO_VERSION);
    }

    /**
     * Retried once only: an instance that errors again leaves the batch unfinished.
     */
    @Test
    public void testInstanceThatErrorsTwiceLeavesTheBatchUnfinished() throws Exception {
        stubResult("proc-a", ProcessMigrationResult.ERROR);

        assertFalse(appService.migrateProcessInstance(Arrays.asList("proc-a"), TEST_PROFILE, "testApp", "1", TO_VERSION));

        verify(appService.workflowAssignmentDao, times(2)).migrateProcessInstanceWithResult("proc-a", TO_VERSION);
        verify(appService.workflowManager, never()).processAbort(anyString());
    }

    /**
     * A batch stopped by errors that kept repeating is not retried: whatever broke is broken for
     * every instance.
     */
    @Test
    public void testBatchStoppedByRepeatedErrorsIsNotRetried() throws Exception {
        fixture().maxConsecutiveErrors = 2;
        stubResult("proc-0", ProcessMigrationResult.ERROR);
        stubResult("proc-1", ProcessMigrationResult.ERROR);
        stubResult("proc-2", ProcessMigrationResult.ERROR);

        assertFalse(appService.migrateProcessInstance(Arrays.asList("proc-0", "proc-1", "proc-2"), TEST_PROFILE, "testApp", "1", TO_VERSION));

        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-0", TO_VERSION);
        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-1", TO_VERSION);
        verify(appService.workflowAssignmentDao, never()).migrateProcessInstanceWithResult("proc-2", TO_VERSION);
    }

    /**
     * Nor during a shutdown, which closes the datasource under the retry.
     */
    @Test
    public void testErrorsAreNotRetriedDuringAShutdown() throws Exception {
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult("proc-a", TO_VERSION)).thenAnswer(invocation -> {
            fixture().shuttingDown = true;
            return ProcessMigrationResult.ERROR;
        });

        assertFalse(appService.migrateProcessInstance(Arrays.asList("proc-a"), TEST_PROFILE, "testApp", "1", TO_VERSION));

        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-a", TO_VERSION);
    }

    /**
     * Outside a transaction there is nothing to wait for.
     */
    @Test
    public void testMigrationStartsImmediatelyOutsideATransaction() throws Exception {
        appService.updateRunningProcesses("testApp", 1L, 2L);

        assertEquals(Arrays.asList("testApp:1->2"), fixture().started);
    }

    private static void complete(int status) {
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCompletion(status);
        }
    }

    /**
     * Only the two permanent outcomes may abort an instance.
     */
    @Test
    public void testOnlyPermanentOutcomesAreAbortable() throws Exception {
        assertTrue(ProcessMigrationResult.MISSING_ACTIVITY.isAbortable());
        assertTrue(ProcessMigrationResult.MISSING_PROCESS_DEFINITION.isAbortable());
        assertTrue(!ProcessMigrationResult.ERROR.isAbortable());
        assertTrue(!ProcessMigrationResult.MIGRATED.isAbortable());
        assertTrue(!ProcessMigrationResult.NOT_RUNNING.isAbortable());
    }
}
