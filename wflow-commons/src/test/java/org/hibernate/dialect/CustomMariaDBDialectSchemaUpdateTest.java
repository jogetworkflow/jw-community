package org.hibernate.dialect;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.engine.jdbc.spi.JdbcServices;
import org.hibernate.tool.hbm2ddl.SchemaUpdate;
import org.hibernate.tool.schema.TargetType;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs a form-table style schema update against a real MySQL or MariaDB server, connected the way
 * Joget connects by default: {@code com.mysql.jdbc.Driver} with a {@code jdbc:mysql://} URL, and the
 * dialect picked by {@code CustomDialectResolver} from {@code hibernate.properties}.
 *
 * <p>Opt-in: each case is skipped unless its server is given in the environment, so a normal build
 * skips both. {@code JOGET_TEST_MYSQL_URL}, {@code JOGET_TEST_MYSQL_USER} and
 * {@code JOGET_TEST_MYSQL_PASSWORD} name a MySQL server; the same three variables with
 * {@code MARIADB} instead of {@code MYSQL} name a MariaDB server. For example
 * {@code JOGET_TEST_MYSQL_URL=jdbc:mysql://localhost:3306/jwdb_test}. The test creates and drops
 * its own table, {@code jwtest_dialect_schema_update}.</p>
 */
@Tag("mysql")
class CustomMariaDBDialectSchemaUpdateTest {

    private static final String TABLE = "jwtest_dialect_schema_update";
    private static final String MAPPING = "org/hibernate/dialect/CustomMariaDBDialectSchemaUpdate.hbm.xml";

    @Test
    void schemaUpdateAddsColumnOnMySql() throws Exception {
        runSchemaUpdate("MYSQL", false);
    }

    @Test
    void schemaUpdateAddsColumnOnMariaDb() throws Exception {
        runSchemaUpdate("MARIADB", true);
    }

    private void runSchemaUpdate(String server, boolean mariaDb) throws Exception {
        String url = System.getenv("JOGET_TEST_" + server + "_URL");
        Assumptions.assumeTrue(url != null && !url.isEmpty(), "JOGET_TEST_" + server + "_URL is not set");
        String user = System.getenv("JOGET_TEST_" + server + "_USER");
        String password = System.getenv("JOGET_TEST_" + server + "_PASSWORD");

        // Joget's own driver class, which hands the connection to MariaDB Connector/J
        Class.forName("com.mysql.jdbc.Driver");
        try (Connection con = DriverManager.getConnection(url, user, password);
                Statement st = con.createStatement()) {
            st.executeUpdate("drop table if exists " + TABLE);
            // the table as it was before a field was added to the form: c_added is missing
            st.executeUpdate("create table " + TABLE + " (id varchar(255) not null, c_name longtext, primary key (id))");
        }

        StandardServiceRegistry registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.connection.driver_class", "com.mysql.jdbc.Driver")
                .applySetting("hibernate.connection.url", url)
                .applySetting("hibernate.connection.username", user == null ? "" : user)
                .applySetting("hibernate.connection.password", password == null ? "" : password)
                .build();
        File script = File.createTempFile("jwtest-schema-update", ".sql");
        try {
            Dialect dialect = registry.getService(JdbcServices.class).getDialect();
            // hibernate.properties names CustomDialectResolver, which picks this dialect for the
            // MariaDB driver whatever the server is
            assertInstanceOf(CustomMariaDBDialect.class, dialect, "dialect resolved for " + url);

            Metadata metadata = new MetadataSources(registry).addResource(MAPPING).buildMetadata();
            SchemaUpdate schemaUpdate = new SchemaUpdate();
            schemaUpdate.setHaltOnError(false);
            schemaUpdate.setFormat(false);
            schemaUpdate.setDelimiter(";");
            schemaUpdate.setOutputFile(script.getPath());
            schemaUpdate.execute(EnumSet.of(TargetType.DATABASE, TargetType.SCRIPT), metadata);

            String ddl = new String(Files.readAllBytes(script.toPath()), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
            System.out.println("[" + server + " " + dialect.getVersion() + "] " + ddl.trim());
            List<?> errors = schemaUpdate.getExceptions();
            assertTrue(errors.isEmpty(), "DDL errors: " + errors);
            assertTrue(ddl.contains("add column c_added"), ddl);
            if (!mariaDb) {
                assertFalse(ddl.contains("if exists"), ddl);
            } else if (dialect.getVersion().isSameOrAfter(10, 5)) {
                assertTrue(ddl.contains("alter table if exists " + TABLE), ddl);
            }

            try (Connection con = DriverManager.getConnection(url, user, password);
                    ResultSet rs = con.getMetaData().getColumns(con.getCatalog(), null, TABLE, "c_added")) {
                assertTrue(rs.next(), "column c_added after the schema update");
                assertEquals("c_added", rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
            }
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
            script.delete();
            try (Connection con = DriverManager.getConnection(url, user, password);
                    Statement st = con.createStatement()) {
                st.executeUpdate("drop table if exists " + TABLE);
            }
        }
    }
}
