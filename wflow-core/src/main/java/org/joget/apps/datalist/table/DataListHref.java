package org.joget.apps.datalist.table;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.StringTokenizer;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.lang.StringEscapeUtils;
import org.apache.commons.lang.StringUtils;

/**
 * A link with query parameters, used for the sort, page and export links of a datalist table.
 *
 * The output must stay byte-identical to what datalists have always rendered, so the parameters are
 * kept in a {@link HashMap} built the same way (same capacities and insertion order), which keeps
 * the parameter order of the generated links unchanged. Parameter values taken from the request are
 * URL-encoded and then HTML-escaped; values added with {@link #addParameter} are written as given.
 */
public class DataListHref implements Cloneable {

    /** Separator written between parameters. */
    public static final String AMPERSAND = "&amp;";

    private String url;
    private Map<String, Object> parameters;
    private String anchor;

    public DataListHref(String baseUrl) {
        this.parameters = new HashMap<String, Object>();
        setFullUrl(baseUrl);
    }

    /**
     * Creates a link to the current request: all request parameters (URL-encoded, then HTML-escaped)
     * and an empty base URL, so the links stay relative to the current page.
     * @param request the current request
     * @param characterEncoding the response encoding used to URL-encode values, null for UTF-8
     * @param requestUri the link base, "?" for the current page
     * @return the link
     */
    public static DataListHref fromRequest(HttpServletRequest request, String characterEncoding, String requestUri) {
        DataListHref href = new DataListHref(request.getRequestURI());
        href.setParameterMap(getRequestParameterMap(request, characterEncoding));
        href.setFullUrl(requestUri);
        return href;
    }

    /**
     * @param request the current request
     * @param characterEncoding encoding for the values, null for UTF-8
     * @return every request parameter with its values URL-encoded
     */
    public static Map<String, Object> getRequestParameterMap(HttpServletRequest request, String characterEncoding) {
        Map<String, Object> map = new HashMap<String, Object>();
        Enumeration<String> parameterNames = request.getParameterNames();
        String encoding = StringUtils.defaultString(characterEncoding, "UTF8");
        while (parameterNames.hasMoreElements()) {
            String paramName = parameterNames.nextElement();
            String[] originalValues = request.getParameterValues(paramName);
            if (originalValues == null) {
                originalValues = new String[0];
            }
            String[] values = new String[originalValues.length];
            for (int i = 0; i < values.length; i++) {
                try {
                    values[i] = URLEncoder.encode(StringUtils.defaultString(originalValues[i]), encoding);
                } catch (UnsupportedEncodingException e) {
                    throw new IllegalStateException(e);
                }
            }
            map.put(paramName, values);
        }
        return map;
    }

    /**
     * Sets the base URL. A query string in it is parsed into parameters; parameters already set are kept.
     * @param baseUrl the URL, may start with "?"
     */
    public final void setFullUrl(String baseUrl) {
        this.url = null;
        this.anchor = null;
        String noAnchorUrl;
        int anchorposition = baseUrl.indexOf('#');

        if (anchorposition != -1) {
            noAnchorUrl = baseUrl.substring(0, anchorposition);
            this.anchor = baseUrl.substring(anchorposition + 1);
        } else {
            noAnchorUrl = baseUrl;
        }

        if (noAnchorUrl.indexOf('?') == -1) {
            this.url = noAnchorUrl;
            return;
        }

        StringTokenizer tokenizer = new StringTokenizer(noAnchorUrl, "?");

        if (baseUrl.startsWith("?")) {
            url = "";
        } else {
            url = tokenizer.nextToken();
        }

        if (!tokenizer.hasMoreTokens()) {
            return;
        }

        StringTokenizer paramTokenizer = new StringTokenizer(tokenizer.nextToken(), "&");
        while (paramTokenizer.hasMoreTokens()) {
            String[] keyValue = StringUtils.split(paramTokenizer.nextToken(), '=');
            String escapedKey = StringEscapeUtils.escapeHtml(keyValue[0]);
            String escapedValue = keyValue.length > 1 ? StringEscapeUtils.escapeHtml(keyValue[1]) : "";

            if (!this.parameters.containsKey(escapedKey)) {
                this.parameters.put(escapedKey, escapedValue);
            } else {
                Object previousValue = this.parameters.get(escapedKey);
                if (previousValue != null && previousValue.getClass().isArray()) {
                    Object[] previousArray = (Object[]) previousValue;
                    Object[] newArray = new Object[previousArray.length + 1];
                    System.arraycopy(previousArray, 0, newArray, 0, previousArray.length);
                    newArray[previousArray.length] = escapedValue;
                    this.parameters.put(escapedKey, newArray);
                } else {
                    this.parameters.put(escapedKey, new Object[]{previousValue, escapedValue});
                }
            }
        }
    }

