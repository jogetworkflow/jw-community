package org.joget.commons.util;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.commons.lang.StringEscapeUtils;
import org.apache.commons.validator.routines.EmailValidator;
import org.json.simple.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.safety.Safelist;
import javax.mail.internet.MimeUtility;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;
import org.apache.commons.codec.binary.Base64;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang.StringUtils;
import org.jsoup.nodes.Document.OutputSettings;
import org.apache.http.HttpEntity;
import org.apache.http.HttpResponse;
import org.apache.http.client.CookieStore;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.conn.ssl.NoopHostnameVerifier;
import org.apache.http.conn.ssl.SSLConnectionSocketFactory;
import org.apache.http.conn.ssl.TrustSelfSignedStrategy;
import org.apache.http.impl.client.BasicCookieStore;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.impl.cookie.BasicClientCookie;
import org.apache.http.ssl.SSLContextBuilder;
import org.apache.http.util.EntityUtils;
import org.json.JSONArray;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Entities.EscapeMode;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Utility methods for String processing
 * 
 */
public class StringUtil {

    public static final String TYPE_REGEX = "regex";
    public static final String TYPE_JSON = "json";
    public static final String TYPE_JAVASCIPT = "javascript";
    public static final String TYPE_HTML = "html";
    public static final String TYPE_XML = "xml";
    public static final String TYPE_JAVA = "java";
    public static final String TYPE_SQL = "sql";
    public static final String TYPE_URL = "url";
    public static final String TYPE_NL2BR = "nl2br";
    public static final String TYPE_SEPARATOR = "separator";
    public static final String TYPE_IMG2BASE64 = "img2base64";
    public static final String TYPE_DATA2BASE64 = "data2base64";
    public static final String TYPE_EXP = "expression";
    public static final String TYPE_DECIMAL = "decimal";

    static final Safelist whitelistRelaxed;
    static {
        // configure jsoup whitelist
        whitelistRelaxed = Safelist.relaxed()
                            .addTags("span", "div", "hr")
                            .addAttributes(":all","id","style","class","title","target", "name")
                            .addProtocols("img", "src", "data")
                            .preserveRelativeLinks(true);
    }

    /**
     * Method used to properly encode the parameters in a URL string
     * @param url
     * @return 
     */
    public static String encodeUrlParam(String url) {
        String urlResult = url;
        try {
            String[] urlPart = urlResult.split("\\?");

            urlResult = urlPart[0];

            if (urlPart.length > 1) {
                urlResult += "?" + constructUrlQueryString(getUrlParams(urlPart[1]));
            }
        } catch (Exception e) {
            LogUtil.error(StringUtil.class.getName(), e, "");
        }

        return urlResult;
    }

    /**
     * Method used to merge 2 query string. If same parameter found, the one from 
     * second query string will override the first query string.
     * @param queryString1
     * @param queryString2
     * @return 
     */
    public static String mergeRequestQueryString(String queryString1, String queryString2) {
        if (queryString1 == null || queryString2 == null) {
            return queryString1;
        }

        Map<String, String[]> params = getUrlParams(queryString1);
        params.putAll(getUrlParams(queryString2));

        return constructUrlQueryString(params);
    }
    
    /**
     * Remove parameter from url. 
     * @param url
     * @param paramKey
     * @return 
     */
    public static String removeParamFromUrl(String url, String paramKey) {
        String urlResult = url;
        try {
            String[] urlPart = urlResult.split("\\?");

            urlResult = urlPart[0];
            Map<String, String[]> resultParams = new HashMap<String, String[]>();

            if (urlPart.length > 1) {
                resultParams.putAll(getUrlParams(urlPart[1]));
            }
            
            if (resultParams.containsKey(paramKey)) {
                resultParams.remove(paramKey);
            } else {
                return url;
            }

            if (!resultParams.isEmpty()) {
                urlResult += "?" + constructUrlQueryString(resultParams);
            }
        } catch (Exception e) {
            LogUtil.error(StringUtil.class.getName(), e, "");
        }

        return urlResult;
    }

    /**
     * Add parameter and its value to url. Override the value if the parameter 
     * is exist in the url
     * @param url
     * @param paramKey
     * @param paramValue
     * @return 
     */
    public static String addParamsToUrl(String url, String paramKey, String paramValue) {
        return addParamsToUrl(url, paramKey, new String[]{paramValue});
    }

    /**
     * Add parameter and its values to url. Override the value if the parameter
     * is exist in the url
     * @param url
     * @param paramKey
     * @param paramValues
     * @return 
     */
    public static String addParamsToUrl(String url, String paramKey, String[] paramValues) {
        Map<String, String[]> params = new HashMap<String, String[]>();
        params.put(paramKey, paramValues);
        return addParamsToUrl(url, params);
    }

    /**
     * Add parameters and its values to url. Override the value if the parameter
     * is exist in the url
     * @param url
     * @param params
     * @return 
     */
    public static String addParamsToUrl(String url, Map<String, String[]> params) {
        String urlResult = url;
        try {
            String[] urlPart = urlResult.split("\\?");

            urlResult = urlPart[0];
            Map<String, String[]> resultParams = new HashMap<String, String[]>();

            if (urlPart.length > 1) {
                resultParams.putAll(getUrlParams(urlPart[1]));
            }
            resultParams.putAll(params);

            if (!resultParams.isEmpty()) {
                urlResult += "?" + constructUrlQueryString(resultParams);
            }
        } catch (Exception e) {
            LogUtil.error(StringUtil.class.getName(), e, "");
        }

        return urlResult;
    }

    /**
     * Converts all request parameters in url to a map
     * @param url
     * @return
     */
    public static Map<String, String[]> getUrlParams(String url) {
        Map<String, String[]> result = new HashMap<String, String[]>();
        try {
            String queryString = url;
            if (url.contains("?")) {
                queryString = url.substring(url.indexOf("?") + 1);
            }
            if (queryString.length() > 1) {
                String[] params = queryString.split("&");

                for (String a : params) {
                    if (!a.isEmpty()) {
                        String[] param = a.split("=");
                        String key = URLDecoder.decode(param[0], "UTF-8");
                        String value = "";
                        if (param.length > 1 && !param[1].isEmpty()) {
                            value = URLDecoder.decode(param[1], "UTF-8");
                        }
                        
                        String[] values = (String[]) result.get(key);
                        if (values != null) {
                            List<String> temp = new ArrayList<String>(Arrays.asList(values));
                            temp.add(value);
                            values = (String[]) temp.toArray(new String[0]);
                        } else {
                            values = new String[]{value};
                        }
                        
                        result.put(key, values);
                    }
                }
            }
        } catch (Exception e) {
        }
        return result;
    }

    /**
     * Builds a query string based on parameters and its values
     * @param params
     * @return 
     */
    public static String constructUrlQueryString(Map<String, String[]> params) {
        String queryString = "";
        try {
            for (String key : params.keySet()) {
                String[] values = params.get(key);
                for (String value : values) {
                    queryString += URLEncoder.encode(key, "UTF-8") + "=" + URLEncoder.encode(value, "UTF-8") + "&";
                }
            }
            if (queryString.endsWith("&")) {
                queryString = queryString.substring(0, queryString.length()-1);
            }
        } catch (Exception e) {
        }
        return queryString;
    }
    
