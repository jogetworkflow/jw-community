package org.joget.commons.util;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.List;
import java.util.StringTokenizer;
import java.util.regex.Pattern;
import jakarta.servlet.http.HttpServletRequest;
import org.owasp.csrfguard.CsrfGuard;
import org.owasp.csrfguard.session.LogicalSession;
import org.springframework.beans.BeansException;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

/**
 * Utility methods used by security feature
 *
 */
@Service("securityUtil")
@Lazy
public class SecurityUtil implements ApplicationContextAware {

    public final static String ENVELOPE = "%%%%";
    private static ApplicationContext appContext;
    private static final Pattern URL_ENCODED_PATTERN = Pattern.compile("%[0-9a-fA-F]{2}");

    /**
     * Utility method to retrieve the ApplicationContext of the system
     * @return
     */
    public static ApplicationContext getApplicationContext() {
        return appContext;
    }

    /**
     * Method used by system to set an ApplicationContext
     * @param context
     * @throws BeansException
     */
    public void setApplicationContext(ApplicationContext context) throws BeansException {
        appContext = context;
    }

    /**
     * Gets the data encryption implementation
     * @return
     */
    public static DataEncryption getDataEncryption() {
        try {
            DataEncryption de = (DataEncryption) getApplicationContext().getBean("dataEncryption");
            return de;
        } catch(Exception e) {
            return null;
        }
    }

    /**
     * Gets the nonce generator implementation
     * @return
     */
    public static NonceGenerator getNonceGenerator() {
        try {
            NonceGenerator ng = (NonceGenerator) getApplicationContext().getBean("nonceGenerator");
            return ng;
        } catch(Exception e) {
            return null;
        }
    }

    /**
     * Encrypt raw content if data encryption implementation is exist
     * @param rawContent
     * @return
     */
    public static String encrypt(String rawContent) {
        DataEncryption de = getDataEncryption();
        if (rawContent != null && de != null) {
            try {
                return ENVELOPE + de.encrypt(rawContent) + ENVELOPE;
            } catch (Exception e) {
                LogUtil.warn(SecurityUtil.class.getName(), "Cannot encrypt content: " + e.toString());
            }
        }
        return rawContent;
    }

    /**
     * Decrypt protected content if data encryption implementation is exist
     * @param protectedContent
     * @return
     */
    public static String decrypt(String protectedContent) {
        DataEncryption de = getDataEncryption();
        if (protectedContent != null && protectedContent.startsWith(ENVELOPE) && protectedContent.endsWith(ENVELOPE) && de != null) {
            try {
                String tempProtectedContent = cleanPrefixPostfix(protectedContent);
                return de.decrypt(tempProtectedContent);
            } catch (Exception e) {
                LogUtil.warn(SecurityUtil.class.getName(), "Cannot decrypt content: " + e.toString());
            }
        }
        return protectedContent;
    }

    /**
     * Computes the hash of a raw content if data encryption implementation is exist
     * @param rawContent
     * @param randomSalt
     * @return
     */
    public static String computeHash(String rawContent, String randomSalt) {
        DataEncryption de = getDataEncryption();
        if (rawContent != null && !rawContent.isEmpty()) {
            if (de != null) {
                return ENVELOPE + de.computeHash(rawContent, randomSalt) + ENVELOPE;
            } else {
                return StringUtil.md5Base16(rawContent);
            }
        }
        return rawContent;
    }

    /**
     * Verify the hash is belong to the raw content if data encryption
     * implementation is exist
     * @param hash
     * @param randomSalt
     * @param rawContent
     * @return
     */
    public static Boolean verifyHash(String hash, String randomSalt, String rawContent) {
        if (hash != null && !hash.isEmpty() && rawContent != null && !rawContent.isEmpty()) {
            DataEncryption de = getDataEncryption();
            if (hash.startsWith(ENVELOPE) && hash.endsWith(ENVELOPE) && de != null) {
                hash = cleanPrefixPostfix(hash);
                return de.verifyHash(hash, randomSalt, rawContent);
            } else {
                return hash.equals(StringUtil.md5Base16(rawContent));
            }
        }
        return false;
    }

    /**
     * Generate a random salt value if data encryption implementation is exist
     * @return
     */
    public static String generateRandomSalt() {
        DataEncryption de = getDataEncryption();
        if (de != null) {
            return de.generateRandomSalt();
        }
        return "";
    }

    /**
     * Check the content is a wrapped in a security envelop if data encryption
     * implementation is exist
     * @param content
     * @return
     */
    public static boolean hasSecurityEnvelope(String content) {
        if (content != null && content.startsWith(ENVELOPE) && content.endsWith(ENVELOPE) && getDataEncryption() != null) {
            return true;
        }
        return false;
    }

