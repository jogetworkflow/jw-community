package org.joget.apps.app.service;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.joget.apps.app.dao.AppDefinitionDao;
import org.joget.apps.app.dao.BuilderDefinitionDaoImpl;
import org.joget.apps.app.dao.FormDefinitionDao;
import org.joget.apps.app.dao.FormDefinitionDaoImpl;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.BuilderDefinition;
import org.joget.apps.app.model.CustomBuilder;
import org.joget.apps.app.model.CustomBuilderCallback;
import org.joget.apps.app.model.FormDefinition;
import org.joget.apps.app.model.ImportAppException;
import org.joget.apps.form.dao.FormDataDao;
import org.joget.apps.form.service.CustomFormDataTableUtil;
import org.joget.commons.util.ResourceBundleUtil;
import org.joget.workflow.util.WorkflowUtil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;
import org.simpleframework.xml.core.Persister;
import org.simpleframework.xml.transform.RegistryMatcher;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.NoTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.interceptor.MatchAlwaysTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.interceptor.TransactionInterceptor;

/**
 * importAppDefinition as a whole, with the DAOs mocked: the builder callbacks run after the
 * cascading save and before the git writes, a failing callback or form data table rolls the
 * imported version back, also when the callback's database work failed without an exception
 * reaching the import, the form data tables are initialized outside the import transaction,
 * and custom form data table definitions with an unusable id are skipped.
 * The same file runs on DX 8 and DX 9. Where the two imports differ (DX 9 saves a bare app
 * version first and deploys the workflow package before the cascading save; DX 8 reloads the
 * app afterwards) the order assertions name both sequences.
 */
public class AppServiceImplImportTest {

    private static final String APP_ID = "testApp";

    private AppServiceImpl appService;
    private PlatformTransactionManager transactionManager;
    private TransactionStatus transactionStatus;
    private CustomBuilder callbackBuilder;
    private MockedStatic<CustomBuilderUtil> customBuilderUtil;
    private MockedStatic<BuilderDefinitionDaoImpl> builderDefinitionDao;
    private MockedStatic<FormDefinitionDaoImpl> formDefinitionDaoImpl;
    private MockedStatic<AppDevUtil> appDevUtil;
    private MockedStatic<WorkflowUtil> workflowUtil;
    private MockedStatic<ResourceBundleUtil> resourceBundleUtil;
    private List<String> calls;
    private List<String> messageKeys;
    private List<Object[]> messageArgs;
    private AppDefinition imported;
    private BuilderDefinition api;
    private BuilderDefinition other;

