package org.joget.apps.app.service;

import org.joget.apps.app.dao.PackageDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.PackageDefinition;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.LogUtil;
import org.joget.workflow.model.dao.ProcessMigrationResult;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers resuming a process instance migration that a previous run left unfinished.
 *
 * The migration record is only the intent -- which app and package, and the version the instances
 * were migrating off -- never per-instance progress. Resuming therefore means re-asking which
 * instances are still on that version and migrating them to the app's current package version, so
 * these tests drive that query and check what happens to the intent sidecar for each outcome.
 */
public class ProcessMigrationResumeTest {

    private static final String TEST_PROFILE = "default";
    private static final String MIGRATION_KEY = TEST_PROFILE + "::testApp_1::1";
    /** where the process ids of this node's runs are issued: the same for its earlier run and this one */
    private static final String PROCESS_CONTEXT = "boot-1/pid:[1]";

    private Path baseDirectory;
    private Path migrationDirectory;
    private TestAppServiceImpl appService;
    private AppDefinition appDef;

    private static class TestAppServiceImpl extends AppServiceImpl {

        private AppDefinition appDef;
        private boolean lockGranted = true;
        private boolean shuttingDown = false;
        private RuntimeException appDefinitionFailure;
        private Runnable whileLocking;
        private int removeUnusedXpdlCalls = 0;
        private final Map<String, String> migrationsAtCleanup = new HashMap<String, String>();
        private boolean released = false;

        TestAppServiceImpl(ProcessUpdateLockManager lockManager) {
            super(lockManager);
        }

        /** the app as it is at this moment, and on the thread afterwards, as the real one does */
        @Override
        public AppDefinition loadAppDefinition(String appId, String version) {
            if (appDefinitionFailure != null) {
                throw appDefinitionFailure;
            }
            AppDefinition loaded = null;
            if (appDef != null && appDef.getAppId().equals(appId)) {
                loaded = new AppDefinition();
                loaded.setAppId(appDef.getAppId());
                loaded.setVersion(appDef.getVersion());
                loaded.setPackageDefinitionList(appDef.getPackageDefinitionList());
            }
            AppUtil.setCurrentAppDefinition(loaded);
            return loaded;
        }

        @Override
        public boolean lockProcessUpdate(AppDefinition appDef) {
            if (whileLocking != null) {
                whileLocking.run();
            }
            return lockGranted;
        }

        @Override
        public void tryReleaseProcessUpdate(AppDefinition appDef) {
            released = true;
        }

        @Override
        protected void removeUnusedXpdl(String profile, String packageId, Collection<String> protectedVersions) {
            removeUnusedXpdlCalls++;
            migrationsAtCleanup.putAll(processMigration);
        }

        @Override
        protected boolean isServerShuttingDown() {
            return shuttingDown;
        }
    }

    @BeforeEach
    public void setUp() throws Exception {
        HostManager.setCurrentProfile(TEST_PROFILE);

        baseDirectory = Files.createTempDirectory("process-migration-resume");
        migrationDirectory = baseDirectory.resolve("app_migration");
        Files.createDirectories(migrationDirectory);

        appService = newAppService();

        appDef = new AppDefinition();
        appDef.setAppId("testApp");
        appDef.setVersion(1L);
        setCurrentPackageVersion(2L);
        appService.appDef = appDef;
    }

    /** the owner of any leftover lock counts as gone, as it does for a killed run */
    private TestAppServiceImpl newAppService() {
        TestAppServiceImpl service = new TestAppServiceImpl(new ProcessUpdateLockManager(baseDirectory, () -> "node-a", (pid, startTime) -> false, () -> PROCESS_CONTEXT, () -> false));
        service.workflowAssignmentDao = mock(WorkflowAssignmentDao.class);
        service.workflowManager = mock(WorkflowManager.class);
        service.workflowUserManager = mock(WorkflowUserManager.class);
        service.packageDefinitionDao = mock(PackageDefinitionDao.class);
        // the real isPackageVersionDeployed runs; only the DAO underneath it is stubbed
        when(service.workflowAssignmentDao.isProcessVersionDeployed(anyString(), anyString())).thenReturn(true);
        // linking an app shows up in what it reads next, as the real one does
        Answer<PackageDefinition> link = (InvocationOnMock invocation) -> {
            setCurrentPackageVersion(invocation.getArgument(2));
            return null;
        };
        when(service.packageDefinitionDao.linkPackageVersion(anyString(), anyLong(), anyLong())).thenAnswer(link);
        return service;
    }

    @AfterEach
    public void tearDown() throws Exception {
        HostManager.resetProfile();
        AppUtil.setCurrentAppDefinition(null);
        appService.processMigration.clear();
        deleteRecursively(baseDirectory);
    }

    private void deleteRecursively(Path path) throws Exception {
        if (path == null || !Files.exists(path)) {
            return;
        }
        if (Files.isDirectory(path)) {
            //try-with-resources: an unclosed DirectoryStream holds an OS directory handle, which on
            //Windows keeps the directory locked and makes the delete below fail
            try (java.nio.file.DirectoryStream<Path> children = Files.newDirectoryStream(path)) {
                for (Path child : children) {
                    deleteRecursively(child);
                }
            }
        }
        Files.deleteIfExists(path);
    }

    private void setCurrentPackageVersion(Long version) {
        PackageDefinition packageDef = new PackageDefinition();
        packageDef.setVersion(version);
        appDef.setPackageDefinitionList(new ArrayList<PackageDefinition>(Arrays.asList(packageDef)));
    }

    private Path intentPath() {
        //appId_appVersion_fromVersion: several package migrations can be outstanding for one app
        //version at a time, so the package version has to be part of the identity
        return migrationDirectory.resolve("testApp_1_1.migration");
    }

    private Path setAsidePath() {
        return migrationDirectory.resolve("testApp_1_1.migration.failed");
    }

    private void writeIntent(String json) throws Exception {
        Files.write(intentPath(), json.getBytes(StandardCharsets.UTF_8));
    }

    private String intentFromNode(String node) {
        return "{\"appId\":\"testApp\",\"appVersion\":\"1\",\"packageId\":\"testApp\","
                + "\"fromVersion\":\"1\",\"toVersion\":\"2\",\"username\":\"admin\",\"startedAt\":1,\"node\":\"" + node + "\"}";
    }

    private String validIntent() {
        return intentFromNode("node-a");
    }

    private String intentMoving(String fromVersion, String toVersion) {
        return "{\"appId\":\"testApp\",\"appVersion\":\"1\",\"packageId\":\"testApp\","
                + "\"fromVersion\":\"" + fromVersion + "\",\"toVersion\":\"" + toVersion + "\",\"username\":\"admin\",\"startedAt\":1,\"node\":\"node-a\"}";
    }

    /** written since this server started, as by a save that may still be running */
    private String intentOfThisServerRun() {
        return intentOfThisServerRun("1", "2");
    }

    private String intentOfThisServerRun(String fromVersion, String toVersion) {
        return "{\"appId\":\"testApp\",\"appVersion\":\"1\",\"packageId\":\"testApp\","
                + "\"fromVersion\":\"" + fromVersion + "\",\"toVersion\":\"" + toVersion + "\",\"username\":\"admin\",\"startedAt\":" + System.currentTimeMillis() + ",\"node\":\"node-a\"}";
    }

    /** an intent of the given app version moving between the given versions, written by an earlier run */
    private Path writeIntentOf(String appVersion, String fromVersion, String toVersion) throws Exception {
        Path path = migrationDirectory.resolve("testApp_" + appVersion + "_" + fromVersion + ".migration");
        Files.write(path, ("{\"appId\":\"testApp\",\"appVersion\":\"" + appVersion + "\",\"packageId\":\"testApp\","
                + "\"fromVersion\":\"" + fromVersion + "\",\"toVersion\":\"" + toVersion + "\",\"username\":\"admin\",\"startedAt\":1,\"node\":\"node-a\"}").getBytes(StandardCharsets.UTF_8));
        return path;
    }

    private void noPackageRow() {
        appDef.setPackageDefinitionList(new ArrayList<PackageDefinition>());
    }

    private void notDeployed(String version) {
        when(appService.workflowAssignmentDao.isProcessVersionDeployed("testApp", version)).thenReturn(false);
    }

