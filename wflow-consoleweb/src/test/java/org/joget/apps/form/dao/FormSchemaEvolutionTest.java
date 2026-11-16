package org.joget.apps.form.dao;

import java.io.File;
import java.io.IOException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import javax.sql.DataSource;
import org.joget.apps.app.dao.FormDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.FormDefinition;
import org.joget.apps.app.model.TestUtil;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.form.model.FormRow;
import org.joget.apps.form.model.FormRowSet;
import org.joget.commons.util.SetupManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

/**
 * Regression suite for the dynamically created form data columns, written to pin the CURRENT
 * correct behaviour before the #2253 performance work changes how schema maintenance runs.
 *
 * <p><b>Why this exists.</b> #2253 is about the cost of Joget's {@code hbm2ddl} pass: every time a
 * form {@code SessionFactory} is rebuilt, {@code FormDataDaoImpl.internalUpdateSchema()} runs a
 * Hibernate {@code SchemaUpdate}, and Hibernate's default {@code grouped} metadata extraction
 * reads the column metadata of the WHOLE database to do it. The intended fix narrows or skips
 * that read. Every candidate fix therefore trades away metadata that the DDL step currently has
 * available to it, and the failure mode of getting that wrong is not a slow request — it is a
 * column that never gets created and form data that is silently dropped.</p>
 *
 * <p>So these tests assert the observable contract that must survive the optimisation:</p>
 * <ol>
 *   <li>a new form's fields become real physical columns, and values round-trip;</li>
 *   <li>a field ADDED to an existing form becomes a real column, driven by the form definition
 *       alone (the read path) and by a submitted row (the write path), without disturbing rows
 *       already stored;</li>
 *   <li>a field REMOVED from a form does not drop its column or its data;</li>
 *   <li>digit-prefixed field names — which are mapped under a {@code t__} property alias, so the
 *       Hibernate property name and the physical column name deliberately differ — still resolve.
 *       This is the case most likely to break an optimisation that decides "nothing to add" by
 *       comparing mapping property names against physical column names;</li>
 *   <li>repeated schema changes each land, not just the first;</li>
 *   <li>several forms sharing one table produce the union of their columns.</li>
 * </ol>
 *
 * <p><b>Portability.</b> Joget ships on MariaDB/MySQL, PostgreSQL, SQL Server and Oracle, and the
 * DDL path is exactly the kind of code that behaves differently on each. Everything here is
 * dialect-neutral: the physical schema is inspected with {@code SELECT * ... WHERE 1=0} and
 * {@code ResultSetMetaData} rather than {@code information_schema} (which SQL Server and Oracle
 * spell differently), and identifiers are compared case-insensitively because Oracle folds
 * unquoted names to upper case and PostgreSQL to lower. Run the whole suite with:
 *
 * <pre>bash skills/joget-java-testing/scripts/run-db-matrix.sh -m wflow-core -t 'FormSchemaEvolutionTest'</pre>
 *
 * <p><b>What this suite deliberately does NOT do.</b> It does not assert the performance property
 * itself — that the metadata read is no longer whole-catalog. That is measured against a real
 * SQL Server by {@code skills/_shared/tests/issue2253/}, because the row count of the driver's
 * {@code getColumns()} call is the metric and it is only observable server-side. A green run here
 * means the fix did not break correctness; it does not mean the fix worked.</p>
 *
 * @see <a href="https://gitlab.joget.org/joget/jw-community/-/issues/2253">#2253</a>
 */
@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testAppsApplicationContext.xml"})
public class FormSchemaEvolutionTest {

    private static final String APP_ID = "testSchemaEvolution";
    private static final Long APP_VERSION = 1L;
    private static final String TABLE = "schemaevo";
    private static final String FORM_ID = "schemaEvoForm";

    @Autowired
    private FormDataDao formDataDao;

    @Autowired
    private FormDefinitionDao formDefinitionDao;

    private AppDefinition appDef;

    /**
     * Oracle needs Joget's PATCHED Hibernate dialect, and on some branches that patch is not on
     * the unit-test classpath.
     *
     * <p>Joget maps every dynamic form column as Hibernate type {@code text}, i.e.
     * {@code Types.LONGVARCHAR}, which STOCK Hibernate's Oracle dialect renders as {@code long}.
     * Oracle permits at most ONE {@code LONG} column per table, so a form with two fields emits
     * {@code create table ... (c_title long, c_status long, ...)} and the CREATE fails. Hibernate's
     * {@code SchemaExport} logs DDL failures instead of throwing, so the table simply never
     * appears and every later statement dies with {@code ORA-00942 table or view does not exist} —
     * a confusing symptom several steps downstream of the cause.
     *
     * <p>The shipped product does not have this problem: Joget overrides the Oracle dialect to
     * register {@code varchar2(4000)} for that type, which is why a real deployment on Oracle
     * creates {@code C_TITLE VARCHAR2(4000)} and works. That override lives in
     * {@code wflow-commons/src/main/java/org/hibernate/dialect/} on 9.1-SNAPSHOT — where this
     * test runs for real on Oracle — but is absent from the 8.2-SNAPSHOT tree, so the 8.2
     * {@code wflow-commons} jar puts no dialect on the test classpath at all.
     *
     * <p>Rather than let that surface as a mystery {@code ORA-00942}, skip with the reason. A skip
     * is NOT a pass: when this triggers, Oracle coverage for this behaviour comes from the
     * deployed-WAR check in {@code skills/_shared/tests/issue2253/oracle-runtime-check.sh}, which
     * exercises the same paths against a real Joget container on Oracle.
     */
    private void skipOnOracleWithoutJogetsPatchedDialect() throws Exception {
        DataSource ds = (DataSource) AppUtil.getApplicationContext().getBean("setupDataSource");
        Connection conn = null;
        String product;
        try {
            conn = ds.getConnection();
            product = conn.getMetaData().getDatabaseProductName();
        } finally {
            close(null, null, conn);
        }
        if (product != null && product.toLowerCase().contains("oracle")) {
            boolean patched = true;
            try {
                Class.forName("org.hibernate.dialect.CustomOracleDialect");
            } catch (ClassNotFoundException e) {
                patched = false;
            }
            Assumptions.assumeTrue(patched,
                    "SKIPPED on Oracle: Joget's patched Hibernate Oracle dialect is not on"
                    + " the test classpath, so form columns would be emitted as Oracle LONG (only one"
                    + " allowed per table) and no table would be created. This is a classpath gap on"
                    + " this branch, NOT a product defect — verify Oracle with"
                    + " skills/_shared/tests/issue2253/oracle-runtime-check.sh instead.");
        }
    }

