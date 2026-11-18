package org.joget.apps.app.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import org.junit.jupiter.api.Test;

/**
 * Secure-default guard for the server-side "OTP just verified" signal that replaces the previous
 * attacker-forgeable request-URL exemption. Absent an explicit verification (which is only set
 * inside MfaAuthenticator.loginUser after a correct OTP), isOtpVerifiedFor must report false so the
 * login-time MFA challenge is NOT skipped.
 */
public class MfaAuthenticatorOtpVerifiedTest {

    @Test
    public void noVerificationSignal_returnsFalse() {
        assertFalse(MfaAuthenticator.isOtpVerifiedFor("cat"));
        assertFalse(MfaAuthenticator.isOtpVerifiedFor("admin"));
    }

    @Test
    public void nullUsername_returnsFalse() {
        assertFalse(MfaAuthenticator.isOtpVerifiedFor(null));
    }
}
