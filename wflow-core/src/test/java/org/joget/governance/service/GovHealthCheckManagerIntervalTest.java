package org.joget.governance.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Verifies that the governance check interval is only ever stored and rendered as digits.
 */
public class GovHealthCheckManagerIntervalTest {

    @Test
    public void numericIntervalsAreKept() {
        Assertions.assertEquals("0", GovHealthCheckManager.normalizeCheckInterval("0"));
        Assertions.assertEquals("300", GovHealthCheckManager.normalizeCheckInterval("300"));
        Assertions.assertEquals("86400", GovHealthCheckManager.normalizeCheckInterval(" 86400 "));
        Assertions.assertEquals("900", GovHealthCheckManager.normalizeCheckInterval("0900"));
    }

    @Test
    public void nonNumericIntervalsBecomeDisabled() {
        Assertions.assertEquals("0", GovHealthCheckManager.normalizeCheckInterval(null));
        Assertions.assertEquals("0", GovHealthCheckManager.normalizeCheckInterval(""));
        Assertions.assertEquals("0", GovHealthCheckManager.normalizeCheckInterval("0');alert(document.domain);('"));
        Assertions.assertEquals("0", GovHealthCheckManager.normalizeCheckInterval("-5"));
        Assertions.assertEquals("0", GovHealthCheckManager.normalizeCheckInterval("300abc"));
        Assertions.assertEquals("0", GovHealthCheckManager.normalizeCheckInterval("1234567890123456789"));
    }
}