    @BeforeEach
    public void setUp() throws Exception {
        // First, because JUnit 4 does not order multiple @Before methods.
        skipOnOracleWithoutJogetsPatchedDialect();

        // Start from no table at all. Reusing a table left behind by an earlier run would make
        // "the column was added" pass without the column ever having been added THIS run — a
        // false green that is worse than no test.
        TestUtil.deleteAllVersions(APP_ID);
        TestUtil.cleanFormMappingFile();
        dropTableQuietly(FormDataDaoImpl.FORM_PREFIX_TABLE_NAME + TABLE);
        resetAllDaoCaches();

        appDef = TestUtil.createAppDefinition(APP_ID, APP_VERSION);
    }

    @AfterEach
    public void tearDown() throws Exception {
        TestUtil.deleteAllVersions(APP_ID);
        TestUtil.cleanFormMappingFile();
        dropTableQuietly(FormDataDaoImpl.FORM_PREFIX_TABLE_NAME + TABLE);
        resetAllDaoCaches();
    }

    /**
     * Drops EVERY cached SessionFactory, not just this table's.
     *
     * <p>{@code clearFormTableCache(table)} is not enough here, and the reason is worth stating:
     * it evicts the load-side key {@code <profile>;app_fd_<table>;app_fd_<table>;} only. The
     * store side is cached under a different key that also carries the submitted row's key set
     * ({@code getSessionFactoryCacheKey}), and those entries survive. That is harmless in
     * production — nothing drops a table behind the DAO's back — but this suite does exactly
     * that, and a surviving store-side factory then inserts into a table that no longer exists.
     * Two tests failed that way before this was added, which is a harness bug, not a product
     * one.</p>
     */
    private void resetAllDaoCaches() {
        // formDataDao is a JDK dynamic proxy (transaction advice) and clearCache() is not on the
        // FormDataDao interface, so it has to be reached on the target object.
        FormDataDao target = AopTestUtils.getUltimateTargetObject(formDataDao);
        Assertions.assertTrue(target instanceof FormDataDaoImpl, "expected to unwrap a FormDataDaoImpl, got " + target.getClass());
        ((FormDataDaoImpl) target).clearCache();
    }

    // ------------------------------------------------------------------ 1. creation

    @Test
    public void newFormFieldsBecomePhysicalColumnsAndValuesRoundTrip() throws Exception {
        createForm(FORM_ID, "title", "status");
        Assertions.assertFalse(tableExists(FormDataDaoImpl.FORM_PREFIX_TABLE_NAME + TABLE),
                "app_fd_" + TABLE + " exists before this test created anything — it would"
                + " assert against a previous run's columns");

        store("row1", new String[]{"title", "Hello"}, new String[]{"status", "open"});

        Set<String> columns = physicalColumns(TABLE);
        Assertions.assertTrue(columns.contains("c_title"), "c_title missing; created columns were " + columns);
        Assertions.assertTrue(columns.contains("c_status"), "c_status missing; created columns were " + columns);

        FormRow loaded = formDataDao.load(FORM_ID, TABLE, "row1");
        Assertions.assertNotNull(loaded, "row1 was not stored at all");
        Assertions.assertEquals("Hello", loaded.getProperty("title"));
        Assertions.assertEquals("open", loaded.getProperty("status"));
    }

    // ------------------------------------------------------------------ 2. the #2253 case

    /**
     * The read path: a field added to the form DEFINITION must produce a physical column on the
     * next load, before anything is written. This is the path that resolves columns from
     * {@code getFormDefinitionColumnNames()} and is the one an over-eager "nothing changed, skip
     * the DDL" optimisation would break.
     */
    @Test
    public void fieldAddedToTheDefinitionCreatesItsColumnOnRead() throws Exception {
        createForm(FORM_ID, "title", "status");
        store("row1", new String[]{"title", "Before"}, new String[]{"status", "open"});
        Assertions.assertFalse(physicalColumns(TABLE).contains("c_added"), "c_added exists before the schema change — the test proves nothing");

        redefineForm(FORM_ID, "title", "status", "added");

        // A read is enough: the mapping is regenerated from the definition and the DDL follows.
        formDataDao.find(FORM_ID, TABLE, null, null, null, null, null, null);

        Set<String> columns = physicalColumns(TABLE);
        Assertions.assertTrue(columns.contains("c_added"), "the added field did not become a column; columns were " + columns);
    }

