package org.joget.apps.form.service;

import org.junit.Assert;
import org.junit.Test;

/**
 * Verifies the server-side form table name rule (letters, numbers and underscores only).
 */
public class FormUtilTableNameTest {

    @Test
    public void validTableNames() {
        Assert.assertTrue(FormUtil.isValidTableName("crm_account"));
        Assert.assertTrue(FormUtil.isValidTableName("A1"));
        Assert.assertTrue(FormUtil.isValidTableName("_"));
        Assert.assertTrue(FormUtil.isValidTableName("a_very_long_table_name_over_twenty_chars"));
    }

    @Test
    public void invalidTableNames() {
        Assert.assertFalse(FormUtil.isValidTableName(null));
        Assert.assertFalse(FormUtil.isValidTableName(""));
        Assert.assertFalse(FormUtil.isValidTableName("x1\"><img src=x onerror=alert(1)>"));
        Assert.assertFalse(FormUtil.isValidTableName("a'b"));
        Assert.assertFalse(FormUtil.isValidTableName("a b"));
        Assert.assertFalse(FormUtil.isValidTableName("a-b"));
        Assert.assertFalse(FormUtil.isValidTableName("a;drop"));
        Assert.assertFalse(FormUtil.isValidTableName("crm\n"));
    }
}
