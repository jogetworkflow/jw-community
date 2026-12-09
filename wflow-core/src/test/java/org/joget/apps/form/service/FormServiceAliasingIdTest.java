package org.joget.apps.form.service;

import java.util.HashMap;
import java.util.Map;
import org.joget.apps.form.model.Form;
import org.joget.apps.form.model.FormRow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A new record must not get an id that names another id's upload folder ("id/" and "id%2F" both store in "id"), while
 * an existing record with such an id keeps working.
 */
public class FormServiceAliasingIdTest {

    private static FormServiceImpl withStored(final String... ids) {
        final Map<String, FormRow> stored = new HashMap<String, FormRow>();
        for (String id : ids) {
            FormRow row = new FormRow();
            row.setId(id);
            stored.put(id, row);
        }
        return new FormServiceImpl() {
            @Override
            protected FormRow loadStoredRecord(Form form, String primaryKeyValue) {
                return stored.get(primaryKeyValue);
            }
        };
    }

    @Test
    public void newRecordWithAnAliasingIdIsRefused() {
        FormServiceImpl service = withStored("qa2476al");
        assertTrue(service.isNewRecordWithAliasingId(new Form(), "qa2476al/"));
        assertTrue(service.isNewRecordWithAliasingId(new Form(), "qa2476al%2F"));
        assertTrue(service.isNewRecordWithAliasingId(new Form(), "a//b"));
        assertTrue(service.isNewRecordWithAliasingId(new Form(), "/lead"));
    }

    /** A trailing dot or spaces round a segment alias only where the file system drops them (Windows). */
    @Test
    public void windowsOnlyAliasesFollowTheServer() {
        FormServiceImpl service = withStored();
        boolean windows = java.io.File.separatorChar == '\\';
        assertEquals(windows, service.isNewRecordWithAliasingId(new Form(), "Acme Inc."));
        assertEquals(windows, service.isNewRecordWithAliasingId(new Form(), "Sales / Marketing"));
        assertFalse(service.isNewRecordWithAliasingId(new Form(), ".."), "dot-only segments are left to FileUtil");
    }

    @Test
    public void existingRecordKeepsItsId() {
        FormServiceImpl service = withStored("qa2476al/");
        assertFalse(service.isNewRecordWithAliasingId(new Form(), "qa2476al/"));
    }

    /** Without proof that the record exists, an aliasing id is treated as a new record and refused. */
    @Test
    public void lookupFailureRefusesAnAliasingId() {
        FormServiceImpl service = new FormServiceImpl() {
            @Override
            protected FormRow loadStoredRecord(Form form, String primaryKeyValue) {
                throw new RuntimeException("database unavailable");
            }
        };
        assertTrue(service.isNewRecordWithAliasingId(new Form(), "qa2476al/"));
    }

    @Test
    public void ordinaryIdsAreNotLookedUp() {
        FormServiceImpl service = new FormServiceImpl() {
            @Override
            protected FormRow loadStoredRecord(Form form, String primaryKeyValue) {
                throw new AssertionError("no lookup for an ordinary id");
            }
        };
        assertFalse(service.isNewRecordWithAliasingId(new Form(), "qa2476al"));
        assertFalse(service.isNewRecordWithAliasingId(new Form(), "INV/2026/0001"));
        assertFalse(service.isNewRecordWithAliasingId(new Form(), "8f0e3c2a-1b2c-4d5e-9f00-112233445566"));
    }

    /** A form with no id field shows the refusal as the form's own error, which the form template renders. */
    @Test
    public void refusalWithoutAnIdFieldIsTheFormsOwnError() {
        Form form = new Form();
        form.setProperty(org.joget.apps.form.service.FormUtil.PROPERTY_ID, "contact");
        org.joget.apps.form.model.FormData formData = new org.joget.apps.form.model.FormData();
        formData.setPrimaryKeyValue("qa2516al/");
        org.joget.apps.form.model.FormData result = withStored().submitForm(form, formData, false);
        assertTrue(result.getFormErrors().containsKey(FormUtil.getElementParameterName(form)),
                String.valueOf(result.getFormErrors()));
    }
}