    /**
     * The write path, and the data-safety half of the contract: storing a row that carries the new
     * field must persist it, and must not disturb rows written before the schema changed.
     */
    @Test
    public void fieldAddedToTheDefinitionStoresItsValueAndPreservesExistingRows() throws Exception {
        createForm(FORM_ID, "title", "status");
        store("row1", new String[]{"title", "Before"}, new String[]{"status", "open"});

        redefineForm(FORM_ID, "title", "status", "added");
        store("row2", new String[]{"title", "After"}, new String[]{"status", "open"},
                new String[]{"added", "NewValue"});

        FormRow after = formDataDao.load(FORM_ID, TABLE, "row2");
        Assertions.assertNotNull(after, "row2 was not stored");
        Assertions.assertEquals("NewValue", after.getProperty("added"), "the value written to the newly added column did not persist");

        FormRow before = formDataDao.load(FORM_ID, TABLE, "row1");
        Assertions.assertNotNull(before, "the row stored before the schema change was lost");
        Assertions.assertEquals("Before", before.getProperty("title"));
        Assertions.assertEquals("open", before.getProperty("status"));
    }

    // ------------------------------------------------------------------ 3. no destructive DDL

    /**
     * Hibernate's {@code SchemaUpdate} is additive and never drops a column, and Joget relies on
     * that: a field removed from a form must leave both the column and the data it holds alone,
     * so that removing a field is reversible and does not destroy customer data. An optimisation
     * that swaps {@code SchemaUpdate} for something that reconciles the table to the mapping would
     * pass every other test here and fail this one.
     */
    @Test
    public void fieldRemovedFromTheDefinitionKeepsItsColumnAndData() throws Exception {
        createForm(FORM_ID, "title", "status", "doomed");
        store("row1", new String[]{"title", "Keep"}, new String[]{"status", "open"},
                new String[]{"doomed", "PreciousData"});
        Assertions.assertTrue(physicalColumns(TABLE).contains("c_doomed"));

        redefineForm(FORM_ID, "title", "status");
        formDataDao.find(FORM_ID, TABLE, null, null, null, null, null, null);

        Set<String> columns = physicalColumns(TABLE);
        Assertions.assertTrue(columns.contains("c_doomed"),
                "c_doomed was dropped — removing a form field must not destroy data; "
                + "columns were " + columns);
        Assertions.assertEquals("PreciousData", rawColumnValue(TABLE, "c_doomed", "row1"), "the removed field's data was destroyed");
    }

    // ------------------------------------------------------------------ 4. aliased property names

    /**
     * A field whose id starts with a digit cannot be a Hibernate property name, so the mapping
     * aliases it to {@code t__<name>} while the physical column stays {@code c_<name>}. Property
     * name and column name therefore differ ON PURPOSE for these fields.
     *
     * <p>This is the trap for the intended #2253 fix. A cheap "does the table already have every
     * column this mapping needs?" check that compares Hibernate property names against physical
     * column names will conclude that {@code t__1stfield} is missing and re-run the DDL forever,
     * or — worse, if it strips prefixes wrongly — conclude nothing is missing and never create the
     * column at all.</p>
     */
    @Test
    public void digitPrefixedFieldNamesStillMapAndRoundTrip() throws Exception {
        // Deliberately added by a schema CHANGE rather than declared up front. Creating the table
        // fresh goes through SchemaExport.createOnly, which emits every column in one CREATE TABLE
        // and so never exercises the ALTER path this issue is about — an earlier version of this
        // test declared the aliased fields at creation time and kept passing while the DDL update
        // was disabled outright.
        createForm(FORM_ID, "title");
        store("row0", new String[]{"title", "seed"});
        Assertions.assertFalse(physicalColumns(TABLE).contains("c_1stfield"), "c_1stfield exists before the schema change — the test proves nothing");

        redefineForm(FORM_ID, "title", "1stfield", "2ndfield");

        store("row1", new String[]{"title", "Aliased"}, new String[]{"1stfield", "one"},
                new String[]{"2ndfield", "two"});

        Set<String> columns = physicalColumns(TABLE);
        Assertions.assertTrue(columns.contains("c_1stfield"), "c_1stfield missing; columns were " + columns);
        Assertions.assertTrue(columns.contains("c_2ndfield"), "c_2ndfield missing; columns were " + columns);

        // Through the read path, which is where the t__ alias is applied.
        FormRow reread = formDataDao.load(FORM_ID, TABLE, "row1");
        Assertions.assertNotNull(reread, "row1 was not stored");
        Assertions.assertEquals("one", reread.getProperty("1stfield"));
        Assertions.assertEquals("two", reread.getProperty("2ndfield"));

        // And the values really are in the aliased columns, not somewhere else that happens to read back.
        Assertions.assertEquals("one", rawColumnValue(TABLE, "c_1stfield", "row1"));
        Assertions.assertEquals("two", rawColumnValue(TABLE, "c_2ndfield", "row1"));
    }

