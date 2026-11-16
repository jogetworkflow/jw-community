package org.joget.apps.app.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.ResetCommand;
import org.eclipse.jgit.lib.ObjectId;
import org.joget.apps.app.dao.AppDefinitionDao;
import org.joget.apps.app.dao.BuilderDefinitionDaoImpl;
import org.joget.apps.app.dao.GitCommitHelper;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.BuilderDefinition;
import org.joget.apps.app.model.CustomBuilder;
import org.joget.apps.app.model.CustomBuilderCallback;
import org.joget.apps.app.model.ImportAppException;
import org.joget.apps.form.dao.FormDataDao;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.ResourceBundleUtil;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.fail;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

/**
 * Builder definitions imported by the cascading save in importAppDefinition must still go
 * through CustomBuilderCallback.addDefinition before their git files are written, as
 * BuilderDefinitionDaoImpl.add() does.
 */
public class AppServiceImplBuilderCallbackTest {

    private static final String MESSAGE_KEY = "console.app.import.error.builderCallback";

    private AppServiceImpl appService;
    private CustomBuilder callbackBuilder;
    private MockedStatic<CustomBuilderUtil> customBuilderUtil;
    private MockedStatic<BuilderDefinitionDaoImpl> builderDefinitionDao;
    private AppDefinition newAppDef;
    private BuilderDefinition api;
    private BuilderDefinition other;
    private BuilderDefinition table;
    private List<String> messageKeys;
    private List<Object[]> messageArgs;

    @BeforeEach
    public void setUp() {
        appService = new AppServiceImpl();
        appService.formDataDao = mock(FormDataDao.class);
        appService.appDefinitionDao = mock(AppDefinitionDao.class);

        callbackBuilder = mock(CustomBuilder.class, withSettings().extraInterfaces(CustomBuilderCallback.class));
        customBuilderUtil = Mockito.mockStatic(CustomBuilderUtil.class);
        customBuilderUtil.when(() -> CustomBuilderUtil.getBuilder("api")).thenReturn(callbackBuilder);
        builderDefinitionDao = Mockito.mockStatic(BuilderDefinitionDaoImpl.class);

        newAppDef = createAppDefinition();
        api = (BuilderDefinition) newAppDef.getBuilderDefinitionList().toArray()[0];
        other = (BuilderDefinition) newAppDef.getBuilderDefinitionList().toArray()[1];
        table = (BuilderDefinition) newAppDef.getBuilderDefinitionList().toArray()[2];

        messageKeys = new ArrayList<>();
        messageArgs = new ArrayList<>();
    }

    @AfterEach
    public void tearDown() {
        // static mocks are bound to the thread, close both even if one fails
        try {
            if (builderDefinitionDao != null) {
                builderDefinitionDao.close();
            }
        } finally {
            if (customBuilderUtil != null) {
                customBuilderUtil.close();
            }
        }
    }

    @Test
    public void testCallbackRunsBeforeGitWrite() {
        List<String> calls = new ArrayList<>();
        doAnswer(invocation -> {
            calls.add("callback " + ((BuilderDefinition) invocation.getArgument(0)).getId());
            return null;
        }).when((CustomBuilderCallback) callbackBuilder).addDefinition(any(BuilderDefinition.class));
        builderDefinitionDao.when(() -> BuilderDefinitionDaoImpl.addToGit(any(BuilderDefinition.class))).thenAnswer(invocation -> {
            calls.add("git " + ((BuilderDefinition) invocation.getArgument(0)).getId());
            return null;
        });
        when(appService.formDataDao.loadWithoutTransaction(anyString(), anyString(), anyString())).thenAnswer(invocation -> {
            calls.add("table " + invocation.getArgument(0));
            return null;
        });

        appService.runBuilderDefinitionCallbacks(newAppDef);

        assertEquals(Arrays.asList("callback API-1", "git API-1", "git other-1", "git app_fd_custom1", "table custom1"), calls);
    }