    protected static String cleanPrefixPostfix(String content) {
        content = content.replaceAll(ENVELOPE, "");

        return content;
    }

    /**
     * Generate a nonce value based on attributes if Nonce Generator implementation is exist
     * @param attributes
     * @param lifepanHour
     * @return
     */
    public static String generateNonce(String[] attributes, int lifepanHour) {

        SetupManager sm = (SetupManager) appContext.getBean("setupManager");
        String extendNonceCacheTime = sm.getSettingValue("extendNonceCacheTime");
        if (extendNonceCacheTime != null && !extendNonceCacheTime.isEmpty()) {
            try {
                lifepanHour += Integer.parseInt(extendNonceCacheTime);
            } catch (Exception e) {}
        }

        if (getNonceGenerator() != null) {
            try {
                return getNonceGenerator().generateNonce(attributes, lifepanHour);
            } catch (Exception e) {
                //Ignore
            }
        }
        return "";
    }

    /**
     * Verify the nonce is a valid nonce against the attributes if Nonce
     * Generator implementation is exist
     * @param nonce
     * @param attributes
     * @return
     */
    public static boolean verifyNonce(String nonce, String[] attributes) {

        if (nonce != null && !nonce.isEmpty() && getNonceGenerator() != null) {
            try {
                return getNonceGenerator().verifyNonce(nonce, attributes);
            } catch (Exception e) {
                //Ignore
            }
        }
        // Security (R3): fail closed. A missing nonceGenerator must NOT accept every nonce;
        // all editions ship a nonceGenerator bean (Community via webApplicationContext.xml).
        return false;
    }

    /**
     * Clear generated nonces of a request hash when the request hash is submitted
     * Generator implementation is exist
     * @param requestHash
     */
    public static void clearNonces(int requestHash) {
        NonceGenerator generator = getNonceGenerator();  // Store in local variable
        if (generator != null) {  // Null check before use
            generator.clearNonces(requestHash);
        } else {
            LogUtil.warn(SecurityUtil.class.getName(), "NonceGenerator is null. Skipping clearNonces.");
        }
    }

    /**
     * Gets the domain name from a given URL
     * @param url
     * @return
     */
    public static String getDomainName(String url) {
        try {
            URI uri = new URI(url);
            return uri.getHost();
        } catch (Exception e) {}
        return null;
    }

    /**
     * Returns the port a URL actually uses, mapping the unspecified port (-1) to the scheme default,
     * so "https://host" and "https://host:443" compare equal.
     */
    private static int effectivePort(String scheme, int port) {
        if (port != -1) {
            return port;
        }
        if ("https".equals(scheme)) {
            return 443;
        }
        if ("http".equals(scheme)) {
            return 80;
        }
        return -1;
    }