    // ------------------------------------------------------------------ 5. repeated evolution

    /**
     * Three successive additions. A fix that caches "this table is up to date" too aggressively
     * typically lands the first change and silently drops the rest.
     */
    @Test
    public void repeatedSchemaChangesEachCreateTheirColumn() throws Exception {
        createForm(FORM_ID, "title");
        store("row0", new String[]{"title", "v0"});

        for (int i = 1; i <= 3; i++) {
            String field = "extra" + i;
            String[] fields = new String[i + 1];
            fields[0] = "title";
            for (int j = 1; j <= i; j++) {
                fields[j] = "extra" + j;
            }
            redefineForm(FORM_ID, fields);

            store("row" + i, new String[]{"title", "v" + i}, new String[]{field, "value" + i});

            Set<String> columns = physicalColumns(TABLE);
            Assertions.assertTrue(columns.contains("c_" + field), "round " + i + ": c_" + field + " was never created; columns were " + columns);
            FormRow row = formDataDao.load(FORM_ID, TABLE, "row" + i);
            Assertions.assertNotNull(row, "round " + i + ": row was not stored");
            Assertions.assertEquals("value" + i, row.getProperty(field), "round " + i + ": value did not persist in the new column");
        }

        // every column from every round must still be there
        Set<String> columns = physicalColumns(TABLE);
        for (int i = 1; i <= 3; i++) {
            Assertions.assertTrue(columns.contains("c_extra" + i), "c_extra" + i + " disappeared by the end; columns were " + columns);
        }
    }

    // ------------------------------------------------------------------ 6. shared table

    /**
     * Several forms can write to one table; the physical table must carry the UNION of their
     * fields. The column set for the table is resolved from all form definitions mapped to it, so
     * an optimisation that narrows the metadata read to "the form being saved" rather than "the
     * table being written" would drop the other forms' columns.
     */
    @Test
    public void formsSharingATableProduceTheUnionOfTheirColumns() throws Exception {
        createForm("schemaEvoA", "title", "onlyInA");
        createForm("schemaEvoB", "title", "onlyInB");
        Assertions.assertFalse(tableExists(FormDataDaoImpl.FORM_PREFIX_TABLE_NAME + TABLE),
                "app_fd_" + TABLE + " exists before this test created anything — the"
                + " union assertion would be measuring a previous run");

        // touch the table through each form
        store("schemaEvoA", "rowA", new String[]{"title", "A"}, new String[]{"onlyInA", "a"});
        store("schemaEvoB", "rowB", new String[]{"title", "B"}, new String[]{"onlyInB", "b"});

        Collection<String> defined = formDataDao.getFormDefinitionColumnNames(TABLE);
        Assertions.assertNotNull(defined, "the table's column set could not be resolved");
        Assertions.assertTrue(defined.contains("onlyInA"), "onlyInA missing from the resolved column set " + defined);
        Assertions.assertTrue(defined.contains("onlyInB"), "onlyInB missing from the resolved column set " + defined);

        Set<String> columns = physicalColumns(TABLE);
        Assertions.assertTrue(columns.contains("c_onlyina"), "c_onlyina missing; columns were " + columns);
        Assertions.assertTrue(columns.contains("c_onlyinb"), "c_onlyinb missing; columns were " + columns);

        Assertions.assertEquals("a", rawColumnValue(TABLE, "c_onlyInA", "rowA"));
        Assertions.assertEquals("b", rawColumnValue(TABLE, "c_onlyInB", "rowB"));
    }

    // ------------------------------------------------------------------ 7. case-differing field ids

    /**
     * Field ids differing only by case (e.g. {@code name}/{@code NAME}), defined by different
     * forms sharing a table, must resolve to the same column and both stay readable (#2256).
     * Only writes through {@code name} here; other write scenarios are covered by the tests below.
     */
    @Test
    public void caseDifferingFieldIdsShareAColumnAndBothStayReadable() throws Exception {
        createForm("schemaEvoA", "title", "name");
        createForm("schemaEvoB", "title", "NAME");
        Assertions.assertFalse(tableExists(FormDataDaoImpl.FORM_PREFIX_TABLE_NAME + TABLE),
                "app_fd_" + TABLE + " exists before this test created anything — the"
                + " assertion would be measuring a previous run");

        store("schemaEvoA", "row1", new String[]{"title", "A"}, new String[]{"name", "lowercase-value"});

        Collection<String> defined = formDataDao.getFormDefinitionColumnNames(TABLE);
        Assertions.assertTrue(defined.contains("name"), "\"name\" was dropped from the resolved column set " + defined);
        Assertions.assertTrue(defined.contains("NAME"), "\"NAME\" was dropped from the resolved column set " + defined);

        // only one physical column backs both casings
        Set<String> columns = physicalColumns(TABLE);
        Assertions.assertTrue(columns.contains("c_name"), "c_name missing; columns were " + columns);
        Assertions.assertEquals("lowercase-value", rawColumnValue(TABLE, "c_name", "row1"));

        // read the same value back through the OTHER form's differently-cased field id
        FormRow viaAlias = formDataDao.load("schemaEvoB", TABLE, "row1");
        Assertions.assertNotNull(viaAlias, "row1 could not be loaded through schemaEvoB's mapping");
        Assertions.assertEquals("lowercase-value", viaAlias.getProperty("NAME"), "the \"NAME\" alias did not resolve to the same column as \"name\"");
    }