    @BeforeEach
    public void setUp() throws Exception {
        calls = new ArrayList<>();
        messageKeys = new ArrayList<>();
        messageArgs = new ArrayList<>();

        AppServiceImpl real = new AppServiceImpl();
        real.formDataDao = mock(FormDataDao.class);
        when(real.formDataDao.loadWithoutTransaction(anyString(), anyString(), anyString())).thenAnswer(invocation -> {
            calls.add("table " + invocation.getArgument(0));
            return null;
        });
        real.formDefinitionDao = mock(FormDefinitionDao.class);
        // DX 9 clears a form column cache in its form loop; DX 8 has no such field
        mockFieldIfPresent(real, "formColumnCache");
        // DX 8 persists with one cascading saveOrUpdate; DX 9 with an early saveOrUpdate and then
        // saveOrUpdateAndReturn, which DX 8's AppDefinitionDao does not have, hence an answer
        // instead of stubs
        real.appDefinitionDao = mock(AppDefinitionDao.class, invocation -> {
            String name = invocation.getMethod().getName();
            if (name.startsWith("saveOrUpdate") && invocation.getArguments().length == 1 && invocation.getArgument(0) instanceof AppDefinition) {
                calls.add("save builders=" + size(((AppDefinition) invocation.getArgument(0)).getBuilderDefinitionList()));
                return invocation.getMethod().getReturnType() == void.class ? null : invocation.getArgument(0);
            }
            if (name.equals("delete")) {
                calls.add("delete");
                return null;
            }
            if (name.equals("findByVersion")) {
                calls.add("findByVersion");
                return Collections.<AppDefinition>emptyList();
            }
            return Mockito.RETURNS_DEFAULTS.answer(invocation);
        });
        transactionManager = mock(PlatformTransactionManager.class);
        transactionStatus = mock(TransactionStatus.class);
        when(transactionManager.getTransaction(any())).thenReturn(transactionStatus);
        real.transactionManager = transactionManager;
        appService = spy(real);

        // no app with this id exists yet
        doReturn(null).when(appService).getPublishedAppDefinition(APP_ID);
        doReturn(null).when(appService).loadAppDefinition(APP_ID, null);
        // DX 8 reloads the app at the end of the import
        AppDefinition reloaded = new AppDefinition();
        reloaded.setAppId(APP_ID);
        reloaded.setId(APP_ID);
        reloaded.setVersion(1L);
        doAnswer(invocation -> {
            calls.add("reload");
            return reloaded;
        }).when(appService).loadAppDefinition(APP_ID, "1");
        doAnswer(invocation -> {
            calls.add("deploy");
            return null;
        }).when(appService).deployWorkflowPackage(anyString(), anyString(), any(byte[].class), anyBoolean());

        callbackBuilder = mock(CustomBuilder.class, withSettings().extraInterfaces(CustomBuilderCallback.class));
        doAnswer(invocation -> {
            calls.add("callback " + ((BuilderDefinition) invocation.getArgument(0)).getId());
            return null;
        }).when((CustomBuilderCallback) callbackBuilder).addDefinition(any(BuilderDefinition.class));
        customBuilderUtil = Mockito.mockStatic(CustomBuilderUtil.class);
        customBuilderUtil.when(() -> CustomBuilderUtil.getBuilder("api")).thenReturn(callbackBuilder);
        builderDefinitionDao = Mockito.mockStatic(BuilderDefinitionDaoImpl.class);
        builderDefinitionDao.when(() -> BuilderDefinitionDaoImpl.addToGit(any(BuilderDefinition.class))).thenAnswer(invocation -> {
            calls.add("git " + ((BuilderDefinition) invocation.getArgument(0)).getId());
            return null;
        });
        formDefinitionDaoImpl = Mockito.mockStatic(FormDefinitionDaoImpl.class);
        appDevUtil = Mockito.mockStatic(AppDevUtil.class);
        appDevUtil.when(AppDevUtil::isGitDisabled).thenReturn(true);
        workflowUtil = Mockito.mockStatic(WorkflowUtil.class);
        workflowUtil.when(WorkflowUtil::getCurrentUsername).thenReturn("admin");
        resourceBundleUtil = Mockito.mockStatic(ResourceBundleUtil.class);
        resourceBundleUtil.when(() -> ResourceBundleUtil.getMessage(anyString(), any(Object[].class))).thenAnswer(invocation -> {
            messageKeys.add(invocation.getArgument(0));
            messageArgs.add(invocation.getArgument(1));
            return "import failed";
        });

        imported = new AppDefinition();
        imported.setAppId(APP_ID);
        imported.setId(APP_ID);
        imported.setName("Test App");
        Collection<BuilderDefinition> builderDefinitions = new ArrayList<>();
        api = builderDefinition("API-1", "api");
        other = builderDefinition("other-1", "other");
        builderDefinitions.add(api);
        builderDefinitions.add(other);
        imported.setBuilderDefinitionList(builderDefinitions);
    }

    @AfterEach
    public void tearDown() {
        // static mocks are bound to the thread, close every one even if another fails
        for (MockedStatic<?> mockedStatic : Arrays.<MockedStatic<?>>asList(resourceBundleUtil, workflowUtil, appDevUtil, formDefinitionDaoImpl, builderDefinitionDao, customBuilderUtil)) {
            try {
                if (mockedStatic != null) {
                    mockedStatic.close();
                }
            } catch (RuntimeException e) {
                // keep closing the others
            }
        }
    }

