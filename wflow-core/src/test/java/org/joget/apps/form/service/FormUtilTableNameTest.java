package org.joget.apps.form.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Verifies the server-side form table name rule (letters, numbers and underscores only).
 */
public class FormUtilTableNameTest {

    @Test
    public void validTableNames() {
        Assertions.assertTrue(FormUtil.isValidTableName("crm_account"));
        Assertions.assertTrue(FormUtil.isValidTableName("A1"));
        Assertions.assertTrue(FormUtil.isValidTableName("_"));
        Assertions.assertTrue(FormUtil.isValidTableName("a_very_long_table_name_over_twenty_chars"));
    }

    @Test
    public void invalidTableNames() {
        Assertions.assertFalse(FormUtil.isValidTableName(null));
        Assertions.assertFalse(FormUtil.isValidTableName(""));
        Assertions.assertFalse(FormUtil.isValidTableName("x1\"><img src=x onerror=alert(1)>"));
        Assertions.assertFalse(FormUtil.isValidTableName("a'b"));
        Assertions.assertFalse(FormUtil.isValidTableName("a b"));
        Assertions.assertFalse(FormUtil.isValidTableName("a-b"));
        Assertions.assertFalse(FormUtil.isValidTableName("a;drop"));
        Assertions.assertFalse(FormUtil.isValidTableName("crm\n"));
    }
}