    /**
     * A stale column casing left by a renamed/removed field ({@code SchemaUpdate} never
     * renames/drops columns) must not be adopted as canonical for two OTHER, live colliding
     * field ids, or the generated mapping marks neither writable instead of exactly one. Asserted
     * against the {@code .hbm.xml} directly, since the standard save path builds its own separate
     * mapping unaffected by this.
     */
    @Test
    public void staleColumnCasingFromARemovedFieldDoesNotBlockLiveCollidingFields() throws Exception {
        createForm("schemaEvoC", "title", "Name");
        store("schemaEvoC", "rowC", new String[]{"title", "C"}, new String[]{"Name", "stale-value"});

        Assumptions.assumeTrue(rawPhysicalColumnLabels(TABLE).contains("c_Name"),
                "this dialect folds unquoted identifiers (e.g. PostgreSQL lower-cases, "
                + "Oracle upper-cases), so a stale \"Name\"-cased column distinct from \"name\"/\"NAME\" "
                + "cannot be constructed here — the scenario this test targets is only reachable on a "
                + "case-preserving dialect such as MySQL/MariaDB/SQL Server");

        // the form that created the stale column is gone; the physical column outlives it
        formDefinitionDao.delete("schemaEvoC", appDef);
        formDataDao.clearFormTableCache(TABLE);

        // two OTHER, live forms now collide on the same lowercase field id
        createForm("schemaEvoA", "title", "name");
        createForm("schemaEvoB", "title", "NAME");

        // LOAD is table-scoped: entity name is the physical table name, not the form's own
        formDataDao.find("schemaEvoA", TABLE, null, null, null, null, null, null);

        String loadEntityName = FormDataDaoImpl.FORM_PREFIX_TABLE_NAME + TABLE;
        boolean nameWritable = mappingPropertyIsWritable(loadEntityName, "name");
        boolean nameUpperWritable = mappingPropertyIsWritable(loadEntityName, "NAME");
        Assertions.assertTrue(nameWritable ^ nameUpperWritable,
                "exactly one of \"name\"/\"NAME\" must remain writable in the generated "
                + "mapping even though a stale \"Name\" column matches neither; got name=" + nameWritable
                + ", NAME=" + nameUpperWritable);
    }

    /** A lone field id with no in-batch collision must still land on the column already established elsewhere */
    @Test
    public void storingThroughANonCanonicalCasingAloneStillLandsOnTheEstablishedColumn() throws Exception {
        createForm("schemaEvoA", "title", "name");
        store("schemaEvoA", "row1", new String[]{"title", "A"}, new String[]{"name", "first-value"});

        Set<String> columnsBefore = rawPhysicalColumnLabels(TABLE);
        Assertions.assertTrue(columnsBefore.contains("c_name"), "c_name missing; columns were " + columnsBefore);

        createForm("schemaEvoB", "title", "NAME");
        // this store's rowSet carries ONLY "NAME" - "name" is not present in the same batch
        store("schemaEvoB", "row2", new String[]{"title", "B"}, new String[]{"NAME", "second-value"});

        Set<String> columnsAfter = rawPhysicalColumnLabels(TABLE);
        Assertions.assertEquals(columnsBefore,
                columnsAfter,
                "a lone alias-cased write must not create a second, differently-cased "
                + "column; columns were " + columnsAfter);
        Assertions.assertEquals("second-value", rawColumnValue(TABLE, "c_name", "row2"));

        FormRow viaCanonical = formDataDao.load("schemaEvoA", TABLE, "row2");
        Assertions.assertNotNull(viaCanonical, "row2 could not be loaded through schemaEvoA's mapping");
        Assertions.assertEquals("second-value",
                viaCanonical.getProperty("name"),
                "value written through \"NAME\" alone did not resolve to the "
                + "established \"name\" column");
    }

    /** Editing only the alias casing of a row that carries both must still persist */
    @Test
    public void savingARowCarryingBothCasingsPersistsTheValueSetOnlyOnTheAliasCasing() throws Exception {
        createForm("schemaEvoA", "title", "name");
        store("schemaEvoA", "row1", new String[]{"title", "A"}, new String[]{"name", "old-value"});
        createForm("schemaEvoB", "title", "NAME");

        FormRow loaded = formDataDao.load("schemaEvoA", TABLE, "row1");
        Assertions.assertEquals("old-value", loaded.getProperty("name"));
        Assertions.assertEquals("old-value", loaded.getProperty("NAME"), "the alias must already be readable before this scenario is meaningful");
        loaded.setProperty("NAME", "new-value");

        FormRowSet rowSet = new FormRowSet();
        rowSet.add(loaded);
        formDataDao.saveOrUpdate("schemaEvoA", TABLE, rowSet);

        Assertions.assertEquals("new-value",
                rawColumnValue(TABLE, "c_name", "row1"),
                "value set on the alias field id was silently dropped instead of "
                + "persisted");
    }