    /**
     * Decodes provided url
     * @param url
     * @return 
     */
    public static String decodeURL(String url) {
        try {
            url = URLDecoder.decode(url, "UTF-8");
        } catch (Exception e) {
        }
        return url;
    }

    /**
     * Escape regex syntax in a string
     * @param inStr
     * @return 
     */
    public static String escapeRegex(String inStr) {
        return (inStr != null) ?  inStr.replaceAll("([\\\\*+\\[\\](){}\\$.?\\^|])", "\\\\$1") : null;
    }
    
    /**
     * Unescape a string based on format
     * @param inStr input String
     * @param format TYPE_HTML, TYPE_JAVA, TYPE_JAVASCIPT, TYPE_JSON, TYPE_SQL, TYPE_XML, TYPE_URL or TYPE_REGEX. Support chain escaping by separate the format in semicolon (;)
     * @return 
     */
    public static String unescapeString(String inStr, String format) {
        return unescapeString(inStr, format, null);
    }
    
    /**
     * Unescape a string based on format and replaced string based on the replace keyword map
     * @param inStr input String
     * @param format TYPE_HTML, TYPE_JAVA, TYPE_JAVASCIPT, TYPE_JSON, TYPE_SQL, TYPE_XML, TYPE_URL or TYPE_REGEX. Support chain escaping by separate the format in semicolon (;)
     * @param replaceMap A map of keyword and new keyword pair to be replaced before escaping
     * @return 
     */
    public static String unescapeString(String inStr, String format, Map<String, String> replaceMap) {
        if (inStr != null && replaceMap != null) {
            Iterator it = replaceMap.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, String> pairs = (Map.Entry<String, String>) it.next();
                inStr = inStr.replaceAll(escapeRegex(pairs.getKey()), escapeRegex(pairs.getValue()));
            }
        }
        
        if (format == null || inStr == null) {
            return inStr;
        }
        
        String[] formats = format.split(";");
        for (String f : formats) {
            if (TYPE_REGEX.equals(f)) {
                inStr = inStr.replaceAll("\\\\([\\\\*+\\[\\](){}\\$.?\\^|])", "$1");
            } else if (TYPE_JSON.equals(f)) {
                inStr = unescapeJSON(inStr);
            } else if (TYPE_JAVASCIPT.equals(f)) {
                inStr = StringEscapeUtils.unescapeJavaScript(inStr);
            } else if (TYPE_HTML.equals(f)) {
                inStr = StringEscapeUtils.unescapeHtml(inStr);
            } else if (TYPE_XML.equals(f)) {
                inStr = StringEscapeUtils.unescapeXml(inStr);
            } else if (TYPE_JAVA.equals(f)) {
                inStr = StringEscapeUtils.unescapeJava(inStr);
            } else if (TYPE_SQL.equals(f)) {
                inStr = inStr.replaceAll("''", "'");
                if (backslashIsSqlEscapeChar()) { //mirror escapeString()'s TYPE_SQL branch
                    inStr = inStr.replace("\\\\", "\\");
                }
            } else if (TYPE_EXP.equals(f)) {
                inStr = StringEscapeUtils.escapeHtml(inStr.replaceAll("''", "'"));
            } else if (TYPE_URL.equals(f)) {
                try {
                    inStr = URLDecoder.decode(inStr, "UTF-8");
                } catch (Exception e) {/* ignored */}
            } else if (TYPE_NL2BR.equals(f)) {
                inStr = inStr.replaceAll("<br class=\"nl2br\" />", "\r\n");
            } else if (f != null && f.startsWith(TYPE_SEPARATOR)) {
                String newSeparator = f.substring(TYPE_SEPARATOR.length() + 1, f.length() -1);
                String [] temps = inStr.split(newSeparator);
                inStr = StringUtils.join(temps, ";");
            } else if (f != null && f.startsWith(TYPE_DECIMAL)) {
                // TODO: Implement logic for TYPE_DECIMAL if required
            } 
        }
        
