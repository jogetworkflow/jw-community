package org.joget.commons.util;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import org.springframework.util.AntPathMatcher;

import au.com.bytecode.opencsv.CSVReader;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Utility methods used by security feature
 *
 */
public class ApiAccessControlUtil {

    private static final AntPathMatcher MATCHER = new AntPathMatcher();

    public static boolean isRequestAllowed(HttpServletRequest request, String clientIp) {
        return isDomainAllowed(request) || isIpAllowed(request, clientIp);
    }

    /**
     * Referer (domain) side only, for endpoints the IP whitelist must not open.
     */
    public static boolean isDomainAllowed(HttpServletRequest request) {
        SetupManager sm = (SetupManager) SecurityUtil.getApplicationContext().getBean("setupManager");
        String domain = SecurityUtil.getDomainName(request.getHeader("referer"));
        if ("true".equals(sm.getSettingValue("useDomainFineControl"))) {
            return SecurityUtil.isAllowedDomain(domain, List.of(request.getServerName()))   // self-host
                    || matchesRule(parseRules(sm.getSettingValue("jsonpWhitelistRules")), getPath(request), domain);
        }
        // legacy - must stay byte-identical to the original filter logic (no trimming)
        String w = sm.getSettingValue("jsonpWhitelist");
        return "*".equals(w) || SecurityUtil.isAllowedDomain(domain, legacyList(w, request.getServerName()));
    }

    private static boolean isIpAllowed(HttpServletRequest request, String clientIp) {
        SetupManager sm = (SetupManager) SecurityUtil.getApplicationContext().getBean("setupManager");
        if ("true".equals(sm.getSettingValue("useIpFineControl"))) {
            return matchesRule(parseRules(sm.getSettingValue("jsonpIPWhitelistRules")), getPath(request), clientIp);
        }
        String w = sm.getSettingValue("jsonpIPWhitelist");
        return "*".equals(w) || SecurityUtil.isAllowedDomain(clientIp, legacyList(w, null));
    }

    private static String getPath(HttpServletRequest request) {
        return request.getServletPath() + (request.getPathInfo() != null ? request.getPathInfo() : "");
    }

    public static List<String[]> parseRules(String csv) {
        List<String[]> rules = new ArrayList<>();
        if (csv == null || csv.trim().isEmpty()) {
            return rules;
        }
        try {
            List rows = new CSVReader(new StringReader(csv)).readAll();
            for (Object o : rows) {
                String[] row = (String[]) o;
                // malformed rows are skipped
                if (row.length >= 3 && !row[1].trim().isEmpty() && !row[2].trim().isEmpty()) {
                    String pattern = row[1].trim();
                    // AntPathMatcher never matches a pattern without the leading '/' against the request path
                    if (!pattern.startsWith("/")) {
                        pattern = "/" + pattern;
                    }
                    rules.add(new String[]{row[0].trim(), pattern, row[2].trim()});
                }
            }
        } catch (IOException e) {
            LogUtil.error(ApiAccessControlUtil.class.getName(), e, "Unable to parse API whitelist rules");
        }
        return rules;
    }

    private static boolean matchesRule(List<String[]> rules, String path, String value) {
        List<String[]> matching = new ArrayList<>();
        for (String[] rule : rules) {
            if (MATCHER.match(rule[1], path)) {
                matching.add(rule);
            }
        }
        if (matching.isEmpty()) {
            return false;
        }

        // the most specific matching pattern decides; equally specific patterns are combined
        Comparator<String> comparator = MATCHER.getPatternComparator(path);
        String best = matching.get(0)[1];
        for (String[] rule : matching) {
            if (comparator.compare(rule[1], best) < 0) {
                best = rule[1];
            }
        }
        for (String[] rule : matching) {
            if (comparator.compare(rule[1], best) == 0 && isAllowedValue(rule[2], value)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAllowedValue(String allowedValues, String value) {
        List<String> allowed = new ArrayList<>();
        for (String v : allowedValues.split(";")) {
            if (!v.trim().isEmpty()) {
                allowed.add(v.trim());
            }
        }
        return allowed.contains("*") || SecurityUtil.isAllowedDomain(value, allowed);
    }

    private static List<String> legacyList(String value, String serverName) {
        List<String> list = new ArrayList<>();
        if (serverName != null) {
            list.add(serverName);
        }
        if (value != null) {
            list.addAll(Arrays.asList(value.split(";")));
        }
        return list;
    }
}
