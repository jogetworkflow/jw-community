package org.joget.apps.form.dao;

import java.lang.reflect.Method;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.mapping.Component;
import org.hibernate.mapping.PersistentClass;
import org.hibernate.mapping.RootClass;
import org.joget.apps.form.model.FormRow;
import org.joget.apps.form.model.FormRowSet;
import org.joget.apps.form.service.FormUtil;
import org.joget.commons.util.DynamicDataSourceManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.util.Arrays;
import org.hibernate.mapping.Property;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The writable casing must come from the mapping in use, so a save never lands on an insert="false" property. */
public class FormDataDaoCasingFromMappingTest {

    private static Property property(String name, boolean insertable) {
        Property p = new Property();
        org.hibernate.mapping.Value value = org.mockito.Mockito.mock(org.hibernate.mapping.Value.class);
        org.mockito.Mockito.when(value.hasAnyInsertableColumns()).thenReturn(true);
        org.mockito.Mockito.when(value.hasAnyUpdatableColumns()).thenReturn(true);
        p.setValue(value);
        p.setName(name);
        p.setInsertable(insertable);
        p.setUpdateable(insertable);
        return p;
    }

    @Test
    public void upperCaseWritableMakesLowerCaseTheAlias() {
        FormDataDaoImpl.CasingResolution r = FormDataDaoImpl.casingFromProperties(
                Arrays.asList(property("addr", false), property("ADDR", true)));
        assertTrue(r.readOnlyAliases.contains("addr"));
        assertEquals("ADDR", r.columnSuffix.get("addr"));
        assertEquals("ADDR", r.columnSuffix.get("ADDR"));
    }

    @Test
    public void lowerCaseWritableMakesUpperCaseTheAlias() {
        FormDataDaoImpl.CasingResolution r = FormDataDaoImpl.casingFromProperties(
                Arrays.asList(property("addr", true), property("ADDR", false)));
        assertTrue(r.readOnlyAliases.contains("ADDR"));
        assertEquals("addr", r.columnSuffix.get("ADDR"));
    }

    @Test
    public void loneFieldIsItsOwnWritable() {
        FormDataDaoImpl.CasingResolution r = FormDataDaoImpl.casingFromProperties(
                Arrays.asList(property("name", true), property("t__order", true)));
        assertTrue(r.readOnlyAliases.isEmpty());
        assertEquals("order", r.columnSuffix.get("order"));
    }

    @Test
    public void severalInsertableMembersPickTheSameWritableRegardlessOfOrder() {
        FormDataDaoImpl.CasingResolution a = FormDataDaoImpl.casingFromProperties(
                Arrays.asList(property("addr", true), property("ADDR", true)));
        FormDataDaoImpl.CasingResolution b = FormDataDaoImpl.casingFromProperties(
                Arrays.asList(property("ADDR", true), property("addr", true)));
        assertEquals(a.columnSuffix, b.columnSuffix);
        assertEquals(a.readOnlyAliases, b.readOnlyAliases);
        assertEquals("ADDR", a.columnSuffix.get("addr"));
    }

    private static final String TABLE = "t_case";

    private MockedStatic<DynamicDataSourceManager> dataSources;

    @BeforeEach
    public void fixedProfile() {
        dataSources = Mockito.mockStatic(DynamicDataSourceManager.class);
        dataSources.when(DynamicDataSourceManager::getCurrentProfile).thenReturn("default");
    }

    @AfterEach
    public void releaseProfile() {
        dataSources.close();
    }

    /** Registers a mapping for {@code sf} the way a real build does. */
    private static void registerMapping(FormDataDaoImpl dao, SessionFactory sf, Property... props) throws Exception {
        Component component = Mockito.mock(Component.class);
        Mockito.when(component.getProperties()).thenReturn(Arrays.asList(props));
        Property custom = Mockito.mock(Property.class);
        Mockito.when(custom.getValue()).thenReturn(component);
        // PersistentClass is a sealed abstract class in Hibernate 7 and cannot be mocked directly;
        // mock its concrete permitted subclass RootClass, exactly as FormDataDaoImplTest does.
        PersistentClass pc = Mockito.mock(RootClass.class);
        Mockito.when(pc.getProperty(FormUtil.PROPERTY_CUSTOM_PROPERTIES)).thenReturn(custom);
        dao.registerSessionFactoryCasing(sf, pc);
    }

