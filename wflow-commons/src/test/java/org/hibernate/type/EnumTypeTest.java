package org.hibernate.type;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Properties;
import org.hibernate.HibernateException;
import org.hibernate.MappingException;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.mapping.PersistentClass;
import org.hibernate.tool.hbm2ddl.SchemaExport;
import org.hibernate.tool.schema.TargetType;
import org.hibernate.type.descriptor.WrapperOptions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The compat {@link EnumType} for plugin {@code hbm.xml} mappings written for Hibernate 6.
 *
 * <p>wflow-commons has no embedded database on its test classpath, so the mapping is checked by
 * building it and generating its DDL as a script, and the values by driving the type with mocked
 * JDBC objects: saving, updating and binding a query parameter all go through
 * {@code nullSafeSet}, and loading goes through {@code nullSafeGet}.</p>
 */
class EnumTypeTest {

    /** Selects the WrapperOptions overloads, which the type implements; the type does not use them. */
    private static final WrapperOptions NO_OPTIONS = null;

    public enum Status {
        NEW, RUNNING, ABORTED
    }

    @Test
    void hbmMappingResolvesToThisTypeWithTheColumnTypesOfHibernate66() throws Exception {
        StandardServiceRegistry registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.dialect", "org.hibernate.dialect.MySQLDialect")
                .applySetting("hibernate.boot.allow_jdbc_metadata_access", "false")
                .build();
        File script = File.createTempFile("jwtest-enum-type", ".sql");
        try {
            Metadata metadata = new MetadataSources(registry)
                    .addResource("org/hibernate/type/EnumTypeTest.hbm.xml")
                    .buildMetadata();
            PersistentClass pc = metadata.getEntityBinding("EnumTypeTestEntity");

            EnumType<?> named = mappedEnumType(pc, "status");
            assertSame(Status.class, named.getEnumClass());
            assertFalse(named.isOrdinal());
            assertEquals(Types.VARCHAR, named.getSqlType());

            EnumType<?> ordinal = mappedEnumType(pc, "ordinalStatus");
            assertTrue(ordinal.isOrdinal(), "ordinal is the default for hbm.xml mappings");
            assertEquals(Types.TINYINT, ordinal.getSqlType());

            EnumType<?> legacy = mappedEnumType(pc, "legacyStatus");
            assertFalse(legacy.isOrdinal());
            assertEquals(Types.VARCHAR, legacy.getSqlType());

            SchemaExport schemaExport = new SchemaExport();
            schemaExport.setFormat(false);
            schemaExport.setDelimiter(";");
            schemaExport.setOutputFile(script.getPath());
            schemaExport.createOnly(EnumSet.of(TargetType.SCRIPT), metadata);
            String ddl = new String(Files.readAllBytes(script.toPath()), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
            assertTrue(ddl.contains("status varchar(255)"), ddl);
            assertTrue(ddl.contains("ordinal_status tinyint"), ddl);
            assertTrue(ddl.contains("legacy_status varchar(255)"), ddl);
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
            script.delete();
        }
    }

    @Test
    void namedValueIsSavedLoadedAndQueriedByName() throws SQLException {
        EnumType<Status> type = enumType(EnumType.NAMED, "true");

        PreparedStatement st = mock(PreparedStatement.class);
        type.nullSafeSet(st, Status.RUNNING, 1, NO_OPTIONS);
        verify(st).setString(1, "RUNNING");
        // an update to another value, and a query parameter, bind the same way
        type.nullSafeSet(st, Status.ABORTED, 2, NO_OPTIONS);
        verify(st).setString(2, "ABORTED");

        ResultSet rs = mock(ResultSet.class);
        when(rs.getString(1)).thenReturn("RUNNING");
        assertEquals(Status.RUNNING, type.nullSafeGet(rs, 1, null));
        when(rs.getString(2)).thenReturn("ABORTED ");
        assertEquals(Status.ABORTED, type.nullSafeGet(rs, 2, null), "as in Hibernate 6.6, the name is trimmed");
    }

    @Test
    void ordinalValueIsSavedLoadedAndQueriedByOrdinal() throws SQLException {
        EnumType<Status> type = enumType(null, null);

        PreparedStatement st = mock(PreparedStatement.class);
        type.nullSafeSet(st, Status.ABORTED, 1, NO_OPTIONS);
        verify(st).setInt(1, 2);

        ResultSet rs = mock(ResultSet.class);
        when(rs.getInt(1)).thenReturn(1);
        when(rs.wasNull()).thenReturn(false);
        assertEquals(Status.RUNNING, type.nullSafeGet(rs, 1, null));

        when(rs.getInt(2)).thenReturn(7);
        assertThrows(HibernateException.class, () -> type.nullSafeGet(rs, 2, null));
    }

    @Test
    void nullIsSavedAndLoadedAsNull() throws SQLException {
        EnumType<Status> named = enumType(EnumType.NAMED, "true");
        EnumType<Status> ordinal = enumType(null, null);

        PreparedStatement st = mock(PreparedStatement.class);
        named.nullSafeSet(st, null, 1, NO_OPTIONS);
        verify(st).setNull(1, Types.VARCHAR);
        ordinal.nullSafeSet(st, null, 2, NO_OPTIONS);
        verify(st).setNull(2, Types.TINYINT);

        ResultSet rs = mock(ResultSet.class);
        when(rs.getString(1)).thenReturn(null);
        assertNull(named.nullSafeGet(rs, 1, null));
        when(rs.getInt(2)).thenReturn(0);
        when(rs.wasNull()).thenReturn(true);
        assertNull(ordinal.nullSafeGet(rs, 2, null));
    }

    @Test
    void legacyTypeParameterDecidesTheColumnTypeAndTheConversion() {
        EnumType<Status> integer = enumType(EnumType.TYPE, String.valueOf(Types.INTEGER));
        assertTrue(integer.isOrdinal());
        assertEquals(Types.INTEGER, integer.getSqlType());

        EnumType<Status> varchar = enumType(EnumType.TYPE, String.valueOf(Types.VARCHAR));
        assertFalse(varchar.isOrdinal());
        assertEquals(Types.VARCHAR, varchar.getSqlType());
    }

    @Test
    void enumClassIsResolvedThroughTheContextClassLoaderFirst() throws Exception {
        // while a plugin builds its session factory, the context class loader is the plugin's
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        RecordingClassLoader recording = new RecordingClassLoader(EnumTypeTest.class.getClassLoader());
        Thread.currentThread().setContextClassLoader(recording);
        try {
            enumType(EnumType.NAMED, "true");
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
        assertTrue(recording.requested.contains(Status.class.getName()), recording.requested.toString());
    }

    private static class RecordingClassLoader extends ClassLoader {
        final java.util.List<String> requested = new java.util.ArrayList<String>();

        RecordingClassLoader(ClassLoader parent) {
            super(parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            requested.add(name);
            return super.loadClass(name, resolve);
        }
    }

    @Test
    void literalAndStringFormsFollowTheConversion() {
        EnumType<Status> named = enumType(EnumType.NAMED, "true");
        assertEquals("'RUNNING'", named.toSqlLiteral(Status.RUNNING));
        assertEquals("RUNNING", named.toString(Status.RUNNING));
        assertEquals(Status.RUNNING, named.fromStringValue("RUNNING"));

        EnumType<Status> ordinal = enumType(null, null);
        assertEquals("1", ordinal.toSqlLiteral(Status.RUNNING));
    }

    @Test
    void missingOrUnknownEnumClassFails() {
        MappingException missing = assertThrows(MappingException.class,
                () -> new EnumType<Status>().setParameterValues(new Properties()));
        assertTrue(missing.getMessage().contains(EnumType.ENUM), missing.getMessage());

        Properties unknown = new Properties();
        unknown.setProperty(EnumType.ENUM, "org.example.NoSuchEnum");
        assertThrows(HibernateException.class, () -> new EnumType<Status>().setParameterValues(unknown));
    }

    private static EnumType<Status> enumType(String parameter, String value) {
        Properties parameters = new Properties();
        parameters.setProperty(EnumType.ENUM, Status.class.getName());
        if (parameter != null) {
            parameters.setProperty(parameter, value);
        }
        EnumType<Status> type = new EnumType<Status>();
        type.setParameterValues(parameters);
        assertSame(Status.class, type.returnedClass());
        return type;
    }

    private static EnumType<?> mappedEnumType(PersistentClass pc, String property) {
        Type type = pc.getProperty(property).getType();
        assertInstanceOf(CustomType.class, type, property);
        return assertInstanceOf(EnumType.class, ((CustomType<?>) type).getUserType(), property);
    }
}
