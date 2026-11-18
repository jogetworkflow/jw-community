package org.joget.apps.app.dao;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import org.hibernate.SessionFactory;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.PackageActivityForm;
import org.joget.apps.app.model.PackageDefinition;
import org.joget.apps.app.service.AppDevUtil;
import org.joget.apps.app.service.AppService;
import org.joget.commons.cache.NoInMemoryCacheManager;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.LogInfoHelperImpl;
import org.joget.commons.util.SecurityUtil;
import org.joget.workflow.model.WorkflowActivity;
import org.joget.workflow.model.WorkflowProcess;
import org.joget.workflow.model.dao.WorkflowHelper;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.util.WorkflowUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.context.ApplicationContext;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.hibernate5.HibernateTransactionManager;
import org.springframework.orm.hibernate5.LocalSessionFactoryBuilder;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * A package row (app_package) is keyed by (packageId, packageVersion) and belongs to one app version.
 * Creating a row on a key that another app version already owns would move that row, with its mappings,
 * to the app version that has none. Real hbm mappings on in-memory H2, the production DAO classes, and one
 * transaction per DAO call as the DAO transaction advice gives. The workflow engine and AppService are stubs.
 */
public class PackageDefinitionRowOwnershipTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private static final String[] HBM = {"AppDefinition", "DatalistDefinition", "FormDefinition", "PackageDefinition", "PackageActivityForm",
        "PackageActivityPlugin", "PackageParticipant", "UserviewDefinition", "BuilderDefinition", "PluginDefaultProperties", "Message",
        "AppResource", "EnvironmentVariable", "UserReplacement"};

    private String url;
    private SessionFactory sf;
    private TransactionTemplate tx;
    private TransactionTemplate txNew;
    private WorkflowManager workflowManager;
    private AppService appService;
    private AppDefinitionDaoImpl appDao;
    private PackageDefinitionDaoImpl pkgDao;

    private ApplicationContext previousContext;
    private ApplicationContext previousSecurityContext;
    private MockedStatic<AppDevUtil> appDevUtil;

    @BeforeEach
    public void setUp() throws Exception {
        //no git copies of what the DAOs save, which would go under wflow.home. Not by setting git.disabled:
        //AppDevUtil reads it once, when it is first used, so it would depend on, and decide for, every
        //other test in this JVM
        appDevUtil = mockStatic(AppDevUtil.class, CALLS_REAL_METHODS);
        appDevUtil.when(AppDevUtil::isGitDisabled).thenReturn(true);
        previousContext = WorkflowUtil.getApplicationContext();
        previousSecurityContext = SecurityUtil.getApplicationContext();
        HostManager.setCurrentProfile("default");

        url = "jdbc:h2:mem:pkgrow" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1;NON_KEYWORDS=VALUE";
        DriverManagerDataSource ds = new DriverManagerDataSource(url, "sa", "");
        ds.setDriverClassName("org.h2.Driver");
        LocalSessionFactoryBuilder b = new LocalSessionFactoryBuilder(ds);
        for (String h : HBM) {
            b.addResource("org/joget/apps/app/model/" + h + ".hbm.xml");
        }
        b.setProperty("hibernate.hbm2ddl.auto", "create");
        b.setProperty("hibernate.enable_lazy_load_no_trans", "true");
        b.setProperty("hibernate.cache.use_second_level_cache", "false");
        //no JTA: Bitronix is on the classpath, and once looked up it starts a transaction journal in the working directory
        b.setProperty("hibernate.transaction.jta.platform", "org.hibernate.engine.transaction.jta.platform.internal.NoJtaPlatform");
        sf = b.buildSessionFactory();
        HibernateTransactionManager tm = new HibernateTransactionManager(sf);
        tx = new TransactionTemplate(tm);
        txNew = new TransactionTemplate(tm);
        txNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        workflowManager = mock(WorkflowManager.class);
        appService = mock(AppService.class);
        //a Mockito mock answers 0 for a Long, not null as the real method does: say "nothing recorded" explicitly
        when(appService.findRecordedProcessVersion(any(AppDefinition.class))).thenReturn(null);
        StaticApplicationContext ctx = new StaticApplicationContext();
        ctx.getBeanFactory().registerSingleton("workflowManager", workflowManager);
        ctx.getBeanFactory().registerSingleton("workflowHelper", mock(WorkflowHelper.class));
        ctx.getBeanFactory().registerSingleton("appService", appService);
        ctx.getBeanFactory().registerSingleton("inMemoryCacheManager", new NoInMemoryCacheManager());
        ctx.getBeanFactory().registerSingleton("logInfoHelper", new LogInfoHelperImpl());
        //the real cache falls back to the app's own package row (AppDefCache.getCachedPackageDefinition); so must the mock
        AppDefCache appDefCache = mock(AppDefCache.class);
        when(appDefCache.getCachedPackageDefinition(any(AppDefinition.class))).thenAnswer(i -> ((AppDefinition) i.getArgument(0)).getPackageDefinition());
        ctx.getBeanFactory().registerSingleton("appFluCache", appDefCache);
        ctx.refresh();
        new WorkflowUtil().setApplicationContext(ctx);
        new SecurityUtil().setApplicationContext(ctx);

        appDao = new AppDefinitionDaoImpl();
        appDao.setSessionFactory(sf);
        pkgDao = new PackageDefinitionDaoImpl();
        pkgDao.setSessionFactory(sf);
        pkgDao.setAppDefinitionDao(appDao);
        pkgDao.appService = appService;
        when(appService.getAppDefinition(anyString(), anyString())).thenAnswer(i -> appDao.loadVersion(i.getArgument(0), Long.valueOf((String) i.getArgument(1))));
    }

    @AfterEach
    public void tearDown() {
        sf.close();
        appDevUtil.close();
        new WorkflowUtil().setApplicationContext(previousContext);
        new SecurityUtil().setApplicationContext(previousSecurityContext);
        HostManager.resetProfile();
    }

    private void appVersion(final long version) {
        tx.execute(s -> {
            AppDefinition a = new AppDefinition();
            a.setAppId("hr");
            a.setVersion(version);
            a.setName("HR");
            appDao.saveOrUpdate(a);
            return null;
        });
    }

    /** App version 2 on package version 7 with two form mappings; app version 1 has no row. */
    private void v1RowlessV2On7() {
        appVersion(1);
        appVersion(2);
        tx.execute(s -> pkgDao.createPackageDefinition(appDao.loadVersion("hr", 2L), 7L));
        tx.execute(s -> {
            pkgDao.addAppActivityForm("hr", 2L, form("formOfAppVersion2"));
            PackageActivityForm other = form("otherFormOfAppVersion2");
            other.setActivityDefId("act2");
            pkgDao.addAppActivityForm("hr", 2L, other);
            return null;
        });
        when(workflowManager.getCurrentPackageVersion("hr")).thenReturn("7");
    }

    private static PackageActivityForm form(String formId) {
        PackageActivityForm f = new PackageActivityForm();
        f.setProcessDefId("proc");
        f.setActivityDefId("act");
        f.setType(PackageActivityForm.ACTIVITY_FORM_TYPE_SINGLE);
        f.setFormId(formId);
        return f;
    }

    private void engineHasProcessWithActivityOnVersions(String... versions) {
        for (String v : versions) {
            WorkflowProcess wp = mock(WorkflowProcess.class);
            when(wp.getId()).thenReturn("hr#" + v + "#proc");
            WorkflowActivity act = mock(WorkflowActivity.class);
            when(act.getId()).thenReturn("act");
            when(act.getType()).thenReturn("normal");
            when(workflowManager.getProcessList("hr", v)).thenReturn(Collections.singletonList(wp));
            when(workflowManager.getProcessActivityDefinitionList("hr#" + v + "#proc")).thenReturn(Collections.singletonList(act));
            when(workflowManager.getProcessParticipantDefinitionList(anyString())).thenReturn(new ArrayList<>());
        }
    }

    private String rows() throws Exception {
        StringBuilder sb = new StringBuilder("app_package=[");
        try (Connection c = DriverManager.getConnection(url, "sa", ""); Statement st = c.createStatement()) {
            try (ResultSet rs = st.executeQuery("select packageId, packageVersion, appId, appVersion from app_package order by packageVersion, appVersion")) {
                while (rs.next()) {
                    sb.append("(").append(rs.getString(1)).append(",").append(rs.getLong(2)).append(" -> app ").append(rs.getString(3)).append(" v").append(rs.getLong(4)).append(")");
                }
            }
            sb.append("] forms=[");
            try (ResultSet rs = st.executeQuery("select packageId, packageVersion, processDefId, activityDefId, formId from app_package_activity_form order by packageVersion, formId")) {
                while (rs.next()) {
                    sb.append("(").append(rs.getString(1)).append(",").append(rs.getLong(2)).append(",").append(rs.getString(3)).append("::").append(rs.getString(4)).append(" -> ").append(rs.getString(5)).append(")");
                }
            }
            sb.append("]");
        }
        return sb.toString();
    }

    private String rowOf(long appVersion) {
        PackageDefinition p = tx.execute(s -> pkgDao.loadAppPackageDefinition("hr", appVersion));
        return p == null ? "none" : p.getId() + "#" + p.getVersion();
    }

    // ---- the takeover ----

    @Test
    public void testMappingSaveOnRowlessVersionDoesNotTakeAnotherVersionsRow() throws Exception {
        v1RowlessV2On7();
        String before = rows();

        try {
            tx.execute(s -> {
                pkgDao.addAppActivityForm("hr", 1L, form("formOfAppVersion1"));
                return null;
            });
            fail("a mapping save on an app version with no row and no recorded process version must be refused");
        } catch (IllegalStateException expected) {
            assertNotNull(expected.getMessage());
        }

        assertEquals(before, rows(), "nothing changed, v2's row and mappings are untouched");
        assertEquals("none", rowOf(1));
        assertEquals("hr#7", rowOf(2));
    }

    @Test
    public void testCreatingARowOnAKeyAnotherAppVersionOwnsIsRefused() throws Exception {
        v1RowlessV2On7();
        String before = rows();

        try {
            tx.execute(s -> pkgDao.createPackageDefinition(appDao.loadVersion("hr", 1L), 7L));
            fail("the key hr#7 belongs to app version 2");
        } catch (IllegalStateException expected) {
            assertEquals("Process version 7 of hr is used by app version 2, so app version 1 cannot be linked to it.", expected.getMessage());
        }

        assertEquals(before, rows());
        assertEquals("none", rowOf(1));
    }

    @Test
    public void testGuardSeesARowCommittedByAnotherTransaction() throws Exception {
        appVersion(1);
        appVersion(2);
        try {
            tx.execute(s -> {
                //the session of this transaction has read app version 1 and found no row for it
                AppDefinition v1 = appDao.loadVersion("hr", 1L);
                assertNull(v1.getPackageDefinition());
                //another transaction commits app version 2's row on the key
                txNew.execute(s2 -> pkgDao.createPackageDefinition(appDao.loadVersion("hr", 2L), 7L));
                return pkgDao.createPackageDefinition(v1, 7L);
            });
            fail("the committed row of app version 2 must be seen");
        } catch (IllegalStateException expected) {
            assertEquals("hr#7", rowOf(2));
            assertEquals("none", rowOf(1));
        }
    }

    // ---- the mapping rule ----

    @Test
    public void testMappingSaveUsesTheProcessVersionAnInterruptedSaveRecorded() throws Exception {
        v1RowlessV2On7();
        when(appService.findRecordedProcessVersion(any(AppDefinition.class))).thenReturn(6L);
        String v2Before = rows().substring(rows().indexOf("(hr,7"));

        tx.execute(s -> {
            pkgDao.addAppActivityForm("hr", 1L, form("formOfAppVersion1"));
            return null;
        });

        assertEquals("hr#6", rowOf(1));
        assertEquals("hr#7", rowOf(2));
        String after = rows();
        assertEquals(true, after.contains("(hr,6 -> app hr v1)(hr,7 -> app hr v2)"));
        assertEquals(true, after.contains("(hr,6,proc::act -> formOfAppVersion1)"));
        assertEquals(true, after.contains("(hr,7,proc::act -> formOfAppVersion2)(hr,7,proc::act2 -> otherFormOfAppVersion2)"), "v2's mappings are untouched");
        assertEquals(true, v2Before.length() > 0);
    }

    @Test
    public void testRecordedProcessVersionOfAnotherAppVersionIsRefused() throws Exception {
        v1RowlessV2On7();
        when(appService.findRecordedProcessVersion(any(AppDefinition.class))).thenReturn(7L);
        String before = rows();

        try {
            tx.execute(s -> {
                pkgDao.addAppActivityForm("hr", 1L, form("formOfAppVersion1"));
                return null;
            });
            fail("process version 7 is app version 2's");
        } catch (IllegalStateException expected) {
            assertNotNull(expected.getMessage());
        }
        assertEquals(before, rows());
    }

    @Test
    public void testMappingSaveWithNothingDeployedCreatesTheRowOnTheAppVersion() throws Exception {
        appVersion(1);
        when(workflowManager.getCurrentPackageVersion("hr")).thenReturn(null);

        tx.execute(s -> {
            pkgDao.addAppActivityForm("hr", 1L, form("formOfAppVersion1"));
            return null;
        });

        assertEquals("hr#1", rowOf(1));
    }

    // ---- callers that must keep working ----

    @Test
    public void testCreateOnAFreeVersionForANewAppVersion() throws Exception {
        v1RowlessV2On7();
        appVersion(3);

        tx.execute(s -> pkgDao.createPackageDefinition(appDao.loadVersion("hr", 3L), 8L));

        assertEquals("hr#8", rowOf(3));
        assertEquals("hr#7", rowOf(2));
    }

    @Test
    public void testCreateOnTheKeyTheSameAppVersionOwnsIsNotRefused() throws Exception {
        v1RowlessV2On7();

        //the guard on its own: the callers create a row only when the app version has none, so saving a
        //second row object on a key it already holds is not a state they reach, and Hibernate rejects it
        final Method guard = PackageDefinitionDaoImpl.class.getDeclaredMethod("checkPackageVersionIsFree", AppDefinition.class, Long.class);
        guard.setAccessible(true);
        tx.execute(s -> {
            try {
                guard.invoke(pkgDao, appDao.loadVersion("hr", 2L), 7L);
            } catch (InvocationTargetException e) {
                throw (RuntimeException) e.getCause();
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
            return null;
        });

        assertEquals("hr#7", rowOf(2));
    }

    @Test
    public void testLinkCreateBranchAndUpdateBranchEachCallInItsOwnTransaction() throws Exception {
        appVersion(1);
        engineHasProcessWithActivityOnVersions("3", "4");
        assertEquals("none", rowOf(1));

        tx.execute(s -> pkgDao.linkPackageVersion("hr", 1L, 3L));
        assertEquals("hr#3", rowOf(1));

        tx.execute(s -> {
            pkgDao.addAppActivityForm("hr", 1L, form("formOfAppVersion1"));
            return null;
        });
        tx.execute(s -> pkgDao.linkPackageVersion("hr", 1L, 4L));

        assertEquals("hr#4", rowOf(1));
        String after = rows();
        assertEquals(true,
                after.contains("app_package=[(hr,4 -> app hr v1)] forms=[(hr,4,proc::act -> formOfAppVersion1)]"), "the row moved and the mapping stayed on it: " + after);
    }

    @Test
    public void testLinkCreateBranchOntoAVersionAnotherAppVersionUsesIsRefused() throws Exception {
        v1RowlessV2On7();
        String before = rows();

        try {
            tx.execute(s -> pkgDao.linkPackageVersion("hr", 1L, 7L));
            fail("the key hr#7 belongs to app version 2");
        } catch (IllegalStateException expected) {
            assertNotNull(expected.getMessage());
        }
        assertEquals(before, rows());
    }

    /**
     * The update branch of linkPackageVersion moves an existing row instead of creating one. Moved onto a key
     * another app version owns, it would take that app version's row, and its mappings with it or gone.
     */
    @Test
    public void testLinkUpdateBranchOntoAVersionAnotherAppVersionUsesIsRefused() throws Exception {
        v1RowlessV2On7();
        engineHasProcessWithActivityOnVersions("3", "7");
        tx.execute(s -> pkgDao.linkPackageVersion("hr", 1L, 3L));
        tx.execute(s -> {
            pkgDao.addAppActivityForm("hr", 1L, form("formOfAppVersion1"));
            return null;
        });
        String before = rows();

        try {
            tx.execute(s -> pkgDao.linkPackageVersion("hr", 1L, 7L));
            fail("the key hr#7 belongs to app version 2");
        } catch (IllegalStateException expected) {
            assertEquals("Process version 7 of hr is used by app version 2, so app version 1 cannot be linked to it.", expected.getMessage());
        }

        assertEquals(before, rows(), "both app versions' rows and mappings are unchanged");
        assertEquals("hr#3", rowOf(1));
        assertEquals("hr#7", rowOf(2));
    }
}
