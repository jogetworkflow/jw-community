package org.joget.apps.app.dao;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.sql.DataSource;
import org.apache.commons.io.FileUtils;
import org.hibernate.SessionFactory;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.BuilderDefinition;
import org.joget.apps.app.model.DatalistDefinition;
import org.joget.apps.app.model.EnvironmentVariable;
import org.joget.apps.app.model.FormDefinition;
import org.joget.apps.app.model.UserviewDefinition;
import org.joget.apps.app.model.Message;
import org.joget.apps.app.model.PluginDefaultProperties;
import org.joget.apps.app.service.AppDevUtil;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.service.AppUtil;
import org.joget.commons.util.SetupManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assertions;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * App definition journeys that go through the definition caches: messages with their en_US
 * fallback, plugin default properties, custom builders and environment variables, each changed
 * both in a transaction of its own and inside an outer transaction (as a form submission or an
 * API call does), the app definition and app config XML written for Git, export and import, and a
 * new version. Each journey prints a line starting with {@code [app journey]} so that runs on two
 * builds can be compared line by line.
 */
@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testAppsApplicationContext.xml"})
public class TestAppDefinitionJourneysAcrossCaches {

    private static final String APP_ID = "appJourneysAcrossCaches";
    private static final String[] TABLES = {"wf_audit_trail", "app_message", "app_plugin_default", "app_env_variable", "app_builder",
        "app_form", "app_datalist", "app_userview", "app_resource", "app_package", "app_app"};

    /** The seeded form's table, unique to this test: import and new version create app_fd_ of it. */
    private static final String FORM_TABLE = "jrny2280";

    private AppDefinition appDef;

    private <T> T bean(String name) {
        return (T) AppUtil.getApplicationContext().getBean(name);
    }

    private TransactionTemplate outerTransaction() {
        return bean("transactionTemplate");
    }

    @BeforeEach
    public void seed() throws Exception {
        clean();
        try (Connection c = ((DataSource) bean("setupDataSource")).getConnection();
             PreparedStatement app = c.prepareStatement(
                    "INSERT INTO app_app (appId, appVersion, name, published, dateCreated, dateModified) VALUES (?, ?, ?, ?, ?, ?)")) {
            Timestamp ts = new Timestamp(System.currentTimeMillis() - 3600000L);
            app.setString(1, APP_ID); app.setLong(2, 1L); app.setString(3, APP_ID); app.setBoolean(4, true);
            app.setTimestamp(5, ts); app.setTimestamp(6, ts);
            app.executeUpdate();
        }
        appDef = loadApp(1L);
    }

    @AfterEach
    public void cleanUp() throws Exception {
        clean();
        try (Connection c = ((DataSource) bean("setupDataSource")).getConnection(); Statement s = c.createStatement()) {
            s.executeQuery("SELECT COUNT(*) FROM app_fd_" + FORM_TABLE).close();
            Assertions.fail("the test's form table must be dropped");
        } catch (java.sql.SQLException expected) {
            // dropped
        }
    }

    private void clean() throws Exception {
        AppDefCache cache = bean("appFluCache");
        for (long v = 1; v <= 3; v++) {
            AppDefinition a = new AppDefinition();
            a.setAppId(APP_ID);
            a.setVersion(v);
            cache.removeAll(a);
        }
        ((SessionFactory) bean("appSessionFactory")).getCache().evictAllRegions();
        try (Connection c = ((DataSource) bean("setupDataSource")).getConnection(); Statement s = c.createStatement()) {
            for (String table : TABLES) {
                s.executeUpdate("DELETE FROM " + table + " WHERE appId = '" + APP_ID + "'");
            }
        }
        try (Connection c = ((DataSource) bean("setupDataSource")).getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate("DROP TABLE app_fd_" + FORM_TABLE);
        } catch (java.sql.SQLException e) {
            // not created (yet)
        }
        FileUtils.deleteQuietly(new File(SetupManager.getBaseDirectory(), "app_src/" + APP_ID));
    }

    private AppDefinition loadApp(long version) {
        return ((AppDefinitionDao) bean("appDefinitionDao")).loadVersion(APP_ID, version);
    }

    private void addMessage(String key, String locale, String text) {
        Message m = new Message();
        m.setAppDefinition(appDef);
        m.setMessageKey(key);
        m.setLocale(locale);
        m.setMessage(text);
        assertTrue(((MessageDao) bean("messageDao")).add(m));
    }

    private static String print(String journey, Object result) {
        String line = "[app journey] " + journey + ": " + result;
        System.out.println(line);
        return line;
    }