    /** Same as above, editing "name" instead - alphabetically not the tie-break winner - must still persist. */
    @Test
    public void savingARowCarryingBothCasingsPersistsTheValueSetRegardlessOfAlphabeticalOrder() throws Exception {
        createForm("schemaEvoA", "title", "name");
        store("schemaEvoA", "row1", new String[]{"title", "A"}, new String[]{"name", "old-value"});
        createForm("schemaEvoB", "title", "NAME");

        FormRow loaded = formDataDao.load("schemaEvoA", TABLE, "row1");
        Assertions.assertEquals("old-value", loaded.getProperty("name"));
        Assertions.assertEquals("old-value", loaded.getProperty("NAME"), "the alias must already be readable before this scenario is meaningful");
        // edit the CANONICAL casing this time, leaving "NAME" as the stale, untouched alias
        loaded.setProperty("name", "new-value");

        FormRowSet rowSet = new FormRowSet();
        rowSet.add(loaded);
        formDataDao.saveOrUpdate("schemaEvoA", TABLE, rowSet);

        Assertions.assertEquals("new-value",
                rawColumnValue(TABLE, "c_name", "row1"),
                "value set on \"name\" was discarded in favor of the stale \"NAME\" "
                + "purely because of alphabetical tie-break order");
    }

    /** Several rows in one batch, only one with conflicting casings: it must not be saved as NULL (#2256). */
    @Test
    public void savingMultipleRowsWhereOnlyOneCarriesBothCasingsKeepsEveryRowsValue() throws Exception {
        createForm("schemaEvoA", "title", "addr");
        store("schemaEvoA", "row1", new String[]{"title", "A"}, new String[]{"addr", "old1"});
        store("schemaEvoA", "row2", new String[]{"title", "B"}, new String[]{"addr", "old2"});
        createForm("schemaEvoB", "title", "ADDR");

        FormRow r1 = formDataDao.load("schemaEvoA", TABLE, "row1");
        FormRow r2 = formDataDao.load("schemaEvoA", TABLE, "row2");
        r1.setProperty("addr", "new1");   // r1 now carries stale ADDR=old1 as well
        r2.setProperty("addr", "new2");   // r2 carries both casings with the same value - no conflict
        r2.setProperty("ADDR", "new2");

        FormRowSet rowSet = new FormRowSet();
        rowSet.add(r1);
        rowSet.add(r2);
        formDataDao.saveOrUpdate("schemaEvoA", TABLE, rowSet);

        Assertions.assertEquals("new1", rawColumnValue(TABLE, "c_addr", "row1"));
        Assertions.assertEquals("new2", rawColumnValue(TABLE, "c_addr", "row2"), "row without both casings was saved as NULL");
    }

    /** Saving the same record twice in one request must not bring the stale value back (#2256). */
    @Test
    public void savingTheSameRecordTwiceInOneRequestKeepsTheEdit() throws Exception {
        org.springframework.mock.web.MockHttpServletRequest request = new org.springframework.mock.web.MockHttpServletRequest();
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(request));
        try {
            createForm("schemaEvoA", "title", "name");
            store("schemaEvoA", "row1", new String[]{"title", "A"}, new String[]{"name", "old-value"});
            createForm("schemaEvoB", "title", "NAME");

            for (int i = 0; i < 2; i++) {
                FormRow row = new FormRow();
                row.setId("row1");
                row.setProperty("name", "new-value");
                row.setProperty("NAME", "old-value");   // stale alias, rebuilt for each save
                FormRowSet rowSet = new FormRowSet();
                rowSet.add(row);
                formDataDao.saveOrUpdate("schemaEvoA", TABLE, rowSet);
            }
            Assertions.assertEquals("new-value", rawColumnValue(TABLE, "c_name", "row1"));
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
    }

    /** Exact #2256 comment repro, issue 1: physical column is c_ADDR, import saves both rows in one batch. */
    @Test
    public void reproIssue1PhysicalUpperColumn() throws Exception {
        createForm("schemaEvoB", "title", "ADDR");
        store("schemaEvoB", "row1", new String[]{"title", "A"}, new String[]{"ADDR", "OLD1"});
        store("schemaEvoB", "row2", new String[]{"title", "B"}, new String[]{"ADDR", "X2"});
        createForm("schemaEvoA", "title", "addr");

        FormRow r1 = new FormRow(); r1.setId("row1");
        r1.setProperty("addr", "NEW1"); r1.setProperty("ADDR", "OLD1");
        FormRow r2 = new FormRow(); r2.setId("row2");
        r2.setProperty("addr", "X2"); r2.setProperty("ADDR", "X2");
        FormRowSet rowSet = new FormRowSet();
        rowSet.add(r1); rowSet.add(r2);
        formDataDao.saveOrUpdate("schemaEvoA", TABLE, rowSet);

        Assertions.assertEquals("NEW1", rawColumnValue(TABLE, "c_ADDR", "row1"));
        Assertions.assertEquals("X2", rawColumnValue(TABLE, "c_ADDR", "row2"));
    }

