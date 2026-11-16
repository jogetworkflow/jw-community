package org.joget.apps.app.model;

import java.io.File;
import java.lang.reflect.Field;
import org.apache.commons.io.FileUtils;
import org.hibernate.SessionFactory;
import org.hibernate.StatelessSession;
import org.hibernate.Transaction;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.proxy.HibernateProxy;
import org.hibernate.proxy.LazyInitializer;
import org.joget.apps.app.dao.AppDefinitionDao;
import org.joget.apps.app.dao.FormDefinitionDao;
import org.joget.apps.app.dao.PackageDefinitionDao;
import org.joget.apps.app.service.AppDevUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1980 (F4): since Hibernate 7.4, {@code hibernate.enable_lazy_load_no_trans} initializes a lazy
 * collection of a detached entity through a temporary StatelessSession. The children it loads get
 * their {@code appDefinition} as a proxy bound to that session. If the session is closed cleanly,
 * Hibernate releases the proxy; if the close fails, the proxy stays bound to the half-closed
 * stateless session, and using it throws "proxies cannot be fetched by a stateless session".
 *
 * <p>This test produces that state directly. It loads the entities through a StatelessSession,
 * gives each an {@code appDefinition} proxy created by that session's {@code internalLoad} (the
 * call Hibernate's loader makes for a lazy many-to-one), and keeps the session open while it uses
 * them. A proxy a query leaves in the entity itself is already released when the query returns,
 * so it cannot show the failed-close state. It checks the guard in
 * {@link AbstractAppVersionedObject#getAppDefinition()} (with {@link FormDefinition}) and the same
 * guard in {@link PackageDefinition#getAppDefinition()} and {@link PackageDefinition#getAppId()}.
 * Without either guard, its tests fail with a {@code SessionException}.</p>
 */
@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testAppsApplicationContext.xml"})
class StatelessSessionProxyGuardTest {

    static final String APP_ID = "statelessProxyGuardTest";
    static final Long APP_VERSION = 1L;
    static final String APP_NAME = "Stateless proxy guard test";
    static final String FORM_ID = "statelessProxyGuardForm";

    @Autowired
    AppDefinitionDao appDefinitionDao;
    @Autowired
    PackageDefinitionDao packageDefinitionDao;
    @Autowired
    FormDefinitionDao formDefinitionDao;
    @Autowired
    ApplicationContext applicationContext;
    SessionFactory appSessionFactory;

    @BeforeEach
    void createApp() {
        // lazy-init factory bean, so it is looked up by name rather than autowired by type
        appSessionFactory = applicationContext.getBean("appSessionFactory", SessionFactory.class);
        cleanUp();

        AppDefinition appDef = new AppDefinition();
        appDef.setId(APP_ID);
        appDef.setVersion(APP_VERSION);
        appDef.setName(APP_NAME);
        appDefinitionDao.saveOrUpdate(appDef);
        appDef = appDefinitionDao.loadVersion(APP_ID, APP_VERSION);
        assertNotNull(appDef);

        PackageDefinition pkg = new PackageDefinition();
        pkg.setId(APP_ID);
        pkg.setVersion(1L);
        pkg.setName("Stateless proxy guard test package");
        pkg.setAppDefinition(appDef);
        packageDefinitionDao.saveOrUpdate(pkg);

        FormDefinition formDef = new FormDefinition();
        formDef.setId(FORM_ID);
        formDef.setName("Stateless proxy guard test form");
        formDef.setTableName("stateless_guard");
        formDef.setJson("{}");
        formDef.setAppDefinition(appDef);
        formDefinitionDao.add(formDef);
    }

    @AfterEach
    void cleanUp() {
        appDefinitionDao.deleteAllVersions(APP_ID);
        try {
            File src = new File(AppDevUtil.getAppDevBaseDirectory() + File.separator + APP_ID);
            if (src.exists()) {
                FileUtils.deleteDirectory(src);
            }
        } catch (Exception e) {
            // the app source folder is only a by-product of saving the definitions
        }
    }

    @Test
    void packageDefinitionGetAppDefinitionReleasesTheProxy() {
        StatelessSession session = appSessionFactory.openStatelessSession();
        Transaction tx = session.beginTransaction();
        try {
            PackageDefinition pkg = loadPackageDefinition(session);
            pkg.setAppDefinition(boundAppDefinitionProxy(session));
            assertBoundToOpenStatelessSession(rawAppDefinition(pkg, PackageDefinition.class), session);

            assertEquals(APP_NAME, pkg.getAppDefinition().getName());
        } finally {
            tx.commit();
            session.close();
        }
    }

    @Test
    void packageDefinitionGetAppIdReleasesTheProxy() {
        StatelessSession session = appSessionFactory.openStatelessSession();
        Transaction tx = session.beginTransaction();
        try {
            PackageDefinition pkg = loadPackageDefinition(session);
            pkg.setAppDefinition(boundAppDefinitionProxy(session));
            assertBoundToOpenStatelessSession(rawAppDefinition(pkg, PackageDefinition.class), session);

            assertEquals(APP_ID, pkg.getAppId());
        } finally {
            tx.commit();
            session.close();
        }
    }

    @Test
    void appVersionedObjectGetAppDefinitionReleasesTheProxy() {
        StatelessSession session = appSessionFactory.openStatelessSession();
        Transaction tx = session.beginTransaction();
        try {
            FormDefinition formDef = session.createQuery(
                    "SELECT e FROM FormDefinition e WHERE e.id = :id AND e.appId = :appId AND e.appVersion = :appVersion", FormDefinition.class)
                    .setParameter("id", FORM_ID)
                    .setParameter("appId", APP_ID)
                    .setParameter("appVersion", APP_VERSION)
                    .getSingleResult();
            formDef.setAppDefinition(boundAppDefinitionProxy(session));
            assertBoundToOpenStatelessSession(rawAppDefinition(formDef, AbstractAppVersionedObject.class), session);

            assertEquals(APP_NAME, formDef.getAppDefinition().getName());
        } finally {
            tx.commit();
            session.close();
        }
    }

    private PackageDefinition loadPackageDefinition(StatelessSession session) {
        return session.createQuery("SELECT e FROM PackageDefinition e WHERE e.id = :id AND e.version = :version", PackageDefinition.class)
                .setParameter("id", APP_ID)
                .setParameter("version", 1L)
                .getSingleResult();
    }

    /** An uninitialized AppDefinition proxy bound to {@code session}, as its loader creates one. */
    private static AppDefinition boundAppDefinitionProxy(StatelessSession session) {
        AppDefinitionKey key = new AppDefinitionKey();
        key.setAppId(APP_ID);
        key.setVersion(APP_VERSION);
        return (AppDefinition) ((SharedSessionContractImplementor) session).internalLoad("AppDefinition", key, false, false);
    }

    /** Precondition: the reference is the state the guard exists for. */
    private static void assertBoundToOpenStatelessSession(Object appDefinition, StatelessSession session) {
        LazyInitializer initializer = HibernateProxy.extractLazyInitializer(appDefinition);
        assertNotNull(initializer, "appDefinition must be a proxy");
        assertTrue(initializer.isUninitialized(), "appDefinition must not be loaded yet");
        assertSame(session, initializer.getSession(), "appDefinition must be bound to the open stateless session");
    }

    /** Reads the field itself, so the guard in the getter does not run. */
    private static Object rawAppDefinition(Object owner, Class<?> declaringClass) {
        try {
            Field field = declaringClass.getDeclaredField("appDefinition");
            field.setAccessible(true);
            return field.get(owner);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