    /**
     * Verifies that a caller-supplied download/fetch URL exactly matches one of a configured set of
     * trusted base URLs, so the server only ever fetches an app/plugin package from a host the
     * administrator has whitelisted.
     *
     * <p>A plain {@code url.startsWith(trustedBase)} test is not an allowlist: it is a string
     * prefix, so {@code https://marketplace.joget.org.evil.example/x} and
     * {@code https://marketplace.joget.org@evil.example/x} both "start with"
     * {@code https://marketplace.joget.org} yet resolve to an attacker's host. This method instead
     * parses both the target and each trusted entry as a {@link URI} and requires, against at least
     * one entry: identical scheme (so a configured https host cannot be downgraded to http),
     * identical host compared case-insensitively (so a suffix such as {@code .evil.example} or an
     * {@code @userinfo} authority no longer matches), no embedded userinfo at all, an identical
     * port, and a path that lies within the entry's path on a segment boundary. A malformed or
     * relative URL, or one with surrounding whitespace, is rejected; callers trim once and then
     * validate and fetch that same value.
     *
     * @param url the caller-supplied URL to validate
     * @param trustedUrlsCsv a comma-separated list of trusted base URLs (e.g. the configured
     *        marketplace hosts); each entry is itself parsed as a URI
     * @return true only when {@code url} resolves to one of the trusted bases
     */
    public static boolean isTrustedDownloadUrl(String url, String trustedUrlsCsv) {
        if (url == null || url.isEmpty() || trustedUrlsCsv == null || trustedUrlsCsv.isEmpty()) {
            return false;
        }
        // parse the exact string the caller will fetch (no trimming here), so the validated value and
        // the fetched value can never differ
        URI target;
        try {
            target = new URI(url);
        } catch (Exception e) {
            return false;
        }
        // require an absolute, hierarchical URL with a host and scheme, and never accept embedded
        // credentials - an "@userinfo" authority is the classic host-confusion vector
        if (!target.isAbsolute() || target.isOpaque() || target.getHost() == null
                || target.getScheme() == null || target.getUserInfo() != null) {
            return false;
        }
        String rawAuthority = target.getRawAuthority();
        if (rawAuthority != null && rawAuthority.indexOf('@') >= 0) {
            return false;
        }
        String targetScheme = target.getScheme().toLowerCase();
        String targetHost = normalizeHost(target.getHost());
        int targetPort = target.getPort();
        // resolve "." and ".." segments before the containment check, so "/apps/../evil" is compared
        // as "/evil"; any ".." that survives (leading, or percent-encoded) is rejected in isPathWithin
        String targetPath = normalizePath(target.normalize().getPath());

        StringTokenizer st = new StringTokenizer(trustedUrlsCsv, ",");
        while (st.hasMoreTokens()) {
            String entry = st.nextToken().trim();
            if (entry.isEmpty()) {
                continue;
            }
            URI base;
            try {
                base = new URI(entry);
            } catch (Exception e) {
                continue;
            }
            if (base.getHost() == null || base.getScheme() == null || base.getUserInfo() != null) {
                continue;
            }
            if (!targetScheme.equals(base.getScheme().toLowerCase())) {
                continue;
            }
            if (!targetHost.equals(normalizeHost(base.getHost()))) {
                continue;
            }
            if (effectivePort(targetScheme, targetPort) != effectivePort(base.getScheme().toLowerCase(), base.getPort())) {
                continue;
            }
            if (isPathWithin(normalizePath(base.getPath()), targetPath)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Lower-cases a host and strips a single trailing dot (the fully-qualified form of a name
     * resolves to the same host), so host comparison in {@link #isTrustedDownloadUrl} is not fooled
     * by case or a trailing dot.
     */
    private static String normalizeHost(String host) {
        if (host == null) {
            return "";
        }
        host = host.toLowerCase();
        if (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        return host;
    }

    /**
     * Normalizes a URI path to a leading-slash form, treating an empty path as "/".
     */
    private static String normalizePath(String path) {
        if (path == null || path.isEmpty()) {
            return "/";
        }
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        return path;
    }

    /**
     * True when {@code target} lies within {@code base} on a path-segment boundary. A base of "/"
     * matches any path on the host; otherwise the target must equal the base or sit below it (i.e.
     * {@code base} or {@code base + "/..."}), so "/apps" does not match "/appsEvil". A target that
     * still contains a ".." segment after normalization (e.g. a leading "/.." or a percent-encoded
     * "%2e%2e" that the server may decode) is never within any base.
     */
    private static boolean isPathWithin(String base, String target) {
        for (String segment : target.split("/")) {
            if ("..".equals(segment)) {
                return false;
            }
        }
        if ("/".equals(base)) {
            return true;
        }
        if (target.equals(base)) {
            return true;
        }
        String prefix = base.endsWith("/") ? base : base + "/";
        return target.startsWith(prefix);
    }

    /**
     * Verify the domain name against a whitelist
     * @param domain
     * @param whitelist
     * @return
     */
    public static boolean isAllowedDomain(String domain, List<String> whitelist) {
        if (whitelist != null && domain != null && domain.contains(", ")) {
            String[] domains = domain.split(", ");
            for (String d : domains) {
                if (whitelist.contains(d)) {
                    return true;
                }
            }
            return false;
        } else {
            return whitelist != null && domain != null && whitelist.contains(domain);
        }
    }

    /**
     * Returns the name of the CRSF token
     * @return
     */
    public static String getCsrfTokenName() {
        CsrfGuard csrfGuard = CsrfGuard.getInstance();
        return csrfGuard.getTokenName();
    }

    /**
     * Returns the value of the CRSF token in the request
     * @param request
     * @return
     */
    public static String getCsrfTokenValue(HttpServletRequest request) {
        CsrfGuard csrfGuard = CsrfGuard.getInstance();
        if (csrfGuard.getLogicalSessionExtractor() != null) {
            LogicalSession logicalSession = csrfGuard.getLogicalSessionExtractor().extractOrCreate(request);
            return csrfGuard.getTokenService().getTokenValue(logicalSession.getKey(), request.getRequestURI());
        }
        return "";
    }

    /**
     * Validates the CSRF token submitted with a request against the token this session is
     * expected to present.
     *
     * Needed because "/web/json/*" is explicitly excluded from CSRFGuard
     * (org.owasp.csrfguard.unprotected.Json in Owasp.CsrfGuard.properties), so a state changing
     * action served from that path gets no token check from the filter and must ask for one
     * itself. Requiring POST is not enough on its own - a cross site HTML form can issue a POST.
     *
     * The token is accepted either as a request parameter or as a request header, both named
     * SecurityUtil#getCsrfTokenName(), which is how the console's own javascript sends it.
     *
     * @param request
     * @return true only when a non empty token was submitted and it matches the expected one
     */
    public static boolean validateCsrfToken(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        try {
            String tokenName = getCsrfTokenName();
            if (tokenName == null || tokenName.isEmpty()) {
                return false;
            }
            String submittedToken = request.getParameter(tokenName);
            if (submittedToken == null || submittedToken.isEmpty()) {
                submittedToken = request.getHeader(tokenName);
            }
            return validateCsrfToken(submittedToken, getCsrfTokenValue(request));
        } catch (Exception e) {
            //CSRFGuard not available/initialised - fail closed rather than let the request through
            LogUtil.debug(SecurityUtil.class.getName(), "Unable to validate the CSRF token: " + e.getMessage());
            return false;
        }
    }

    /**
     * Compares a submitted CSRF token against the expected one. An absent or empty token on
     * either side is always a failure - an empty expected token must never make every request
     * valid.
     * @param submittedToken the token presented by the caller
     * @param expectedToken the token this session is expected to present
     * @return
     */
    public static boolean validateCsrfToken(String submittedToken, String expectedToken) {
        if (submittedToken == null || submittedToken.isEmpty()
                || expectedToken == null || expectedToken.isEmpty()) {
            return false;
        }
        //constant time comparison, so the check does not leak the expected token byte by byte
        return MessageDigest.isEqual(submittedToken.getBytes(StandardCharsets.UTF_8),
                expectedToken.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Validates a boolean String
     * @param input
     * @return
     * @throws IllegalArgumentException if the input is invalid
     */
    public static Boolean validateBooleanInput(Boolean input) throws IllegalArgumentException {
        return input;
    }

    /**
     * Validates an input String
     * @param input
     * @return
     * @throws IllegalArgumentException if the input is invalid
     */
    public static String validateStringInput(String input) throws IllegalArgumentException {
        return validateInput(input, "^[0-9a-zA-Z_\\-\\.\\#\\:]+$");
    }

    /**
     * Validates input
     * @param input
     * @param patternStr
     * @return
     * @throws IllegalArgumentException if the input is invalid
     */
    public static String validateInput(String input, String patternStr) throws IllegalArgumentException {
        Pattern pattern = Pattern.compile(patternStr);
        if (input != null && !input.isEmpty() && !pattern.matcher(input).matches()) {
            throw new IllegalArgumentException("Invalid input: " + input);
        }
        return input;
    }

    /**
     * Normalize a filename to prevent path traversal attacks
     *
     * <p>This method does not strip any slashes from the filename, only parent directory traversals. Any other slashes
     * will have to be manually stripped if required.</p>
     *
     * <p>For example, {@code ../etc/passwd} will be normalized to {@code etc/passwd}.</p>
     *
     * @param filename the filename or path to normalize
     * @return the normalized filename
     * @throws SecurityException if the filename contains path traversal attempts
     */
    public static String normalizedFileName(String filename) {
        try {
            // Decode repeatedly until stable: a single decode leaves a double-encoded traversal
            // (e.g. %252e%252e%252f -> %2e%2e%2f) still encoded, so the ../ check below passes, and a
            // caller that decodes a second time (several import paths do) then re-materialises ../ and
            // escapes the base directory. Looping until no %XX remains closes that, while the
            // match-before-decode guard still avoids turning a filename that only contains '+' into
            // spaces. Bounded to stop pathological input; if it still looks encoded at the cap, reject.
            int guard = 0;
            while (URL_ENCODED_PATTERN.matcher(filename).find()) {
                if (++guard > 10) {
                    throw new SecurityException("Invalid filename (excessive URL-encoding): " + filename);
                }
                filename = URLDecoder.decode(filename, "UTF-8");
            }
        } catch (SecurityException se) {
            throw se;
        } catch (Exception e) {
            // for security reasons, throw exception for caller to handle and prevent proceeding any further
            throw new RuntimeException(e);
        }

        String normalizedFileName = Normalizer.normalize(filename, Normalizer.Form.NFC);
        if (normalizedFileName.contains("../") || normalizedFileName.contains("..\\")) {
            throw new SecurityException("Invalid filename " + normalizedFileName);
        }

        return normalizedFileName;
    }
}
