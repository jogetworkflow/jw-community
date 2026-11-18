package org.joget.governance.service;

import org.junit.Assert;
import org.junit.Test;

/**
 * Verifies that the governance check interval is only ever stored and rendered as digits.
 */
public class GovHealthCheckManagerIntervalTest {

    @Test
    public void numericIntervalsAreKept() {
        Assert.assertEquals("0", GovHealthCheckManager.normalizeCheckInterval("0"));
        Assert.assertEquals("300", GovHealthCheckManager.normalizeCheckInterval("300"));
        Assert.assertEquals("86400", GovHealthCheckManager.normalizeCheckInterval(" 86400 "));
        Assert.assertEquals("900", GovHealthCheckManager.normalizeCheckInterval("0900"));
    }

    @Test
    public void nonNumericIntervalsBecomeDisabled() {
        Assert.assertEquals("0", GovHealthCheckManager.normalizeCheckInterval(null));
        Assert.assertEquals("0", GovHealthCheckManager.normalizeCheckInterval(""));
        Assert.assertEquals("0", GovHealthCheckManager.normalizeCheckInterval("0');alert(document.domain);('"));
        Assert.assertEquals("0", GovHealthCheckManager.normalizeCheckInterval("-5"));
        Assert.assertEquals("0", GovHealthCheckManager.normalizeCheckInterval("300abc"));
        Assert.assertEquals("0", GovHealthCheckManager.normalizeCheckInterval("1234567890123456789"));
    }
}
