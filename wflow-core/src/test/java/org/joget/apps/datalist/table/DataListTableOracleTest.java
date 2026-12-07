package org.joget.apps.datalist.table;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks the datalist table classes against the output of displaytag 1.2, which they replace.
 *
 * {@code displaytag-1.2-oracle.txt} was written once by running displaytag 1.2 itself (ParamEncoder,
 * DefaultHref, SmartListHelper with its built-in defaults) over the inputs below, so these tests need
 * no displaytag on the class path. Each line is: kind, input, expected output, separated by tabs, with
 * non-ASCII characters written as \\uXXXX.
 */
public class DataListTableOracleTest {

    private static final List<String[]> CASES = new ArrayList<String[]>();

    @BeforeAll
    public static void load() throws Exception {
        try (InputStream is = DataListTableOracleTest.class.getResourceAsStream("displaytag-1.2-oracle.txt");
             BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] parts = line.split("\t", -1);
                CASES.add(new String[]{parts[0], unescape(parts[1]), unescape(parts[2])});
            }
        }
        assertTrue(CASES.size() > 1000, "oracle file not loaded");
    }

    private static String unescape(String s) {
        if ("\\N".equals(s)) {
            return null;
        }
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length() && s.charAt(i + 1) == '\\') {
                b.append('\\');
                i++;
            } else if (c == '\\' && i + 5 < s.length() && s.charAt(i + 1) == 'u') {
                b.append((char) Integer.parseInt(s.substring(i + 2, i + 6), 16));
                i += 5;
            } else {
                b.append(c);
            }
        }
        return b.toString();
    }

    private static List<String[]> cases(String kind) {
        List<String[]> result = new ArrayList<String[]>();
        for (String[] c : CASES) {
            if (c[0].equals(kind)) {
                result.add(c);
            }
        }
        assertTrue(!result.isEmpty(), "no oracle cases of kind " + kind);
        return result;
    }

    @Test
    public void paramEncoderMatchesDisplaytag() {
        for (String[] c : cases("enc")) {
            assertEquals(c[2], new DataListParamEncoder(c[1]).encodeParameterName("p"), "id " + c[1]);
        }
    }

    @Test
    public void paramEncoderKnownPrefixes() {
        //prefixes seen in saved datalist URLs; they must never change
        assertEquals("d-3993561-p", new DataListParamEncoder("dl_basic").encodeParameterName("p"));
        assertEquals("d-7198922-e", new DataListParamEncoder("dl_noexport").encodeParameterName("e"));
        assertTrue(new DataListParamEncoder("dl_basic").isParameterEncoded("d-3993561-s"));
        assertTrue(!new DataListParamEncoder("dl_basic").isParameterEncoded("d-7198922-s"));
    }

    @Test
    public void hrefMatchesDisplaytag() {
        for (String[] c : cases("href")) {
            assertEquals(c[2], new DataListHref(c[1]).toString(), "url " + c[1]);
        }
        for (String[] c : cases("hrefsort")) {
            DataListHref h = new DataListHref(c[1]).clone();
            h.addParameter("d-123-s", 3);
            h.addParameter("d-123-o", 2);
            h.addParameter("d-123-p", 1);
            assertEquals(c[2], h.toString(), "url " + c[1]);
        }
        for (String[] c : cases("hrefexport")) {
            DataListHref h = new DataListHref(c[1]).clone();
            for (int code : new int[]{1, 2, 3, 5}) {
                h.addParameter("d-123-e", code);
                h.addParameter("6578706f7274", "1");
            }
            assertEquals(c[2], h.toString(), "url " + c[1]);
        }
        for (String[] c : cases("hrefnull")) {
            DataListHref h = new DataListHref(c[1]).clone();
            h.addParameter("d-123-p", (Object) null);
            h.removeParameter("a");
            assertEquals(c[2], h.toString(), "url " + c[1]);
        }
    }

    @Test
    public void hrefFromParameterMapMatchesDisplaytag() {
        String[][][] maps = {
            {{"a", "1"}, {"b", "%3Cx%3E", "2"}, {"d-123-p", "2"}},
            {{"id", "r05"}, {"foo", "bar", "baz"}, {"q", "%3Cx%3E"}, {"d-3993561-p", "2"}},
            {{"x&y", "<z>"}, {"_lang", "ar"}, {"zz", ""}}};
        List<String[]> expected = cases("hrefmap");
        assertEquals(maps.length, expected.size());
        for (int m = 0; m < maps.length; m++) {
            Map<String, Object> parameters = new HashMap<String, Object>();
            for (String[] kv : maps[m]) {
                parameters.put(kv[0], Arrays.copyOfRange(kv, 1, kv.length));
            }
            DataListHref h = new DataListHref("/jw/web/userview/a/b/_/c");
            h.setParameterMap(parameters);
            h.removeParameter("id");
            h.setFullUrl("?");
            assertEquals(expected.get(m)[2], h.toString(), "map " + expected.get(m)[1]);
        }
    }

    @Test
    public void paginationMatchesDisplaytag() {
        DataListTableProperties props = DataListTableProperties.getInstance(Locale.US);
        for (String kind : new String[]{"summary", "nav", "offset"}) {
            for (String[] c : cases(kind)) {
                String[] in = c[1].split(",");
                int size = Integer.parseInt(in[0]);
                int pageSize = Integer.parseInt(in[1]);
                int page = Integer.parseInt(in[2]);
                List<Integer> rows = new ArrayList<Integer>();
                for (int i = 0; i < Math.min(pageSize, size); i++) {
                    rows.add(i);
                }
                DataListPagination pagination = new DataListPagination(rows, size, pageSize, props, true);
                pagination.setCurrentPage(page);
                String actual;
                if ("summary".equals(kind)) {
                    actual = pagination.getSearchResultsSummary();
                } else if ("nav".equals(kind)) {
                    actual = pagination.getPageNavigationBar(new DataListHref("?a=1&b=%3Cx%3E"), "d-123-p");
                } else {
                    actual = pagination.getFirstIndexForCurrentPage() + "," + pagination.getListForCurrentPage().size();
                }
                assertEquals(c[2], actual, kind + " " + c[1]);
            }
        }
    }
}
