package org.joget.apps.app.service;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.joget.commons.util.DataEncryption;
import org.joget.commons.util.LogInfoHelperImpl;
import org.joget.commons.util.SecurityUtil;
import org.joget.plugin.property.service.PropertyUtil;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.context.support.StaticApplicationContext;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The app dev settings (builders page and dev/submit) send the git password through the property
 * editor. It must reach the page masked, survive a save where the password field was not retyped,
 * and still be stored in a form getAppDevProperties decrypts back to the real password.
 */
public class AppDevUtilGitPasswordTest {
    private ApplicationContext originalSecurityUtilContext;

    private static final String SECRET = "dummy-secret";

    /** Reversible stand-in for the enterprise encryption implementation. */
    public static class StubEncryption implements DataEncryption {
        public String encrypt(String raw) {
            return Base64.getEncoder().encodeToString(("enc:" + raw).getBytes(StandardCharsets.UTF_8));
        }
        public String decrypt(String p) {
            return new String(Base64.getDecoder().decode(p), StandardCharsets.UTF_8).substring(4);
        }
        public String computeHash(String raw, String salt) {
            return raw;
        }
        public Boolean verifyHash(String hash, String salt, String raw) {
            return hash.equals(raw);
        }
        public String generateRandomSalt() {
            return "";
        }
    }

    private static void withEncryption(boolean enabled) {
        StaticApplicationContext ctx = new StaticApplicationContext();
        // LogUtil looks this bean up whenever SecurityUtil has a context
        ctx.registerSingleton("logInfoHelper", LogInfoHelperImpl.class);
        if (enabled) {
            ctx.registerSingleton("dataEncryption", StubEncryption.class);
        }
        ctx.refresh();
        new SecurityUtil().setApplicationContext(ctx);
    }

    @BeforeEach
    public void saveContext() {
        // restored, not nulled: Spring injects this static once per cached test context, and later test
        // classes in the same JVM reuse that context
        originalSecurityUtilContext = SecurityUtil.getApplicationContext();
    }

    @AfterEach
    public void reset() {
        new SecurityUtil().setApplicationContext(originalSecurityUtilContext);
    }

    /** Same JSON the controller builds for the builders page and for dev/submit's old properties. */
    private static String devSettingsJson(String decryptedPassword) {
        JSONObject o = new JSONObject();
        o.put("id", "poc");
        o.put(AppDevUtil.PROPERTY_GIT_URI, "https://example.invalid/repo.git");
        o.put(AppDevUtil.PROPERTY_GIT_PASSWORD, AppDevUtil.protectGitPassword(decryptedPassword));
        return o.toString(4);
    }

    /** What the property editor posts back for the password field (see PropertyEditor.Type.Password). */
    private static String submitted(String passwordFieldValue) {
        JSONObject o = new JSONObject();
        o.put("id", "poc");
        o.put(AppDevUtil.PROPERTY_GIT_URI, "https://example.invalid/repo.git");
        o.put(AppDevUtil.PROPERTY_GIT_PASSWORD, "%%%%" + passwordFieldValue + "%%%%");
        return o.toString();
    }

    /** Runs dev/submit's processing and returns the value written to app.properties. */
    private static String store(String newJson) {
        String json = PropertyUtil.propertiesJsonStoreProcessing(devSettingsJson(SECRET), newJson);
        return AppDevUtil.unprotectGitPassword(new JSONObject(json).getString(AppDevUtil.PROPERTY_GIT_PASSWORD));
    }

    /** The value the page holds in the password field (envelope stripped as the editor does). */
    private static String pageFieldValue(String page) {
        return new JSONObject(page).getString(AppDevUtil.PROPERTY_GIT_PASSWORD).replace("%%%%", "");
    }

    private void assertRoundTrip() {
        String page = PropertyUtil.propertiesJsonLoadProcessing(devSettingsJson(SECRET));
        assertFalse(page.contains(SECRET), "page must not contain the git password: " + page);
        assertTrue(page.contains(PropertyUtil.PASSWORD_PROTECTED_VALUE));

        // saved without retyping: the stored value still yields the original password
        String stored = store(submitted(pageFieldValue(page)));
        assertFalse(stored.contains(PropertyUtil.PASSWORD_PROTECTED_VALUE));
        assertEquals(SECRET, SecurityUtil.decrypt(stored));

        // a newly typed password replaces it
        assertEquals("new-secret", SecurityUtil.decrypt(store(submitted("new-secret"))));

        // clearing the field stores an empty password, and the next page load shows an empty field
        String cleared = store(submitted(""));
        assertEquals("", SecurityUtil.decrypt(cleared));
        String reloaded = PropertyUtil.propertiesJsonLoadProcessing(devSettingsJson(SecurityUtil.decrypt(cleared)));
        assertEquals("", new JSONObject(reloaded).getString(AppDevUtil.PROPERTY_GIT_PASSWORD));
    }

    @Test
    public void passwordMaskedAndKeptWithEncryption() {
        withEncryption(true);
        assertRoundTrip();
        String stored = store(submitted(pageFieldValue(PropertyUtil.propertiesJsonLoadProcessing(devSettingsJson(SECRET)))));
        assertTrue(SecurityUtil.hasSecurityEnvelope(stored), "stored encrypted");
        assertFalse(stored.contains(SECRET));
    }

    @Test
    public void passwordMaskedAndKeptWithoutEncryption() {
        withEncryption(false);
        assertRoundTrip();
        // without an encryption implementation the password is stored as before (plain), not wrapped
        assertEquals(SECRET, store(submitted(pageFieldValue(PropertyUtil.propertiesJsonLoadProcessing(devSettingsJson(SECRET))))));
    }

    @Test
    public void emptyPasswordUnchanged() {
        withEncryption(true);
        assertEquals(null, AppDevUtil.protectGitPassword(null));
        assertEquals("", AppDevUtil.protectGitPassword(""));
        assertEquals(null, AppDevUtil.unprotectGitPassword(null));
    }
}