        return inStr;
    }
    
    public static String unescapeJSON(String input) {
        StringBuilder builder = new StringBuilder();

        int i = 0;
        while (i < input.length()) {
            char delimiter = input.charAt(i);
            i++; // consume letter or backslash

            if (delimiter == '\\' && i < input.length()) {

                // consume first after backslash
                char ch = input.charAt(i);
                i++;

                if (ch == '\\' || ch == '/' || ch == '"' || ch == '\'') {
                    builder.append(ch);
                } else if (ch == 'n') {
                    builder.append('\n');
                } else if (ch == 'r') {
                    builder.append('\r');
                } else if (ch == 't') {
                    builder.append('\t');
                } else if (ch == 'b') {
                    builder.append('\b');
                } else if (ch == 'f') {
                    builder.append('\f');
                } else if (ch == 'u') {

                    StringBuilder hex = new StringBuilder();

                    // expect 4 digits
                    if (i + 4 > input.length()) {
                        throw new RuntimeException("Not enough unicode digits! ");
                    }
                    for (char x : input.substring(i, i + 4).toCharArray()) {
                        if (!Character.isLetterOrDigit(x)) {
                            throw new RuntimeException("Bad character in unicode escape.");
                        }
                        hex.append(Character.toLowerCase(x));
                    }
                    i += 4; // consume those four digits.

                    int code = Integer.parseInt(hex.toString(), 16);
                    builder.append((char) code);
                } else {
                    throw new RuntimeException("Illegal escape sequence: \\" + ch);
                }
            } else { // it's not a backslash, or it's the last character.
                builder.append(delimiter);
            }
        }

        return builder.toString();
    }
    
    /**
     * Escape a string based on format
     * @param inStr input String
     * @param format TYPE_HTML, TYPE_JAVA, TYPE_JAVASCIPT, TYPE_JSON, TYPE_DECIMAL, TYPE_SQL, TYPE_XML, TYPE_URL or TYPE_REGEX. Support chain escaping by separate the format in semicolon (;)
     * @return 
     */
    public static String escapeString(String inStr, String format) {
        return escapeString(inStr, format, null);
    }

    /**
     * Escape a string based on format and replaced string based on the replace keyword map
     * @param inStr input String
     * @param format TYPE_HTML, TYPE_JAVA, TYPE_JAVASCIPT, TYPE_JSON, TYPE_DECIMAL, TYPE_SQL, TYPE_XML, TYPE_URL or TYPE_REGEX. Support chain escaping by separate the format in semicolon (;)
     * @param replaceMap A map of keyword and new keyword pair to be replaced before escaping
     * @return 
     */
    public static String escapeString(String inStr, String format, Map<String, String> replaceMap) {
        if (inStr != null && replaceMap != null) {
            Iterator it = replaceMap.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, String> pairs = (Map.Entry<String, String>) it.next();
                inStr = inStr.replaceAll(escapeRegex(pairs.getKey()), escapeRegex(pairs.getValue()));
            }
        }
        
        if (format == null || inStr == null) {
            return inStr;
        }
        
        String[] formats = format.split(";");
        for (String f : formats) {
            if (TYPE_REGEX.equals(f)) {
                inStr = escapeRegex(inStr);
            } else if (TYPE_JSON.equals(f)) {
                inStr = JSONObject.escape(inStr);
            } else if (TYPE_JAVASCIPT.equals(f)) {
                inStr = StringEscapeUtils.escapeJavaScript(inStr);
            } else if (TYPE_HTML.equals(f)) {
                inStr = StringEscapeUtils.escapeHtml(inStr);
            } else if (TYPE_XML.equals(f)) {
                inStr = StringEscapeUtils.escapeXml(inStr);
            } else if (TYPE_JAVA.equals(f)) {
                inStr = StringEscapeUtils.escapeJava(inStr);
            } else if (TYPE_SQL.equals(f)) {
                // escapeSql() only doubles single quotes. On MySQL/MariaDB a backslash is itself an
                // escape character inside a string literal unless NO_BACKSLASH_ESCAPES is set, so a
                // payload containing "\'" can consume the doubled quote and break out of the literal.
                // Escape the backslash first, then let escapeSql() double the quotes. On PostgreSQL
                // (standard_conforming_strings=on, the default), SQL Server and Oracle a backslash
                // is ordinary data, so doubling it there would corrupt the value instead - gate on
                // the current tenant's engine.
                inStr = backslashIsSqlEscapeChar()
                        ? StringEscapeUtils.escapeSql(inStr.replace("\\", "\\\\"))
                        : StringEscapeUtils.escapeSql(inStr);
            } else if (TYPE_EXP.equals(f)) {
                inStr = StringEscapeUtils.unescapeHtml(inStr).replaceAll("'", "''");
            } else if (TYPE_URL.equals(f)) {
                try {
                    inStr = URLEncoder.encode(inStr, "UTF-8");
                    inStr = inStr.replaceAll(StringUtil.escapeRegex("+"), StringUtil.escapeRegex("%20"));
                } catch (Exception e) {/* ignored */}
            } else if (TYPE_NL2BR.equals(f)) {
                inStr = inStr.replaceAll("(\r\n|\n)", "<br class=\"nl2br\" />");
            } else if (TYPE_IMG2BASE64.equals(f)) {
                inStr = imageToBase64(inStr);
            } else if (f != null && f.startsWith(TYPE_DATA2BASE64)) {
                String size = "";
                if (f.length() > TYPE_DATA2BASE64.length()) {
                    size = f.substring(TYPE_DATA2BASE64.length() + 1, f.length() -1).trim();
                }
                inStr = dataToBase64(inStr, size);
            } else if (f != null && f.startsWith(TYPE_SEPARATOR) && inStr.contains(";")) {
                String newSeparator = f.substring(TYPE_SEPARATOR.length() + 1, f.length() -1);
                String [] temps = inStr.split(";");
                inStr = StringUtils.join(temps, newSeparator);
            } else if (f != null && f.startsWith(TYPE_DECIMAL) ) {
                String newDecimal = f.substring(TYPE_DECIMAL.length() + 1, f.length() -1);
                inStr = StringUtil.numberFormat(inStr, "", "", "", false, newDecimal);
            }           
        }
        
        return inStr;
    }

    /**
     * Whether the current tenant's datasource treats "\" as an escape character inside a
     * single-quoted SQL string literal - true for MySQL/MariaDB without NO_BACKSLASH_ESCAPES,
     * false for PostgreSQL (standard_conforming_strings=on, the default), SQL Server and Oracle,
     * where a backslash is ordinary data and doubling it would corrupt the value.
     *
     * Fails safe as MySQL/MariaDB (true) when the engine can't be determined, since that direction
     * risks a corrupted value rather than a reopened SQL injection.
     */
    protected static boolean backslashIsSqlEscapeChar() {
        String workflowUrl = null;
        try {
            workflowUrl = DynamicDataSourceManager.getProperty("workflowUrl");
        } catch (Throwable t) {
            // Datasource layer not initialised yet (early boot, no tenant context, or a unit test):
            // fall through to the documented fail-safe below, which treats an undeterminable engine
            // as MySQL/MariaDB (true) rather than propagating the lookup failure to the caller.
        }
        return backslashIsSqlEscapeChar(workflowUrl);
    }

    /**
     * Pure form of {@link #backslashIsSqlEscapeChar()}, taking the JDBC URL directly so the
     * per-engine logic can be unit tested without a live datasource configuration.
     */
    protected static boolean backslashIsSqlEscapeChar(String workflowUrl) {
        if (workflowUrl == null) {
            return true;
        }
        String u = workflowUrl.toLowerCase();
        if (!(u.startsWith("jdbc:mysql") || u.startsWith("jdbc:mariadb"))) {
            return false;
        }
        return !u.contains("no_backslash_escapes");
    }

    /** Loopback host used as the fixed, non-client-controlled authority for img2base64 fetches. */
    protected static final String LOCALHOST_LOOPBACK = "127.0.0.1";

    /**
     * Optional system property naming the base URL ("scheme://host:port") img2base64 uses to reach
     * this server, for deployments where the request's local port is not a plain HTTP or HTTPS
     * connector (eg. an AJP connector behind Apache httpd). When unset, the image is fetched from
     * 127.0.0.1 on the request's local port, first over http and then over https. When neither
     * works (eg. AJP) the image is left as a URL.
     */
    public static final String IMG2BASE64_LOCAL_URL_PROPERTY = "wflow.img2base64.localUrl";

    /** Largest local image (bytes) img2base64 inlines; larger responses are left as a URL. */
    protected static final int IMG2BASE64_MAX_BYTES = 5 * 1024 * 1024;

    private static final Pattern IMG2BASE64_CONTENT_TYPE = Pattern.compile("^image/[A-Za-z0-9.+-]+$");
    private static final Pattern IMG2BASE64_HOST_HEADER = Pattern.compile("^[A-Za-z0-9._\\-]+(:[0-9]{1,5})?$|^\\[[0-9A-Fa-f:.]+\\](:[0-9]{1,5})?$");

    /**
     * Build the URL that {@link #imageToBase64(String)} fetches for an {@code <img>} src, pinned to
     * the loopback interface and the connector's own local port so the client-controlled Host
     * header can never steer the fetch off-origin.
     *
     * The src is eligible only when it is a clean, path-absolute path inside this webapp: it must
     * equal the context path or start with the context path followed by "/" (for the ROOT context,
     * any path starting with "/"), and must not contain "..", a backslash, ";" (path parameters),
     * an encoded dot/slash/backslash/semicolon/percent, "//" or a scheme. Returns {@code null} for
     * any ineligible src, in which case no request is made and the image is left untouched.
     *
     * @param scheme      http or https, used only to reach the local connector
     * @param localPort   the connector's local port (request.getLocalPort()), never the Host port
     * @param contextPath the webapp context path (empty for a ROOT deployment)
     * @param src         the raw {@code src} attribute value from the content
     */
    protected static String buildLocalImageFetchUrl(String scheme, int localPort, String contextPath, String src) {
        return buildLocalImageFetchUrl(scheme, LOCALHOST_LOOPBACK, localPort, contextPath, src);
    }

    /**
     * As {@link #buildLocalImageFetchUrl(String, int, String, String)}, with an explicit host for
     * the configured local base URL. The host is never taken from the request.
     */
    protected static String buildLocalImageFetchUrl(String scheme, String host, int port, String contextPath, String src) {
        if (!isEligibleLocalImagePath(contextPath, src) || scheme == null || host == null) {
            return null;
        }
        try {
            // src becomes the path component, so any ":" inside it is encoded and cannot introduce
            // an authority.
            URI srcUri = new URI(scheme, null, host, port, src, null, null);
            return srcUri.toASCIIString();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * True when src is a clean path inside the webapp at contextPath. See
     * {@link #buildLocalImageFetchUrl(String, int, String, String)}.
     */
    protected static boolean isEligibleLocalImagePath(String contextPath, String src) {
        if (src == null || src.isEmpty() || contextPath == null) {
            return false;
        }
        if (!src.startsWith("/") || src.contains("://")) {
            return false;
        }
        // Context-path boundary: "/jwevil/x" or "/jw-other/x" must not match context "/jw".
        if (!contextPath.isEmpty() && !src.equals(contextPath) && !src.startsWith(contextPath + "/")) {
            return false;
        }
        String rest = src.substring(contextPath.length());
        // "//" anywhere after the context (including a protocol-relative "//host" for the ROOT
        // context), dot segments, backslashes and path parameters could all be normalised by the
        // server into a different webapp or resource than the prefix check above admitted.
        if (rest.contains("//") || src.contains("\\") || src.contains(";")) {
            return false;
        }
        // only a whole "." or ".." segment is a dot segment; a file name such as "scan..v2.png" is
        // not. The whole src is checked: the fetch sends all of it, including any "?" or "#", as
        // the path. A segment is also cut at "?" or "#", so "..?x" is refused too.
        for (String segment : src.split("/", -1)) {
            for (int i = 0; i < segment.length(); i++) {
                char c = segment.charAt(i);
                if (c == '?' || c == '#') {
                    segment = segment.substring(0, i);
                    break;
                }
            }
            if (".".equals(segment) || "..".equals(segment)) {
                return false;
            }
        }
        String lower = src.toLowerCase();
        if (lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c") || lower.contains("%3b") || lower.contains("%25")) {
            return false;
        }
        for (int i = 0; i < src.length(); i++) {
            if (Character.isISOControl(src.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * The base URLs ("scheme://host:port") to try, in order, for the local fetch. A configured
     * {@link #IMG2BASE64_LOCAL_URL_PROPERTY} is used on its own; otherwise loopback on the local
     * port over http, then https (a TLS-terminating proxy can make the request scheme https while
     * the connector is http, and vice versa).
     */
    protected static List<String[]> getLocalImageFetchTargets(String configuredLocalUrl, int localPort) {
        List<String[]> targets = new ArrayList<String[]>();
        if (configuredLocalUrl != null && !configuredLocalUrl.trim().isEmpty()) {
            try {
                URI u = new URI(configuredLocalUrl.trim());
                String scheme = u.getScheme() != null ? u.getScheme().toLowerCase() : null;
                if (("http".equals(scheme) || "https".equals(scheme)) && u.getHost() != null) {
                    int port = u.getPort() > 0 ? u.getPort() : ("https".equals(scheme) ? 443 : 80);
                    targets.add(new String[]{scheme, u.getHost(), Integer.toString(port)});
                    return targets;
                }
            } catch (Exception e) {
                // fall through to the loopback defaults
            }
            LogUtil.warn(StringUtil.class.getName(), "Ignoring invalid " + IMG2BASE64_LOCAL_URL_PROPERTY + ": " + configuredLocalUrl);
        }
        if (localPort > 0) {
            targets.add(new String[]{"http", LOCALHOST_LOOPBACK, Integer.toString(localPort)});
            targets.add(new String[]{"https", LOCALHOST_LOOPBACK, Integer.toString(localPort)});
        }
        return targets;
    }

    /**
     * The Host header to send with the local fetch: the original request's server name (and port
     * when not the scheme default), so Host-based tenant/profile resolution resolves the same tenant
     * as the original request. Returns null when the value is not a plain host[:port], in which case
     * the client's default (the loopback target) is used.
     */
    protected static String buildLocalImageHostHeader(String serverName, int serverPort, String scheme) {
        if (serverName == null || serverName.isEmpty()) {
            return null;
        }
        String host = serverName;
        if (host.indexOf(':') >= 0 && !host.startsWith("[")) {
            host = "[" + host + "]";
        }
        boolean defaultPort = serverPort <= 0
                || ("http".equalsIgnoreCase(scheme) && serverPort == 80)
                || ("https".equalsIgnoreCase(scheme) && serverPort == 443);
        if (!defaultPort) {
            host += ":" + serverPort;
        }
        return IMG2BASE64_HOST_HEADER.matcher(host).matches() ? host : null;
    }

    /**
     * Convert a local response into a data URI, or return null to leave the image as a URL. Only an
     * HTTP 200 response with an image/* content type and a body of at most maxBytes is inlined, so
     * a non-image resource reachable with the caller's session (eg. a JSON API or an admin page)
     * is never copied into the rendered content.
     */
    protected static String toInlineImageDataUri(int statusCode, String contentType, long contentLength, InputStream body, int maxBytes) throws java.io.IOException {
        if (statusCode != 200 || contentType == null || body == null) {
            return null;
        }
        String mime = contentType;
        int semi = mime.indexOf(';');
        if (semi >= 0) {
            mime = mime.substring(0, semi);
        }
        mime = mime.trim().toLowerCase();
        if (!IMG2BASE64_CONTENT_TYPE.matcher(mime).matches()) {
            return null;
        }
        if (contentLength > maxBytes) {
            return null;
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        int n;
        while ((n = body.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                return null;
            }
            bos.write(buf, 0, n);
        }
        return "data:" + mime + ";base64," + Base64.encodeBase64String(bos.toByteArray());
    }

    /**
     * Fetch one local image and return it as a data URI, or null to leave it as a URL. Tries each
     * target in turn; a target that fails with an I/O error or answers 400 (eg. plain http sent to
     * a TLS connector) moves on to the next one. Any other response is final.
     */
    protected static String fetchLocalImageAsDataUri(List<String[]> targets, String contextPath, String src, String hostHeader, String jsessionId) {
        if (hostHeader == null) {
            // without the viewer's host the loopback request would resolve the default profile/tenant
            // (and carry the viewer's session cookie there), so leave the image as a URL
            return null;
        }
        for (String[] target : targets) {
            String fetchUrl = buildLocalImageFetchUrl(target[0], target[1], Integer.parseInt(target[2]), contextPath, src);
            if (fetchUrl == null) {
                return null;
            }
            CloseableHttpClient httpClient = null;
            try {
                HttpClientBuilder httpClientBuilder = HttpClients.custom();
                // Do not follow redirects: the image is expected to be served directly by this
                // server. Following redirects would let a redirecting local resource bounce the
                // fetch (and the forwarded cookie) to another host.
                httpClientBuilder.disableRedirectHandling();
                httpClientBuilder.setDefaultRequestConfig(RequestConfig.custom()
                        .setRedirectsEnabled(false)
                        .setConnectTimeout(5000)
                        .setConnectionRequestTimeout(5000)
                        .setSocketTimeout(30000)
                        .build());

                // Forward the caller's session so images that need authentication (eg. form file
                // downloads) still resolve. The target is never derived from the request.
                if (jsessionId != null) {
                    CookieStore cookieStore = new BasicCookieStore();
                    BasicClientCookie cookie = new BasicClientCookie("JSESSIONID", jsessionId);
                    cookie.setPath(contextPath.isEmpty() ? "/" : contextPath);
                    cookie.setDomain(target[1]);
                    cookieStore.addCookie(cookie);
                    httpClientBuilder.setDefaultCookieStore(cookieStore);
                }

                if ("https".equals(target[0]) && isLoopbackHost(target[1])) {
                    // Loopback only: the certificate will not match 127.0.0.1, so hostname
                    // verification is relaxed. This must never apply to a non-loopback target.
                    SSLContextBuilder builder = new SSLContextBuilder();
                    builder.loadTrustMaterial(null, new TrustSelfSignedStrategy());
                    httpClientBuilder.setSSLSocketFactory(new SSLConnectionSocketFactory(builder.build(), NoopHostnameVerifier.INSTANCE));
                }

                httpClient = httpClientBuilder.build();
                HttpGet get = new HttpGet(fetchUrl);
                // The TCP connection stays on the target above; the Host header only tells this
                // server which virtual host / tenant the original request was for.
                if (hostHeader != null) {
                    get.setHeader("Host", hostHeader);
                }

                HttpResponse response = httpClient.execute(get);
                int status = response.getStatusLine().getStatusCode();
                HttpEntity entity = response.getEntity();
                if (status == 400) {
                    EntityUtils.consumeQuietly(entity);
                    continue;
                }
                if (entity == null) {
                    return null;
                }
                InputStream is = entity.getContent();
                try {
                    String contentType = entity.getContentType() != null ? entity.getContentType().getValue() : null;
                    return toInlineImageDataUri(status, contentType, entity.getContentLength(), is, IMG2BASE64_MAX_BYTES);
                } finally {
                    try {
                        is.close();
                    } catch (Exception ex) {
                        // ignore
                    }
                }
            } catch (java.net.ConnectException e) {
                // nothing is listening on this port; another scheme on the same port will not help
                LogUtil.debug(StringUtil.class.getName(), "img2base64: unable to connect to " + fetchUrl + ": " + e.getMessage());
                return null;
            } catch (Exception e) {
                LogUtil.debug(StringUtil.class.getName(), "img2base64: unable to fetch " + fetchUrl + ": " + e.getMessage());
            } finally {
                try {
                    if (httpClient != null) {
                        httpClient.close();
                    }
                } catch (Exception ex) {
                    LogUtil.error(StringUtil.class.getName(), ex, "");
                }
            }
        }
        return null;
    }

    private static boolean isLoopbackHost(String host) {
        return LOCALHOST_LOOPBACK.equals(host) || "localhost".equalsIgnoreCase(host) || "[::1]".equals(host) || "::1".equals(host);
    }

    public static String imageToBase64(String content) {
        if (content == null || !content.contains("<img")) {
            return content;
        }
        try {
            HttpServletRequest request = null;
            try {
                request = ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
            } catch (Exception e) {
                // no current request
            }
            if (request == null) {
                return content;
            }

            // Read everything needed from the request up front, inside this try, so a recycled or
            // unusable request leaves the content untouched instead of breaking rendering.
            String contextPath = request.getContextPath();
            int localPort = request.getLocalPort();
            String hostHeader = buildLocalImageHostHeader(request.getServerName(), request.getServerPort(), request.getScheme());
            String jsessionId = null;
            Cookie[] cookies = request.getCookies();
            if (cookies != null) {
                for (Cookie c : cookies) {
                    if (c != null && "JSESSIONID".equalsIgnoreCase(c.getName())) {
                        jsessionId = c.getValue();
                        break;
                    }
                }
            }
            if (contextPath == null) {
                return content;
            }
            List<String[]> targets = getLocalImageFetchTargets(System.getProperty(IMG2BASE64_LOCAL_URL_PROPERTY), localPort);
            if (targets.isEmpty()) {
                return content;
            }

            //find all image src
            Set<String> urls = new HashSet<String>();
            Pattern pattern = Pattern.compile("<img[^>]*>");
            Matcher matcher = pattern.matcher(content);
            while (matcher.find()) {
                String imgString = matcher.group(0);
                Pattern patternSrc = Pattern.compile("src=\"([^\\\"]*)\"");
                Matcher matcherSrc = patternSrc.matcher(imgString);
                if (matcherSrc.find()) {
                    urls.add(matcherSrc.group(1));
                }
            }

            //convert each eligible image src to base64. The fetch always goes to this server
            //(loopback on the connector's own local port, or the configured local URL) - never to
            //request.getServerName()/getServerPort(), which come from the client-controlled Host
            //header - and only an image response is inlined.
            for (String orgSrc : urls) {
                if (!isEligibleLocalImagePath(contextPath, orgSrc)) {
                    continue;
                }
                String imageStr = fetchLocalImageAsDataUri(targets, contextPath, orgSrc, hostHeader, jsessionId);
                if (imageStr != null) {
                    content = content.replaceAll(StringUtil.escapeRegex(orgSrc), StringUtil.escapeRegex(imageStr));
                }
            }
        } catch (Exception e) {
            LogUtil.error(StringUtil.class.getName(), e, "");
        }

        return content;
    }
    
    public static String dataToBase64(String content, String size) {
        if (content != null && !content.isEmpty()) {
            //if the data is appended with base64 data, extract it
            if (content.contains("||data:image/")) {
                content = content.substring(content.indexOf("||data:image/") + 2);
            } else if (content.startsWith("<svg")) { //convert svg image
                String base64 = Base64.encodeBase64String(content.getBytes(StandardCharsets.UTF_8));
                content = "data:image/svg+xml;base64," + base64;
            } else if (content.startsWith("[") 
                    && content.endsWith("]") 
                    && content.contains("lx")) { //convert json graphics data
                
                int width = 200;
                int height = 80;
                
                if (size != null && !size.isEmpty()) {
                    String widthStr = size;
                    String heightStr = size;
                    if (size.contains(",")) {
                        String[] temp = size.split(",");
                        widthStr = temp[0].trim();
                        heightStr = temp[1].trim();
                    }
                    
                    try {
                        width = Integer.parseInt(widthStr);
                    } catch(Exception e) {}
                    
                    try {
                        height = Integer.parseInt(heightStr);
                    } catch(Exception e) {}
                }
                
                try {
                    String jsonstr = URLDecoder.decode(content, "UTF-8");
                    JSONArray jarr = new JSONArray(jsonstr);
                    BufferedImage offscreenImage = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                    Graphics2D g2 = offscreenImage.createGraphics();
                    g2.setColor(Color.white);
                    g2.fillRect(0,0,width,height);
                    g2.setPaint(Color.black);
                    g2.setStroke(new BasicStroke(2));
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    for (int i = 0; i < jarr.length(); i++) {
                        org.json.JSONObject jobj = jarr.getJSONObject(i);
                        g2.drawLine(jobj.getInt("lx"), jobj.getInt("ly"), jobj.getInt("mx"), jobj.getInt("my"));
                    }

                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    ImageIO.setUseCache(false);
                    ImageIO.write( offscreenImage, "png", baos );
                    baos.flush();
                    byte[] imageInByte = baos.toByteArray();
                    baos.close();   
                    String base64bytes = Base64.encodeBase64String(imageInByte);
                    content = "data:image/png;base64," + base64bytes;

                } catch (Exception e) { }
            }
        }
        
        return content;
    }

    /**
     * A comparator to compare string value with letter case ignored
     */
    public class IgnoreCaseComparator implements Comparator<String> {

        /**
         * Compare 2 strings with letter case ignored
         * @param strA
         * @param strB
         * @return 
         */
        public int compare(String strA, String strB) {
            return strA.compareToIgnoreCase(strB);
        }
    }

    /**
     * Encrypt the content with MD5
     * @param content
     * @return 
     */
    public static String md5(String content) {
        try {
            MessageDigest m = MessageDigest.getInstance("MD5");
            byte[] data = content.getBytes();
            m.update(data, 0, data.length);
            BigInteger i = new BigInteger(1, m.digest());
            return String.format("%1$032X", i);
        } catch (Exception ex) {
            LogUtil.error(StringUtil.class.getName(), ex, "");
        }
        return "";
    }

    /**
     * Encrypt the content with MD5 base16
     * @param content
     * @return 
     */
    public static String md5Base16(String content) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] bytes = md.digest(content.getBytes());
            StringBuffer sb = new StringBuffer();
            for (int i = 0; i < bytes.length; i++) {
                byte b = bytes[i];
                String hex = Integer.toHexString((int) 0x00FF & b);
                if (hex.length() == 1) {
                    sb.append("0");
                }
                sb.append(hex);
            }
            return sb.toString();
        } catch (Exception e) {
            LogUtil.error(StringUtil.class.getName(), e, "");
            return null;
        }
    }
    
    /**
     * Encrypt the UTF-8 content with MD5 base16
     * @param content
     * @return 
     */
    public static String md5Base16Utf8(String content) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] bytes = md.digest(content.getBytes("UTF-8"));
            StringBuffer sb = new StringBuffer();
            for (int i = 0; i < bytes.length; i++) {
                byte b = bytes[i];
                String hex = Integer.toHexString((int) 0x00FF & b);
                if (hex.length() == 1) {
                    sb.append("0");
                }
                sb.append(hex);
            }
            return sb.toString();
        } catch (Exception e) {
            LogUtil.error(StringUtil.class.getName(), e, "");
            return null;
        }
    }

    /**
     * Computes the SHA-256 hex digest of the UTF-8 bytes of the content. Used to
     * reduce a large payload (e.g. binder JSON) to a fixed-length, collision-resistant
     * token when it only needs to be bound/compared rather than recovered.
     * @param content
     * @return the lowercase hex digest, or null on error / null input
     */
    public static String sha256Base16Utf8(String content) {
        if (content == null) {
            return null;
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(content.getBytes("UTF-8"));
            StringBuffer sb = new StringBuffer();
            for (int i = 0; i < bytes.length; i++) {
                byte b = bytes[i];
                String hex = Integer.toHexString((int) 0x00FF & b);
                if (hex.length() == 1) {
                    sb.append("0");
                }
                sb.append(hex);
            }
            return sb.toString();
        } catch (Exception e) {
            LogUtil.error(StringUtil.class.getName(), e, "");
            return null;
        }
    }

    /**
     * Remove all HTML tags from the content
     * @param content
     * @return
     */
    public static String stripAllHtmlTag(String content) {
        return stripAllHtmlTag(content, true);
    }
    
    /**
     * Remove all HTML tags from the content
     * @param content
     * @param prettyPrint
     * @return 
     */
    public static String stripAllHtmlTag(String content, boolean prettyPrint) {
        if (content != null && !content.isEmpty()) {
            if (prettyPrint) {
                content = Jsoup.clean(content, "", Safelist.none(), new OutputSettings().escapeMode(EscapeMode.xhtml));
            } else {
                content = Jsoup.clean(content, "", Safelist.none(), new OutputSettings().prettyPrint(false).escapeMode(EscapeMode.xhtml));
            }
        }
        return content;
    }

    /**
     * Checks that a value does not contain HTML after decoding HTML entities once.
     *
     * @param value the value to check
     * @return true when the value contains no HTML
     */
    public static boolean isValidInput(String value) {
        if (value == null || value.isEmpty()) {
            return true;
        }

        String decoded = unescapeString(value.trim(), TYPE_HTML, null);
        return Jsoup.isValid(decoded, Safelist.none());
    }
    
    /**
     * Removed all HTML tags not in the allowed map from the content
     * @param content
     * @param allowedTag
     * @return 
     */
    public static String stripHtmlTag(String content, String[] allowedTag) {
        if (content != null && !content.isEmpty()) {
            Safelist whitelist = Safelist.none()
                                    .addAttributes(":all","style","class","title","id","target")
                                    .preserveRelativeLinks(true);
            for (String tag : allowedTag) {
                whitelist.addTags(tag);
                
                if ("a".equalsIgnoreCase(tag)) {
                    whitelist.addAttributes("a", "href");
                    whitelist.addProtocols("a", "href", "http", "https", "mailto");
                } else if ("img".equalsIgnoreCase(tag)) {
                    whitelist.addAttributes("img", "src");
                    whitelist.addProtocols("img", "src", "http", "https");
                }
            }
            content = Jsoup.clean(content, "http://base.uri" , whitelist);  //put dummy base to allow releative path
        }
        return content;
    }
    
    /**
     * Remove script and unknown tag from the content
     * @param content
     * @return 
     */
    public static String stripHtmlRelaxed(String content) {
        if (content != null && content.indexOf("<") >= 0) {
            content = Jsoup.clean(content, "http://base.uri", whitelistRelaxed, new OutputSettings().syntax(OutputSettings.Syntax.xml));  //put dummy base to allow releative path
        }
        return content;
    }
    
    /**
     * Encrypt all keywords in the content which wrapped in SecurityUtil.ENVELOPE
     * with SecurityUtil.encrypt method
     * @param content
     * @return 
     */
    public static String encryptContent(String content) {
        //parse content
        if (content != null && content.contains(SecurityUtil.ENVELOPE)) {
            Pattern pattern = Pattern.compile(SecurityUtil.ENVELOPE + "((?!" + SecurityUtil.ENVELOPE + ").)*" + SecurityUtil.ENVELOPE);
            Matcher matcher = pattern.matcher(content);
            Set<String> sList = new HashSet<String>();
            while (matcher.find()) {
                sList.add(matcher.group(0));
            }

            try {
                if (!sList.isEmpty()) {
                    for (String s : sList) {
                        String tempS = s.replaceAll(SecurityUtil.ENVELOPE, "");
                        tempS = SecurityUtil.encrypt(tempS);

                        content = content.replaceAll(escapeRegex(s), escapeRegex(tempS));
                    }
                }
            } catch (Exception ex) {
                LogUtil.error(StringUtil.class.getName(), ex, "");
            }
        }

        return content;
    }

    /**
     * Decrypt all keywords in the content which wrapped in SecurityUtil.ENVELOPE
     * with SecurityUtil.decrypt method
     * @param content
     * @return 
     */
    public static String decryptContent(String content) {
        return decryptAndEscapeContent(content, null);
    }
    
    /**
     * Decrypt all keywords in the content which wrapped in SecurityUtil.ENVELOPE and escape it before replace
     * with SecurityUtil.decrypt method
     * @param content
     * @param escapeType
     * @return 
     */
    public static String decryptAndEscapeContent(String content, String escapeType) {
        //parse content
        if (content != null && content.contains(SecurityUtil.ENVELOPE)) {
            Pattern pattern = Pattern.compile(SecurityUtil.ENVELOPE + "((?!" + SecurityUtil.ENVELOPE + ").)*" + SecurityUtil.ENVELOPE);
            Matcher matcher = pattern.matcher(content);
            Set<String> sList = new HashSet<String>();
            while (matcher.find()) {
                sList.add(matcher.group(0));
            }

            try {
                if (!sList.isEmpty()) {
                    for (String s : sList) {
                        String tempS = SecurityUtil.decrypt(s);
                        
                        //support escape value with different syntax before replace it
                        if (escapeType != null && !escapeType.isEmpty()) {
                            tempS = StringUtil.escapeString(tempS, escapeType);
                        }
                        
                        content = content.replaceAll(StringUtil.escapeRegex(s), StringUtil.escapeRegex(tempS));
                    }
                }
            } catch (Exception ex) {
                LogUtil.error(StringUtil.class.getName(), ex, "");
            }
        }

        return content;
    }
    
    /**
     * Search a keyword and replace it with a new keyword in byte content
     * @param bytes
     * @param search
     * @param replacement
     * @return 
     */
    public static byte[] searchAndReplaceByteContent(byte[] bytes, String search, String replacement) {
        if (search != null && replacement != null) {
            Map<String, String> replacements = new HashMap<String, String>();
            replacements.put(search, replacement);
            
            bytes = searchAndReplaceByteContent(bytes, replacements);
        }
        return bytes;
    }
    
    /**
     * Search keywords and replace it with corresponding new keyword in byte content
     * @param bytes
     * @param replacements
     * @return 
     */
    public static byte[] searchAndReplaceByteContent(byte[] bytes, Map<String, String> replacements) {
        return searchAndReplaceByteContent(bytes, replacements, null, null);
    }
    
    /**
     * Search keywords and replace it with corresponding new keyword in byte content
     * @param bytes
     * @param replacements
     * @param startFromLine
     * @param endAtLine
     * @return 
     */
    public static byte[] searchAndReplaceByteContent(byte[] bytes, Map<String, String> replacements, Integer startFromLine, Integer endAtLine) {
        if (replacements != null && !replacements.isEmpty()) {
            try {
                String content = new String(bytes, "UTF-8");
                
                content = searchAndReplaceContent(content, replacements, false, startFromLine, endAtLine);
                
                bytes = content.getBytes("UTF-8");
            } catch (Exception e) {
                //ignore
            }
        }
        return bytes;
    }
    
    /**
     * Search keywords and replace the first occurrence with corresponding new keyword in byte content
     * @param bytes
     * @param search
     * @param replacement
     * @return 
     */
    public static byte[] searchAndReplaceFirstByteContent(byte[] bytes, String search, String replacement) {
        if (search != null && replacement != null) {
            Map<String, String> replacements = new HashMap<String, String>();
            replacements.put(search, replacement);
            
            bytes = searchAndReplaceFirstByteContent(bytes, replacements);
        }
        return bytes;
    }
    
    /**
     * Search keywords and replace the first occurrence with corresponding new keyword in byte content
     * @param bytes
     * @param replacements
     * @return 
     */
    public static byte[] searchAndReplaceFirstByteContent(byte[] bytes, Map<String, String> replacements) {
        return searchAndReplaceFirstByteContent(bytes, replacements, null, null);
    }
    
    /**
     * Search keywords and replace the first occurrence with corresponding new keyword in byte content
     * @param bytes
     * @param replacements
     * @param startFromLine
     * @param endAtLine
     * @return 
     */
    public static byte[] searchAndReplaceFirstByteContent(byte[] bytes, Map<String, String> replacements, Integer startFromLine, Integer endAtLine) {
        if (replacements != null && !replacements.isEmpty()) {
            try {
                String content = new String(bytes, "UTF-8");
                
                content = searchAndReplaceContent(content, replacements, true, startFromLine, endAtLine);
                
                bytes = content.getBytes("UTF-8");
            } catch (Exception e) {
                //ignore
            }
        }
        return bytes;
    }
    
    /**
     * Search keywords and replace it with corresponding new keyword in content
     * @param content
     * @param replacements
     * @param replaceFirst
     * @param startFromLine
     * @param endAtLine
     * @return 
     */
    public static String searchAndReplaceContent(String content, Map<String, String> replacements, boolean replaceFirst, Integer startFromLine, Integer endAtLine) {
        if (replacements != null && !replacements.isEmpty()) {
            try {
                int length = content.length();
                int startIndex = 0;
                String before = "";
                String after = "";
                Map<String, String> founds = new LinkedHashMap<String, String>();
                String newLineChar = "\n";
                if ((startFromLine != null && startFromLine > 0) || (endAtLine != null && endAtLine > 0)) {
                    if (content.contains("\r\n")) {
                        newLineChar = "\r\n";
                    } else if (content.contains("\r")) {
                        newLineChar = "\r";
                    }
                }
                if (startFromLine != null && startFromLine > 0) {
                    //find the newline char
                    while (startFromLine-- > 0) {
                        startIndex = content.indexOf(newLineChar, startIndex+1);
                    }
                    if (startIndex < 0) {
                        return content; // the start line is reach the end, nothing to replace
                    }
                }
                if (endAtLine != null && endAtLine > 0) {
                    length = 0;
                    //find the newline char
                    while (endAtLine-- >= 0) {
                        length = content.indexOf(newLineChar, length+1);
                    }
                    if (length < 0) {
                        length = content.length();
                    }
                }
                //prevent the replacement is done on the excluded line
                if (startIndex > 0) {
                    before = content.substring(0, startIndex);
                }
                if (length != content.length()) {
                    after = content.substring(length);
                }
                if (!before.isEmpty() || !after.isEmpty()) {
                    content = content.substring(startIndex, length);
                    length = content.length();
                }
                
                //keep the search to always search from the orginal content
                for (String search : replacements.keySet()) {
                    int index = 0; //since the content before start from line is moved to before variable, it should start from 0. 
                    index = content.indexOf(search, index);
                    String current = "";
                    int start = 0;
                    int end = 0;
                    int space = 0;
                    int slength = search.length();
                    while (index != -1) {
                        start = index;
                        end = index + slength;
                        //adding a few more chars in front or behind to locate the correct string when it is not break by space
                        if (!search.startsWith(" ")) { 
                            space = content.indexOf(" ", start - 5);
                            if (space > start - 5 && space < start && space != -1) {  //if there is a space, start from space
                                start = space;
                            } else {
                                start = start - 5;
                            }
                        }
                        if (!search.endsWith(" ")){
                            space = content.indexOf(" ", end);
                            if (space < end + 5 && space != -1) {  //if there is a space within next 5 char, end at space
                                end = space;
                            } else {
                                end = end + 5;
                            }
                        }
                        if (start < 0) {
                            start = 0;
                        }
                        if (end >= length) {
                            end = length - 1;
                        }
                        current = content.substring(start, end);
                        if (!founds.containsKey(current)) {
                            founds.put(current, current.replaceAll(StringUtil.escapeRegex(search), StringUtil.escapeRegex(replacements.get(search))));
                        }
                        
                        if (replaceFirst) {
                            break;
                        }
                        
                        index = content.indexOf(search, index + 1);
                    }
                }
                
                //actual replacement done after found all contents to be replaced
                if (!founds.isEmpty()) {
                    for (String found : founds.keySet()) {
                        if (replaceFirst) {
                            content = content.replaceFirst(StringUtil.escapeRegex(found), StringUtil.escapeRegex(founds.get(found)));
                        } else {
                            content = content.replaceAll(StringUtil.escapeRegex(found), StringUtil.escapeRegex(founds.get(found)));
                        }
                    }
                }
                
                if (!before.isEmpty() || !after.isEmpty()) {
                    content = before + content + after;
                }
            } catch (Exception e) {
                //ignore
            }
        }
        return content;
    }
    
    /**
     * Method used for validate an email. Options to validate multiple email separated
     * by semicolon (;)
     * @param email
     * @param multiple
     * @return 
     */
    public static boolean validateEmail(String email, boolean multiple) {
        // Check for leading or trailing spaces in the entire email string
        if (!email.equals(email.trim())) {
            return false;
        }
         
        String[] emails;
        if (multiple) {
            emails = email.split(";");
        } else {
            emails = new String[]{email};
        }
        
        EmailValidator validator = EmailValidator.getInstance(true);
        
        boolean valid = true;
        for (String e : emails) {
            if (!validator.isValid(e.trim())) {
                valid = false;
                break;
            }
        }
                
        return valid;        
    }
    
    /**
     * Method used for encode personal name in an email. 
     * by semicolon (;)
     * @param email
     * @param multiple
     * @return 
     */
    public static String encodeEmail(String email) {
        if (email.contains("<") && email.contains(">")) {
            try {
                email = MimeUtility.encodeWord(email.substring(0, email.indexOf("<")), "UTF-8", null) + email.substring(email.indexOf("<"));
            } catch (Exception e) {
                LogUtil.debug(StringUtil.class.getName(), "Not able to encode " + email);
            }
        }
        return email;
    }
    
    /**
     * Method used to format number value
     * @param value
     * @param format
     * @param prefix
     * @param postfix
     * @param useThousandSeparator
     * @param numOfDecimal
     * @return 
     */
    public static String numberFormat(String value, String format, String prefix, String postfix, boolean useThousandSeparator, String numOfDecimal) {
        int decimal = 0;
        if (numOfDecimal != null && !numOfDecimal.isEmpty()) {
            try {
                decimal = Integer.parseInt(numOfDecimal);
            } catch (Exception e) {}
        }
        
        String decimalSeperator = ".";
        String thousandSeparator = ",";
        if("EURO".equalsIgnoreCase(format)){
            decimalSeperator = ",";
            thousandSeparator = ".";
        }
        
        String numberStr = removeNumberFormat(value, format, prefix, postfix);
                
        String exponent = "";
        boolean isNumber = false;
        double number = 0;
        try {
            number = Double.parseDouble(numberStr);
            isNumber = true;
        } catch (Exception e) {}
        
        if (!isNumber) {
            number = 0;
        } else {
            int eindex = numberStr.indexOf("e");
            if (eindex > -1){
                exponent = numberStr.substring(eindex);
                number = Double.parseDouble(numberStr.substring(0, eindex));
            }
        }
        
        String sign = number < 0 ? "-" : "";
        String decimalFormat = "0";
        if (decimal > 0) {
            decimalFormat += ".";
            for (int i = 0; i < decimal; i++){
                decimalFormat += "0";
            }
        }
        DecimalFormat df = new DecimalFormat(decimalFormat, new DecimalFormatSymbols(Locale.US));
        String integerStr = df.format(Math.abs(number));
        
        int start = integerStr.length();
        if (integerStr.contains(".")) {
            start = integerStr.indexOf(".");
            if("EURO".equalsIgnoreCase(format)){
                integerStr = integerStr.replace(".", decimalSeperator);
            }
        }
        
        if(useThousandSeparator){
            for (int i = start - 3; i > 0; i -= 3){
                integerStr = integerStr.substring(0 , i) + thousandSeparator + integerStr.substring(i);
            }
        }
        
        String resultString = "";
        if(!sign.isEmpty()){
            resultString += sign;
        }
        if(prefix != null && !prefix.isEmpty()){
            resultString += prefix + ' ';
        }
        resultString += integerStr;
        if(!exponent.isEmpty()){
            resultString += ' ' + exponent;
        }
        if(postfix != null && !postfix.isEmpty()){
            resultString += ' ' + postfix;
        }
        
        return resultString;
    }
    
    /**
     * Method to remove number format
     * @param value
     * @param format
     * @param prefix
     * @param postfix
     * @return 
     */
    public static String removeNumberFormat(String value, String format, String prefix, String postfix) {
        String decimalSeperator = ".";
        String thousandSeparator = ",";
        if("EURO".equalsIgnoreCase(format)){
            decimalSeperator = ",";
            thousandSeparator = ".";
        }
        
        String numberStr = value.replaceAll("\\s", "");
        numberStr = numberStr.replaceAll(StringUtil.escapeRegex(thousandSeparator), "");
        numberStr = numberStr.replaceAll(StringUtil.escapeRegex(decimalSeperator), ".");
        if(prefix != null && !prefix.isEmpty()){
            numberStr = numberStr.replaceAll(StringUtil.escapeRegex(prefix), "");
        }
        if(postfix != null && !postfix.isEmpty()){
            numberStr = numberStr.replaceAll(StringUtil.escapeRegex(postfix), "");
        }
        return numberStr;
    }
    
    /**
     * Replace old hibernate 4.x (?) parameters with 5.x ordinal (?1) style parameters.
     * @param condition
     * @param params
     * @return
     */
    public static String replaceOrdinalParameters(final String condition, final Object[] params) {
        String newCondition = condition;
        if (condition != null && condition.contains("?") && params != null && params.length > 0) {
            int ordinalParameter = 1;
            newCondition = "";
            for (int i = 0; i < condition.length(); i++) {
                char c = condition.charAt(i);
                if (c == '?' && (i == condition.length() - 1 || !Character.isDigit(condition.charAt(i + 1)))) {
                    // found a ? without a number after it
                    newCondition += "?" + ordinalParameter++;
                } else {
                    newCondition += c;
                }
            }
        }
        return newCondition;
    }

    /**
     * Fixes unclosed HTML tags in an HTML snippet using Jsoup.
     * <p>Note: This method is intended for HTML fragments (not full documents).
     * Any document-level tags (e.g.: {@code <html>}, {@code <head>}, {@code <body>}) in the
     * input will be stripped from the output.
     *
     * @param content the HTML snippet to fix
     * @return the HTML snippet with unclosed tags properly closed,
     *         or the original content if null, empty, or an error occurs
     */
    public static String fixUnclosedTags(String content) {
        if (content != null && !content.isEmpty()) {
            try {
                Document doc = Jsoup.parseBodyFragment(content);
                doc.outputSettings().prettyPrint(false);
                return doc.body().html();
            } catch (Exception e) {
                LogUtil.error(StringUtil.class.getName(), e, "Not able to fix unclosed tags");
            }
        }
        return content;
    }
}
