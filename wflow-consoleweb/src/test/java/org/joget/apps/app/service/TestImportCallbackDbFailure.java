package org.joget.apps.app.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.joget.apps.app.dao.BuilderDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.BuilderDefinition;
import org.joget.apps.app.model.CustomBuilder;
import org.joget.apps.app.model.CustomBuilderCallback;
import org.joget.apps.app.model.ImportAppException;
import org.joget.apps.form.dao.FormDataDao;
import org.joget.commons.util.ResourceBundleUtil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.util.AopTestUtils;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.TransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A builder callback that runs a database statement which fails during an app import, with the
 * real Spring context, transaction manager, DAO proxies and database. The failure must roll the
 * imported app version back whether the callback throws it or not: a platform DAO that swallows
 * the failed INSERT (BuilderDefinitionDao.add returns false and the statement stays queued in the
 * session), a DAO exception the callback catches (the transaction is marked rollback-only), or a
 * statement the callback runs on the session itself. Clone App returns "Error creating new app."
 * when its transaction can still commit and rethrows the failure when a DAO proxy marked it
 * rollback-only; New Version rethrows it. The app service is called as on a server with the
 * AspectJ weaver, where Spring's AnnotationTransactionAspect, without a transaction manager,
 * wraps the @Transactional methods inside the proxy. A callback's in-place edit of the
 * definition reaches the database. App ids start with "zpn1t" and are deleted before and after
 * each test.
 */
@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testAppsApplicationContext.xml"})
public class TestImportCallbackDbFailure {

    private static final String TYPE = "zpcb";
    private static final String[] APP_IDS = {"zpn1ta", "zpn1tb", "zpn1tc", "zpn1td", "zpn1te", "zpn1tf", "zpn1tg", "zpn1th", "zpn1ti", "zpn1tj", "zpn1tk", "zpn1tl", "zpn1tm", "zpn1ts"};

    @Autowired
    private AppService appService;
    @Autowired
    private BuilderDefinitionDao builderDefinitionDao;
    @Autowired
    private FormDataDao formDataDao;
    @Autowired
    @Qualifier("transactionManager")
    private PlatformTransactionManager transactionManager;
    @Autowired
    @Qualifier("app")
    private SessionFactory sessionFactory;

    /** appService as a server with the AspectJ weaver runs it, see woven() */
    private AppService importer;
    private MockedStatic<CustomBuilderUtil> customBuilderUtil;
    private MockedStatic<AppDevUtil> appDevUtil;
    private MockedStatic<ResourceBundleUtil> resourceBundleUtil;

    @BeforeEach
    public void setUp() {
        deleteRows();
        importer = woven(appService);
        // a builder whose callback acts by the suffix of the definition id
        CustomBuilder builder = mock(CustomBuilder.class, withSettings().extraInterfaces(CustomBuilderCallback.class));
        doAnswer(invocation -> {
            callback((BuilderDefinition) invocation.getArgument(0));
            return null;
        }).when((CustomBuilderCallback) builder).addDefinition(any(BuilderDefinition.class));
        customBuilderUtil = Mockito.mockStatic(CustomBuilderUtil.class);
        customBuilderUtil.when(() -> CustomBuilderUtil.getBuilder(TYPE)).thenReturn(builder);
        appDevUtil = Mockito.mockStatic(AppDevUtil.class, Mockito.CALLS_REAL_METHODS);
        appDevUtil.when(AppDevUtil::isGitDisabled).thenReturn(true);
        resourceBundleUtil = Mockito.mockStatic(ResourceBundleUtil.class, Mockito.CALLS_REAL_METHODS);
    }

    @AfterEach
    public void tearDown() {
        try {
            for (MockedStatic<?> mockedStatic : Arrays.<MockedStatic<?>>asList(resourceBundleUtil, appDevUtil, customBuilderUtil)) {
                if (mockedStatic != null) {
                    mockedStatic.close();
                }
            }
        } finally {
            deleteRows();
        }
    }