    @Test
    public void messagesKeepTheirEnglishFallbackAndChangesInsideATransaction() {
        final MessageDao dao = bean("messageDao");
        addMessage("k1", "en_US", "Hello");
        addMessage("k2", "en_US", "Bye");
        addMessage("k1", "fr_FR", "Bonjour");
        appDef = loadApp(1L);

        Map<String, Message> fr = dao.getCachedMessageList("fr_FR", appDef);
        print("messages fr", fr.get("k1").getMessage() + "," + fr.get("k2").getMessage());
        assertEquals("Bonjour", fr.get("k1").getMessage());
        assertEquals("Bye", fr.get("k2").getMessage(), "the en_US message stands in for a missing fr_FR one");

        String inside = outerTransaction().execute(status -> {
            Message m = dao.loadByMessageKey("k1", "fr_FR", appDef);
            m.setMessage("Salut");
            dao.update(m);
            return dao.getCachedMessageList("fr_FR", appDef).get("k1").getMessage();
        });
        print("messages fr after update inside a transaction", inside);
        assertEquals("Salut", inside);
        assertEquals("Salut", dao.getCachedMessageList("fr_FR", loadApp(1L)).get("k1").getMessage());
        assertEquals("Hello", dao.getCachedMessageList("en_US", loadApp(1L)).get("k1").getMessage());
    }

    @Test
    public void pluginDefaultsAndBuildersChangeInsideATransaction() {
        final PluginDefaultPropertiesDao defaults = bean("pluginDefaultPropertiesDao");
        final BuilderDefinitionDao builders = bean("builderDefinitionDao");
        PluginDefaultProperties p = new PluginDefaultProperties();
        p.setAppDefinition(appDef);
        p.setId("org.example.Plugin");
        p.setPluginName("Plugin");
        p.setPluginProperties("{\"a\":\"1\"}");
        assertTrue(defaults.add(p));
        BuilderDefinition b = new BuilderDefinition();
        b.setAppDefinition(appDef);
        b.setId("b1");
        b.setName("b1");
        b.setType("custom");
        b.setJson("{}");
        assertTrue(builders.add(b));
        appDef = loadApp(1L);

        assertEquals("{\"a\":\"1\"}", defaults.loadById("org.example.Plugin", appDef).getPluginProperties());
        assertNotNull(builders.loadById("b1", appDef));

        String inside = outerTransaction().execute(status -> {
            PluginDefaultProperties loaded = defaults.loadById("org.example.Plugin", appDef);
            loaded.setPluginProperties("{\"a\":\"2\"}");
            defaults.update(loaded);
            String props = defaults.loadById("org.example.Plugin", appDef).getPluginProperties();
            assertNull(defaults.loadById("org.example.Missing", appDef), "an unknown plugin has no defaults");
            assertNotNull(builders.loadById("b1", appDef));
            builders.delete("b1", appDef);
            return props + "," + builders.loadById("b1", appDef);
        });
        print("plugin defaults and builder inside a transaction", inside);
        assertEquals("{\"a\":\"2\"},null", inside);
        AppDefinition fresh = loadApp(1L);
        assertEquals("{\"a\":\"2\"}", defaults.loadById("org.example.Plugin", fresh).getPluginProperties());
        assertNull(builders.loadById("b1", fresh));
        assertNull(defaults.loadById("org.example.Missing", fresh));
    }

    @Test
    public void environmentVariablesChangeInsideATransaction() {
        final EnvironmentVariableDao dao = bean("environmentVariableDao");
        EnvironmentVariable e = new EnvironmentVariable();
        e.setAppDefinition(appDef);
        e.setId("e1");
        e.setValue("v1");
        assertTrue(dao.add(e));
        appDef = loadApp(1L);
        String inside = outerTransaction().execute(status -> {
            EnvironmentVariable loaded = dao.loadById("e1", appDef);
            loaded.setValue("v2");
            dao.update(loaded);
            return dao.loadById("e1", appDef).getValue();
        });
        print("environment variable inside a transaction", inside);
        assertEquals("v2", inside);
        assertEquals("v2", dao.loadById("e1", loadApp(1L)).getValue());
    }