    @Test
    public void testGitWriteSeesChangesMadeByCallback() {
        doAnswer(invocation -> {
            ((BuilderDefinition) invocation.getArgument(0)).setId("API-2");
            return null;
        }).when((CustomBuilderCallback) callbackBuilder).addDefinition(api);

        appService.runBuilderDefinitionCallbacks(newAppDef);

        ArgumentCaptor<BuilderDefinition> captor = ArgumentCaptor.forClass(BuilderDefinition.class);
        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(captor.capture()), times(3));
        assertEquals("API-2", captor.getAllValues().get(0).getId());
    }

    @Test
    public void testCallbackMayRemoveAndReAddItsDefinition() {
        // the API Builder takes the definition out of the app's list and adds it again when it
        // regenerates the id
        doAnswer(invocation -> {
            BuilderDefinition def = invocation.getArgument(0);
            newAppDef.getBuilderDefinitionList().remove(def);
            newAppDef.getBuilderDefinitionList().add(def);
            return null;
        }).when((CustomBuilderCallback) callbackBuilder).addDefinition(api);

        appService.runBuilderDefinitionCallbacks(newAppDef);

        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(api));
        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(other));
        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(table));
    }

    @Test
    public void testCallbackMayReplaceTheAppCollections() {
        // as when AppDefinitionDaoImpl.updateDateModified refreshes newAppDef on DX 9
        doAnswer(invocation -> {
            Collection<BuilderDefinition> old = newAppDef.getBuilderDefinitionList();
            newAppDef.setBuilderDefinitionList(new ArrayList<>(old));
            old.clear();
            return null;
        }).when((CustomBuilderCallback) callbackBuilder).addDefinition(api);

        appService.runBuilderDefinitionCallbacks(newAppDef);

        ArgumentCaptor<BuilderDefinition> captor = ArgumentCaptor.forClass(BuilderDefinition.class);
        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(captor.capture()), times(3));
        assertEquals(Arrays.asList(api, other, table), captor.getAllValues());
        verify(appService.formDataDao).loadWithoutTransaction("custom1", "custom1", "xyz123");
    }

    @Test
    public void testCustomFormDataTableIsInitializedBestEffort() {
        when(appService.formDataDao.loadWithoutTransaction("custom1", "custom1", "xyz123")).thenThrow(new RuntimeException("table error"));

        appService.runBuilderDefinitionCallbacks(newAppDef);

        verify(appService.formDataDao).loadWithoutTransaction("custom1", "custom1", "xyz123");
        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(table));
    }

    @Test
    public void testCallbackFailureRollsBackImport() {
        // type and id come from the imported zip and are escaped for the html error page
        api.setType("api<b>&");
        api.setId("API-<i>&1");
        customBuilderUtil.when(() -> CustomBuilderUtil.getBuilder("api<b>&")).thenReturn(callbackBuilder);
        doThrow(new RuntimeException("callback error")).when((CustomBuilderCallback) callbackBuilder).addDefinition(api);
        when(appService.appDefinitionDao.findByVersion(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(Collections.<AppDefinition>emptyList());

        ImportAppException e = runAndExpectFailure(true, null);

        assertEquals("builder callback failed", e.getMessage());
        assertEquals("callback error", e.getCause().getMessage());
        assertEquals(Arrays.asList(MESSAGE_KEY), messageKeys);
        assertArrayEquals(new Object[]{"api&lt;b&gt;&amp;", "API-&lt;i&gt;&amp;1", ""}, messageArgs.get(0));
        assertEquals(0, e.getCause().getSuppressed().length);
        verify(appService.appDefinitionDao, times(1)).delete(newAppDef);
        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(any(BuilderDefinition.class)), never());
        verify(appService.formDataDao, never()).loadWithoutTransaction(anyString(), anyString(), anyString());
    }

    @Test
    public void testCallbackFailureWithFailedDelete() {
        RuntimeException deleteError = new RuntimeException("delete error");
        doThrow(new RuntimeException("callback error")).when((CustomBuilderCallback) callbackBuilder).addDefinition(api);
        when(appService.appDefinitionDao.findByVersion(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(Collections.<AppDefinition>emptyList());
        doThrow(deleteError).when(appService.appDefinitionDao).delete(any(AppDefinition.class));

        ImportAppException e = runAndExpectFailure(true, null);

        assertEquals(Arrays.asList(MESSAGE_KEY), messageKeys);
        assertArrayEquals(new Object[]{"api", "API-1", " (Failed to rollback, unable to delete AppDefinition)"}, messageArgs.get(0));
        assertEquals("callback error", e.getCause().getMessage());
        assertEquals(1, e.getCause().getSuppressed().length);
        assertSame(deleteError, e.getCause().getSuppressed()[0]);
    }

    @Test
    public void testCallbackLinkageErrorRollsBackImport() {
        // e.g. a builder plugin compiled against classes this platform version does not have
        NoClassDefFoundError linkageError = new NoClassDefFoundError("missing class");
        doThrow(linkageError).when((CustomBuilderCallback) callbackBuilder).addDefinition(api);
        when(appService.appDefinitionDao.findByVersion(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(Collections.<AppDefinition>emptyList());

        ImportAppException e = runAndExpectFailure(true, null);

        assertSame(linkageError, e.getCause());
        assertEquals(Arrays.asList(MESSAGE_KEY), messageKeys);
        assertArrayEquals(new Object[]{"api", "API-1", ""}, messageArgs.get(0));
        verify(appService.appDefinitionDao, times(1)).delete(newAppDef);
        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(any(BuilderDefinition.class)), never());
    }

    @Test
    public void testGitWriteFailureRollsBackImport() {
        RuntimeException gitError = new RuntimeException("git error");
        builderDefinitionDao.when(() -> BuilderDefinitionDaoImpl.addToGit(other)).thenThrow(gitError);
        when(appService.appDefinitionDao.findByVersion(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(Collections.<AppDefinition>emptyList());

        ImportAppException e = runAndExpectFailure(true, null);

        assertSame(gitError, e.getCause());
        assertEquals(Arrays.asList(MESSAGE_KEY), messageKeys);
        assertArrayEquals(new Object[]{"other", "other-1", ""}, messageArgs.get(0));
        verify(appService.appDefinitionDao, times(1)).delete(newAppDef);
        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(api));
        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(table), never());
        verify(appService.formDataDao, never()).loadWithoutTransaction(anyString(), anyString(), anyString());
    }

    @Test
    public void testRollbackDeletesTheReFetchedAppDefinition() {
        AppDefinition fetched = createAppDefinition();
        doThrow(new RuntimeException("callback error")).when((CustomBuilderCallback) callbackBuilder).addDefinition(api);
        when(appService.appDefinitionDao.findByVersion("testApp", "testApp", 1L, null, null, null, null, null)).thenReturn(Arrays.asList(fetched));

        runAndExpectFailure(true, null);

        verify(appService.appDefinitionDao, times(1)).delete(same(fetched));
        verify(appService.appDefinitionDao, never()).delete(same(newAppDef));
    }

    @Test
    public void testRollbackReportsFailedGitReset() throws Exception {
        GitCommitHelper gch = mock(GitCommitHelper.class);
        Git git = mock(Git.class, RETURNS_DEEP_STUBS);
        when(gch.getGit()).thenReturn(git);
        when(git.getRepository().resolve("HEAD")).thenReturn(ObjectId.zeroId());
        when(git.reset().setMode(ResetCommand.ResetType.HARD).setRef("HEAD").call()).thenThrow(new RuntimeException("reset error"));
        doThrow(new RuntimeException("callback error")).when((CustomBuilderCallback) callbackBuilder).addDefinition(api);
        when(appService.appDefinitionDao.findByVersion(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(Collections.<AppDefinition>emptyList());

        runAndExpectFailure(false, gch);

        // the commit message is cleared before the reset, so a failed reset cannot commit the import
        verify(gch).setCommitMessage(null);
        verify(appService.appDefinitionDao, times(1)).delete(newAppDef);
        assertEquals(" (Failed to rollback, unable to reset Git)", messageArgs.get(0)[2]);
    }

    @Test
    public void testRollbackSkipsGitResetWithoutCommit() throws Exception {
        GitCommitHelper gch = mock(GitCommitHelper.class);
        Git git = mock(Git.class, RETURNS_DEEP_STUBS);
        when(gch.getGit()).thenReturn(git);
        when(git.getRepository().resolve("HEAD")).thenReturn(null);
        doThrow(new RuntimeException("callback error")).when((CustomBuilderCallback) callbackBuilder).addDefinition(api);
        when(appService.appDefinitionDao.findByVersion(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(Collections.<AppDefinition>emptyList());

        runAndExpectFailure(false, gch);

        verify(gch).setCommitMessage(null);
        verify(git, never()).reset();
        verify(appService.appDefinitionDao, times(1)).delete(newAppDef);
        assertEquals("", messageArgs.get(0)[2]);
    }

    @Test
    public void testRollbackResetsGitWithCommit() throws Exception {
        GitCommitHelper gch = mock(GitCommitHelper.class);
        Git git = mock(Git.class, RETURNS_DEEP_STUBS);
        when(gch.getGit()).thenReturn(git);
        when(git.getRepository().resolve("HEAD")).thenReturn(ObjectId.zeroId());
        doThrow(new RuntimeException("callback error")).when((CustomBuilderCallback) callbackBuilder).addDefinition(api);
        when(appService.appDefinitionDao.findByVersion(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(Collections.<AppDefinition>emptyList());

        runAndExpectFailure(false, gch);

        verify(gch).setCommitMessage(null);
        verify(git.reset().setMode(ResetCommand.ResetType.HARD).setRef("HEAD")).call();
        verify(appService.appDefinitionDao, times(1)).delete(newAppDef);
        assertEquals("", messageArgs.get(0)[2]);
    }

    @Test
    public void testRollbackReportsFailedGitResetAndDelete() throws Exception {
        GitCommitHelper gch = mock(GitCommitHelper.class);
        Git git = mock(Git.class, RETURNS_DEEP_STUBS);
        when(gch.getGit()).thenReturn(git);
        when(git.getRepository().resolve("HEAD")).thenReturn(ObjectId.zeroId());
        when(git.reset().setMode(ResetCommand.ResetType.HARD).setRef("HEAD").call()).thenThrow(new RuntimeException("reset error"));
        doThrow(new RuntimeException("callback error")).when((CustomBuilderCallback) callbackBuilder).addDefinition(api);
        when(appService.appDefinitionDao.findByVersion(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(Collections.<AppDefinition>emptyList());
        doThrow(new RuntimeException("delete error")).when(appService.appDefinitionDao).delete(any(AppDefinition.class));

        runAndExpectFailure(false, gch);

        assertEquals(" (Failed to rollback, unable to reset Git; Failed to rollback, unable to delete AppDefinition)", messageArgs.get(0)[2]);
    }

    @Test
    public void testCustomFormDataTableWithoutPrefixIsSkipped() {
        // FormDataDaoImpl only reads custom table definitions by "app_fd_" + table name; the
        // substring of a shorter id used to throw after the callback and the git write
        table.setId("rvt");
        List<String> calls = new ArrayList<>();
        builderDefinitionDao.when(() -> BuilderDefinitionDaoImpl.addToGit(any(BuilderDefinition.class))).thenAnswer(invocation -> {
            calls.add("git " + ((BuilderDefinition) invocation.getArgument(0)).getId());
            return null;
        });

        try (MockedStatic<LogUtil> logUtil = Mockito.mockStatic(LogUtil.class)) {
            appService.runBuilderDefinitionCallbacks(newAppDef);
            logUtil.verify(() -> LogUtil.warn(eq(AppServiceImpl.class.getName()), contains("rvt")));
        }

        assertEquals(Arrays.asList("git API-1", "git other-1", "git rvt"), calls);
        verify(appService.formDataDao, never()).loadWithoutTransaction(anyString(), anyString(), anyString());
    }

    @Test
    public void testCustomFormDataTableWithBarePrefixIsSkipped() {
        // an id of exactly "app_fd_" would create a table named "app_fd_"
        table.setId("app_fd_");

        try (MockedStatic<LogUtil> logUtil = Mockito.mockStatic(LogUtil.class)) {
            appService.runBuilderDefinitionCallbacks(newAppDef);
            logUtil.verify(() -> LogUtil.warn(eq(AppServiceImpl.class.getName()), contains("app_fd_")));
        }

        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(table));
        verify(appService.formDataDao, never()).loadWithoutTransaction(anyString(), anyString(), anyString());
    }

    @Test
    public void testCustomFormDataTableIsInitializedOutsideTheImportTransaction() {
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        TransactionStatus status = mock(TransactionStatus.class);
        when(transactionManager.getTransaction(any())).thenReturn(status);
        appService.transactionManager = transactionManager;

        appService.runBuilderDefinitionCallbacks(newAppDef);

        // the dummy load must not join the import transaction: a failing load would mark it
        // rollback-only although the failure is caught
        ArgumentCaptor<TransactionDefinition> definition = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactionManager).getTransaction(definition.capture());
        assertEquals(TransactionDefinition.PROPAGATION_NOT_SUPPORTED, definition.getValue().getPropagationBehavior());
        verify(appService.formDataDao).loadWithoutTransaction("custom1", "custom1", "xyz123");
        verify(transactionManager).commit(status);
    }

    @Test
    public void testCustomFormDataTableFailureIsRolledBackOutsideTheImportTransaction() {
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        TransactionStatus status = mock(TransactionStatus.class);
        when(transactionManager.getTransaction(any())).thenReturn(status);
        appService.transactionManager = transactionManager;
        when(appService.formDataDao.loadWithoutTransaction("custom1", "custom1", "xyz123")).thenThrow(new RuntimeException("table error"));

        appService.runBuilderDefinitionCallbacks(newAppDef);

        verify(transactionManager).rollback(status);
        verify(transactionManager, never()).commit(any());
        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(table));
    }

    /**
     * Runs the callbacks with the static AppDevUtil and ResourceBundleUtil mocked, records the
     * message lookups and returns the expected ImportAppException.
     */
    private ImportAppException runAndExpectFailure(boolean gitDisabled, GitCommitHelper gch) {
        try (MockedStatic<AppDevUtil> appDevUtil = Mockito.mockStatic(AppDevUtil.class);
                MockedStatic<ResourceBundleUtil> resourceBundleUtil = Mockito.mockStatic(ResourceBundleUtil.class)) {
            appDevUtil.when(AppDevUtil::isGitDisabled).thenReturn(gitDisabled);
            appDevUtil.when(() -> AppDevUtil.getGitCommitHelper(newAppDef)).thenReturn(gch);
            resourceBundleUtil.when(() -> ResourceBundleUtil.getMessage(anyString(), any(Object[].class))).thenAnswer(invocation -> {
                messageKeys.add(invocation.getArgument(0));
                messageArgs.add(invocation.getArgument(1));
                return "builder callback failed";
            });

            appService.runBuilderDefinitionCallbacks(newAppDef);
            fail("ImportAppException expected");
            return null;
        } catch (ImportAppException e) {
            return e;
        }
    }

    private AppDefinition createAppDefinition() {
        AppDefinition appDef = new AppDefinition();
        appDef.setAppId("testApp");
        appDef.setId("testApp");
        appDef.setVersion(1L);

        Collection<BuilderDefinition> builderDefinitions = new ArrayList<>();
        builderDefinitions.add(createBuilderDefinition(appDef, "API-1", "api"));
        builderDefinitions.add(createBuilderDefinition(appDef, "other-1", "other"));
        builderDefinitions.add(createBuilderDefinition(appDef, "app_fd_custom1", "formdata_table"));
        appDef.setBuilderDefinitionList(builderDefinitions);
        return appDef;
    }

    private BuilderDefinition createBuilderDefinition(AppDefinition appDef, String id, String type) {
        BuilderDefinition def = new BuilderDefinition();
        def.setAppDefinition(appDef);
        def.setId(id);
        def.setType(type);
        def.setJson("{\"properties\":{\"id\":\"" + id + "\"}}");
        return def;
    }
}
