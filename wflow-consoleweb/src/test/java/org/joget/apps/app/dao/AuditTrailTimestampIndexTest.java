package org.joget.apps.app.dao;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.orm.jpa.hibernate.LocalSessionFactoryBean;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

/**
 * {@code wf_audit_trail.timestamp} must be indexed, and an existing install must get the index on
 * upgrade without a manual step.
 *
 * <p>The Audit Trail listing orders by {@code timestamp} and filters on a {@code timestamp} range,
 * and the table is never purged. Without the index every page view reads and sorts the whole table:
 * 45 s on a 1.46M-row production table.</p>
 *
 * <p>The index is declared in {@code AuditTrail.hbm.xml}, so {@code reportSessionFactory}'s
 * {@code hbm2ddl.auto=update} creates it. The install scripts create it too, so the first test alone
 * cannot tell whether an upgraded install gets it; the second test removes it and runs the same
 * schema update the session factory runs at startup.</p>
 *
 * <p>On Oracle the mapping's single-column index serves the date-range filter but not the unfiltered
 * listing, because Oracle leaves rows whose keys are all NULL out of an index. The Oracle install
 * script therefore creates it as ({@code timestamp}, {@code id}) under the same name; this test
 * restores whichever columns it found.</p>
 *
 * <p>Falsifiable: remove the {@code index} attribute from {@code AuditTrail.hbm.xml} and
 * {@link #schemaUpdateCreatesTheIndexOnAnExistingTable()} fails.</p>
 */
@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testAppsApplicationContext.xml"})
public class AuditTrailTimestampIndexTest {

    static final String INDEX_NAME = "idx_wf_audit_trail_timestamp";
    static final String MAPPING = "/org/joget/apps/app/model/AuditTrail.hbm.xml";

    @Autowired
    private ApplicationContext applicationContext;

    @Test
    public void timestampIsIndexedOnThisDialect() throws Exception {
        buildReportSessionFactory();
        Assertions.assertNotNull(findTimestampIndex(), "no index on wf_audit_trail.timestamp - the"
                + " Audit Trail listing reads and sorts the whole table on this dialect");
    }

    @Test
    public void schemaUpdateCreatesTheIndexOnAnExistingTable() throws Exception {
        buildReportSessionFactory();
        dropIndexIfPresent();
        Assertions.assertNull(findTimestampIndex(),
                "fixture: the index should be gone before the schema update");

        runSchemaUpdate();

        String index = findTimestampIndex();
        Assertions.assertNotNull(index, "hbm2ddl update did not create " + INDEX_NAME + " on"
                + " wf_audit_trail.timestamp - upgraded installs keep a full table sort on every"
                + " Audit Trail page");
    }

    /** Columns of the index this test dropped, in order, or null if it dropped nothing. */
    private List<String> droppedColumns;

    /**
     * Put back exactly the index this test dropped, whatever happened after the drop: the schema
     * update recreates it single-column, which would downgrade a two-column Oracle install index.
     */
    @AfterEach
    public void restoreIndex() throws Exception {
        if (droppedColumns == null || droppedColumns.equals(indexColumns())) {
            return;
        }
        if (findTimestampIndex() != null) {
            dropIndex();
        }
        try (Connection c = dataSource().getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate("CREATE INDEX " + INDEX_NAME + " ON wf_audit_trail ("
                    + String.join(", ", droppedColumns) + ")");
        }
    }

    /** reportSessionFactory is lazy and bootstraps in the background; touching it waits for its schema update. */
    private void buildReportSessionFactory() {
        ((SessionFactory) applicationContext.getBean("reportSessionFactory")).getMetamodel();
    }

    /** The same schema update reportSessionFactory runs, on the AuditTrail mapping alone. */
    private void runSchemaUpdate() throws Exception {
        LocalSessionFactoryBean factory = new LocalSessionFactoryBean();
        factory.setDataSource(dataSource());
        factory.setMappingResources(MAPPING);
        Properties props = new Properties();
        props.setProperty("hibernate.hbm2ddl.auto", "update");
        props.setProperty("hibernate.hbm2ddl.jdbc_metadata_extraction_strategy", "individually");
        factory.setHibernateProperties(props);
        factory.afterPropertiesSet();
        factory.destroy();
    }

    private DataSource dataSource() {
        return (DataSource) applicationContext.getBean("setupDataSource");
    }

    /**
     * {@link #INDEX_NAME} if it exists with wf_audit_trail.timestamp as its first column, or null.
     * Matched by name: an index someone added by hand under another name does not count, because
     * the schema update would still create this one.
     */
    private String findTimestampIndex() throws Exception {
        List<String> columns = indexColumns();
        return !columns.isEmpty() && "timestamp".equalsIgnoreCase(columns.get(0)) ? INDEX_NAME : null;
    }

    /** Columns of {@link #INDEX_NAME} on wf_audit_trail, in key order; empty if there is no such index. */
    private List<String> indexColumns() throws Exception {
        List<String> columns = new ArrayList<>();
        try (Connection c = dataSource().getConnection()) {
            DatabaseMetaData md = c.getMetaData();
            // Dialects disagree on identifier case, so try the spellings rather than guess. The
            // schema is passed so a shared PostgreSQL/Oracle server cannot answer from another schema.
            for (String table : new String[]{"wf_audit_trail", "WF_AUDIT_TRAIL"}) {
                try (ResultSet rs = md.getIndexInfo(c.getCatalog(), c.getSchema(), table, false, true)) {
                    while (rs.next()) {
                        if (INDEX_NAME.equalsIgnoreCase(rs.getString("INDEX_NAME"))) {
                            int position = rs.getShort("ORDINAL_POSITION");
                            while (columns.size() < position) {
                                columns.add(null);
                            }
                            columns.set(position - 1, rs.getString("COLUMN_NAME"));
                        }
                    }
                }
                if (!columns.isEmpty()) {
                    break;
                }
            }
        }
        return columns;
    }

    private void dropIndexIfPresent() throws Exception {
        List<String> columns = indexColumns();
        if (findTimestampIndex() == null) {
            return;
        }
        dropIndex();
        droppedColumns = columns;
    }

    private void dropIndex() throws Exception {
        try (Connection c = dataSource().getConnection(); Statement s = c.createStatement()) {
            String product = c.getMetaData().getDatabaseProductName().toLowerCase();
            if (product.contains("postgres") || product.contains("oracle")) {
                s.executeUpdate("DROP INDEX " + INDEX_NAME);
            } else {
                s.executeUpdate("DROP INDEX " + INDEX_NAME + " ON wf_audit_trail");
            }
        }
    }
}