    private static void normalize(FormDataDaoImpl dao, FormRowSet rows, Session session) throws Exception {
        Method m = FormDataDaoImpl.class.getDeclaredMethod("normalizeCaseAliasKeys", FormRowSet.class, String.class, Session.class);
        m.setAccessible(true);
        m.invoke(dao, rows, TABLE, session);
    }

    private static FormRowSet rowWith(String key, String value) {
        FormRow row = new FormRow();
        row.setId("id-1");
        row.put(key, value);
        FormRowSet rows = new FormRowSet();
        rows.add(row);
        return rows;
    }

    @Test
    public void keysAreRenamedToTheWritableCasingOfTheSessionsOwnMapping() throws Exception {
        FormDataDaoImpl dao = new FormDataDaoImpl();
        SessionFactory sf = Mockito.mock(SessionFactory.class);
        Session session = Mockito.mock(Session.class);
        Mockito.when(session.getSessionFactory()).thenReturn(sf);
        registerMapping(dao, sf, property("addr", false), property("ADDR", true));

        // addr alone would be the alphabetical pick of the batch, but the mapping writes through ADDR
        FormRowSet rows = rowWith("addr", "V");
        normalize(dao, rows, session);

        FormRow row = rows.get(0);
        assertEquals("V", row.getProperty("ADDR"));
        assertTrue(!row.containsKey("addr"));
    }

    @Test
    public void aMappingBuiltForAnotherFactoryIsNotTrusted() throws Exception {
        FormDataDaoImpl dao = new FormDataDaoImpl();
        SessionFactory other = Mockito.mock(SessionFactory.class);
        SessionFactory mine = Mockito.mock(SessionFactory.class);
        Session session = Mockito.mock(Session.class);
        Mockito.when(session.getSessionFactory()).thenReturn(mine);
        registerMapping(dao, other, property("addr", false), property("ADDR", true));

        // no usable mapping: the row is left on the batch casing instead of being renamed to ADDR
        FormRowSet rows = rowWith("addr", "V");
        normalize(dao, rows, session);

        assertEquals("V", rows.get(0).getProperty("addr"));
    }

    @Test
    public void saveAlignsKeysAfterTheSessionIsOpened() throws Exception {
        final FormRowSet rows = rowWith("addr", "V");
        final boolean[] keyWasStillOriginalWhenOpened = new boolean[1];
        final SessionFactory sf = Mockito.mock(SessionFactory.class);
        final Session session = Mockito.mock(Session.class);
        Mockito.when(session.getSessionFactory()).thenReturn(sf);
        FormDataDaoImpl dao = new FormDataDaoImpl() {
            @Override
            protected Session getHibernateSession(String entityName, String tableName, FormRowSet rowSet, int actionType) {
                keyWasStillOriginalWhenOpened[0] = rowSet.get(0).containsKey("addr");
                return session;
            }
        };
        registerMapping(dao, sf, property("addr", false), property("ADDR", true));

        dao.internalSaveOrUpdate(TABLE, TABLE, rows);

        assertTrue(keyWasStillOriginalWhenOpened[0], "the session (and so the mapping) must be opened before keys are aligned");
        Mockito.verify(session).merge(Mockito.eq(TABLE), Mockito.argThat((Object r) -> ((FormRow) r).containsKey("ADDR")));
    }

    @Test
    public void keysStillFollowTheSessionsMappingAfterAFormBuilderSaveClearsTheCaches() throws Exception {
        FormDataDaoImpl dao = new FormDataDaoImpl();
        SessionFactory sf = Mockito.mock(SessionFactory.class);
        Session session = Mockito.mock(Session.class);
        Mockito.when(session.getSessionFactory()).thenReturn(sf);
        registerMapping(dao, sf, property("addr", true), property("ADDR", false));

        // clearFormTableCache()/clearCache() lands between opening the session and aligning the keys;
        // the source cache is empty here and the shared caches are not even wired, as after a clear
        FormRowSet rows = rowWith("ADDR", "RACE-1");
        normalize(dao, rows, session);

        assertEquals("RACE-1", rows.get(0).getProperty("addr"));
        assertTrue(!rows.get(0).containsKey("ADDR"));
    }
}
