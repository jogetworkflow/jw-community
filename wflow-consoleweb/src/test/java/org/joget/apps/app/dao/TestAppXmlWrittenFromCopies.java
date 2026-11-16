package org.joget.apps.app.dao;

import java.io.ByteArrayOutputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import javax.sql.DataSource;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.proxy.HibernateProxy;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.AppResource;
import org.joget.apps.app.model.BuilderDefinition;
import org.joget.apps.app.model.DatalistDefinition;
import org.joget.apps.app.model.EnvironmentVariable;
import org.joget.apps.app.model.FormDefinition;
import org.joget.apps.app.model.Message;
import org.joget.apps.app.model.PackageDefinition;
import org.joget.apps.app.model.PluginDefaultProperties;
import org.joget.apps.app.model.UserviewDefinition;
import org.joget.apps.app.service.AppDevUtil;
import org.joget.apps.app.service.AppUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.simpleframework.xml.Serializer;
import org.simpleframework.xml.core.Persister;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The Git XML writers serialise copies of the app and its package instead of changing the
 * (possibly shared) app itself. The XML must stay what the writers produced when they changed the
 * app: each writer is compared with those steps run on a private, detached instance.
 */
@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testAppsApplicationContext.xml"})
public class TestAppXmlWrittenFromCopies {

    private static final String APP_ID = "appXmlWrittenFromCopies";
    private static final String[] TABLES = {"wf_audit_trail", "app_message", "app_plugin_default", "app_env_variable",
        "app_builder", "app_form", "app_datalist", "app_userview", "app_resource", "app_package", "app_app"};

    private AppDefinition appDef;

    @SuppressWarnings("unchecked")
    private <T> T bean(String name) {
        return (T) AppUtil.getApplicationContext().getBean(name);
    }

    private AppDefinition loadApp() {
        return ((AppDefinitionDao) bean("appDefinitionDao")).loadVersion(APP_ID, 1L);
    }