    /**
     * The @Transactional proxy, and inside it a transactional layer without a transaction
     * manager, which binds a TransactionInfo without a TransactionStatus, as the
     * AnnotationTransactionAspect woven into AppServiceImpl does on a server with the weaver.
     */
    private AppService woven(AppService bean) {
        AnnotationTransactionAttributeSource attributes = new AnnotationTransactionAttributeSource();
        ProxyFactory proxyFactory = new ProxyFactory(AopTestUtils.<Object>getUltimateTargetObject(bean));
        proxyFactory.setInterfaces(AppService.class);
        proxyFactory.addAdvice(new TransactionInterceptor(transactionManager, attributes));
        proxyFactory.addAdvice(new TransactionInterceptor((TransactionManager) null, attributes));
        return (AppService) proxyFactory.getProxy();
    }

    private void callback(BuilderDefinition o) {
        String id = o.getId();
        if (id.endsWith("-daolong")) {
            // a platform DAO whose INSERT fails: add() logs the error and returns false
            BuilderDefinition copy = new BuilderDefinition();
            StringBuilder longId = new StringBuilder(id);
            while (longId.length() < 400) {
                longId.append('x');
            }
            copy.setId(longId.toString());
            copy.setType(o.getType());
            copy.setName(o.getName());
            copy.setJson(o.getJson());
            copy.setAppDefinition(o.getAppDefinition());
            builderDefinitionDao.add(copy);
        } else if (id.endsWith("-v2daocatch")) {
            // the caught DAO exception below, but only in version 2 (New Version of an app imported with it)
            if (Long.valueOf(2L).equals(o.getAppDefinition().getVersion())) {
                callback(copyWithSuffix(o, "-daocatch"));
            }
        } else if (id.endsWith("-daocatch")) {
            // a DAO exception caught by the callback: the DAO proxy marked the transaction rollback-only
            try {
                formDataDao.find("zpn1tdc", "zpn1tdc", "where 1=", null, null, null, null, null);
            } catch (RuntimeException e) {
                // swallowed
            }
        } else if (id.endsWith("-raw")) {
            // a statement run on the session by the callback itself, which fails and is rethrown
            BuilderDefinition copy = new BuilderDefinition();
            StringBuilder longId = new StringBuilder(id);
            while (longId.length() < 400) {
                longId.append('x');
            }
            copy.setId(longId.toString());
            copy.setType(o.getType());
            copy.setName(o.getName());
            copy.setJson(o.getJson());
            copy.setAppDefinition(o.getAppDefinition());
            copy.setDateCreated(new Date());
            copy.setDateModified(new Date());
            Session session = sessionFactory.getCurrentSession();
            session.persist("BuilderDefinition", copy);
            session.flush();
        } else if (id.endsWith("-rawcatch")) {
            // the same statement, caught by the callback (as the API Builder does when a rename fails)
            try {
                callback(copyWithSuffix(o, "-raw"));
            } catch (RuntimeException e) {
                // swallowed
            }
        } else if (id.endsWith("-edit")) {
            // an edit of the persisted definition in place, without a DAO call
            o.setName("edited");
            o.setJson("{\"properties\":{\"id\":\"" + id + "\",\"edited\":\"yes\"}}");
        } else if (id.endsWith("-rename")) {
            // the API Builder's rename: delete and insert the definition again under a new key
            Session session = sessionFactory.getCurrentSession();
            AppDefinition appDef = o.getAppDefinition();
            appDef.getBuilderDefinitionList().remove(o);
            session.remove(o);
            session.flush();
            o.setId(id + "-new");
            session.persist("BuilderDefinition", o);
            session.flush();
            appDef.getBuilderDefinitionList().add(o);
        }
    }

    /** The definition itself, with another id suffix, so that callback() runs another mode on it. */
    private static BuilderDefinition copyWithSuffix(BuilderDefinition o, String suffix) {
        BuilderDefinition copy = new BuilderDefinition();
        copy.setId(o.getId() + suffix);
        copy.setType(o.getType());
        copy.setName(o.getName());
        copy.setJson(o.getJson());
        copy.setAppDefinition(o.getAppDefinition());
        return copy;
    }