    /**
     * Adds or replaces a parameter. The value is written as given (not escaped).
     * @param name parameter name
     * @param value parameter value, null writes "name="
     * @return this link
     */
    public DataListHref addParameter(String name, Object value) {
        this.parameters.put(name, value != null ? value.toString() : null);
        return this;
    }

    /**
     * Adds or replaces a numeric parameter.
     * @param name parameter name
     * @param value parameter value
     * @return this link
     */
    public DataListHref addParameter(String name, int value) {
        this.parameters.put(name, Integer.valueOf(value));
        return this;
    }

    /**
     * @param name parameter name, as it appears in the request
     */
    public void removeParameter(String name) {
        this.parameters.remove(StringEscapeUtils.escapeHtml(name));
    }

    /**
     * @return a copy of the parameters
     */
    public Map<String, Object> getParameterMap() {
        Map<String, Object> copyMap = new HashMap<String, Object>(this.parameters.size());
        copyMap.putAll(this.parameters);
        return copyMap;
    }

    /**
     * Replaces the parameters. Names and values are HTML-escaped.
     * @param parametersMap the parameters, values are String or String[]
     */
    public void setParameterMap(Map<String, Object> parametersMap) {
        this.parameters = new HashMap<String, Object>(parametersMap.size());
        addParameterMap(parametersMap);
    }

    /**
     * Adds parameters that are not set yet. Names and values are HTML-escaped.
     * @param parametersMap the parameters, values are String or String[]
     */
    public void addParameterMap(Map<String, Object> parametersMap) {
        if (parametersMap == null) {
            return;
        }
        Iterator<Map.Entry<String, Object>> mapIterator = parametersMap.entrySet().iterator();
        while (mapIterator.hasNext()) {
            Map.Entry<String, Object> entry = mapIterator.next();
            String key = StringEscapeUtils.escapeHtml(entry.getKey());

            if (!this.parameters.containsKey(key)) {
                Object value = entry.getValue();
                if (value != null) {
                    if (value.getClass().isArray()) {
                        String[] values = (String[]) value;
                        for (int i = 0; i < values.length; i++) {
                            values[i] = StringEscapeUtils.escapeHtml(values[i]);
                        }
                    } else {
                        value = StringEscapeUtils.escapeHtml(value.toString());
                    }
                }
                this.parameters.put(key, value);
            }
        }
    }

    public String getBaseUrl() {
        return this.url;
    }

    public String getAnchor() {
        return this.anchor;
    }

    public void setAnchor(String name) {
        this.anchor = name;
    }

    @Override
    public String toString() {
        StringBuilder buffer = new StringBuilder(30);
        buffer.append(this.url);

        if (this.parameters.size() > 0) {
            buffer.append('?');
            Iterator<Map.Entry<String, Object>> iterator = this.parameters.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<String, Object> entry = iterator.next();
                Object key = entry.getKey();
                Object value = entry.getValue();

                if (value == null) {
                    buffer.append(key).append('=');
                } else if (value.getClass().isArray()) {
                    Object[] values = (Object[]) value;
                    for (int i = 0; i < values.length; i++) {
                        if (i > 0) {
                            buffer.append(AMPERSAND);
                        }
                        buffer.append(key).append('=').append(values[i]);
                    }
                } else {
                    buffer.append(key).append('=').append(value);
                }

                if (iterator.hasNext()) {
                    buffer.append(AMPERSAND);
                }
            }
        }

        if (this.anchor != null) {
            buffer.append('#');
            buffer.append(this.anchor);
        }

        return buffer.toString();
    }

    @Override
    public DataListHref clone() {
        try {
            DataListHref href = (DataListHref) super.clone();
            href.parameters = new HashMap<String, Object>(this.parameters);
            return href;
        } catch (CloneNotSupportedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Writes a link the way the table writes it: a new line, then the anchor tag.
     * @param href the link target
     * @param body the link body, written as given
     * @return the anchor HTML
     */
    public static String anchor(DataListHref href, String body) {
        return "\n<a" + (href != null ? " href=\"" + href.toString() + "\"" : "") + ">" + body + "</a>";
    }
}