    @Test
    public void gitXmlExportImportAndNewVersionCarryEveryList() throws Exception {
        addMessage("k1", "en_US", "Hello");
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
        BuilderDefinition b = new BuilderDefinition();
        b.setAppDefinition(appDef);
        b.setId("b1");
        b.setName("b1");
        b.setType("custom");
        b.setJson("{}");
        assertTrue(((BuilderDefinitionDao) bean("builderDefinitionDao")).add(b));
        FormDefinition f = new FormDefinition();
        f.setAppDefinition(appDef);
        f.setId("f1");
        f.setName("f1");
        f.setTableName(FORM_TABLE);
        f.setJson("{\"className\":\"org.joget.apps.form.model.Form\",\"properties\":{\"id\":\"f1\",\"tableName\":\"" + FORM_TABLE + "\"},\"elements\":[]}");
        assertTrue(((FormDefinitionDao) bean("formDefinitionDao")).add(f));
        DatalistDefinition l = new DatalistDefinition();
        l.setAppDefinition(appDef);
        l.setId("l1");
        l.setName("l1");
        l.setJson("{\"id\":\"l1\",\"name\":\"l1\"}");
        assertTrue(((DatalistDefinitionDao) bean("datalistDefinitionDao")).add(l));
        UserviewDefinition u = new UserviewDefinition();
        u.setAppDefinition(appDef);
        u.setId("u1");
        u.setName("u1");
        u.setJson("{\"className\":\"org.joget.apps.userview.model.Userview\",\"properties\":{\"id\":\"u1\",\"name\":\"u1\"},\"categories\":[]}");
        assertTrue(((UserviewDefinitionDao) bean("userviewDefinitionDao")).add(u));

        AppDefinition app = loadApp(1L);
        String appXml = AppDevUtil.getAppDefinitionXml(app);
        String configXml = AppDevUtil.getAppConfigXml(app);
        print("app definition xml", digest(appXml));
        print("app config xml", digest(configXml));
        print("lists after the xml", app.getFormDefinitionList().size() + " forms, " + app.getMessageList().size()
                + " messages, " + app.getPluginDefaultPropertiesList().size() + " plugin defaults, "
                + app.getEnvironmentVariableList().size() + " environment variables, "
                + app.getBuilderDefinitionList().size() + " builders");
        // the digests of the XML the writers produced when they changed the app itself instead of
        // a copy: written from a copy, the XML must stay the same. A deliberate change to the XML
        // (a new element, a serializer upgrade) changes them too: then check the XML and update them
        String hint = " (if the XML was changed on purpose, check it and update the digest)";
        assertEquals("fef9503f1b86be1b (677 chars)", digest(appXml), "app definition xml changed" + hint + ":\n" + appXml);
        assertEquals("b0500fda966175ab (967 chars)", digest(configXml), "app config xml changed" + hint + ":\n" + configXml);
        assertTrue(appXml.contains("Hello"));
        assertTrue(configXml.contains("org.example.Plugin") && configXml.contains("e1"));
        assertEquals(1, app.getMessageList().size(), "the lists are back after the xml");
        assertEquals(1, app.getBuilderDefinitionList().size());

        AppService appService = bean("appService");
        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        appService.exportApp(APP_ID, "1", zip);
        print("export entries", zipEntries(zip.toByteArray()));

        AppDefinition imported = appService.importApp(zip.toByteArray());
        AppDefinition importedApp = loadApp(imported.getVersion());
        String counts = counts(importedApp);
        print("imported version " + imported.getVersion(), counts);
        assertEquals("1 forms, 1 datalists, 1 userviews, 1 messages, 1 plugin defaults, 1 environment variables, 1 builders", counts);

        AppDefinition next = appService.createNewAppDefinitionVersion(APP_ID, 1L);
        String nextCounts = counts(loadApp(next.getVersion()));
        print("new version " + next.getVersion(), nextCounts);
        assertEquals(counts, nextCounts);
    }

    private static String counts(AppDefinition app) {
        return app.getFormDefinitionList().size() + " forms, " + app.getDatalistDefinitionList().size() + " datalists, "
                + app.getUserviewDefinitionList().size() + " userviews, " + app.getMessageList().size() + " messages, " + app.getPluginDefaultPropertiesList().size()
                + " plugin defaults, " + app.getEnvironmentVariableList().size() + " environment variables, "
                + app.getBuilderDefinitionList().size() + " builders";
    }

    private static String digest(String xml) throws Exception {
        String stable = xml.replaceAll("<date(Created|Modified)>[^<]*</date(Created|Modified)>", "");
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(stable.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            sb.append(String.format("%02x", hash[i]));
        }
        return sb + " (" + stable.length() + " chars)";
    }

    private static String zipEntries(byte[] zip) throws Exception {
        List<String> names = new ArrayList<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                names.add(entry.getName());
            }
        }
        Collections.sort(names);
        return names.toString();
    }
}
