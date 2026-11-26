package org.joget.workflow.model.service;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Duplicate assignments (same ActivityId and ResourceId) make the engine's assignment lookup throw
 * NonUniqueQueryException. Force complete removes them first. These tests run the cleanup on
 * seeded rows in a real database.
 *
 * Database: H2 in memory by default. Set -Dqa.db.url, -Dqa.db.user, -Dqa.db.password and
 * -Dqa.db.driverJar (path to the JDBC driver jar) to run on MariaDB/MySQL or PostgreSQL.
 * The database must be a throwaway one: the tests drop and create SHKAssignmentsTable and
 * SHKResourcesTable (columns and unique keys as in jwdb-*.sql, without foreign keys).
 */
class WorkflowManagerImplDuplicateAssignmentTest {

    private static final String ACT = "9_2_crm_process1_approve_proposal";
    private static final String OTHER_ACT = "11_2_crm_process1_approve_proposal";
    private static final long ACT_OID = 1001232L;
    private static final long OTHER_ACT_OID = 1001300L;
    private static final long ADMIN = 1001201L, CAT = 1001202L, CLARK = 1001203L, DAVID = 1001204L;

    private Driver driver;
    private Connection con;
    private long cnt = 900000000L;

    @BeforeEach
    public void setUp() throws Exception {
        con = connect();
        exec("DROP TABLE IF EXISTS SHKAssignmentsTable");
        exec("DROP TABLE IF EXISTS SHKResourcesTable");
        String suffix = isMySql() ? " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci" : "";
        exec("CREATE TABLE SHKResourcesTable (Username varchar(100) NOT NULL, Name varchar(100), oid decimal(19,0) NOT NULL, version int NOT NULL, PRIMARY KEY (oid), CONSTRAINT I1_SHKResourcesTable UNIQUE (Username))" + suffix);
        exec("CREATE TABLE SHKAssignmentsTable (Activity decimal(19,0) NOT NULL, TheResource decimal(19,0) NOT NULL, ActivityId varchar(100) NOT NULL, ActivityProcessId varchar(100) NOT NULL, ActivityProcessDefName varchar(200) NOT NULL, ResourceId varchar(100) NOT NULL, IsAccepted smallint NOT NULL, IsValid smallint NOT NULL, CNT decimal(19,0) NOT NULL, oid decimal(19,0) NOT NULL, version int NOT NULL, PRIMARY KEY (oid), CONSTRAINT I1_SHKAssignmentsTable UNIQUE (CNT), CONSTRAINT I2_SHKAssignmentsTable UNIQUE (Activity, TheResource))" + suffix);
        resource("admin", ADMIN);
        resource("cat", CAT);
        resource("clark", CLARK);
        resource("david", DAVID);
    }

    @AfterEach
    public void tearDown() throws Exception {
        if (con != null) {
            exec("DROP TABLE IF EXISTS SHKAssignmentsTable");
            exec("DROP TABLE IF EXISTS SHKResourcesTable");
            con.close();
        }
    }

    /** the issue's case: a second admin row linked to another user's resource */
    @Test
    public void duplicateLinkedToAnotherUserIsRemovedAndTheCorrectRowKept() throws Exception {
        assign(101, ACT_OID, ADMIN, ACT, "admin");
        assign(102, ACT_OID, CAT, ACT, "admin");
        assign(201, OTHER_ACT_OID, ADMIN, OTHER_ACT, "admin");

        List<String> changes = cleanup(con, ACT);

        assertEquals(Arrays.asList("Removed duplicate assignment 102 of admin"), changes);
        assertEquals(Arrays.asList("101:" + ADMIN), rows(ACT, "admin"));
        assertEquals(Arrays.asList("201:" + ADMIN), rows(OTHER_ACT, "admin"), "other activity untouched");
        assertEquals(Collections.emptyList(), cleanup(con, ACT), "rerun is a no-op");
    }

    /** the developer's first scenario: both rows linked to other users, the oldest is kept and corrected */
    @Test
    public void bothRowsLinkedToOtherUsersKeepsOldestAndCorrectsIt() throws Exception {
        assign(101, ACT_OID, CAT, ACT, "admin");
        assign(102, ACT_OID, CLARK, ACT, "admin");

        List<String> changes = cleanup(con, ACT);

        assertEquals(Arrays.asList("Removed duplicate assignment 102 of admin", "Corrected resource of assignment 101 of admin"), changes);
        assertEquals(Arrays.asList("101:" + ADMIN), rows(ACT, "admin"));
        assertEquals(Collections.emptyList(), cleanup(con, ACT), "rerun is a no-op");
    }

