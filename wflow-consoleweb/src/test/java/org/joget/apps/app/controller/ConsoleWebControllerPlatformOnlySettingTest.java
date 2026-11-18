package org.joget.apps.app.controller;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

/**
 * In virtual-host (cloud) mode the general settings submit blanks the platform-only settings, so a
 * tenant administrator cannot point the shared server's APM proxy at another host.
 */
public class ConsoleWebControllerPlatformOnlySettingTest {

    @Test
    public void platformOnlySettings() {
        assertTrue(ConsoleWebController.isPlatformOnlySetting("dataFileBasePath"));
        assertTrue(ConsoleWebController.isPlatformOnlySetting("designerwebBaseUrl"));
        assertTrue(ConsoleWebController.isPlatformOnlySetting("glowrootUrl"));
    }

    @Test
    public void tenantSettings() {
        assertFalse(ConsoleWebController.isPlatformOnlySetting("systemLocale"));
        assertFalse(ConsoleWebController.isPlatformOnlySetting("smtpHost"));
        assertFalse(ConsoleWebController.isPlatformOnlySetting(null));
    }
}
