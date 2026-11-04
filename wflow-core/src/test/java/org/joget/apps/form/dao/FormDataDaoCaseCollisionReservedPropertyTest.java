package org.joget.apps.form.dao;

import java.lang.reflect.Method;
import org.joget.apps.form.model.FormRow;
import org.joget.apps.form.model.FormRowSet;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/** A user field whose id differs only by case from a reserved row property must not clobber it. */
public class FormDataDaoCaseCollisionReservedPropertyTest {

    private void invokeNormalize(FormRowSet rowSet) throws Exception {
        Method m = FormDataDaoImpl.class.getDeclaredMethod("normalizeCaseAliasKeys", FormRowSet.class, String.class, org.hibernate.Session.class);
        m.setAccessible(true);
        m.invoke(new FormDataDaoImpl(), rowSet, null, null);
    }

    @Test
    public void uppercaseIdFieldDoesNotClobberTheRealRowId() throws Exception {
        FormRow row = new FormRow();
        row.setId("existing-uuid-1234"); // real system PK, already assigned before store, as FormServiceImpl does
        row.put("ID", "FIELD-ID-1");      // user's own field literally named "ID"
        row.put("name", "N1");

        FormRowSet rowSet = new FormRowSet();
        rowSet.add(row);

        invokeNormalize(rowSet);

        assertNotNull("the real row id must survive so Hibernate can save the row", row.getId());
        assertEquals("existing-uuid-1234", row.getId());
        assertEquals("the user's own \"ID\" field must be untouched", "FIELD-ID-1", row.get("ID"));
    }

    @Test
    public void uppercaseDateCreatedFieldDoesNotClobberTheRealDateCreated() throws Exception {
        FormRow row = new FormRow();
        row.setId("existing-uuid-5678");
        java.util.Date realDateCreated = new java.util.Date(0L);
        row.setDateCreated(realDateCreated); // real system property, key "dateCreated"
        row.put("DateCreated", "DC-1");       // user's own field literally named "DateCreated"
        row.put("name", "B1");

        FormRowSet rowSet = new FormRowSet();
        rowSet.add(row);

        invokeNormalize(rowSet);

        assertEquals("the real dateCreated must survive so the column isn't saved NULL",
                realDateCreated, row.getDateCreated());
        assertEquals("the user's own \"DateCreated\" field must be untouched", "DC-1", row.get("DateCreated"));
    }

    /**
     * Two *live* fields differing only by case (neither is a reserved property) must still
     * collapse to one physical column - that part of the design is unchanged. Only the
     * alphabetically-smaller casing is kept on the row; the other's value is dropped.
     */
    @Test
    public void genuineCaseCollisionBetweenTwoLiveFieldsStillCollapsesToOneColumn() throws Exception {
        FormRow row = new FormRow();
        row.setId("existing-uuid-9999");
        row.put("code", "LOWER-1");
        row.put("CODE", "UPPER-1");

        FormRowSet rowSet = new FormRowSet();
        rowSet.add(row);

        invokeNormalize(rowSet);

        assertEquals("UPPER-1", row.get("CODE"));
        assertEquals(null, row.get("code"));
    }
}