    /**
     * Scenario A: 'Admin' is the same user as 'admin' where the database compares case-insensitively
     * (MariaDB/MySQL default collation), and a different user where it does not (PostgreSQL, H2).
     * Either way, afterwards the engine's lookup by (ActivityId, ResourceId) finds exactly one row.
     */
    @Test
    public void caseVariantFollowsTheDatabaseComparison() throws Exception {
        assign(101, ACT_OID, ADMIN, ACT, "admin");
        assign(102, ACT_OID, CAT, ACT, "Admin");

        List<String> changes = cleanup(con, ACT);

        System.out.println("QA2433 db=" + con.getMetaData().getDatabaseProductName() + " " + con.getMetaData().getDatabaseProductVersion() + " caseInsensitive=" + caseInsensitive() + " changes=" + changes);
        if (caseInsensitive()) {
            assertEquals(1, changes.size());
            assertTrue(changes.get(0).startsWith("Removed duplicate assignment 102 of "), changes.get(0));
            assertEquals(Arrays.asList(101L), oids(ACT));
        } else {
            assertEquals(Collections.emptyList(), changes);
            assertEquals(Arrays.asList(101L, 102L), oids(ACT));
        }
        assertEquals(1, lookupCount(ACT, "admin"));
        assertEquals(1, lookupCount(ACT, "Admin"));
    }

    /**
     * Scenario B: the correction of admin's kept row would hit the unique key (Activity, TheResource)
     * because clark's row already uses admin's resource; it is skipped, and cat's duplicate on the
     * same activity is still removed.
     */
    @Test
    public void uniqueKeyCollisionIsSkippedAndOtherUsersStillCleaned() throws Exception {
        assign(101, ACT_OID, DAVID, ACT, "admin");
        assign(102, ACT_OID, CLARK, ACT, "admin");
        assign(103, ACT_OID, ADMIN, ACT, "clark");
        assign(104, ACT_OID, CAT, ACT, "cat");
        assign(105, ACT_OID, 1001299L, ACT, "cat");

        List<String> changes = cleanup(con, ACT);

        assertEquals(new HashSet<String>(Arrays.asList("Removed duplicate assignment 102 of admin", "Removed duplicate assignment 105 of cat")), new HashSet<String>(changes));
        assertEquals(2, changes.size());
        assertEquals(Arrays.asList("101:" + DAVID), rows(ACT, "admin"), "admin kept, not corrected");
        assertEquals(Arrays.asList("104:" + CAT), rows(ACT, "cat"), "cat's correct row kept");
        assertEquals(Arrays.asList("103:" + ADMIN), rows(ACT, "clark"), "clark untouched");
        assertEquals(1, lookupCount(ACT, "admin"));
        assertEquals(1, lookupCount(ACT, "cat"));
        assertEquals(Collections.emptyList(), cleanup(con, ACT), "rerun is a no-op");
    }

    /** a second user with a single assignment on the same activity is not touched */
    @Test
    public void secondUserWithOneAssignmentIsUntouched() throws Exception {
        assign(101, ACT_OID, CAT, ACT, "admin");
        assign(102, ACT_OID, ADMIN, ACT, "admin");
        assign(103, ACT_OID, CLARK, ACT, "clark");

        List<String> changes = cleanup(con, ACT);

        assertEquals(Arrays.asList("Removed duplicate assignment 101 of admin"), changes);
        assertEquals(Arrays.asList("103:" + CLARK), rows(ACT, "clark"));
        assertEquals(Arrays.asList("102:" + ADMIN), rows(ACT, "admin"));
    }

    /** another request removed the duplicate already: nothing to do, nothing reported */
    @Test
    public void rerunAfterConcurrentDeleteIsNoOp() throws Exception {
        assign(101, ACT_OID, CAT, ACT, "admin");
        assign(102, ACT_OID, CLARK, ACT, "admin");
        try (Connection other = connect()) {
            assertEquals(2, cleanup(other, ACT).size());
        }
        assertEquals(Collections.emptyList(), cleanup(con, ACT));
        assertEquals(Arrays.asList("101:" + ADMIN), rows(ACT, "admin"));
    }

    /** many requests clean the same activity at once: each change is reported once in total */
    @Test
    public void concurrentCleanupsReportEachChangeOnce() throws Exception {
        for (int round = 0; round < 10; round++) {
            exec("DELETE FROM SHKAssignmentsTable");
            assign(101, ACT_OID, CLARK, ACT, "admin");
            assign(102, ACT_OID, DAVID, ACT, "admin");
            assign(103, ACT_OID, 1001297L, ACT, "admin");
            assign(104, ACT_OID, 1001298L, ACT, "cat");
            assign(105, ACT_OID, CAT, ACT, "cat");

            int threads = 8;
            final CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            List<Future<List<String>>> results = new ArrayList<Future<List<String>>>();
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(new Callable<List<String>>() {
                    public List<String> call() throws Exception {
                        try (Connection c = connect()) {
                            List<String> changes = new ArrayList<String>();
                            start.await();
                            WorkflowManagerImpl.removeDuplicateAssignments(c, ACT, changes);
                            return changes;
                        }
                    }
                }));
            }
            start.countDown();
            List<String> all = new ArrayList<String>();
            for (Future<List<String>> f : results) {
                all.addAll(f.get());
            }
            pool.shutdown();

