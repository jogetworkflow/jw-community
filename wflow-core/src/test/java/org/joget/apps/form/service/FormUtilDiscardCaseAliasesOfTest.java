package org.joget.apps.form.service;

import java.util.Arrays;
import org.joget.apps.form.model.FormRow;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A stale case-alias key must not outlive a partial-update edit on its sibling casing. */
public class FormUtilDiscardCaseAliasesOfTest {

    @Test
    public void removesOnlyTheOtherCasingsOfTheGivenKey() {
        FormRow row = new FormRow();
        row.setProperty("address", "A-NEW");
        row.setProperty("ADDRESS", "A-OLD");
        row.setProperty("mobile", "M-NEW");

        FormUtil.discardCaseAliasesOf(row, "address");

        assertEquals("A-NEW", row.getProperty("address"));
        assertNull(row.getProperty("ADDRESS"), "the stale alias must be removed");
        assertEquals("M-NEW", row.getProperty("mobile"), "an unrelated field must be untouched");
    }

    @Test
    public void isANoOpWhenNoOtherCasingIsPresent() {
        FormRow row = new FormRow();
        row.setProperty("address", "A-NEW");

        FormUtil.discardCaseAliasesOf(row, "address");

        assertEquals("A-NEW", row.getProperty("address"));
    }

    @Test
    public void isANoOpForNullRowOrKey() {
        FormRow row = new FormRow();
        row.setProperty("address", "A-NEW");

        FormUtil.discardCaseAliasesOf(null, "address");
        FormUtil.discardCaseAliasesOf(row, null);

        assertEquals("A-NEW", row.getProperty("address"));
    }

    @Test
    public void removesMultipleOtherCasingsOfTheSameKey() {
        FormRow row = new FormRow();
        row.setProperty("code", "C-NEW");
        row.setProperty("CODE", "C-OLD-1");
        row.setProperty("Code", "C-OLD-2");

        FormUtil.discardCaseAliasesOf(row, "code");

        assertEquals("C-NEW", row.getProperty("code"));
        assertFalse(row.getCustomProperties().containsKey("CODE"));
        assertFalse(row.getCustomProperties().containsKey("Code"));
    }

    /** A protected key survives even if it case-collides with the key being discarded around. */
    @Test
    public void protectedKeysSurviveEvenIfTheyCaseCollideWithTheGivenKey() {
        FormRow row = new FormRow();
        row.setProperty("address", "A-STALE-FROM-LOAD");
        row.setProperty("ADDRESS", "A-STALE-FROM-LOAD");

        // simulate two mappings in the same run, applied in turn
        FormUtil.discardCaseAliasesOf(row, "address", Arrays.asList("address", "ADDRESS"));
        row.setProperty("address", "A1");
        FormUtil.discardCaseAliasesOf(row, "ADDRESS", Arrays.asList("address", "ADDRESS"));
        row.setProperty("ADDRESS", "A2");

        assertEquals("A1", row.getProperty("address"), "a sibling mapping's own edit in the same run must survive");
        assertEquals("A2", row.getProperty("ADDRESS"));
    }

    @Test
    public void nullProtectedKeysBehavesLikeNoProtection() {
        FormRow row = new FormRow();
        row.setProperty("address", "A-NEW");
        row.setProperty("ADDRESS", "A-OLD");

        FormUtil.discardCaseAliasesOf(row, "address", null);

        assertEquals("A-NEW", row.getProperty("address"));
        assertNull(row.getProperty("ADDRESS"));
    }

    /** Reserved row metadata is never discarded as a case-alias. */
    @Test
    public void reservedRowMetadataSurvivesEvenWithoutExplicitProtection() {
        FormRow row = new FormRow();
        row.setId("real-row-id");
        row.setProperty("ID", "FIELD-ID-1");

        FormUtil.discardCaseAliasesOf(row, "ID");

        assertEquals("real-row-id", row.getId(), "the real system id must never be discarded as a stray case-alias");
        assertEquals("FIELD-ID-1", row.getProperty("ID"));
    }
}