    @BeforeEach
    public void seed() throws Exception {
        clean();
        try (Connection c = ((DataSource) bean("setupDataSource")).getConnection();
             PreparedStatement app = c.prepareStatement(
                    "INSERT INTO app_app (appId, appVersion, name, published, dateCreated, dateModified, description, license, meta)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)");
             PreparedStatement form = c.prepareStatement(
                    "INSERT INTO app_package_activity_form (processDefId, activityDefId, packageId, packageVersion, ouid, type, formId,"
                    + " autoContinue, disableSaveAsDraft) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)");
             PreparedStatement pkg = c.prepareStatement(
                    "INSERT INTO app_package (packageId, packageVersion, name, appId, appVersion, dateCreated, dateModified)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            Timestamp ts = new Timestamp(System.currentTimeMillis() - 3600000L);
            app.setString(1, APP_ID); app.setLong(2, 1L); app.setString(3, APP_ID); app.setBoolean(4, true);
            app.setTimestamp(5, ts); app.setTimestamp(6, ts);
            app.setString(7, "an app description"); app.setString(8, "a license"); app.setString(9, "{\"m\":1}");
            app.executeUpdate();
            pkg.setString(1, APP_ID); pkg.setLong(2, 3L); pkg.setString(3, APP_ID); pkg.setString(4, APP_ID);
            pkg.setLong(5, 1L); pkg.setTimestamp(6, ts); pkg.setTimestamp(7, ts);
            pkg.executeUpdate();
            form.setString(1, "process1"); form.setString(2, "activity1"); form.setString(3, APP_ID); form.setLong(4, 3L);
            form.setString(5, "process1::activity1"); form.setString(6, "SINGLE"); form.setString(7, "f1");
            form.setBoolean(8, false); form.setBoolean(9, false);
            form.executeUpdate();
        }
        appDef = loadApp();
        Message m = new Message();
        m.setAppDefinition(appDef);
        m.setMessageKey("k1");
        m.setLocale("en_US");
        m.setMessage("Hello");
        assertTrue(((MessageDao) bean("messageDao")).add(m));
        PluginDefaultProperties p = new PluginDefaultProperties();
        p.setAppDefinition(appDef);
        p.setId("org.example.Plugin");
        p.setPluginName("Plugin");
        p.setPluginProperties("{\"a\":\"1\"}");
        assertTrue(((PluginDefaultPropertiesDao) bean("pluginDefaultPropertiesDao")).add(p));
        EnvironmentVariable e = new EnvironmentVariable();
        e.setAppDefinition(appDef);
        e.setId("e1");
        e.setValue("v1");
        assertTrue(((EnvironmentVariableDao) bean("environmentVariableDao")).add(e));
        FormDefinition f = new FormDefinition();
        f.setAppDefinition(appDef);
        f.setId("f1");
        f.setName("f1");
        f.setTableName("f1");
        f.setJson("{\"className\":\"org.joget.apps.form.model.Form\",\"properties\":{\"id\":\"f1\",\"tableName\":\"f1\"},\"elements\":[]}");
        assertTrue(((FormDefinitionDao) bean("formDefinitionDao")).add(f));
        UserviewDefinition u = new UserviewDefinition();
        u.setAppDefinition(appDef);
        u.setId("u1");
        u.setName("u1");
        u.setJson("{\"className\":\"org.joget.apps.userview.model.Userview\",\"properties\":{\"id\":\"u1\",\"name\":\"u1\"},\"categories\":[]}");
        assertTrue(((UserviewDefinitionDao) bean("userviewDefinitionDao")).add(u));
    }

    @AfterEach
    public void cleanUp() throws Exception {
        clean();
    }

    private void clean() throws Exception {
        AppDefinition a = new AppDefinition();
        a.setAppId(APP_ID);
        a.setVersion(1L);
        ((AppDefCache) bean("appFluCache")).removeAll(a);
        ((SessionFactory) bean("appSessionFactory")).getCache().evictAllRegions();
        try (Connection c = ((DataSource) bean("setupDataSource")).getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate("DELETE FROM app_package_activity_form WHERE packageId = '" + APP_ID + "'");
            for (String table : TABLES) {
                s.executeUpdate("DELETE FROM " + table + " WHERE appId = '" + APP_ID + "'");
            }
        }
        org.apache.commons.io.FileUtils.deleteQuietly(new java.io.File(org.joget.commons.util.SetupManager.getBaseDirectory(), "app_src/" + APP_ID));
    }

    @Test
    public void theXmlIsTheSameAsWhenTheWritersChangedTheAppItself() {
        TransactionTemplate tx = bean("transactionTemplate");
        String[] xml = tx.execute(status -> {
            status.setRollbackOnly();
            AppDefinition app = loadApp();
            // load every list, so the instance can be detached and changed below
            app.getFormDefinitionList().size();
            app.getDatalistDefinitionList().size();
            app.getUserviewDefinitionList().size();
            app.getBuilderDefinitionList().size();
            app.getPluginDefaultPropertiesList().size();
            app.getEnvironmentVariableList().size();
            app.getMessageList().size();
            app.getResourceList().size();
            PackageDefinition pkg = unproxy(app.getPackageDefinition());
            assertNotNull(pkg, "the package must load");
            String appXml = AppDevUtil.getAppDefinitionXml(app);
            String configXml = AppDevUtil.getAppConfigXml(app);

            // the steps the writers took before, on a detached instance that nothing else uses (the
            // package is evicted with the app; its fields are put back, and this transaction only
            // rolls back)
            Session session = ((SessionFactory) bean("appSessionFactory")).getCurrentSession();
            session.evict(app);
            return new String[] {appXml, configXml, appXmlChangingTheApp(app, pkg), configXmlChangingTheApp(app)};
        });
        System.out.println("[xml from copies] app definition xml:\n" + xml[0] + "\n[xml from copies] app config xml:\n" + xml[1]);
        assertEquals(xml[2], xml[0], "app definition xml");
        assertEquals(xml[3], xml[1], "app config xml");
        assertTrue(xml[0].contains("Hello") && xml[0].contains("<packageDefinition") && xml[0].contains("<version></version>"));
        // the seed must keep filling the fields a copy could miss, or the comparison above proves little
        assertTrue(xml[0].contains("an app description") && xml[0].contains("a license"), "app fields in the xml");
        assertTrue(xml[0].contains("process1::activity1"), "package map in the xml");
        assertFalse(xml[0].contains("<formDefinition>"), "forms are left out of the app definition xml");
        assertTrue(xml[1].contains("org.example.Plugin") && xml[1].contains("e1"));
        assertFalse(xml[1].contains("Hello"), "messages are left out of the app config xml");
    }

    private static PackageDefinition unproxy(PackageDefinition p) {
        return p instanceof HibernateProxy
                ? (PackageDefinition) ((HibernateProxy) p).getHibernateLazyInitializer().getImplementation() : p;
    }

    private static String serialize(AppDefinition app) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Serializer serializer = new Persister();
            serializer.write(app, baos);
            return baos.toString("UTF-8").replace("<version>" + app.getVersion() + "</version>", "<version></version>");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String appXmlChangingTheApp(AppDefinition app, PackageDefinition pkg) {
        Collection<FormDefinition> forms = app.getFormDefinitionList();
        Collection<DatalistDefinition> lists = app.getDatalistDefinitionList();
        Collection<UserviewDefinition> userviews = app.getUserviewDefinitionList();
        Collection<BuilderDefinition> builders = app.getBuilderDefinitionList();
        Collection<PluginDefaultProperties> pluginDefaults = app.getPluginDefaultPropertiesList();
        Collection<EnvironmentVariable> variables = app.getEnvironmentVariableList();
        Collection<PackageDefinition> packages = app.getPackageDefinitionList();
        Date created = app.getDateCreated();
        Date modified = app.getDateModified();
        Long packageVersion = pkg.getVersion();
        Date packageCreated = pkg.getDateCreated();
        Date packageModified = pkg.getDateModified();
        try {
            app.setFormDefinitionList(null);
            app.setDatalistDefinitionList(null);
            app.setUserviewDefinitionList(null);
            app.setBuilderDefinitionList(null);
            app.setDateCreated(null);
            app.setDateModified(null);
            pkg.setVersion(null);
            pkg.setDateCreated(null);
            pkg.setDateModified(null);
            Collection<PackageDefinition> single = new ArrayList<>();
            single.add(pkg);
            app.setPackageDefinitionList(single);
            app.setPluginDefaultPropertiesList(null);
            app.setEnvironmentVariableList(null);
            return serialize(app);
        } finally {
            app.setFormDefinitionList(forms);
            app.setDatalistDefinitionList(lists);
            app.setUserviewDefinitionList(userviews);
            app.setBuilderDefinitionList(builders);
            app.setPluginDefaultPropertiesList(pluginDefaults);
            app.setEnvironmentVariableList(variables);
            app.setPackageDefinitionList(packages);
            app.setDateCreated(created);
            app.setDateModified(modified);
            pkg.setVersion(packageVersion);
            pkg.setDateCreated(packageCreated);
            pkg.setDateModified(packageModified);
        }
    }

    private static String configXmlChangingTheApp(AppDefinition app) {
        Collection<Message> messages = app.getMessageList();
        Collection<AppResource> resources = app.getResourceList();
        Collection<PackageDefinition> packages = app.getPackageDefinitionList();
        app.setFormDefinitionList(null);
        app.setDatalistDefinitionList(null);
        app.setUserviewDefinitionList(null);
        app.setBuilderDefinitionList(null);
        app.setDateCreated(null);
        app.setDateModified(null);
        app.setPackageDefinitionList(null);
        app.setMessageList(null);
        app.setResourceList(null);
        try {
            return serialize(app);
        } finally {
            app.setMessageList(messages);
            app.setResourceList(resources);
            app.setPackageDefinitionList(packages);
        }
    }
}