            Collections.sort(all);
            List<String> expected = new ArrayList<String>(Arrays.asList(
                    "Removed duplicate assignment 102 of admin",
                    "Removed duplicate assignment 103 of admin",
                    "Corrected resource of assignment 101 of admin",
                    "Removed duplicate assignment 104 of cat"));
            Collections.sort(expected);
            assertEquals(expected, all, "round " + round);
            assertEquals(Arrays.asList("101:" + ADMIN), rows(ACT, "admin"));
            assertEquals(Arrays.asList("105:" + CAT), rows(ACT, "cat"));
        }
    }

    // ---- helpers

    private static List<String> cleanup(Connection c, String activityId) throws SQLException {
        List<String> changes = new ArrayList<String>();
        WorkflowManagerImpl.removeDuplicateAssignments(c, activityId, changes);
        return changes;
    }

    private Connection connect() throws Exception {
        String url = System.getProperty("qa.db.url", "jdbc:h2:mem:qa2433;DB_CLOSE_DELAY=-1");
        Properties p = new Properties();
        p.setProperty("user", System.getProperty("qa.db.user", "sa"));
        p.setProperty("password", System.getProperty("qa.db.password", ""));
        if (driver == null) {
            String jar = System.getProperty("qa.db.driverJar");
            if (jar == null || jar.isEmpty()) {
                driver = java.sql.DriverManager.getDriver(url);
            } else {
                ClassLoader cl = new URLClassLoader(new URL[]{new File(jar).toURI().toURL()}, getClass().getClassLoader());
                for (Driver d : java.util.ServiceLoader.load(Driver.class, cl)) {
                    if (d.acceptsURL(url)) {
                        driver = d;
                        break;
                    }
                }
            }
        }
        Connection c = driver.connect(url, p);
        c.setAutoCommit(true);
        return c;
    }

    private boolean isMySql() throws SQLException {
        String name = con.getMetaData().getDatabaseProductName().toLowerCase();
        return name.contains("mysql") || name.contains("mariadb");
    }

    private boolean caseInsensitive() throws SQLException {
        try (Statement s = con.createStatement(); ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM SHKResourcesTable WHERE Username = 'ADMIN'")) {
            rs.next();
            return rs.getLong(1) == 1;
        }
    }

    private void exec(String sql) throws SQLException {
        try (Statement s = con.createStatement()) {
            s.executeUpdate(sql);
        }
    }

    private void resource(String username, long oid) throws SQLException {
        try (PreparedStatement ps = con.prepareStatement("INSERT INTO SHKResourcesTable (Username, Name, oid, version) VALUES (?, ?, ?, 0)")) {
            ps.setString(1, username);
            ps.setString(2, username);
            ps.setLong(3, oid);
            ps.executeUpdate();
        }
    }

    private void assign(long oid, long activity, long theResource, String activityId, String resourceId) throws SQLException {
        try (PreparedStatement ps = con.prepareStatement("INSERT INTO SHKAssignmentsTable (Activity, TheResource, ActivityId, ActivityProcessId, ActivityProcessDefName, ResourceId, IsAccepted, IsValid, CNT, oid, version) VALUES (?, ?, ?, '2_crm_process1', 'crm#1#process1', ?, 0, 1, ?, ?, 0)")) {
            ps.setLong(1, activity);
            ps.setLong(2, theResource);
            ps.setString(3, activityId);
            ps.setString(4, resourceId);
            ps.setLong(5, cnt++);
            ps.setLong(6, oid);
            ps.executeUpdate();
        }
    }

    /** "oid:TheResource" of the rows the engine's lookup would find, ordered by oid */
    private List<String> rows(String activityId, String resourceId) throws SQLException {
        List<String> rows = new ArrayList<String>();
        try (PreparedStatement ps = con.prepareStatement("SELECT oid, TheResource FROM SHKAssignmentsTable WHERE ActivityId = ? AND ResourceId = ? ORDER BY oid")) {
            ps.setString(1, activityId);
            ps.setString(2, resourceId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(rs.getLong(1) + ":" + rs.getLong(2));
                }
            }
        }
        return rows;
    }

    private List<Long> oids(String activityId) throws SQLException {
        List<Long> oids = new ArrayList<Long>();
        try (PreparedStatement ps = con.prepareStatement("SELECT oid FROM SHKAssignmentsTable WHERE ActivityId = ? ORDER BY oid")) {
            ps.setString(1, activityId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    oids.add(rs.getLong(1));
                }
            }
        }
        return oids;
    }

    /** rows the engine's lookup by (ActivityId, ResourceId) returns; it requires exactly one */
    private int lookupCount(String activityId, String resourceId) throws SQLException {
        return rows(activityId, resourceId).size();
    }
}