    /** Exact #2256 comment repro, issue 2: binder-merged rows saved twice; second row carries stale alias, DB holds first edit. */
    @Test
    public void reproIssue2TwoSheetsSameRow() throws Exception {
        org.springframework.mock.web.MockHttpServletRequest request = new org.springframework.mock.web.MockHttpServletRequest();
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(request));
        try {
            createForm("schemaEvoA", "title", "addr");
            store("schemaEvoA", "row1", new String[]{"title", "A"}, new String[]{"addr", "R-OLD"});
            createForm("schemaEvoB", "title", "ADDR");

            FormRow s1 = formDataDao.load("schemaEvoA", TABLE, "row1");
            s1.setProperty("addr", "V1");   // loaded row: ADDR=R-OLD stale
            FormRowSet rs1 = new FormRowSet(); rs1.add(s1);
            formDataDao.saveOrUpdate("schemaEvoA", TABLE, rs1);

            FormRow s2 = new FormRow(); s2.setId("row1");
            s2.setProperty("addr", "V2"); s2.setProperty("ADDR", "R-OLD");
            FormRowSet rs2 = new FormRowSet(); rs2.add(s2);
            formDataDao.saveOrUpdate("schemaEvoA", TABLE, rs2);

            Assertions.assertEquals("V2", rawColumnValue(TABLE, "c_addr", "row1"));
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
    }

    /**
     * Whether the generated {@code <property>} element for {@code propertyName} in
     * {@code <entityName>.hbm.xml} is writable (no {@code insert="false"} attribute).
     */
    private boolean mappingPropertyIsWritable(String entityName, String propertyName) throws IOException {
        String path = SetupManager.getBaseDirectory();
        if (!path.endsWith(File.separator)) {
            path += File.separator;
        }
        File mappingFile = new File(path + "app_forms", entityName + ".hbm.xml");
        Assertions.assertTrue(mappingFile.exists(), "mapping file missing: " + mappingFile);
        String xml = new String(java.nio.file.Files.readAllBytes(mappingFile.toPath()));
        String marker = "name=\"" + propertyName + "\"";
        int idx = xml.indexOf(marker);
        Assertions.assertTrue(idx >= 0, "property \"" + propertyName + "\" not found in " + mappingFile);
        // attributes serialize alphabetically, so "insert" can precede "name" in the same tag
        int tagStart = xml.lastIndexOf("<property", idx);
        int tagEnd = xml.indexOf("/>", idx);
        String tag = xml.substring(tagStart, tagEnd);
        return !tag.contains("insert=\"false\"");
    }

    // ================================================================== helpers

    private void createForm(String formId, String... fieldIds) throws Exception {
        FormDefinition formDef = new FormDefinition();
        formDef.setId(formId);
        formDef.setAppId(appDef.getAppId());
        formDef.setAppVersion(appDef.getVersion());
        formDef.setAppDefinition(appDef);
        formDef.setName(formId);
        formDef.setTableName(TABLE);
        formDef.setJson(formJson(formId, fieldIds));
        formDefinitionDao.add(formDef);
        formDataDao.clearFormTableCache(TABLE);
    }

    /** Rewrites the form's field list, the way publishing an edited form does. */
    private void redefineForm(String formId, String... fieldIds) throws Exception {
        FormDefinition formDef = formDefinitionDao.loadById(formId, appDef);
        Assertions.assertNotNull(formDef, "form " + formId + " not found; the test setup is broken");
        formDef.setJson(formJson(formId, fieldIds));
        formDefinitionDao.update(formDef);
        formDataDao.clearFormTableCache(TABLE);
    }

    private void store(String rowId, String[]... properties) {
        store(FORM_ID, rowId, properties);
    }

    private void store(String formId, String rowId, String[]... properties) {
        FormRow row = new FormRow();
        row.setId(rowId);
        for (String[] property : properties) {
            row.setProperty(property[0], property[1]);
        }
        FormRowSet rowSet = new FormRowSet();
        rowSet.add(row);
        formDataDao.saveOrUpdate(formId, TABLE, rowSet);
    }

    private static String formJson(String formId, String... fieldIds) {
        StringBuilder fields = new StringBuilder();
        for (int i = 0; i < fieldIds.length; i++) {
            if (i > 0) {
                fields.append(",");
            }
            fields.append("{\"className\":\"org.joget.apps.form.lib.TextField\",\"properties\":{")
                  .append("\"id\":\"").append(fieldIds[i]).append("\",")
                  .append("\"label\":\"").append(fieldIds[i]).append("\"}}");
        }
        return "{\"className\":\"org.joget.apps.form.model.Form\",\"properties\":{"
                + "\"id\":\"" + formId + "\",\"name\":\"" + formId + "\","
                + "\"tableName\":\"" + TABLE + "\","
                + "\"loadBinder\":{\"className\":\"org.joget.apps.form.lib.WorkflowFormBinder\"},"
                + "\"storeBinder\":{\"className\":\"org.joget.apps.form.lib.WorkflowFormBinder\"}},"
                + "\"elements\":[{\"className\":\"org.joget.apps.form.model.Section\",\"properties\":{"
                + "\"id\":\"section1\",\"label\":\"Section\"},"
                + "\"elements\":[{\"className\":\"org.joget.apps.form.model.Column\",\"properties\":{\"width\":\"100%\"},"
                + "\"elements\":[" + fields + "]}]}]}";
    }

