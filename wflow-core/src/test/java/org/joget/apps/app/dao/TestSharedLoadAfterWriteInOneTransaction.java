package org.joget.apps.app.dao;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.FormDefinition;
import org.joget.apps.app.service.AppUtil;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit4.SpringJUnit4ClassRunner;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.Assert.*;

/**
 * A save inside an outer transaction (a form submission, an API call, an app import) updates the
 * app's row; a later load of another definition of the same app in the same transaction that is
 * not cached yet then loads a copy for sharing in
 * a transaction of its own (AppDefCache.loadForSharing), which reads the app's row on another
 * connection. On a database that locks rows for readers (SQL Server, DB2), that read would wait
 * for the outer transaction if it still held the row's lock, while the outer transaction waits
 * for the read. This checks, from another connection, whether the row is locked after the save,
 * and that the load after the save finishes.
 */
@RunWith(SpringJUnit4ClassRunner.class)
@ContextConfiguration(locations = {"classpath:testAppsApplicationContext.xml"})
public class TestSharedLoadAfterWriteInOneTransaction {

    private static final String APP_ID = "appSharedLoadAfterWrite";
    private static final String[] TABLES = {"wf_audit_trail", "app_form", "app_app"};

    private AppDefinition appDef;
    private final Timestamp seedTime = new Timestamp((System.currentTimeMillis() - 3600000L) / 1000L * 1000L);

    @SuppressWarnings("unchecked")
    private <T> T bean(String name) {
        return (T) AppUtil.getApplicationContext().getBean(name);
    }

    @Before
    public void seed() throws Exception {
        clean();
        try (Connection c = ((DataSource) bean("setupDataSource")).getConnection();
             PreparedStatement app = c.prepareStatement(
                    "INSERT INTO app_app (appId, appVersion, name, published, dateCreated, dateModified) VALUES (?, ?, ?, ?, ?, ?)")) {
            Timestamp ts = seedTime;
            app.setString(1, APP_ID); app.setLong(2, 1L); app.setString(3, APP_ID); app.setBoolean(4, true);
            app.setTimestamp(5, ts); app.setTimestamp(6, ts);
            app.executeUpdate();
        }
        appDef = loadApp();
        FormDefinitionDao dao = bean("formDefinitionDao");
        for (String id : new String[] {"formA", "formB"}) {
            FormDefinition f = new FormDefinition();
            f.setId(id);
            f.setName(id);
            f.setAppDefinition(appDef);
            f.setJson("{\"className\":\"org.joget.apps.form.model.Form\",\"properties\":{\"id\":\"" + id + "\"},\"elements\":[]}");
            assertTrue(dao.add(f));
        }
        // Each add stamped the app with the current time. A DATETIME without fractions keeps it
        // to the second, and MySQL rounds (MariaDB truncates), so it can read back up to half a
        // second ahead; a value cached before then counts as older than the app and is dropped
        // when read. Back to the seed time, an hour ago.
        try (Connection c = ((DataSource) bean("setupDataSource")).getConnection();
             PreparedStatement u = c.prepareStatement("UPDATE app_app SET dateModified = ? WHERE appId = ? AND appVersion = ?")) {
            u.setTimestamp(1, seedTime);
            u.setString(2, APP_ID);
            u.setLong(3, 1L);
            u.executeUpdate();
        }
        ((SessionFactory) bean("appSessionFactory")).getCache().evictAllRegions();
        appDef = loadApp();
    }

    @After
    public void cleanUp() throws Exception {
        clean();
    }

    private void clean() throws Exception {
        AppDefCache cache = bean("appFluCache");
        AppDefinition a = new AppDefinition();
        a.setAppId(APP_ID);
        a.setVersion(1L);
        cache.removeAll(a);
        ((SessionFactory) bean("appSessionFactory")).getCache().evictAllRegions();
        try (Connection c = ((DataSource) bean("setupDataSource")).getConnection(); Statement s = c.createStatement()) {
            for (String table : TABLES) {
                s.executeUpdate("DELETE FROM " + table + " WHERE appId = '" + APP_ID + "'");
            }
        }
        org.apache.commons.io.FileUtils.deleteQuietly(new java.io.File(org.joget.commons.util.SetupManager.getBaseDirectory(), "app_src/" + APP_ID));
    }

    private AppDefinition loadApp() {
        return ((AppDefinitionDao) bean("appDefinitionDao")).loadVersion(APP_ID, 1L);
    }

    /** "readable" if another connection can read the app's row within 5 s, else what stopped it. */
    private String readAppRowFromAnotherConnection() {
        try (Connection c = ((DataSource) bean("setupDataSource")).getConnection();
             PreparedStatement q = c.prepareStatement("SELECT name FROM app_app WHERE appId = ? AND appVersion = ?")) {
            q.setQueryTimeout(5);
            q.setString(1, APP_ID);
            q.setLong(2, 1L);
            try (ResultSet rs = q.executeQuery()) {
                return rs.next() ? "readable" : "no row";
            }
        } catch (SQLException e) {
            return "blocked or failed: " + e;
        }
    }

    @Test(timeout = 120000)
    public void loadAfterASaveInTheSameTransactionDoesNotWaitForTheSave() throws Exception {
        final FormDefinitionDao dao = bean("formDefinitionDao");
        final TransactionTemplate outer = bean("transactionTemplate");
        final AtomicReference<String> rowAfterSave = new AtomicReference<String>();
        final AtomicReference<Object> loaded = new AtomicReference<Object>();
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        final long[] loadMs = {-1};
        // nothing of this app cached, so no load below is served from an earlier one
        ((AppDefCache) bean("appFluCache")).removeAll(appDef);

        Thread request = new Thread(() -> {
            try {
                outer.execute(status -> {
                    // as in a real request: the app is loaded in this transaction and a definition
                    // of it is saved, which updates the app's row
                    AppDefinition app = loadApp();
                    FormDefinition a = dao.loadById("formA", app);
                    a.setDescription("changed " + System.nanoTime());
                    dao.update(a); // updates the app's row
                    rowAfterSave.set(readAppRowFromAnotherConnection());
                    long t = System.nanoTime();
                    loaded.set(dao.loadById("formB", app)); // misses: loads a copy for sharing
                    loadMs[0] = (System.nanoTime() - t) / 1000000L;
                    return null;
                });
            } catch (Throwable t) {
                failure.set(t);
            }
        }, "shared-load-after-write");
        request.setDaemon(true);
        request.start();
        request.join(60000);

        System.out.println("[shared load after write] row after save from another connection: " + rowAfterSave.get()
                + "; load after save: " + (request.isAlive() ? "STILL RUNNING after 60 s" : loadMs[0] + " ms")
                + "; failure: " + failure.get());
        assertFalse("the load after a save in the same transaction must not wait for the save's transaction", request.isAlive());
        assertNull("the request must not fail: " + failure.get(), failure.get());
        assertNotNull("the second form must load", loaded.get());
        assertEquals("another connection must be able to read the app's row after the save", "readable", rowAfterSave.get());
        // the load after the save loaded a copy for sharing: without it this test proves nothing
        assertNotNull("the second form must be shared after the load", ((AppDefCache) bean("appFluCache")).get(
                org.joget.commons.util.DynamicDataSourceManager.getCurrentProfile() + "_" + APP_ID + "_1_FORM_formB", appDef));
    }
}
