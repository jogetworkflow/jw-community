package org.hibernate.dialect;

import org.hibernate.engine.jdbc.dialect.spi.DialectResolutionInfo;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Joget's {@code com.mysql.jdbc.Driver} hands connections to the MariaDB driver, so
 * {@link CustomMariaDBDialect} is also used for MySQL servers. MySQL rejects
 * {@code ALTER TABLE IF EXISTS} and has none of MariaDB's other IF EXISTS forms or
 * {@code INSERT ... RETURNING}, and MariaDB has the first and the last only from 10.5,
 * so each flag is checked per server.
 */
class CustomMariaDBDialectTest {

    @Test
    void mysqlServerGetsPlainAlterTable() {
        // what MariaDB Connector/J 2.7.x reports for a MySQL 8.4 server
        CustomMariaDBDialect dialect = new CustomMariaDBDialect(new StubInfo("MySQL", "8.4.5", 8, 4));

        assertFalse(dialect.supportsIfExistsAfterAlterTable());
        assertEquals("alter table app_app", dialect.getAlterTableString("app_app"));
    }

    @Test
    void mariaDbServerKeepsIfExists() {
        CustomMariaDBDialect dialect = new CustomMariaDBDialect(new StubInfo("MariaDB", "11.4.5-MariaDB-ubu2404", 11, 4));

        assertTrue(dialect.supportsIfExistsAfterAlterTable());
        assertEquals("alter table if exists app_app", dialect.getAlterTableString("app_app"));
    }

    @Test
    void mysql80GetsNoMariaDbOnlyFeature() {
        assertNoMariaDbOnlyFeature(new CustomMariaDBDialect(new StubInfo("MySQL", "8.0.40", 8, 0)));
    }

    @Test
    void mysql84GetsNoMariaDbOnlyFeature() {
        assertNoMariaDbOnlyFeature(new CustomMariaDBDialect(new StubInfo("MySQL", "8.4.5", 8, 4)));
    }

    @Test
    void unknownServerIsNotTreatedAsMariaDb() {
        assertNoMariaDbOnlyFeature(new CustomMariaDBDialect(new StubInfo(null, "10.6.20", 10, 6)));
    }

    @Test
    void mariaDb104HasNoAlterTableIfExistsOrInsertReturning() {
        CustomMariaDBDialect dialect = new CustomMariaDBDialect(new StubInfo("MariaDB", "10.4.34-MariaDB", 10, 4));

        assertFalse(dialect.supportsIfExistsAfterAlterTable());
        assertFalse(dialect.supportsInsertReturning());
        assertTrue(dialect.supportsIfExistsBeforeIndexName());
        assertTrue(dialect.supportsIfExistsBeforeConstraintName());
        assertEquals("alter table app_app", dialect.getAlterTableString("app_app"));
    }

    @Test
    void mariaDb105GetsAlterTableIfExistsAndInsertReturning() {
        assertAllMariaDbFeatures(new CustomMariaDBDialect(new StubInfo("MariaDB", "10.5.27-MariaDB", 10, 5)));
    }

    @Test
    void mariaDb106GetsAlterTableIfExistsAndInsertReturning() {
        assertAllMariaDbFeatures(new CustomMariaDBDialect(new StubInfo("MariaDB", "10.6.20-MariaDB", 10, 6)));
    }

    @Test
    void mariaDb114GetsAlterTableIfExistsAndInsertReturning() {
        assertAllMariaDbFeatures(new CustomMariaDBDialect(new StubInfo("MariaDB", "11.4.5-MariaDB-ubu2404", 11, 4)));
    }

    private static void assertNoMariaDbOnlyFeature(CustomMariaDBDialect dialect) {
        assertFalse(dialect.supportsIfExistsAfterAlterTable());
        assertFalse(dialect.supportsIfExistsBeforeIndexName());
        assertFalse(dialect.supportsIfExistsBeforeConstraintName());
        assertFalse(dialect.supportsInsertReturning());
        assertEquals("alter table app_app", dialect.getAlterTableString("app_app"));
    }

    private static void assertAllMariaDbFeatures(CustomMariaDBDialect dialect) {
        assertTrue(dialect.supportsIfExistsAfterAlterTable());
        assertTrue(dialect.supportsIfExistsBeforeIndexName());
        assertTrue(dialect.supportsIfExistsBeforeConstraintName());
        assertTrue(dialect.supportsInsertReturning());
        assertEquals("alter table if exists app_app", dialect.getAlterTableString("app_app"));
    }

    /**
     * The values a driver would return from DatabaseMetaData. No metadata object is given,
     * so the dialect falls back to its configuration defaults and needs no connection.
     */
    private static class StubInfo implements DialectResolutionInfo {
        private final String databaseName;
        private final String databaseVersion;
        private final int majorVersion;
        private final int minorVersion;

        StubInfo(String databaseName, String databaseVersion, int majorVersion, int minorVersion) {
            this.databaseName = databaseName;
            this.databaseVersion = databaseVersion;
            this.majorVersion = majorVersion;
            this.minorVersion = minorVersion;
        }

        @Override
        public String getDatabaseName() {
            return databaseName;
        }

        @Override
        public String getDatabaseVersion() {
            return databaseVersion;
        }

        @Override
        public int getDatabaseMajorVersion() {
            return majorVersion;
        }

        @Override
        public int getDatabaseMinorVersion() {
            return minorVersion;
        }

        @Override
        public String getDriverName() {
            return "MariaDB Connector/J";
        }

        @Override
        public int getDriverMajorVersion() {
            return 2;
        }

        @Override
        public int getDriverMinorVersion() {
            return 7;
        }

        @Override
        public String getSQLKeywords() {
            return "";
        }
    }
}