    private void verifyNotLinked() {
        verify(appService.packageDefinitionDao, never()).linkPackageVersion(anyString(), anyLong(), anyLong());
    }

    private void verifyNoInstanceTouched() {
        verify(appService.workflowManager, never()).processAbort(anyString());
        verify(appService.workflowAssignmentDao, never()).migrateProcessInstanceWithResult(anyString(), anyString());
    }

    private String writtenIntent() throws Exception {
        return new String(Files.readAllBytes(intentPath()), StandardCharsets.UTF_8);
    }

    private void instancesRemaining(String... processIds) {
        when(appService.workflowAssignmentDao.getMigrateProcessInstances("testApp#1"))
                .thenReturn(Arrays.asList(processIds));
    }

    /**
     * The core resume: the instances still on the old version are migrated, and the record of the
     * interrupted migration is cleared once it finishes.
     */
    @Test
    public void testResumesRemainingInstancesAndClearsIntent() throws Exception {
        writeIntent(validIntent());
        instancesRemaining("proc-a", "proc-b");
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.MIGRATED);

        assertFalse(appService.resumeInterruptedProcessMigrations());

        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-a", "2");
        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-b", "2");
        assertFalse(Files.exists(intentPath()), "a finished migration must not be resumed again");
        assertTrue(appService.released, "the lock must be released afterwards");
        // asserted positively so a cleanup that throws -- and is swallowed by recovery's catch-all
        // -- fails this test instead of passing it silently
        assertEquals(1, appService.removeUnusedXpdlCalls);
    }

    /**
     * The package moved on after the migration was interrupted (the app is now on version 3):
     * the remaining instances go to the app's current version, not to the recorded one, which the
     * app has left and a later migration from it would never pick them up from.
     */
    @Test
    public void testResumesToTheCurrentPackageVersionNotTheRecordedOne() throws Exception {
        writeIntent(validIntent());
        setCurrentPackageVersion(3L);
        instancesRemaining("proc-a");
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.MIGRATED);

        appService.resumeInterruptedProcessMigrations();

        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-a", "3");
        verify(appService.workflowAssignmentDao, never()).migrateProcessInstanceWithResult("proc-a", "2");
        assertFalse(Files.exists(intentPath()));
    }

    /**
     * An app still on the version the instances were migrating off has nothing to resume: a server
     * that died before the version changed, or a save that never changed it.
     */
    @Test
    public void testNothingToResumeWhenTheAppIsOnTheFromVersion() throws Exception {
        writeIntent(validIntent());
        setCurrentPackageVersion(1L);

        assertFalse(appService.resumeInterruptedProcessMigrations());

        assertFalse(Files.exists(intentPath()));
        assertTrue(appService.released, "the lock taken to check this must be released");
        verify(appService.workflowAssignmentDao, never()).getMigrateProcessInstances(anyString());
    }

    /**
     * The record is written before the version changes, so with the lock held the same reading can
     * mean a save is running and is about to change it. Nothing is discarded until the lock is free.
     */
    @Test
    public void testUnchangedVersionIsNotDiscardedWhileTheLockIsHeld() throws Exception {
        writeIntent(validIntent());
        setCurrentPackageVersion(1L);
        appService.lockGranted = false;

        assertTrue(appService.resumeInterruptedProcessMigrations());
        assertTrue(Files.exists(intentPath()));
        assertFalse(appService.released, "a lock this did not take is not released");

        appService.lockGranted = true;

        assertFalse(appService.resumeInterruptedProcessMigrations());
        assertFalse(Files.exists(intentPath()));
    }

    /**
     * The version changing while the lock is being taken is exactly what the lock is there to
     * catch: the record stays, and the next pass resumes it.
     */
    @Test
    public void testVersionChangedWhileTakingTheLockIsNotDiscarded() throws Exception {
        writeIntent(validIntent());
        setCurrentPackageVersion(1L);
        instancesRemaining("proc-a");
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.MIGRATED);
        appService.whileLocking = () -> setCurrentPackageVersion(2L);

        assertTrue(appService.resumeInterruptedProcessMigrations());
        assertTrue(Files.exists(intentPath()));
        assertTrue(appService.released);

        appService.whileLocking = null;

        assertFalse(appService.resumeInterruptedProcessMigrations());
        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-a", "2");
        assertFalse(Files.exists(intentPath()));
    }

    /**
     * A check that fails under the lock settles nothing: the record stays and the lock is released.
     */
    @Test
    public void testFailedRecheckUnderTheLockIsDeferred() throws Exception {
        writeIntent(validIntent());
        setCurrentPackageVersion(1L);
        appService.whileLocking = () -> appService.appDefinitionFailure = new IllegalStateException("database not ready");

        assertTrue(appService.resumeInterruptedProcessMigrations());

        assertTrue(Files.exists(intentPath()));
        assertTrue(appService.released);
    }

    /**
     * What a server killed inside a version change leaves: an app with no package row, its
     * instances still on the old version, and the version the save deployed still there. The app
     * is linked to that version with nothing else to wait for, and the next pass moves the
     * instances to it, spending no attempt on the way.
     */
    @Test
    public void testAppLeftWithNoPackageIsLinkedToTheVersionTheSaveDeployed() throws Exception {
        writeIntent(validIntent());
        noPackageRow();
        instancesRemaining("proc-a");
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.MIGRATED);

        assertTrue(appService.resumeInterruptedProcessMigrations(), "the next pass resumes it");

        verify(appService.packageDefinitionDao, times(1)).linkPackageVersion("testApp", 1L, 2L);
        verifyNoInstanceTouched();
        assertEquals(validIntent(), writtenIntent());
        assertTrue(appService.released, "the lock is not kept");

        assertFalse(appService.resumeInterruptedProcessMigrations());

        verify(appService.packageDefinitionDao, times(1)).linkPackageVersion(anyString(), anyLong(), anyLong());
        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-a", "2");
        assertFalse(Files.exists(intentPath()));
        assertFalse(Files.exists(setAsidePath()));
    }

    /**
     * Every version of an app shares one package, so the package's newest version can be another
     * app version's design. The version this save deployed is the one that is this app's.
     */
    @Test
    public void testAppIsNotLinkedToThePackagesNewestVersion() throws Exception {
        writeIntent(validIntent());
        noPackageRow();
        when(appService.workflowManager.getCurrentPackageVersion("testApp")).thenReturn("9");

        appService.resumeInterruptedProcessMigrations();

        verify(appService.packageDefinitionDao, times(1)).linkPackageVersion("testApp", 1L, 2L);
        verify(appService.packageDefinitionDao, never()).linkPackageVersion("testApp", 1L, 9L);
    }

    /**
     * With the version the save deployed gone, the app goes back to the version its instances are
     * on, and there is then nothing left to migrate.
     */
    @Test
    public void testAppLeftWithNoPackageGoesBackWhenTheSavedVersionIsGone() throws Exception {
        writeIntent(validIntent());
        noPackageRow();
        notDeployed("2");

        assertTrue(appService.resumeInterruptedProcessMigrations());
        verify(appService.packageDefinitionDao, times(1)).linkPackageVersion("testApp", 1L, 1L);

        assertFalse(appService.resumeInterruptedProcessMigrations());
        verifyNoInstanceTouched();
        assertFalse(Files.exists(intentPath()));
        assertFalse(Files.exists(setAsidePath()));
    }

    /**
     * The recorded target is only trusted as a move forward: anything else leaves the version the
     * instances are on as the one to go to.
     */
    @Test
    public void testAppIsNotLinkedToARecordedVersionThatIsNotAMoveForward() throws Exception {
        for (String toVersion : new String[] {"3", "5", "x", ""}) {
            writeIntent(intentMoving("5", toVersion));
            noPackageRow();

            assertTrue(appService.resumeInterruptedProcessMigrations(), toVersion);
            assertFalse(appService.resumeInterruptedProcessMigrations(), toVersion);
            assertFalse(Files.exists(intentPath()), toVersion);
        }
        verify(appService.packageDefinitionDao, times(4)).linkPackageVersion("testApp", 1L, 5L);
    }

    /**
     * With no version of its own left to go to, nothing is created and no instance is touched.
     */
    @Test
    public void testAppLeftWithNoPackageAndNoVersionToGoToIsSetAside() throws Exception {
        writeIntent(validIntent());
        noPackageRow();
        notDeployed("1");
        notDeployed("2");
        instancesRemaining("proc-a");

        assertFalse(appService.resumeInterruptedProcessMigrations());

        verifyNotLinked();
        verifyNoInstanceTouched();
        assertFalse(Files.exists(intentPath()));
        assertTrue(Files.exists(setAsidePath()));
        assertTrue(appService.released, "the lock is not kept");
    }

    /**
     * An intent recorded since this server started belongs to a save of this run, which settles it
     * itself: it may still be running, between the version change's delete and insert, or about to
     * start its own migration of these very instances. Whatever the app looks like, recovery
     * leaves it alone, takes no lock and does not keep retrying it; the next start settles what
     * the save did not.
     */
    @Test
    public void testIntentOfThisServerRunIsLeftToItsSave() throws Exception {
        String intent = intentOfThisServerRun();
        writeIntent(intent);
        instancesRemaining("proc-a");

        noPackageRow();
        assertFalse(appService.resumeInterruptedProcessMigrations(), "no row");
        setCurrentPackageVersion(1L);
        assertFalse(appService.resumeInterruptedProcessMigrations(), "still on the version it is moving off");
        setCurrentPackageVersion(2L);
        assertFalse(appService.resumeInterruptedProcessMigrations(), "already on the version it is moving to");

        verifyNotLinked();
        verifyNoInstanceTouched();
        assertEquals(intent, writtenIntent());
        assertFalse(Files.exists(setAsidePath()));
        assertFalse(appService.released, "nothing is locked");
        verify(appService.workflowAssignmentDao, never()).getMigrateProcessInstances(anyString());
    }

    @Test
    public void testAppIsNotLinkedWhileTheLockIsHeld() throws Exception {
        writeIntent(validIntent());
        noPackageRow();
        appService.lockGranted = false;

        assertTrue(appService.resumeInterruptedProcessMigrations());

        verifyNotLinked();
        assertEquals(validIntent(), writtenIntent());
    }

    /**
     * A deploy can recreate the row while the lock is being taken. Linking as well would collide
     * with it; the next pass resumes to the row that is there.
     */
    @Test
    public void testRowRecreatedWhileTakingTheLockIsNotLinkedAgain() throws Exception {
        writeIntent(validIntent());
        noPackageRow();
        appService.whileLocking = () -> setCurrentPackageVersion(4L);

        assertTrue(appService.resumeInterruptedProcessMigrations());

        verifyNotLinked();
        assertEquals(validIntent(), writtenIntent());
        assertTrue(appService.released, "the lock is not kept");
    }

    /**
     * Most likely the database is not reachable: not an attempt, the lock goes back, and it is
     * tried again shortly.
     */
    @Test
    public void testFailedLinkIsTriedAgainWithoutCountingAnAttempt() throws Exception {
        writeIntent(validIntent());
        noPackageRow();
        doThrow(new RuntimeException("database unavailable"))
                .when(appService.packageDefinitionDao).linkPackageVersion(anyString(), anyLong(), anyLong());

        assertTrue(appService.resumeInterruptedProcessMigrations());
        assertTrue(appService.resumeInterruptedProcessMigrations());

        assertEquals(validIntent(), writtenIntent());
        assertFalse(Files.exists(setAsidePath()));
        assertTrue(appService.released, "the lock is not kept");
    }

    /**
     * The recovery thread tries a failed link again every minute, and one ERROR says all of that.
     */
    @Test
    public void testFailedLinkIsReportedOnce() throws Exception {
        writeIntent(validIntent());
        noPackageRow();
        doThrow(new RuntimeException("database unavailable"))
                .when(appService.packageDefinitionDao).linkPackageVersion(anyString(), anyLong(), anyLong());

        try (MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            appService.resumeInterruptedProcessMigrations();
            appService.resumeInterruptedProcessMigrations();
            appService.resumeInterruptedProcessMigrations();

            log.verify(() -> LogUtil.error(anyString(), any(Throwable.class), contains("Unable to check the interrupted process migration for testApp")), times(1));
        }
    }

    /**
     * Once a link goes through, the next failure is a new one and is reported.
     */
    @Test
    public void testFailureAfterALinkIsReportedAfresh() throws Exception {
        writeIntent(validIntent());
        noPackageRow();
        doThrow(new RuntimeException("database unavailable")).doAnswer((InvocationOnMock invocation) -> {
            setCurrentPackageVersion(invocation.getArgument(2));
            return null;
        }).when(appService.packageDefinitionDao).linkPackageVersion(anyString(), anyLong(), anyLong());

        try (MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            appService.resumeInterruptedProcessMigrations();
            appService.resumeInterruptedProcessMigrations();
            doThrow(new RuntimeException("database unavailable")).when(appService.workflowAssignmentDao).isProcessVersionDeployed(anyString(), anyString());
            appService.resumeInterruptedProcessMigrations();

            log.verify(() -> LogUtil.error(anyString(), any(Throwable.class), contains("Unable to check the interrupted process migration for testApp")), times(2));
        }
    }

    /**
     * What the operator has to do differs: only an app that lost its package lost its mappings.
     */
    @Test
    public void testLinkingAnAppSaysWhatHappenedToIt() throws Exception {
        writeIntent(validIntent());
        noPackageRow();
        try (MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            appService.resumeInterruptedProcessMigrations();

            log.verify(() -> LogUtil.warn(anyString(), contains("App testApp version 1 lost its process package when a save was interrupted, and is now linked to process version 2. Its form, plugin and participant mappings were lost")), times(1));
            log.verify(() -> LogUtil.warn(anyString(), contains("which is not deployed")), never());
        }
    }

    @Test
    public void testLinkingAnAppBackSaysWhereItWas() throws Exception {
        writeIntent(validIntent());
        notDeployed("2");
        try (MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            appService.resumeInterruptedProcessMigrations();

            log.verify(() -> LogUtil.warn(anyString(), contains("App testApp version 1 was on process version 2, which is not deployed, and is now linked to process version 1.")), times(1));
            log.verify(() -> LogUtil.warn(anyString(), contains("lost its process package")), never());
        }
    }

    /**
     * The recovery thread passes over every intent again while any one is deferred. A failed
     * attempt must not be repeated by that: three passes would use up the attempts in minutes,
     * when the record says the next one waits for the next startup.
     */
    @Test
    public void testFailedAttemptIsNotRepeatedByTheRetryLoop() throws Exception {
        writeIntent(validIntent());
        instancesRemaining("proc-a");
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.ERROR);

        assertFalse(appService.resumeInterruptedProcessMigrations());
        assertFalse(appService.resumeInterruptedProcessMigrations(), "already counted, so not deferred");
        assertFalse(appService.resumeInterruptedProcessMigrations());

        // one attempt: the batch and its retry of the instance that errored
        verify(appService.workflowAssignmentDao, times(2)).migrateProcessInstanceWithResult("proc-a", "2");
        assertTrue(writtenIntent().contains("\"attempt\":1"), writtenIntent());
    }

    /**
     * The next startup is a new run, and tries again.
     */
    @Test
    public void testFailedAttemptIsRetriedOnTheNextStartup() throws Exception {
        writeIntent(validIntent());
        instancesRemaining("proc-a");
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.ERROR);
        appService.resumeInterruptedProcessMigrations();

        TestAppServiceImpl restarted = newAppService();
        restarted.appDef = appDef;
        when(restarted.workflowAssignmentDao.getMigrateProcessInstances("testApp#1")).thenReturn(Arrays.asList("proc-a"));
        when(restarted.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.ERROR);
        restarted.resumeInterruptedProcessMigrations();

        // the batch and its retry of the instance that errored
        verify(restarted.workflowAssignmentDao, times(2)).migrateProcessInstanceWithResult("proc-a", "2");
        assertTrue(writtenIntent().contains("\"attempt\":2"), writtenIntent());
    }

    /**
     * A new save writes a new record over the same file, which is new work rather than the attempt
     * already counted.
     */
    @Test
    public void testNewRecordOnTheSameFileIsNotSkipped() throws Exception {
        writeIntent(validIntent());
        instancesRemaining("proc-a");
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.ERROR, ProcessMigrationResult.ERROR, ProcessMigrationResult.MIGRATED);
        appService.resumeInterruptedProcessMigrations();

        writeIntent(validIntent());
        appService.resumeInterruptedProcessMigrations();

        // the counted attempt (the batch and its retry), then the new record's
        verify(appService.workflowAssignmentDao, times(3)).migrateProcessInstanceWithResult("proc-a", "2");
        assertFalse(Files.exists(intentPath()));
    }

    /**
     * Skipping a counted intent must not stop a deferred one beside it from being retried.
     */
    @Test
    public void testDeferredIntentIsRetriedBesideACountedOne() throws Exception {
        writeIntent(validIntent());
        instancesRemaining("proc-a");
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.ERROR, ProcessMigrationResult.ERROR, ProcessMigrationResult.MIGRATED);
        appService.resumeInterruptedProcessMigrations();

        Path deferred = migrationDirectory.resolve("testApp_1_0.migration");
        Files.write(deferred, validIntent().replace("\"fromVersion\":\"1\"", "\"fromVersion\":\"0\"").getBytes(StandardCharsets.UTF_8));
        appService.lockGranted = false;
        assertTrue(appService.resumeInterruptedProcessMigrations());

        appService.lockGranted = true;
        when(appService.workflowAssignmentDao.getMigrateProcessInstances("testApp#0")).thenReturn(Arrays.asList("proc-b"));
        assertFalse(appService.resumeInterruptedProcessMigrations());

        // the counted attempt: the batch and its retry of the instance that errored
        verify(appService.workflowAssignmentDao, times(2)).migrateProcessInstanceWithResult("proc-a", "2");
        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-b", "2");
        assertFalse(Files.exists(deferred));
        assertTrue(Files.exists(intentPath()));
    }

    /**
     * Resume is public on AppService, so whoever called it keeps their own user and app.
     */
    @Test
    public void testCallersThreadStateIsRestored() throws Exception {
        writeIntent(validIntent());
        instancesRemaining();
        AppDefinition callersApp = new AppDefinition();
        AppUtil.setCurrentAppDefinition(callersApp);
        when(appService.workflowUserManager.getCurrentThreadUser()).thenReturn("caller");

        appService.resumeInterruptedProcessMigrations();

        verify(appService.workflowUserManager, times(1)).setCurrentThreadUser("caller");
        verify(appService.workflowUserManager, never()).clearCurrentThreadUser();
        assertSame(callersApp, AppUtil.getCurrentAppDefinition());
    }

    /**
     * The recovery thread has no user or app of its own, so it is left with none.
     */
    @Test
    public void testThreadWithNoCallerStateIsLeftClean() throws Exception {
        writeIntent(validIntent());
        instancesRemaining();
        AppUtil.setCurrentAppDefinition(null);

        appService.resumeInterruptedProcessMigrations();

        verify(appService.workflowUserManager, times(1)).clearCurrentThreadUser();
        assertNull(AppUtil.getCurrentAppDefinition());
    }

    /**
     * A pass that only checks and defers leaves the caller's app on the thread too, and does not
     * leave the recovery thread holding the app it just read for its next pass.
     */
    @Test
    public void testDeferredPassLeavesTheThreadsAppAlone() throws Exception {
        writeIntent(validIntent());
        appService.lockGranted = false;
        AppDefinition callersApp = new AppDefinition();
        AppUtil.setCurrentAppDefinition(callersApp);

        assertTrue(appService.resumeInterruptedProcessMigrations());
        assertSame(callersApp, AppUtil.getCurrentAppDefinition());

        AppUtil.setCurrentAppDefinition(null);

        assertTrue(appService.resumeInterruptedProcessMigrations());
        assertNull(AppUtil.getCurrentAppDefinition());
    }

    /**
     * Linking an app reads it again, and that read must not leave it on the caller's thread.
     */
    @Test
    public void testLinkingAnAppLeavesTheThreadsAppAlone() throws Exception {
        writeIntent(validIntent());
        noPackageRow();
        AppDefinition callersApp = new AppDefinition();
        AppUtil.setCurrentAppDefinition(callersApp);

        assertTrue(appService.resumeInterruptedProcessMigrations());

        verify(appService.packageDefinitionDao, times(1)).linkPackageVersion("testApp", 1L, 2L);
        assertSame(callersApp, AppUtil.getCurrentAppDefinition());
    }

    /**
     * A thread already holding this very app, with no package yet, must not have that answer the
     * check once the row is back: it is not the app as it is now.
     */
    @Test
    public void testAppHeldOnTheThreadDoesNotAnswerTheCheck() throws Exception {
        writeIntent(validIntent());
        instancesRemaining("proc-a");
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.MIGRATED);
        AppDefinition heldApp = new AppDefinition();
        heldApp.setAppId("testApp");
        heldApp.setVersion(1L);
        heldApp.setPackageDefinitionList(new ArrayList<PackageDefinition>());
        AppUtil.setCurrentAppDefinition(heldApp);

        assertFalse(appService.resumeInterruptedProcessMigrations());

        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-a", "2");
        assertFalse(Files.exists(intentPath()));
        assertSame(heldApp, AppUtil.getCurrentAppDefinition());
    }

    /**
     * The check under the lock has to read the version again: an app held on the thread still
     * showing the old version would have the record discarded just after the version moved on.
     */
    @Test
    public void testRecheckUnderTheLockIsNotAnsweredByTheAppHeldOnTheThread() throws Exception {
        writeIntent(validIntent());
        setCurrentPackageVersion(1L);
        AppDefinition heldApp = new AppDefinition();
        heldApp.setAppId("testApp");
        heldApp.setVersion(1L);
        heldApp.setPackageDefinitionList(appDef.getPackageDefinitionList());
        AppUtil.setCurrentAppDefinition(heldApp);
        appService.whileLocking = () -> setCurrentPackageVersion(2L);

        assertTrue(appService.resumeInterruptedProcessMigrations());

        assertTrue(Files.exists(intentPath()));
        assertSame(heldApp, AppUtil.getCurrentAppDefinition());
    }

    /**
     * Putting the caller's app back must not cancel a reload it was due, or the next read on that
     * thread gets the old app, whichever way the resume went.
     */
    @Test
    public void testPendingAppResetSurvivesTheResume() throws Exception {
        writeIntent(validIntent());
        instancesRemaining();
        AppUtil.setCurrentAppDefinition(new AppDefinition());
        AppUtil.resetAppDefinition();

        assertFalse(appService.resumeInterruptedProcessMigrations());
        assertTrue(AppUtil.isAppDefinitionReset());

        writeIntent(validIntent());
        appDef.setPackageDefinitionList(new ArrayList<PackageDefinition>());
        AppUtil.setCurrentAppDefinition(new AppDefinition());
        AppUtil.resetAppDefinition();

        assertTrue(appService.resumeInterruptedProcessMigrations());
        assertTrue(AppUtil.isAppDefinitionReset());
    }

    /**
     * A migration that had in fact completed before the server stopped leaves no instances on the
     * old version, so resuming is a single query and the record is cleared.
     */
    @Test
    public void testNothingLeftToMigrateStillClearsIntent() throws Exception {
        writeIntent(validIntent());
        instancesRemaining();

        appService.resumeInterruptedProcessMigrations();

        verify(appService.workflowAssignmentDao, never()).migrateProcessInstanceWithResult(anyString(), anyString());
        assertFalse(Files.exists(intentPath()));
    }

    /**
     * An empty file cannot be resumed. It is set aside for an operator rather than re-read on every
     * startup, and rather than deleted.
     */
    @Test
    public void testUnreadableIntentIsSetAside() throws Exception {
        writeIntent("");

        assertFalse(appService.resumeInterruptedProcessMigrations());

        assertFalse(Files.exists(intentPath()));
        assertTrue(Files.exists(setAsidePath()));
        verify(appService.workflowAssignmentDao, never()).getMigrateProcessInstances(anyString());
    }

    /**
     * Likewise for a damaged file.
     */
    @Test
    public void testMalformedIntentIsSetAside() throws Exception {
        writeIntent("{not json");

        appService.resumeInterruptedProcessMigrations();

        assertFalse(Files.exists(intentPath()));
        assertTrue(Files.exists(setAsidePath()));
    }

    /**
     * An intent for an app that has since been deleted is discarded rather than retried forever.
     */
    @Test
    public void testIntentForMissingAppIsDiscarded() throws Exception {
        writeIntent(validIntent());
        appService.appDef = null;

        appService.resumeInterruptedProcessMigrations();

        assertFalse(Files.exists(intentPath()));
        assertFalse(Files.exists(setAsidePath()));
        verify(appService.workflowAssignmentDao, never()).getMigrateProcessInstances(anyString());
    }

    /**
     * When the lock is held elsewhere -- another cluster node is already resuming this, or a
     * migration is running here -- nothing is resumed, the record is kept for whoever does get the
     * lock, no attempt is spent, and the caller is told to try again shortly.
     */
    @Test
    public void testLockedElsewhereIsDeferredWithoutCountingAnAttempt() throws Exception {
        writeIntent(validIntent());
        appService.lockGranted = false;

        assertTrue(appService.resumeInterruptedProcessMigrations(), "the caller must retry");

        assertTrue(Files.exists(intentPath()), "another node still needs this record");
        assertFalse(writtenIntent().contains("\"attempt\""));
        verify(appService.workflowAssignmentDao, never()).getMigrateProcessInstances(anyString());
    }

    /**
     * A migration already running in this server from the same version -- started by a deploy that
     * does not take the lock -- is not run a second time alongside it: the resume waits for it.
     */
    @Test
    public void testAlreadyMigratingFromThatVersionIsDeferred() throws Exception {
        writeIntent(validIntent());
        appService.processMigration.put(MIGRATION_KEY, "2");

        assertTrue(appService.resumeInterruptedProcessMigrations());

        verify(appService.workflowAssignmentDao, never()).getMigrateProcessInstances(anyString());
        assertEquals("2", appService.processMigration.get(MIGRATION_KEY), "the running migration's entry is not the resume's to remove");
        assertTrue(Files.exists(intentPath()));
        assertFalse(writtenIntent().contains("\"attempt\""));
    }

    /**
     * A resume that does not finish keeps its record and counts the attempt, so repeated failures
     * are counted rather than retried blindly forever. Nothing is aborted on the way out.
     */
    @Test
    public void testUnfinishedResumeKeepsIntentAndCountsTheAttempt() throws Exception {
        writeIntent(validIntent());
        instancesRemaining("proc-a", "proc-b");
        // every instance fails the way a broken datasource makes them fail
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.ERROR);

        assertFalse(appService.resumeInterruptedProcessMigrations());

        assertTrue(Files.exists(intentPath()), "an unfinished resume must stay recorded");
        assertTrue(writtenIntent().contains("\"attempt\":1"), "the attempt must be recorded, was: " + writtenIntent());
        verify(appService.workflowManager, never()).processAbort(anyString());
        assertEquals(0, appService.removeUnusedXpdlCalls);
    }

    /**
     * A resume stopped by a server shutdown is not a failure a restart cannot fix, so it does not
     * use up an attempt: three restarts in a maintenance window must not abandon the migration.
     */
    @Test
    public void testShutdownDuringResumeDoesNotCountAnAttempt() throws Exception {
        writeIntent(validIntent());
        when(appService.workflowAssignmentDao.getMigrateProcessInstances("testApp#1")).thenAnswer(new Answer<Collection<String>>() {
            @Override
            public Collection<String> answer(InvocationOnMock invocation) {
                appService.shuttingDown = true;
                return Arrays.asList("proc-a", "proc-b");
            }
        });

        appService.resumeInterruptedProcessMigrations();

        assertTrue(Files.exists(intentPath()));
        assertFalse(writtenIntent().contains("\"attempt\""), "a shutdown must not count as an attempt, was: " + writtenIntent());
        verify(appService.workflowAssignmentDao, never()).migrateProcessInstanceWithResult(anyString(), anyString());
    }

    /**
     * An exception partway through the migration itself counts as an attempt, so a migration that
     * keeps throwing stops being retried once the cap is reached.
     */
    @Test
    public void testExceptionDuringTheMigrationCountsAnAttempt() throws Exception {
        writeIntent(validIntent());
        when(appService.workflowAssignmentDao.getMigrateProcessInstances("testApp#1")).thenThrow(new IllegalStateException("Connection refused"));

        appService.resumeInterruptedProcessMigrations();

        assertTrue(writtenIntent().contains("\"attempt\":1"), "the attempt must be recorded, was: " + writtenIntent());
        assertTrue(appService.released);
    }

    /**
     * Failing to look the app up happens before anything is touched -- most likely the database is
     * not reachable yet -- so it is retried shortly and not counted.
     */
    @Test
    public void testFailedChecksAreDeferredWithoutCountingAnAttempt() throws Exception {
        writeIntent(validIntent());
        appService.appDefinitionFailure = new IllegalStateException("Connection refused");

        assertTrue(appService.resumeInterruptedProcessMigrations());

        assertFalse(writtenIntent().contains("\"attempt\""));
        verify(appService.workflowAssignmentDao, never()).getMigrateProcessInstances(anyString());
    }

    /**
     * Likewise when the deployment check cannot be completed: a transient failure must not exhaust
     * the retries of a migration whose target is actually deployed.
     */
    @Test
    public void testUnverifiableTargetIsDeferredWithoutCountingAnAttempt() throws Exception {
        writeIntent(validIntent());
        when(appService.workflowAssignmentDao.isProcessVersionDeployed("testApp", "2")).thenThrow(new IllegalStateException("Session is closed"));

        assertTrue(appService.resumeInterruptedProcessMigrations());

        verify(appService.workflowAssignmentDao, never()).getMigrateProcessInstances(anyString());
        assertFalse(writtenIntent().contains("\"attempt\""), "no attempt may be counted, was: " + writtenIntent());
    }

    /**
     * An app linked to a version whose design is gone goes back to the version its instances are
     * on: the design it pointed to cannot be run, nothing is aborted, and the record then has
     * nothing left to do.
     */
    @Test
    public void testAppOnAnUndeployedVersionIsLinkedBack() throws Exception {
        writeIntent(validIntent());
        notDeployed("2");
        instancesRemaining("proc-a", "proc-b");

        assertTrue(appService.resumeInterruptedProcessMigrations());
        verify(appService.packageDefinitionDao, times(1)).linkPackageVersion("testApp", 1L, 1L);
        verifyNoInstanceTouched();

        assertFalse(appService.resumeInterruptedProcessMigrations());
        verifyNoInstanceTouched();
        assertFalse(Files.exists(intentPath()));
        assertFalse(Files.exists(setAsidePath()));
    }

    /**
     * Linked on to a later version whose design is gone, the app goes to the version the migration
     * was moving to when that one is still there, and the instances follow it forward.
     */
    @Test
    public void testAppOnAnUndeployedLaterVersionGoesToTheRecordedVersion() throws Exception {
        writeIntent(validIntent());
        setCurrentPackageVersion(4L);
        notDeployed("4");
        instancesRemaining("proc-a");
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.MIGRATED);

        assertTrue(appService.resumeInterruptedProcessMigrations());
        verify(appService.packageDefinitionDao, times(1)).linkPackageVersion("testApp", 1L, 2L);

        assertFalse(appService.resumeInterruptedProcessMigrations());
        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-a", "2");
        assertFalse(Files.exists(intentPath()));
    }

    /**
     * With no design left for the app to go to, nothing is migrated or aborted, and the record is
     * set aside for an operator.
     */
    @Test
    public void testAppOnAnUndeployedVersionWithNoVersionToGoToIsSetAside() throws Exception {
        writeIntent(validIntent());
        notDeployed("1");
        notDeployed("2");
        instancesRemaining("proc-a", "proc-b");

        assertFalse(appService.resumeInterruptedProcessMigrations());

        verifyNotLinked();
        verifyNoInstanceTouched();
        assertFalse(Files.exists(intentPath()));
        assertTrue(Files.exists(setAsidePath()));
    }

    /**
     * On another node a deploy that has not reached this server yet looks the same, so nothing
     * changes for an intent written since this server started.
     */
    @Test
    public void testUndeployedVersionOfThisServerRunIsNotLinked() throws Exception {
        String intent = intentOfThisServerRun();
        writeIntent(intent);
        notDeployed("2");

        assertFalse(appService.resumeInterruptedProcessMigrations());

        verifyNotLinked();
        assertEquals(intent, writtenIntent());
    }

    /**
     * Instances are never moved to an older version: any at an activity it does not have would be
     * aborted. They stay where they are, and the record goes to an operator.
     */
    @Test
    public void testInstancesAreNotMovedToAnOlderVersion() throws Exception {
        writeIntent(intentMoving("5", "6"));
        setCurrentPackageVersion(2L);
        when(appService.workflowAssignmentDao.getMigrateProcessInstances("testApp#5")).thenReturn(Arrays.asList("proc-a"));

        assertFalse(appService.resumeInterruptedProcessMigrations());

        verifyNotLinked();
        verifyNoInstanceTouched();
        assertFalse(Files.exists(intentPath()));
        assertTrue(Files.exists(setAsidePath()));
    }

    /**
     * With no instance on the version it would move off, the record has nothing left to protect.
     */
    @Test
    public void testOlderVersionWithNoInstancesDiscardsTheIntent() throws Exception {
        writeIntent(intentMoving("5", "6"));
        setCurrentPackageVersion(2L);
        when(appService.workflowAssignmentDao.getMigrateProcessInstances("testApp#5")).thenReturn(Collections.<String>emptyList());

        assertFalse(appService.resumeInterruptedProcessMigrations());

        verifyNotLinked();
        verifyNoInstanceTouched();
        assertFalse(Files.exists(intentPath()));
        assertFalse(Files.exists(setAsidePath()));
    }

    @Test
    public void testFailedCheckOfAnOlderVersionIsTriedAgain() throws Exception {
        String intent = intentMoving("5", "6");
        writeIntent(intent);
        setCurrentPackageVersion(2L);
        when(appService.workflowAssignmentDao.getMigrateProcessInstances("testApp#5")).thenThrow(new RuntimeException("database unavailable"));

        assertTrue(appService.resumeInterruptedProcessMigrations());

        assertEquals(intent, writtenIntent());
        assertFalse(Files.exists(setAsidePath()));
    }

    /**
     * As text, version 10 would sort before version 9 and the migration would be refused.
     */
    @Test
    public void testVersionsCompareAsNumbers() throws Exception {
        writeIntent(intentMoving("9", "10"));
        setCurrentPackageVersion(10L);
        when(appService.workflowAssignmentDao.getMigrateProcessInstances("testApp#9")).thenReturn(Arrays.asList("proc-a"));
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.MIGRATED);

        assertFalse(appService.resumeInterruptedProcessMigrations());

        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-a", "10");
        assertFalse(Files.exists(intentPath()));
        assertFalse(Files.exists(setAsidePath()));
    }

    /**
     * Shark only assigns numbers, so anything else is damaged data a restart will not fix.
     */
    @Test
    public void testFromVersionThatIsNotANumberIsSetAside() throws Exception {
        writeIntent(intentMoving("abc", "2"));

        assertFalse(appService.resumeInterruptedProcessMigrations());

        verifyNotLinked();
        verifyNoInstanceTouched();
        assertFalse(Files.exists(intentPath()));
        assertTrue(Files.exists(setAsidePath()));
    }

    /**
     * A migration that keeps failing is eventually given up on rather than re-walking every
     * instance on every single startup. Its record is set aside, not deleted, so an operator can
     * see what was left and rename it back to retry.
     */
    @Test
    public void testResumeGivesUpAfterRepeatedAttemptsAndSetsTheIntentAside() throws Exception {
        writeIntent("{\"appId\":\"testApp\",\"appVersion\":\"1\",\"packageId\":\"testApp\","
                + "\"fromVersion\":\"1\",\"toVersion\":\"2\",\"node\":\"\",\"attempt\":3}");

        appService.resumeInterruptedProcessMigrations();

        assertFalse(Files.exists(intentPath()), "an unwinnable migration must stop being retried");
        assertTrue(Files.exists(setAsidePath()));
        verify(appService.workflowAssignmentDao, never()).getMigrateProcessInstances(anyString());
    }

    /**
     * The intent set aside on giving up has its count started again, so that renaming it back, as
     * the log says, has the next startup try it again rather than give up at once. It is otherwise
     * the record that was given up on, and the log still says how many attempts were made.
     */
    @Test
    public void testGivenUpIntentIsRetriedOnceRenamedBack() throws Exception {
        String givenUp = "{\"appId\":\"testApp\",\"appVersion\":\"1\",\"packageId\":\"testApp\","
                + "\"fromVersion\":\"1\",\"toVersion\":\"2\",\"startedAt\":1,\"node\":\"node-a\",\"attempt\":3}";
        writeIntent(givenUp);

        try (MockedStatic<LogUtil> log = mockStatic(LogUtil.class)) {
            appService.resumeInterruptedProcessMigrations();

            log.verify(() -> LogUtil.error(anyString(), isNull(), contains("Giving up on the interrupted process migration for testApp from version 1 after 3 attempts.")), times(1));
        }
        assertFalse(Files.exists(intentPath()));
        JSONObject setAside = new JSONObject(new String(Files.readAllBytes(setAsidePath()), StandardCharsets.UTF_8));
        assertEquals(0, setAside.getInt("attempt"));
        JSONObject original = new JSONObject(givenUp);
        for (String field : new String[] {"appId", "appVersion", "packageId", "fromVersion", "toVersion", "startedAt"}) {
            assertEquals(original.get(field).toString(), setAside.get(field).toString(), field);
        }
        verify(appService.workflowAssignmentDao, never()).getMigrateProcessInstances(anyString());

        //renamed back, and found by the next startup: a new service, as a new JVM has
        Files.move(setAsidePath(), intentPath());
        TestAppServiceImpl restarted = newAppService();
        restarted.appDef = appDef;
        when(restarted.workflowAssignmentDao.getMigrateProcessInstances("testApp#1")).thenReturn(Arrays.asList("proc-a"));
        when(restarted.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString())).thenReturn(ProcessMigrationResult.MIGRATED);
        assertFalse(restarted.resumeInterruptedProcessMigrations());

        verify(restarted.workflowAssignmentDao, times(1)).getMigrateProcessInstances("testApp#1");
        verify(restarted.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-a", "2");
        assertFalse(Files.exists(intentPath()));
        assertFalse(Files.exists(setAsidePath()));
    }

    /**
     * An instance that errors once is retried within the same attempt, and its success completes
     * the resume without using up an attempt.
     */
    @Test
    public void testInstanceThatErrorsOnceDoesNotCostAnAttempt() throws Exception {
        writeIntent(validIntent());
        instancesRemaining("proc-a");
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.ERROR, ProcessMigrationResult.MIGRATED);

        assertFalse(appService.resumeInterruptedProcessMigrations());

        assertFalse(Files.exists(intentPath()), "completed, so cleared");
        verify(appService.workflowAssignmentDao, times(2)).migrateProcessInstanceWithResult("proc-a", "2");
    }

    /**
     * Numbers where strings were written are accepted rather than wedging the record: getString
     * would throw on them, escape the method, and the record would be neither set aside nor
     * counted on every startup.
     */
    @Test
    public void testNumericFieldsResumeNormally() throws Exception {
        writeIntent("{\"appId\":\"testApp\",\"appVersion\":1,\"packageId\":\"testApp\","
                + "\"fromVersion\":1,\"toVersion\":2,\"node\":\"\"}");
        instancesRemaining("proc-a");
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.MIGRATED);

        appService.resumeInterruptedProcessMigrations();

        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-a", "2");
        assertFalse(Files.exists(intentPath()));
    }

    /**
     * A record with a blank required field cannot be resumed and is set aside.
     */
    @Test
    public void testBlankRequiredFieldIsSetAside() throws Exception {
        writeIntent("{\"appId\":\"testApp\",\"appVersion\":\"1\",\"packageId\":\"\","
                + "\"fromVersion\":\"1\",\"toVersion\":\"2\"}");

        appService.resumeInterruptedProcessMigrations();

        assertTrue(Files.exists(setAsidePath()));
        verify(appService.workflowAssignmentDao, never()).getMigrateProcessInstances(anyString());
    }

    /**
     * An intent that does not name an app version cannot be resumed safely -- the app definition
     * would resolve to the app's latest version -- so it is set aside.
     */
    @Test
    public void testIntentWithoutAppVersionIsSetAside() throws Exception {
        writeIntent("{\"appId\":\"testApp\",\"packageId\":\"testApp\",\"fromVersion\":\"1\",\"toVersion\":\"2\"}");

        appService.resumeInterruptedProcessMigrations();

        assertTrue(Files.exists(setAsidePath()));
        verify(appService.workflowAssignmentDao, never()).getMigrateProcessInstances(anyString());
    }

    /**
     * Two package migrations can be outstanding for the same app version at once: a 1->2 run
     * interrupted by a kill, then a 2->3 save before recovery gets to it. Keyed only by app
     * version, the second would overwrite the first and the instances still on version 1 would be
     * referenced by nothing.
     */
    @Test
    public void testIntentsForDifferentPackageVersionsCoexist() throws Exception {
        appService.recordProcessMigrationIntent(appDef, "testApp", 1L, 2L, "admin");
        appService.recordProcessMigrationIntent(appDef, "testApp", 2L, 3L, "admin");

        assertTrue(Files.exists(migrationDirectory.resolve("testApp_1_1.migration")), "the interrupted 1->2 intent must survive");
        assertTrue(Files.exists(migrationDirectory.resolve("testApp_1_2.migration")), "the new 2->3 intent must also exist");
    }

    /**
     * Both of those, left by an earlier run and resumed in either order, end with every instance on
     * the app's current version: neither is resumed towards the version it originally recorded.
     */
    @Test
    public void testOutstandingIntentsForOneAppAllEndOnTheCurrentVersion() throws Exception {
        setCurrentPackageVersion(3L);
        writeIntentOf("1", "1", "2");
        writeIntentOf("1", "2", "3");
        when(appService.workflowAssignmentDao.getMigrateProcessInstances("testApp#1")).thenReturn(Arrays.asList("proc-a"));
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.MIGRATED);

        appService.resumeInterruptedProcessMigrations();

        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-a", "3");
        verify(appService.workflowAssignmentDao, never()).migrateProcessInstanceWithResult("proc-a", "2");
        assertFalse(Files.exists(migrationDirectory.resolve("testApp_1_1.migration")));
        assertFalse(Files.exists(migrationDirectory.resolve("testApp_1_2.migration")), "its instances are already on the current version");
    }

    /**
     * The attempt counter is rewritten on the very file that was read, not on a path re-derived
     * from the app definition -- otherwise the counter never advances and the retry cap never
     * engages.
     */
    @Test
    public void testAttemptIsRecordedOnTheSameFile() throws Exception {
        writeIntent(validIntent());
        instancesRemaining("proc-a");
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.ERROR);

        appService.resumeInterruptedProcessMigrations();

        // exactly one sidecar, and it is the one we wrote
        int sidecars = 0;
        try (java.nio.file.DirectoryStream<Path> files = Files.newDirectoryStream(migrationDirectory, "*.migration")) {
            for (Path p : files) {
                sidecars++;
            }
        }
        assertEquals(1, sidecars);
        assertTrue(writtenIntent().contains("\"attempt\":1"), "the attempt must be recorded, was: " + writtenIntent());
    }

    /**
     * For as long as it runs, a resume is registered as a migration of that app, as a save's
     * migration is -- which keeps removeUnusedXpdl away from its versions -- and the entry is
     * removed again before the lock is released.
     */
    @Test
    public void testResumeIsRegisteredAsAMigrationWhileItRuns() throws Exception {
        writeIntent(validIntent());
        final Map<String, String> seen = new HashMap<String, String>();
        when(appService.workflowAssignmentDao.getMigrateProcessInstances("testApp#1")).thenAnswer(new Answer<Collection<String>>() {
            @Override
            public Collection<String> answer(InvocationOnMock invocation) {
                seen.putAll(appService.processMigration);
                return Collections.<String>emptyList();
            }
        });

        appService.resumeInterruptedProcessMigrations();

        assertEquals("2", seen.get(MIGRATION_KEY));
        assertFalse(appService.processMigration.containsKey(MIGRATION_KEY));
        assertTrue(appService.released);
    }

    /**
     * A deploy made while a resume runs re-targets it, and the re-targeted entry is still removed
     * afterwards. Left behind, it would make tryReleaseProcessUpdate believe a migration is still
     * running and never release the lock, blocking the Process Builder until a restart.
     */
    @Test
    public void testReTargetedResumeStillRemovesItsEntry() throws Exception {
        writeIntent(validIntent());
        instancesRemaining("proc-a", "proc-b");
        final String deployKey = TEST_PROFILE + "::testApp_1::2";
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString())).thenAnswer(new Answer<ProcessMigrationResult>() {
            @Override
            public ProcessMigrationResult answer(InvocationOnMock invocation) {
                // a deploy from version 2 to 3 lands while the resume is running
                appService.processMigration.put(deployKey, "3");
                return ProcessMigrationResult.MIGRATED;
            }
        });

        appService.resumeInterruptedProcessMigrations();

        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-b", "3");
        assertFalse(appService.processMigration.containsKey(MIGRATION_KEY), "the resume's own entry must be gone");
        assertEquals("3", appService.processMigration.get(deployKey), "the deploy's entry is not the resume's to remove");
    }

    /**
     * A finished resume removes its own entry before the unused versions are removed: left in
     * place, it would keep the version its instances have just moved off.
     */
    @Test
    public void testFinishedResumeDoesNotKeepTheVersionItMovedOff() throws Exception {
        writeIntent(validIntent());
        instancesRemaining("proc-a");
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.MIGRATED);

        appService.resumeInterruptedProcessMigrations();

        assertEquals(1, appService.removeUnusedXpdlCalls);
        assertFalse(appService.migrationsAtCleanup.containsKey(MIGRATION_KEY));
    }

    /**
     * The app's version is read again once the lock is held: a deploy that found the lock held
     * moves the app on regardless, and resuming towards the version read before would strand the
     * instances on one the app has already left. The next pass resumes towards where it is now.
     */
    @Test
    public void testVersionChangedWhileTakingTheLockIsResumedToTheNewVersion() throws Exception {
        writeIntent(validIntent());
        instancesRemaining("proc-a");
        when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                .thenReturn(ProcessMigrationResult.MIGRATED);
        appService.whileLocking = () -> setCurrentPackageVersion(3L);

        assertTrue(appService.resumeInterruptedProcessMigrations());

        verifyNoInstanceTouched();
        assertEquals(validIntent(), writtenIntent());
        assertTrue(appService.released, "the lock is not kept");

        appService.whileLocking = null;
        assertFalse(appService.resumeInterruptedProcessMigrations());

        verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-a", "3");
        verify(appService.workflowAssignmentDao, never()).migrateProcessInstanceWithResult("proc-a", "2");
        assertFalse(Files.exists(intentPath()));
    }

    /**
     * Two saves recorded for an app that then lost its row, such as an 8 to 9 migration still
     * pending when a 9 to 10 save was killed inside its version change. Intents are listed in no
     * particular order, and whichever comes first, the app is linked to the latest design and every
     * instance ends on it: linking to 9 first would take the app back from 10, and then discard the
     * 9 to 10 intent as having nothing to do.
     */
    @Test
    public void testTwoSavesOfAnAppThatLostItsRowEndOnTheLatestDesign() throws Exception {
        for (boolean olderFirst : new boolean[] {true, false}) {
            appService = newAppService();
            appService.appDef = appDef;
            noPackageRow();
            Path older = writeIntentOf("1", "8", "9");
            Path newer = writeIntentOf("1", "9", "10");
            when(appService.workflowAssignmentDao.getMigrateProcessInstances("testApp#8")).thenReturn(Arrays.asList("proc-a"));
            when(appService.workflowAssignmentDao.getMigrateProcessInstances("testApp#9")).thenReturn(Arrays.asList("proc-b"));
            when(appService.workflowAssignmentDao.migrateProcessInstanceWithResult(anyString(), anyString()))
                    .thenReturn(ProcessMigrationResult.MIGRATED);

            appService.resumeProcessMigration(olderFirst ? older : newer);
            appService.resumeProcessMigration(olderFirst ? newer : older);
            appService.resumeInterruptedProcessMigrations();

            String order = olderFirst ? "older first" : "newer first";
            verify(appService.packageDefinitionDao, times(1)).linkPackageVersion("testApp", 1L, 10L);
            verify(appService.packageDefinitionDao, times(1)).linkPackageVersion(anyString(), anyLong(), anyLong());
            verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-a", "10");
            verify(appService.workflowAssignmentDao, times(1)).migrateProcessInstanceWithResult("proc-b", "10");
            assertFalse(Files.exists(older), order);
            assertFalse(Files.exists(newer), order);
        }
    }

    /**
     * Only the app version's own saves count, and only those recorded before this server started:
     * another app version's design shares the package, another app's or another package's versions
     * are not this app's designs at all, and a save of this run may not have got as far as its
     * version change.
     */
    @Test
    public void testOnlyThisAppVersionsEarlierSavesDecideTheLink() throws Exception {
        noPackageRow();
        Path intent = writeIntentOf("1", "8", "9");
        writeIntentOf("2", "9", "12");
        Files.write(migrationDirectory.resolve("otherApp_1_9.migration"), ("{\"appId\":\"otherApp\",\"appVersion\":\"1\",\"packageId\":\"testApp\","
                + "\"fromVersion\":\"9\",\"toVersion\":\"13\",\"startedAt\":1}").getBytes(StandardCharsets.UTF_8));
        Files.write(migrationDirectory.resolve("testApp_1_7.migration"), ("{\"appId\":\"testApp\",\"appVersion\":\"1\",\"packageId\":\"otherPackage\","
                + "\"fromVersion\":\"7\",\"toVersion\":\"14\",\"startedAt\":1}").getBytes(StandardCharsets.UTF_8));
        Files.write(migrationDirectory.resolve("testApp_1_9.migration"), intentOfThisServerRun("9", "11").getBytes(StandardCharsets.UTF_8));

        assertTrue(appService.resumeProcessMigration(intent));

        verify(appService.packageDefinitionDao, times(1)).linkPackageVersion("testApp", 1L, 9L);
        verify(appService.packageDefinitionDao, times(1)).linkPackageVersion(anyString(), anyLong(), anyLong());
    }

    /**
     * A mapping save on an app version that lost its package row links it to what its own interrupted
     * saves were moving between, newest first, and only to a version that is deployed. A record of this
     * server run counts too: the question comes from a save, not from recovery.
     */
    @Test
    public void testRecordedProcessVersionIsTheNewestDeployedOneOfThisAppVersion() throws Exception {
        writeIntentOf("1", "3", "4");
        Files.write(migrationDirectory.resolve("testApp_1_4.migration"), intentOfThisServerRun("4", "5").getBytes(StandardCharsets.UTF_8));
        notDeployed("5");

        assertEquals(Long.valueOf(4L), appService.findRecordedProcessVersion(appDef));
    }

    /**
     * Another app version's records, another app's, and records of another package name designs that
     * are not this app version's.
     */
    @Test
    public void testRecordedProcessVersionIgnoresOtherAppVersionsAndApps() throws Exception {
        writeIntentOf("2", "3", "4");
        Files.write(migrationDirectory.resolve("otherApp_1_3.migration"), ("{\"appId\":\"otherApp\",\"appVersion\":\"1\",\"packageId\":\"otherApp\","
                + "\"fromVersion\":\"3\",\"toVersion\":\"4\",\"startedAt\":1}").getBytes(StandardCharsets.UTF_8));
        Files.write(migrationDirectory.resolve("testApp_1_7.migration"), ("{\"appId\":\"testApp\",\"appVersion\":\"1\",\"packageId\":\"otherPackage\","
                + "\"fromVersion\":\"7\",\"toVersion\":\"8\",\"startedAt\":1}").getBytes(StandardCharsets.UTF_8));

        assertNull(appService.findRecordedProcessVersion(appDef));
        verify(appService.workflowAssignmentDao, never()).isProcessVersionDeployed(anyString(), anyString());
    }

    /**
     * A save interrupted before its new version was deployed leaves its instances, and the design they
     * run, on the version it was moving off.
     */
    @Test
    public void testRecordedProcessVersionFallsBackToTheVersionInstancesAreOn() throws Exception {
        writeIntentOf("1", "3", "4");
        notDeployed("4");

        assertEquals(Long.valueOf(3L), appService.findRecordedProcessVersion(appDef));
    }

    /**
     * No record means no answer, never a guess: not a set-aside record, which is not listed, and not a
     * file that cannot be read as one.
     */
    @Test
    public void testRecordedProcessVersionIsNullWithNoRecord() throws Exception {
        assertNull(appService.findRecordedProcessVersion(appDef));
        verify(appService.workflowAssignmentDao, never()).isProcessVersionDeployed(anyString(), anyString());

        Files.write(migrationDirectory.resolve("testApp_1_3.migration.failed"), intentMoving("3", "4").getBytes(StandardCharsets.UTF_8));
        assertNull(appService.findRecordedProcessVersion(appDef));

        Files.write(migrationDirectory.resolve("testApp_1_5.migration"), "not a record".getBytes(StandardCharsets.UTF_8));
        assertNull(appService.findRecordedProcessVersion(appDef));
    }

    /**
     * A killed save can leave its lock with no intent beside it, so recovery looks at the locks
     * themselves. A save is otherwise refused until the expiry.
     */
    @Test
    public void testOwnLeftoverLockIsClearedWithNoIntentBesideIt() throws Exception {
        Path lock = leftoverLock("node-a");

        appService.clearAbandonedProcessUpdateLocks();

        assertFalse(Files.exists(lock));
    }

    /**
     * What counts is who holds the lock, not who wrote the intent: after this node died, a peer may
     * have reclaimed the lock and be resuming this very migration.
     */
    @Test
    public void testPeersLockIsKeptEvenWhenTheIntentNamesThisNode() throws Exception {
        Path lock = leftoverLock("node-b");
        writeIntent(intentFromNode("node-a"));

        appService.clearAbandonedProcessUpdateLocks();
        appService.resumeInterruptedProcessMigrations();

        assertTrue(Files.exists(lock));
    }

    /** a lock file last touched long before this JVM started, as a killed run leaves it */
    private Path leftoverLock(String ownerNode) throws Exception {
        Path lock = migrationDirectory.resolve("testApp_1.lock");
        Files.write(lock, ("token-of-a-dead-jvm\n" + ownerNode + "\t" + PROCESS_CONTEXT + "\t123\t456").getBytes(StandardCharsets.UTF_8));
        Files.setLastModifiedTime(lock, FileTime.fromMillis(1000L));
        return lock;
    }

    /**
     * With no real user to resume under, the record carries no username at all rather than a
     * sentinel that recovery would replay as a non-existent directory user. It also carries no
     * profile: the sidecar already lives in that profile's directory.
     */
    @Test
    public void testIntentWithoutUserOmitsUsernameAndProfile() throws Exception {
        appService.recordProcessMigrationIntent(appDef, "testApp", 1L, 2L, null);

        assertFalse(writtenIntent().contains("\"username\""), writtenIntent());
        assertFalse(writtenIntent().contains("\"profile\""), writtenIntent());
    }

    /**
     * Nothing recorded means nothing to do, and no database access at all.
     */
    @Test
    public void testNoIntentsIsANoOp() throws Exception {
        assertFalse(appService.resumeInterruptedProcessMigrations());

        verify(appService.workflowAssignmentDao, never()).getMigrateProcessInstances(anyString());
    }

    /**
     * A migration writes its intent before it starts, so a kill at any later point leaves
     * something to resume from, and clears it when it finishes. The intent names the node that
     * wrote it.
     */
    @Test
    public void testIntentIsRecordedThenCleared() throws Exception {
        appService.recordProcessMigrationIntent(appDef, "testApp", 1L, 2L, "admin");
        assertTrue(Files.exists(intentPath()));

        String written = writtenIntent();
        assertTrue(written.contains("\"packageId\":\"testApp\""));
        assertTrue(written.contains("\"fromVersion\":\"1\""));
        assertTrue(written.contains("\"toVersion\":\"2\""));
        assertTrue(written.contains("\"node\":\"node-a\""), written);

        appService.clearProcessMigrationIntent(appDef, "1");
        assertFalse(Files.exists(intentPath()));
    }
}