    private static AppDefinition app(String appId, String... builderIds) {
        AppDefinition appDef = new AppDefinition();
        appDef.setAppId(appId);
        appDef.setVersion(1L);
        appDef.setName(appId);
        Collection<BuilderDefinition> builders = new ArrayList<>();
        for (String builderId : builderIds) {
            BuilderDefinition definition = new BuilderDefinition();
            definition.setId(builderId);
            definition.setType(TYPE);
            definition.setName(builderId);
            definition.setJson("{\"properties\":{\"id\":\"" + builderId + "\"}}");
            builders.add(definition);
        }
        appDef.setBuilderDefinitionList(builders);
        return appDef;
    }

    private void assertImportRolledBack(String appId, String builderId) {
        Throwable thrown = null;
        try {
            importer.importAppDefinition(app(appId, "zp-ok", builderId), 1L, null);
        } catch (Throwable e) {
            thrown = e;
        }
        String rows = rows(appId);
        assertTrue(thrown instanceof ImportAppException, "ImportAppException expected, was " + thrown + "; rows after the import: " + rows);
        resourceBundleUtil.verify(() -> ResourceBundleUtil.getMessage(eq("console.app.import.error.builderCallback"), any(Object[].class)));
        assertEquals("app_app=0 app_builder=0", rows, "rows of " + appId + " after the import");
    }

    /**
     * The copy is deleted in every case. When the failure passed through a transactional DAO proxy
     * it marked the clone's transaction rollback-only, which cannot commit: the clone then rethrows
     * the ImportAppException for its caller instead of returning the error list, whose commit
     * would fail with UnexpectedRollbackException. Otherwise the error list is returned as before.
     */
    private void assertCloneRolledBack(String appId, String builderId, boolean marked) {
        Collection<String> errors = null;
        Throwable thrown = null;
        try {
            errors = importer.createAppDefinition(app(appId), app("zpn1ts", "zp-ok", builderId), null);
        } catch (Throwable e) {
            thrown = e;
        }
        String rows = rows(appId);
        if (marked) {
            assertTrue(thrown instanceof ImportAppException, "ImportAppException expected, was " + thrown + "; rows after the clone: " + rows);
        } else {
            assertTrue(thrown == null && Arrays.asList("console.app.error.label.create").equals(new ArrayList<>(errors)),
                    "\"Error creating new app.\" expected, was " + thrown + " / " + errors + "; rows after the clone: " + rows);
        }
        assertEquals("app_app=0 app_builder=0", rows, "rows of " + appId + " after the clone");
    }

    @Test
    public void testImportRollsBackWhenAPlatformDaoInsertFailsInACallback() {
        assertImportRolledBack("zpn1ta", "zp-daolong");
    }

    @Test
    public void testCloneDeletesTheCopyWhenAPlatformDaoInsertFailsInACallback() {
        assertCloneRolledBack("zpn1tb", "zp-daolong", true);
    }

    @Test
    public void testImportRollsBackWhenACallbackSwallowsADaoException() {
        assertImportRolledBack("zpn1tc", "zp-daocatch");
    }

    @Test
    public void testCloneDeletesTheCopyWhenACallbackSwallowsADaoException() {
        assertCloneRolledBack("zpn1td", "zp-daocatch", true);
    }

    @Test
    public void testCloneReportsTheErrorWhenACallbackStatementOnTheSessionFails() {
        assertCloneRolledBack("zpn1tk", "zp-raw", false);
    }

    @Test
    public void testCloneReportsTheErrorWhenACallbackSwallowsAFailedStatementOnTheSession() {
        assertCloneRolledBack("zpn1tl", "zp-rawcatch", false);
    }

    @Test
    public void testNewVersionRollsBackWhenACallbackSwallowsADaoException() {
        importer.importAppDefinition(app("zpn1tm", "zp-ok", "zp-v2daocatch"), 1L, null);
        assertEquals("app_app=1 app_builder=2", rows("zpn1tm"));

        Throwable thrown = null;
        try {
            importer.createNewAppDefinitionVersion("zpn1tm", 1L);
        } catch (Throwable e) {
            thrown = e;
        }

        // the new version is deleted and the failure reaches the caller; version 1 is kept
        assertTrue(thrown instanceof ImportAppException, "ImportAppException expected, was " + thrown);
        resourceBundleUtil.verify(() -> ResourceBundleUtil.getMessage(eq("console.app.import.error.builderCallback"), any(Object[].class)));
        assertEquals("app_app=1 app_builder=2", rows("zpn1tm"), "rows of zpn1tm after the failed new version");
    }

