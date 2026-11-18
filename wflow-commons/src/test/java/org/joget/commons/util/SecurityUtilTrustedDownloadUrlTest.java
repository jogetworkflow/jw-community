package org.joget.commons.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Coverage for {@link SecurityUtil#isTrustedDownloadUrl(String, String)}, the strict per-URI
 * allowlist that replaced the {@code url.startsWith(trustedBase)} prefix test used by the
 * marketplace "install from URL" and governance "install/publish" endpoints.
 *
 * <p>The prefix test accepted any string that began with a trusted base, so a suffix host
 * ({@code marketplace.joget.org.evil.example}) or an {@code @userinfo} authority
 * ({@code marketplace.joget.org@evil.example}) resolved to an attacker's host while still passing.
 * These cases assert the real host/scheme/port/path checks hold and those bypasses are rejected.
 */
public class SecurityUtilTrustedDownloadUrlTest {

    /** The shipped {@code appCenter.link.marketplace.trusted} value (console.properties). */
    private static final String TRUSTED =
            "https://marketplace.joget.org,https://marketplace.cloud.joget.com,"
            + "https://marketplace.ondemand.joget.com,http://marketplace.ondemand.joget.com";

    // ---- legitimate trusted URLs still pass ----

    @Test
    public void acceptsConfiguredHttpsMarketplaceHosts() {
        assertTrue(SecurityUtil.isTrustedDownloadUrl("https://marketplace.joget.org/download/app.jwa", TRUSTED));
        assertTrue(SecurityUtil.isTrustedDownloadUrl("https://marketplace.cloud.joget.com/plugin.jar", TRUSTED));
        assertTrue(SecurityUtil.isTrustedDownloadUrl("https://marketplace.ondemand.joget.com/a/b/c", TRUSTED));
    }

    @Test
    public void acceptsBareHostWithoutPath() {
        assertTrue(SecurityUtil.isTrustedDownloadUrl("https://marketplace.joget.org", TRUSTED));
    }

    @Test
    public void acceptsConfiguredHttpEntryForItsHost() {
        // the trusted list explicitly contains an http:// entry for this one host, so http is allowed
        // only for that host - and only because the entry's own scheme matches
        assertTrue(SecurityUtil.isTrustedDownloadUrl("http://marketplace.ondemand.joget.com/x", TRUSTED));
    }

    @Test
    public void hostComparisonIsCaseInsensitive() {
        assertTrue(SecurityUtil.isTrustedDownloadUrl("https://MARKETPLACE.JOGET.ORG/x", TRUSTED));
    }

    @Test
    public void toleratesFullyQualifiedTrailingDot() {
        assertTrue(SecurityUtil.isTrustedDownloadUrl("https://marketplace.joget.org./x", TRUSTED));
    }

    // ---- the exploited bypasses are rejected ----

    @Test
    public void rejectsSuffixHostConfusion() {
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://marketplace.joget.org.evil.example/x", TRUSTED));
        assertFalse(SecurityUtil.isTrustedDownloadUrl("http://marketplace.ondemand.joget.com.evil.example/marker.jar", TRUSTED));
    }

    @Test
    public void rejectsUserInfoAuthorityConfusion() {
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://marketplace.joget.org@evil.example/x", TRUSTED));
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://marketplace.joget.org:pass@evil.example/x", TRUSTED));
        // userinfo present even when the real host IS trusted must still be rejected, so the
        // userinfo guard is load-bearing independently of the host check
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://anyuser@marketplace.joget.org/x", TRUSTED));
    }

    @Test
    public void rejectsSchemeDowngradeForHttpsOnlyHost() {
        // marketplace.joget.org is configured https only; http must not pass
        assertFalse(SecurityUtil.isTrustedDownloadUrl("http://marketplace.joget.org/x", TRUSTED));
    }

    @Test
    public void rejectsNonHttpSchemes() {
        assertFalse(SecurityUtil.isTrustedDownloadUrl("ftp://marketplace.joget.org/x", TRUSTED));
        assertFalse(SecurityUtil.isTrustedDownloadUrl("file:///etc/passwd", TRUSTED));
    }

    @Test
    public void rejectsExplicitPort() {
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://marketplace.joget.org:8443/x", TRUSTED));
    }

    @Test
    public void rejectsUnrelatedAndLookalikeHosts() {
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://evil.example/x", TRUSTED));
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://marketplace.joget.orgx.com/x", TRUSTED));
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://notmarketplace.joget.org/x", TRUSTED));
    }

    @Test
    public void rejectsMalformedRelativeAndBlankInput() {
        assertFalse(SecurityUtil.isTrustedDownloadUrl("not a url", TRUSTED));
        assertFalse(SecurityUtil.isTrustedDownloadUrl("/relative/path", TRUSTED));
        assertFalse(SecurityUtil.isTrustedDownloadUrl("", TRUSTED));
        assertFalse(SecurityUtil.isTrustedDownloadUrl(null, TRUSTED));
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://marketplace.joget.org/x", null));
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://marketplace.joget.org/x", ""));
    }

    // ---- path-prefix must respect segment boundaries ----

    @Test
    public void pathPrefixMatchesOnSegmentBoundaryOnly() {
        String csv = "https://host.example/apps";
        assertTrue(SecurityUtil.isTrustedDownloadUrl("https://host.example/apps", csv));
        assertTrue(SecurityUtil.isTrustedDownloadUrl("https://host.example/apps/download.jar", csv));
        // "/appsEvil" must NOT be treated as within "/apps"
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://host.example/appsEvil", csv));
        // a different path outside the configured prefix is rejected
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://host.example/other", csv));
    }
    // ---- authority/encoding edge cases ----

    @Test
    public void rejectsPercentEncodedAtInAuthority() {
        // "%40" is not a legal host character, so the authority is registry-based with no host
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://marketplace.joget.org%40evil.example/x", TRUSTED));
        // encoded "@" inside a real userinfo is still userinfo
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://a%40b@marketplace.joget.org/x", TRUSTED));
    }

    @Test
    public void rejectsBackslashInUrl() {
        // browsers and some clients treat "\" as "/", so the host could be read as evil.example
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://evil.example\\@marketplace.joget.org/x", TRUSTED));
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://marketplace.joget.org\\.evil.example/x", TRUSTED));
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://marketplace.joget.org/a\\b", TRUSTED));
    }

    @Test
    public void schemeComparisonIsCaseInsensitive() {
        assertTrue(SecurityUtil.isTrustedDownloadUrl("HTTPS://marketplace.joget.org/x", TRUSTED));
        // but an uppercase http scheme is still a downgrade for an https-only host
        assertFalse(SecurityUtil.isTrustedDownloadUrl("HTTP://marketplace.joget.org/x", TRUSTED));
    }

    @Test
    public void rejectsSurroundingWhitespace() {
        // the validated string must be exactly the fetched string; callers trim once beforehand
        assertFalse(SecurityUtil.isTrustedDownloadUrl(" https://marketplace.joget.org/x", TRUSTED));
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://marketplace.joget.org/x ", TRUSTED));
    }

    // ---- dot-segments cannot escape an entry's path ----

    @Test
    public void dotDotCannotEscapeEntryPath() {
        String csv = "https://host.example/apps";
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://host.example/apps/../evil", csv));
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://host.example/apps/sub/../../evil/x.jar", csv));
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://host.example/apps/./../evil", csv));
    }

    @Test
    public void encodedOrLeadingDotDotIsRejected() {
        String csv = "https://host.example/apps";
        // URI.normalize does not touch "%2e%2e", but the decoded path holds ".." which a server may honour
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://host.example/apps/%2e%2e/evil", csv));
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://host.example/apps/%2E%2E/evil", csv));
        // a ".." left over after normalization is never within any entry, even a root entry
        assertFalse(SecurityUtil.isTrustedDownloadUrl("https://marketplace.joget.org/../x", TRUSTED));
    }

    @Test
    public void dotSegmentsThatStayWithinEntryAreAccepted() {
        String csv = "https://host.example/apps";
        // normalizes to /apps/a.jar
        assertTrue(SecurityUtil.isTrustedDownloadUrl("https://host.example/apps/sub/../a.jar", csv));
        assertTrue(SecurityUtil.isTrustedDownloadUrl("https://host.example/other/../apps/a.jar", csv));
    }

    @Test
    public void explicitDefaultPortMatchesEntryWithoutPort() {
        String trusted = "https://marketplace.joget.org,http://marketplace.ondemand.joget.com";
        org.junit.jupiter.api.Assertions.assertTrue(SecurityUtil.isTrustedDownloadUrl("https://marketplace.joget.org:443/jw/x", trusted));
        org.junit.jupiter.api.Assertions.assertTrue(SecurityUtil.isTrustedDownloadUrl("http://marketplace.ondemand.joget.com:80/jw/x", trusted));
        org.junit.jupiter.api.Assertions.assertFalse(SecurityUtil.isTrustedDownloadUrl("https://marketplace.joget.org:8443/jw/x", trusted));
        org.junit.jupiter.api.Assertions.assertFalse(SecurityUtil.isTrustedDownloadUrl("https://marketplace.joget.org:80/jw/x", trusted));
    }
}
