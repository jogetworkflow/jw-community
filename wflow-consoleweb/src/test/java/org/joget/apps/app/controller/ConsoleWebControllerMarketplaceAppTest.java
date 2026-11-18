package org.joget.apps.app.controller;

import org.joget.commons.util.ResourceBundleUtil;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.ui.ModelMap;

import static org.junit.Assert.assertEquals;

/**
 * The marketplace app page only embeds a URL that matches a configured trusted marketplace base
 * URL by scheme, host, port and path, not by string prefix.
 */
public class ConsoleWebControllerMarketplaceAppTest {

    private static String appUrlFor(String url) {
        ModelMap model = new ModelMap();
        try (MockedStatic<ResourceBundleUtil> rb = Mockito.mockStatic(ResourceBundleUtil.class)) {
            rb.when(() -> ResourceBundleUtil.getMessage("appCenter.link.marketplace.trusted")).thenReturn("https://marketplace.joget.org");
            new ConsoleWebController().marketplaceApp(model, url);
        }
        return (String) model.get("appUrl");
    }

    @Test
    public void trustedUrlIsEmbedded() {
        assertEquals("https://marketplace.joget.org/jw/web/userview/mp/app", appUrlFor(" https://marketplace.joget.org/jw/web/userview/mp/app "));
    }

    @Test
    public void prefixLookalikesAreNotEmbedded() {
        assertEquals("", appUrlFor("https://marketplace.joget.org.evil.example/app"));
        assertEquals("", appUrlFor("https://marketplace.joget.org@evil.example/app"));
        assertEquals("", appUrlFor("https://marketplace.joget.org:8443/app"));
    }
}