    /**
     * The physical column names of a form data table, lower-cased.
     *
     * <p>Read through {@code ResultSetMetaData} rather than {@code information_schema} or
     * {@code DatabaseMetaData.getColumns}: {@code information_schema} is not spelled the same on
     * SQL Server and does not exist on Oracle, and {@code getColumns} needs the table name in the
     * dialect's own identifier case (Oracle folds unquoted names upper, PostgreSQL lower), which
     * is exactly the kind of per-dialect branching this suite is meant to avoid. {@code WHERE 1=0}
     * is valid on all four engines and returns no rows.</p>
     */
    private Set<String> physicalColumns(String tableName) throws SQLException {
        Set<String> columns = new LinkedHashSet<String>();
        DataSource ds = (DataSource) AppUtil.getApplicationContext().getBean("setupDataSource");
        Connection conn = null;
        Statement stmt = null;
        ResultSet rs = null;
        try {
            conn = ds.getConnection();
            stmt = conn.createStatement();
            rs = stmt.executeQuery("SELECT * FROM " + FormDataDaoImpl.FORM_PREFIX_TABLE_NAME + tableName + " WHERE 1=0");
            ResultSetMetaData md = rs.getMetaData();
            for (int i = 1; i <= md.getColumnCount(); i++) {
                columns.add(md.getColumnLabel(i).toLowerCase());
            }
        } finally {
            close(rs, stmt, conn);
        }
        return columns;
    }

    /**
     * The physical column names of a form data table, AS STORED (not lower-cased) — unlike
     * {@link #physicalColumns(String)}, which deliberately loses casing for existence checks, this
     * is for tests that need to know a dialect's actual, case-preserved column name.
     */
    private Set<String> rawPhysicalColumnLabels(String tableName) throws SQLException {
        Set<String> columns = new LinkedHashSet<String>();
        DataSource ds = (DataSource) AppUtil.getApplicationContext().getBean("setupDataSource");
        Connection conn = null;
        Statement stmt = null;
        ResultSet rs = null;
        try {
            conn = ds.getConnection();
            stmt = conn.createStatement();
            rs = stmt.executeQuery("SELECT * FROM " + FormDataDaoImpl.FORM_PREFIX_TABLE_NAME + tableName + " WHERE 1=0");
            ResultSetMetaData md = rs.getMetaData();
            for (int i = 1; i <= md.getColumnCount(); i++) {
                columns.add(md.getColumnLabel(i));
            }
        } finally {
            close(rs, stmt, conn);
        }
        return columns;
    }

    /**
     * Reads one column of one row with plain JDBC, bypassing the Hibernate mapping entirely.
     *
     * <p>Asserting through {@code formDataDao.load()} alone is not enough for the aliased-column
     * cases: a mapping that reads and writes the same wrong column round-trips perfectly and still
     * has the data in the wrong place. This looks at the table itself.</p>
     */
    private String rawColumnValue(String tableName, String columnName, String rowId) throws SQLException {
        DataSource ds = (DataSource) AppUtil.getApplicationContext().getBean("setupDataSource");
        Connection conn = null;
        java.sql.PreparedStatement stmt = null;
        ResultSet rs = null;
        try {
            conn = ds.getConnection();
            stmt = conn.prepareStatement("SELECT " + columnName + " FROM "
                    + FormDataDaoImpl.FORM_PREFIX_TABLE_NAME + tableName + " WHERE id = ?");
            stmt.setString(1, rowId);
            rs = stmt.executeQuery();
            return rs.next() ? rs.getString(1) : null;
        } finally {
            close(rs, stmt, conn);
        }
    }

    /**
     * Best-effort DROP. There is no portable {@code DROP TABLE IF EXISTS} across all four engines
     * (Oracle has none), so the failure when the table is absent is expected and swallowed.
     */
    private void dropTableQuietly(String tableName) {
        DataSource ds = (DataSource) AppUtil.getApplicationContext().getBean("setupDataSource");
        Connection conn = null;
        Statement stmt = null;
        try {
            conn = ds.getConnection();
            stmt = conn.createStatement();
            stmt.executeUpdate("DROP TABLE " + tableName);
        } catch (SQLException e) {
            // Expected when the table does not exist. NOT proof of anything on its own — the
            // assertion below is what makes the drop trustworthy.
        } finally {
            close(null, stmt, conn);
        }
        // Swallowing every SQLException would also swallow "could not drop, it is locked", and the
        // suite would then assert against a table left over from an earlier run — a column created
        // last time reads exactly like a column created this time.
        Assertions.assertFalse(tableExists(tableName),
                "could not drop " + tableName + "; every assertion in this test would be"
                + " measuring a previous run's table");
    }

    /** True if the table can be selected from. Dialect-neutral: WHERE 1=0 is valid on all four. */
    private boolean tableExists(String tableName) {
        DataSource ds = (DataSource) AppUtil.getApplicationContext().getBean("setupDataSource");
        Connection conn = null;
        Statement stmt = null;
        ResultSet rs = null;
        try {
            conn = ds.getConnection();
            stmt = conn.createStatement();
            rs = stmt.executeQuery("SELECT * FROM " + tableName + " WHERE 1=0");
            return true;
        } catch (SQLException e) {
            return false;
        } finally {
            close(rs, stmt, conn);
        }
    }

    private static void close(ResultSet rs, Statement stmt, Connection conn) {
        if (rs != null) {
            try { rs.close(); } catch (SQLException e) { /* ignore */ }
        }
        if (stmt != null) {
            try { stmt.close(); } catch (SQLException e) { /* ignore */ }
        }
        if (conn != null) {
            try { conn.close(); } catch (SQLException e) { /* ignore */ }
        }
    }
}
