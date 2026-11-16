package org.joget.apps.form.service;

import java.lang.reflect.Method;
import java.util.Set;
import org.joget.apps.form.model.FormRow;
import org.joget.apps.form.model.FormRowSet;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Export must not duplicate a case-alias column under every casing, but a genuine mismatch stays visible */
public class FormUtilFormRowSetToJsonTest {

    @Test
    public void exportCollapsesCaseAliasKeysThatShareTheSameValue() {
        FormRow row = new FormRow();
        row.setId("row1");
        row.setProperty("address", "123 Main St");
        row.setProperty("ADDRESS", "123 Main St");

        FormRowSet rowSet = new FormRowSet();
        rowSet.add(row);

        JSONObject obj = firstObject(FormUtil.formRowSetToJson(rowSet, true));
        assertTrue(obj.has("address") ^ obj.has("ADDRESS"), "exactly one of \"address\"/\"ADDRESS\" must remain in the exported row");
    }

    @Test
    public void exportKeepsBothCasingsWhenTheirValuesDisagree() {
        FormRow row = new FormRow();
        row.setId("row1");
        row.setProperty("address", "old value");
        row.setProperty("ADDRESS", "different value");

        FormRowSet rowSet = new FormRowSet();
        rowSet.add(row);

        JSONObject obj = firstObject(FormUtil.formRowSetToJson(rowSet, true));
        assertTrue(obj.has("address"), "a genuine value mismatch must not be hidden");
        assertTrue(obj.has("ADDRESS"), "a genuine value mismatch must not be hidden");
        assertEquals("old value", obj.getString("address"));
        assertEquals("different value", obj.getString("ADDRESS"));
    }

    @Test
    public void nonExportSerializationKeepsBothCasingsUnchanged() {
        FormRow row = new FormRow();
        row.setId("row1");
        row.setProperty("address", "123 Main St");
        row.setProperty("ADDRESS", "123 Main St");

        FormRowSet rowSet = new FormRowSet();
        rowSet.add(row);

        JSONObject obj = firstObject(FormUtil.formRowSetToJson(rowSet));
        assertTrue(obj.has("address"));
        assertTrue(obj.has("ADDRESS"));
    }

    @Test
    public void exportLeavesUnrelatedFieldsWithTheSameValueAlone() {
        FormRow row = new FormRow();
        row.setId("row1");
        row.setProperty("firstName", "Same");
        row.setProperty("lastName", "Same");

        FormRowSet rowSet = new FormRowSet();
        rowSet.add(row);

        JSONObject obj = firstObject(FormUtil.formRowSetToJson(rowSet, true));
        assertTrue(obj.has("firstName"), "two distinct field ids must never be collapsed, even with equal values");
        assertTrue(obj.has("lastName"), "two distinct field ids must never be collapsed, even with equal values");
    }

    /** Via reflection: getProperty() nulls non-String values, which must not look like a duplicate. */
    @Test
    public void dedupDecisionDoesNotTreatDifferingNonStringValuesAsEqual() throws Exception {
        FormRow row = new FormRow();
        row.setId("row1");
        row.put("tags", new String[]{"a", "b"});
        row.put("TAGS", new String[]{"c", "d"});

        Method m = FormUtil.class.getDeclaredMethod("duplicateCaseAliasKeys", FormRow.class);
        m.setAccessible(true);
        @SuppressWarnings("unchecked")
        Set<String> toSkip = (Set<String>) m.invoke(null, row);

        assertTrue(toSkip.isEmpty(),
                "two genuinely different non-String values must not be treated as a "
                + "duplicate and skipped from export");
    }

    private static JSONObject firstObject(String json) {
        JSONArray array = new JSONArray(json);
        assertFalse(array.isEmpty(), "expected at least one row in " + json);
        return array.getJSONObject(0);
    }
}