    @Test
    public void testImportRollsBackWhenACallbackStatementOnTheSessionFails() {
        assertImportRolledBack("zpn1te", "zp-raw");
    }

    @Test
    public void testImportRollsBackWhenACallbackSwallowsAFailedStatementOnTheSession() {
        assertImportRolledBack("zpn1th", "zp-rawcatch");
    }

    @Test
    public void testImportKeepsADefinitionRenamedByACallback() {
        AppDefinition imported = importer.importAppDefinition(app("zpn1tf", "zp-ok", "zp-rename"), 1L, null);

        assertTrue(imported != null);
        assertEquals("app_app=1 app_builder=2", rows("zpn1tf"));
        assertEquals("zp-ok,zp-rename-new", builderIds("zpn1tf"));
    }

    @Test
    public void testImportKeepsAnInPlaceEditOfACallback() {
        importer.importAppDefinition(app("zpn1ti", "zp-ok", "zp-edit"), 1L, null);

        assertEquals("edited", builderName("zpn1ti", "zp-edit"));
    }

    @Test
    public void testCloneKeepsAnInPlaceEditOfACallback() {
        Collection<String> errors = importer.createAppDefinition(app("zpn1tj"), app("zpn1ts", "zp-ok", "zp-edit"), null);

        assertTrue(errors.isEmpty(), errors.toString());
        assertEquals("edited", builderName("zpn1tj", "zp-edit"));
    }

    @Test
    public void testCloneWithAPassingCallback() {
        Collection<String> errors = importer.createAppDefinition(app("zpn1tg"), app("zpn1ts", "zp-ok"), null);

        assertTrue(errors.isEmpty(), errors.toString());
        assertEquals("app_app=1 app_builder=1", rows("zpn1tg"));
    }

    private String rows(String appId) {
        return new TransactionTemplate(transactionManager).execute(status -> sessionFactory.getCurrentSession().doReturningWork(c -> {
            StringBuilder sb = new StringBuilder();
            for (String table : new String[]{"app_app", "app_builder"}) {
                try (java.sql.PreparedStatement ps = c.prepareStatement("select count(*) from " + table + " where appId = ?")) {
                    ps.setString(1, appId);
                    try (java.sql.ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        sb.append(sb.length() > 0 ? " " : "").append(table).append("=").append(rs.getInt(1));
                    }
                }
            }
            return sb.toString();
        }));
    }

    private String builderName(String appId, String builderId) {
        return new TransactionTemplate(transactionManager).execute(status -> sessionFactory.getCurrentSession().doReturningWork(c -> {
            try (java.sql.PreparedStatement ps = c.prepareStatement("select name from app_builder where appId = ? and id = ?")) {
                ps.setString(1, appId);
                ps.setString(2, builderId);
                try (java.sql.ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getString(1) : null;
                }
            }
        }));
    }

    private String builderIds(String appId) {
        return new TransactionTemplate(transactionManager).execute(status -> sessionFactory.getCurrentSession().doReturningWork(c -> {
            StringBuilder sb = new StringBuilder();
            try (java.sql.PreparedStatement ps = c.prepareStatement("select id from app_builder where appId = ? order by id")) {
                ps.setString(1, appId);
                try (java.sql.ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        sb.append(sb.length() > 0 ? "," : "").append(rs.getString(1));
                    }
                }
            }
            return sb.toString();
        }));
    }

    private void deleteRows() {
        new TransactionTemplate(transactionManager).execute(status -> {
            sessionFactory.getCurrentSession().doWork(c -> {
                for (String appId : APP_IDS) {
                    for (String table : new String[]{"app_builder", "app_app"}) {
                        try (java.sql.PreparedStatement ps = c.prepareStatement("delete from " + table + " where appId = ?")) {
                            ps.setString(1, appId);
                            ps.executeUpdate();
                        }
                    }
                }
            });
            return null;
        });
    }
}