    @Test
    public void testCallbacksRunAfterTheCascadingSaveAndBeforeTheGitWrites() throws Exception {
        appService.importAppDefinition(imported, 1L, null);

        assertOrder(Arrays.asList("save builders=2", "callback API-1", "git API-1", "git other-1", "reload"),
                Arrays.asList("save builders=null", "save builders=2", "callback API-1", "git API-1", "git other-1"));
        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(api), times(1));
        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(other), times(1));
    }

    @Test
    public void testImportedBuilderDefinitionsAreDateStamped() throws Exception {
        appService.importAppDefinition(imported, 1L, null);

        // DX 8 always stamped them; DX 9 restored it with #2413
        assertNotNull(api.getDateCreated());
        assertNotNull(api.getDateModified());
    }

    @Test
    public void testWorkflowPackageIsDeployedAfterTheCallbacksOrBeforeTheCascadingSave() throws Exception {
        appService.importAppDefinition(imported, 1L, new byte[]{1});

        // DX 8 deploys after the callbacks; DX 9 before the cascading save, so a rolled back
        // import leaves the deployed package behind there (documented limitation)
        assertOrder(Arrays.asList("save builders=2", "callback API-1", "git API-1", "git other-1", "deploy", "reload"),
                Arrays.asList("save builders=null", "deploy", "save builders=2", "callback API-1", "git API-1", "git other-1"));
    }

    @Test
    public void testCallbackFailureRollsBackTheImport() throws Exception {
        RuntimeException callbackError = new RuntimeException("callback error");
        doThrow(callbackError).when((CustomBuilderCallback) callbackBuilder).addDefinition(api);

        try {
            appService.importAppDefinition(imported, 1L, null);
            fail("ImportAppException expected");
        } catch (ImportAppException e) {
            assertSame(callbackError, e.getCause());
        }

        assertEquals(Arrays.asList("console.app.import.error.builderCallback"), messageKeys);
        assertTrue(calls.contains("delete"), calls.toString());
        assertFalse(calls.contains("reload"), calls.toString());
        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(any(BuilderDefinition.class)), never());
    }

    @Test
    public void testFormDataTablesAreInitializedOutsideTheImportTransaction() throws Exception {
        imported.setFormDefinitionList(Arrays.asList(formDefinition("form1", "t1")));

        appService.importAppDefinition(imported, 1L, null);

        assertOrder(Arrays.asList("save builders=2", "table t1", "callback API-1", "git API-1", "git other-1", "reload"),
                Arrays.asList("save builders=null", "save builders=2", "table t1", "callback API-1", "git API-1", "git other-1"));
        // a load that failed inside the import transaction would mark it rollback-only
        ArgumentCaptor<TransactionDefinition> definition = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactionManager).getTransaction(definition.capture());
        assertEquals(TransactionDefinition.PROPAGATION_NOT_SUPPORTED, definition.getValue().getPropagationBehavior());
        verify(transactionManager).commit(transactionStatus);
        verify(transactionManager, never()).rollback(any());
    }

    @Test
    public void testFormDataTableFailureRollsBackTheImport() throws Exception {
        imported.setFormDefinitionList(Arrays.asList(formDefinition("form1", "t1")));
        RuntimeException tableError = new RuntimeException("table error");
        when(appService.formDataDao.loadWithoutTransaction("t1", "t1", "xyz123")).thenThrow(tableError);

        try {
            appService.importAppDefinition(imported, 1L, null);
            fail("ImportAppException expected");
        } catch (ImportAppException e) {
            assertSame(tableError, e.getCause());
        }

        assertEquals(Arrays.asList("console.app.import.error.createTable"), messageKeys);
        assertEquals("t1", messageArgs.get(0)[0]);
        assertTrue(calls.contains("delete"), calls.toString());
        assertFalse(calls.contains("callback API-1"), calls.toString());
        // the failure only rolled back the load's own transaction
        verify(transactionManager).rollback(transactionStatus);
        verify(transactionManager, never()).commit(any());
    }

    @Test
    public void testCustomFormDataTableFailureDoesNotFailTheImport() throws Exception {
        BuilderDefinition table = builderDefinition("app_fd_custom1", CustomFormDataTableUtil.TYPE);
        imported.getBuilderDefinitionList().add(table);
        when(appService.formDataDao.loadWithoutTransaction("custom1", "custom1", "xyz123")).thenThrow(new RuntimeException("table error"));

        AppDefinition result = appService.importAppDefinition(imported, 1L, null);

        assertNotNull(result);
        assertFalse(calls.contains("delete"), calls.toString());
        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(table), times(1));
        verify(transactionManager).rollback(transactionStatus);
    }

    @Test
    public void testCustomFormDataTableWithBarePrefixIsNotInitialized() throws Exception {
        // the id must be "app_fd_" + table name: "app_fd_" alone would create a table named app_fd_
        BuilderDefinition table = builderDefinition("app_fd_", CustomFormDataTableUtil.TYPE);
        imported.getBuilderDefinitionList().add(table);

        AppDefinition result = appService.importAppDefinition(imported, 1L, null);

        assertNotNull(result);
        verify(appService.formDataDao, never()).loadWithoutTransaction(anyString(), anyString(), anyString());
        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(table), times(1));
        verify(transactionManager, never()).getTransaction(any());
    }

    @Test
    public void testCustomFormDataTableCacheIsClearedBeforeItIsInitialized() throws Exception {
        // a custom table dropped since it was last loaded is only recreated when its cached
        // session factory and mapping file are discarded first
        BuilderDefinition table = builderDefinition("app_fd_x_pd", CustomFormDataTableUtil.TYPE);
        imported.getBuilderDefinitionList().add(table);

        appService.importAppDefinition(imported, 1L, null);

        verify(appService.formDataDao, times(1)).clearFormTableCache("x_pd");
        org.mockito.InOrder order = Mockito.inOrder(appService.formDataDao);
        order.verify(appService.formDataDao).clearFormTableCache("x_pd");
        order.verify(appService.formDataDao).loadWithoutTransaction("x_pd", "x_pd", "xyz123");
    }

    @Test
    public void testCustomFormDataTableCacheIsNotClearedForOtherDefinitions() throws Exception {
        // no "app_fd_" prefix, and the prefix on a definition that is not a custom table
        imported.getBuilderDefinitionList().add(builderDefinition("x_pd", CustomFormDataTableUtil.TYPE));
        imported.getBuilderDefinitionList().add(builderDefinition("app_fd_y_pd", "other"));

        appService.importAppDefinition(imported, 1L, null);

        verify(appService.formDataDao, never()).clearFormTableCache(anyString());
    }

    @Test
    public void testCloneReportsTheErrorWhenTheImportRollsBack() throws Exception {
        // Clone App: createAppDefinition imports a copy of the source app; an ImportAppException
        // (callback, git or form data table failure) is reported instead of saving an empty app
        doThrow(new ImportAppException("import failed")).when(appService).importAppDefinition(any(AppDefinition.class), anyLong(), any());
        AppDefinition copy = new AppDefinition();
        copy.setAppId("sourceApp");
        copy.setId("sourceApp");
        copy.setVersion(1L);
        copy.setName("Source App");
        copy.setBuilderDefinitionList(new ArrayList<>(Arrays.asList(builderDefinition("API-1", "api"))));
        AppDefinition clone = new AppDefinition();
        clone.setAppId("cloneApp");
        clone.setId("cloneApp");
        clone.setName("Clone App");

        Collection<String> errors = appService.createAppDefinition(clone, copy, null);

        assertEquals(Arrays.asList("console.app.error.label.create"), new ArrayList<>(errors));
        verify(appService.appDefinitionDao, never()).saveOrUpdate(any(AppDefinition.class));
    }

    @Test
    public void testCallbackIsFlushedBeforeItsGitFile() throws Exception {
        useSession();

        appService.importAppDefinition(imported, 1L, null);

        // the definition without a callback is not flushed
        assertOrder(Arrays.asList("save builders=2", "callback API-1", "flush", "git API-1", "git other-1", "reload"),
                Arrays.asList("save builders=null", "save builders=2", "callback API-1", "flush", "git API-1", "git other-1"));
    }

    @Test
    public void testCallbackStatementFailingAtTheFlushRollsBackTheImport() throws Exception {
        // e.g. an INSERT the callback ran on the session, which failed and was not rethrown: it
        // stays queued in the session and fails again at the next flush
        Session session = useSession();
        RuntimeException flushError = new RuntimeException("flush error");
        doAnswer(invocation -> {
            calls.add("flush");
            throw flushError;
        }).when(session).flush();

        try {
            appService.importAppDefinition(imported, 1L, null);
            fail("ImportAppException expected");
        } catch (ImportAppException e) {
            assertSame(flushError, e.getCause());
        }

        assertEquals(Arrays.asList("console.app.import.error.builderCallback"), messageKeys);
        // the queued statement is dropped before the version is re-fetched and deleted
        assertTrue(calls.indexOf("clear") > calls.indexOf("flush"), calls.toString());
        assertTrue(calls.indexOf("findByVersion") > calls.indexOf("clear"), calls.toString());
        assertTrue(calls.indexOf("delete") > calls.indexOf("findByVersion"), calls.toString());
        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(any(BuilderDefinition.class)), never());
    }

    @Test
    public void testCallbackThatSwallowsAFailedDaoCallRollsBackTheImport() throws Exception {
        // the DAO proxy marks the import transaction rollback-only although the callback catches
        // the exception (BuilderDefinitionDao.add catches it itself and returns false); without
        // the rollback the import would fail at its commit with its rows kept
        AppServiceImplFormTableTransactionTest.RecordingTransactionManager importTransactionManager = new AppServiceImplFormTableTransactionTest.RecordingTransactionManager();
        FormDataDao failingDao = mock(FormDataDao.class);
        when(failingDao.loadWithoutTransaction(anyString(), anyString(), anyString())).thenThrow(new RuntimeException("dao error"));
        FormDataDao dao = transactional(failingDao, FormDataDao.class, importTransactionManager);
        doAnswer(invocation -> {
            calls.add("callback API-1");
            try {
                dao.loadWithoutTransaction("t1", "t1", "key");
            } catch (RuntimeException e) {
                // swallowed by the callback
            }
            // as on a server with the AspectJ weaver, TransactionAspectSupport cannot tell
            try {
                TransactionAspectSupport.currentTransactionStatus();
                fail("NoTransactionException expected");
            } catch (NoTransactionException e) {
                // the innermost transactional layer has no transaction manager
            }
            return null;
        }).when((CustomBuilderCallback) callbackBuilder).addDefinition(api);
        appService.transactionManager = importTransactionManager;

        try {
            woven(appService, importTransactionManager).importAppDefinition(imported, 1L, null);
            fail("ImportAppException expected");
        } catch (ImportAppException e) {
            assertTrue(e.getCause() instanceof IllegalStateException, String.valueOf(e.getCause()));
        }

        assertEquals(Arrays.asList("console.app.import.error.builderCallback"), messageKeys);
        assertTrue(calls.contains("delete"), calls.toString());
        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(any(BuilderDefinition.class)), never());
        // the DAO proxy's mark, the check's own participating rollback, the import's rollback
        assertEquals(Arrays.asList("begin", "setRollbackOnly", "setRollbackOnly", "rollback"), importTransactionManager.events);
    }

    @Test
    public void testRollbackOnlyMarkFromBeforeTheCallbacksIsNotBlamedOnThem() throws Exception {
        AppServiceImplFormTableTransactionTest.RecordingTransactionManager importTransactionManager = new AppServiceImplFormTableTransactionTest.RecordingTransactionManager();
        // marked before the callbacks run, e.g. by a failed audit trail write of the cascading save
        doAnswer(invocation -> {
            calls.add("save builders=" + size(((AppDefinition) invocation.getArgument(0)).getBuilderDefinitionList()));
            importTransactionManager.current.rollbackOnly = true;
            return null;
        }).when(appService.appDefinitionDao).saveOrUpdate(any(AppDefinition.class));
        appService.transactionManager = importTransactionManager;

        try {
            woven(appService, importTransactionManager).importAppDefinition(imported, 1L, null);
            fail("the import still fails at its commit");
        } catch (RuntimeException e) {
            assertFalse(e instanceof ImportAppException, String.valueOf(e));
        }

        assertTrue(calls.contains("callback API-1"), calls.toString());
        assertFalse(calls.contains("delete"), calls.toString());
        builderDefinitionDao.verify(() -> BuilderDefinitionDaoImpl.addToGit(api), times(1));
    }

    @Test
    public void testCloneRethrowsWhenTheImportMarkedTheTransactionRollbackOnly() throws Exception {
        // Clone App: a builder callback's failed DAO call marked the transaction rollback-only
        // (see checkCallbackDatabaseWork), so the clone cannot commit: createAppDefinition
        // rethrows the ImportAppException for the controller instead of returning an error list,
        // whose commit would fail with UnexpectedRollbackException
        AppServiceImplFormTableTransactionTest.RecordingTransactionManager cloneTransactionManager = new AppServiceImplFormTableTransactionTest.RecordingTransactionManager();
        doAnswer(invocation -> {
            calls.add("callback " + ((BuilderDefinition) invocation.getArgument(0)).getId());
            cloneTransactionManager.current.rollbackOnly = true;
            return null;
        }).when((CustomBuilderCallback) callbackBuilder).addDefinition(any(BuilderDefinition.class));
        appService.transactionManager = cloneTransactionManager;

        try {
            woven(appService, cloneTransactionManager).createAppDefinition(cloneApp(), sourceApp(), null);
            fail("ImportAppException expected");
        } catch (ImportAppException e) {
            assertTrue(e.getCause() instanceof IllegalStateException, String.valueOf(e.getCause()));
        }

        assertEquals(Arrays.asList("console.app.import.error.builderCallback"), messageKeys);
        // the copy is deleted and nothing is saved afterwards (no empty app)
        assertEquals(calls.size() - 1, calls.lastIndexOf("delete"), calls.toString());
        // the probe's and the catch's participating rollbacks, then the clone's rollback
        assertEquals(Arrays.asList("begin", "setRollbackOnly", "setRollbackOnly", "rollback"), cloneTransactionManager.events);
    }

    @Test
    public void testCloneKeepsReportingTheErrorWhenTheTransactionIsNotMarked() throws Exception {
        // a callback that throws leaves the transaction usable: the error list is returned and
        // the clone's transaction commits, as before
        AppServiceImplFormTableTransactionTest.RecordingTransactionManager cloneTransactionManager = new AppServiceImplFormTableTransactionTest.RecordingTransactionManager();
        doThrow(new RuntimeException("callback error")).when((CustomBuilderCallback) callbackBuilder).addDefinition(any(BuilderDefinition.class));
        appService.transactionManager = cloneTransactionManager;

        Collection<String> errors = woven(appService, cloneTransactionManager).createAppDefinition(cloneApp(), sourceApp(), null);

        assertEquals(Arrays.asList("console.app.error.label.create"), new ArrayList<>(errors));
        assertEquals(calls.size() - 1, calls.lastIndexOf("delete"), calls.toString());
        assertEquals(Arrays.asList("begin", "commit"), cloneTransactionManager.events);
    }

    @Test
    public void testNewVersionSurfacesTheImportFailure() throws Exception {
        // New Version: createNewAppDefinitionVersion imports the serialized current version; an
        // ImportAppException is rethrown so that the controller can report it, instead of the
        // null that ended in a NullPointerException
        currentVersion();
        ImportAppException importError = new ImportAppException("import failed");
        doThrow(importError).when(appService).importAppDefinition(any(AppDefinition.class), eq(2L), any());

        try {
            appService.createNewAppDefinitionVersion(APP_ID, 1L);
            fail("ImportAppException expected");
        } catch (ImportAppException e) {
            assertSame(importError, e);
        }

        assertFalse(calls.stream().anyMatch(call -> call.startsWith("save")), calls.toString());
    }

    @Test
    public void testNewVersionStillReturnsNullForOtherFailures() throws Exception {
        currentVersion();
        doThrow(new RuntimeException("serialization error")).when(appService).getAppDefinitionXml(APP_ID, 1L);

        assertNull(appService.createNewAppDefinitionVersion(APP_ID, 1L));
    }

    /** Version 1 of the app exists and serializes to the imported app. */
    private void currentVersion() throws Exception {
        AppDefinition current = new AppDefinition();
        current.setAppId(APP_ID);
        current.setId(APP_ID);
        current.setVersion(1L);
        current.setName("Test App");
        when(appService.appDefinitionDao.loadVersion(APP_ID, 1L)).thenReturn(current);
        when(appService.appDefinitionDao.getLatestVersion(APP_ID)).thenReturn(1L);
        imported.setVersion(1L);
        RegistryMatcher matcher = new RegistryMatcher();
        matcher.bind(Date.class, new CustomDateFormatTransformer());
        ByteArrayOutputStream xml = new ByteArrayOutputStream();
        new Persister(matcher).write(imported, xml);
        doReturn(xml.toByteArray()).when(appService).getAppDefinitionXml(APP_ID, 1L);
    }

    /** The source app of a clone, with one definition of the callback builder. */
    private static AppDefinition sourceApp() {
        AppDefinition copy = new AppDefinition();
        copy.setAppId("sourceApp");
        copy.setId("sourceApp");
        copy.setVersion(1L);
        copy.setName("Source App");
        copy.setBuilderDefinitionList(new ArrayList<>(Arrays.asList(builderDefinition("API-1", "api"))));
        return copy;
    }

    /** The clone, with the app id that the import stubs of setUp() expect. */
    private static AppDefinition cloneApp() {
        AppDefinition clone = new AppDefinition();
        clone.setAppId(APP_ID);
        clone.setId(APP_ID);
        clone.setName("Clone App");
        return clone;
    }

    /** A session factory whose current session records its flushes and clears. */
    private Session useSession() {
        SessionFactory sessionFactory = mock(SessionFactory.class);
        Session session = mock(Session.class);
        when(sessionFactory.getCurrentSession()).thenReturn(session);
        doAnswer(invocation -> {
            calls.add("flush");
            return null;
        }).when(session).flush();
        doAnswer(invocation -> {
            calls.add("clear");
            return null;
        }).when(session).clear();
        appService.appSessionFactory = sessionFactory;
        return session;
    }

    /** A proxy that runs every method of the target in a transaction, as the txAdvice and @Transactional proxies do. */
    @SuppressWarnings("unchecked")
    private static <T> T transactional(T target, Class<T> type, PlatformTransactionManager transactionManager) {
        ProxyFactory proxyFactory = new ProxyFactory(target);
        proxyFactory.setInterfaces(type);
        proxyFactory.addAdvice(new TransactionInterceptor(transactionManager, new MatchAlwaysTransactionAttributeSource()));
        return (T) proxyFactory.getProxy();
    }

    /**
     * The app service as a server with the AspectJ weaver runs it: the @Transactional proxy, and
     * inside it Spring's AnnotationTransactionAspect without a transaction manager, which binds a
     * TransactionInfo without a TransactionStatus.
     */
    private static AppService woven(AppService target, PlatformTransactionManager transactionManager) {
        ProxyFactory proxyFactory = new ProxyFactory(target);
        proxyFactory.setInterfaces(AppService.class);
        proxyFactory.addAdvice(new TransactionInterceptor(transactionManager, new MatchAlwaysTransactionAttributeSource()));
        proxyFactory.addAdvice(new TransactionInterceptor((TransactionManager) null, new MatchAlwaysTransactionAttributeSource()));
        return (AppService) proxyFactory.getProxy();
    }

    /** The import differs between DX 8 and DX 9; the recorded calls must match one of the two orders exactly. */
    private void assertOrder(List<String> dx8Order, List<String> dx9Order) {
        assertTrue(calls.equals(dx8Order) || calls.equals(dx9Order), "calls: " + calls);
    }

    private static void mockFieldIfPresent(AppServiceImpl target, String fieldName) throws Exception {
        try {
            Field field = AppServiceImpl.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(target, mock(field.getType()));
        } catch (NoSuchFieldException e) {
            // not on this line
        }
    }

    private static String size(Collection<?> collection) {
        return collection == null ? "null" : String.valueOf(collection.size());
    }

    private static BuilderDefinition builderDefinition(String id, String type) {
        BuilderDefinition definition = new BuilderDefinition();
        definition.setId(id);
        definition.setType(type);
        definition.setJson("{\"properties\":{\"id\":\"" + id + "\"}}");
        return definition;
    }

    private static FormDefinition formDefinition(String id, String tableName) {
        FormDefinition definition = new FormDefinition();
        definition.setId(id);
        definition.setTableName(tableName);
        definition.setJson("{\"properties\":{\"id\":\"" + id + "\",\"tableName\":\"" + tableName + "\"}}");
        return definition;
    }
}
