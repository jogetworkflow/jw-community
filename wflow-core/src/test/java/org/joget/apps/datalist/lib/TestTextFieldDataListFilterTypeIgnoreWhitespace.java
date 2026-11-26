package org.joget.apps.datalist.lib;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.joget.apps.datalist.model.DataList;
import org.joget.apps.datalist.model.DataListCollection;
import org.joget.apps.datalist.model.DataListFilterQueryObject;
import org.joget.apps.datalist.service.DataListUtil;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Tests the Text Field filter's "Ignore Whitespace?" option. A database runs the filter condition as SQL, while the
 * JSON API binder with "Auto Handling Filters" evaluates the same condition in memory. In both cases spaces, tabs,
 * carriage returns and line feeds are removed from the stored value and the search input, the in-memory filter
 * compares only the filtered column, and with the option unticked the condition is the same as without the option.
 */
public class TestTextFieldDataListFilterTypeIgnoreWhitespace {

    private static final String CODE = "MC-PC-SP-25-0038085-00-D"; // r2's code, and r1's without its spaces
    private static final String NO_ROWS = "";

    @Test
    public void testQueryUnchangedWhenOptionOff() {
        DataListFilterQueryObject any = query("AB C", "any", false, "");
        Assertions.assertEquals("(lower(code) like lower(?))", any.getQuery());
        Assertions.assertArrayEquals(new String[]{"%AB C%"}, any.getValues());

        DataListFilterQueryObject exact = query("AB C", "exact", false, "");
        Assertions.assertEquals("(code = ?)", exact.getQuery());
        Assertions.assertArrayEquals(new String[]{"AB C"}, exact.getValues());

        Assertions.assertNotNull(query("   ", "any", false, ""), "whitespace is a normal search value when the option is off");
    }

    @Test
    public void testQueryWhenOptionOn() {
        String column = DataListUtil.ignoreWhitespaceColumn("code");
        Assertions.assertEquals("replace(replace(replace(replace(code, ' ', ''), '\t', ''), '\r', ''), '\n', '')", column);

        DataListFilterQueryObject any = query(" AB\tC\r\n", "any", true, "");
        Assertions.assertEquals("(lower(" + column + ") like lower(?))", any.getQuery());
        Assertions.assertArrayEquals(new String[]{"%ABC%"}, any.getValues());

        DataListFilterQueryObject startsWith = query("AB C", "startsWith", true, "");
        Assertions.assertArrayEquals(new String[]{"ABC%"}, startsWith.getValues());

        DataListFilterQueryObject endsWith = query("AB C", "endsWith", true, "");
        Assertions.assertArrayEquals(new String[]{"%ABC"}, endsWith.getValues());

        DataListFilterQueryObject exact = query("AB C", "exact", true, "");
        Assertions.assertEquals("(" + column + " = ?)", exact.getQuery());
        Assertions.assertArrayEquals(new String[]{"ABC"}, exact.getValues());

        Assertions.assertNull(query("   ", "any", true, ""), "whitespace only input is no filter");
    }

    @Test
    public void testNumberSearchUnaffected() {
        for (boolean ignoreWhitespace : new boolean[]{false, true}) {
            DataListFilterQueryObject largerThan = query("10", "largerThan", ignoreWhitespace, "");
            Assertions.assertEquals("(cast(code as big_decimal) >= cast(? as big_decimal))", largerThan.getQuery());
            Assertions.assertArrayEquals(new String[]{"10"}, largerThan.getValues());
        }
    }

    @Test
    public void testUnknownSearchTypeIsAny() {
        // a search type the dropdown does not offer, e.g. from a modified URL, searches as "any"
        for (String searchType : new String[]{"foo", ""}) {
            DataListFilterQueryObject unknown = query("AB C", searchType, false, "");
            Assertions.assertEquals("(lower(code) like lower(?))", unknown.getQuery());
            Assertions.assertArrayEquals(new String[]{"%AB C%"}, unknown.getValues());
            Assertions.assertEquals("r3", filter(rows(), unknown));
        }
        Assertions.assertNull(query("   ", "foo", true, ""), "whitespace only input is no filter");
    }

    @Test
    public void testWhitespaceHelpers() {
        Assertions.assertEquals("ABC", DataListUtil.removeWhitespace(" A\tB\r\nC "));
        Assertions.assertEquals("NB\u00A0SP", DataListUtil.removeWhitespace("NB\u00A0SP"));
        Assertions.assertNull(DataListUtil.removeWhitespace(null));

        String query = "(lower(" + DataListUtil.ignoreWhitespaceColumn("code") + ") like lower(?))";
        Assertions.assertTrue(DataListUtil.isIgnoreWhitespaceColumn(query, "code"));
        Assertions.assertFalse(DataListUtil.isIgnoreWhitespaceColumn(query, "notes"));
        Assertions.assertFalse(DataListUtil.isIgnoreWhitespaceColumn("(lower(code) like lower(?))", "code"));
        Assertions.assertFalse(DataListUtil.isIgnoreWhitespaceColumn(query, ""));
    }

    @Test
    public void testJsonApiColumnMatching() {
        String wrapped = "lower(" + DataListUtil.ignoreWhitespaceColumn("code") + ") like lower(?)";
        Assertions.assertTrue(JsonApiDatalistBinder.hasColumn(wrapped, "code", true));
        Assertions.assertFalse(JsonApiDatalistBinder.hasColumn(wrapped, "place", false), "part of a function name");
        Assertions.assertFalse(JsonApiDatalistBinder.hasColumn(wrapped, "lace", false), "part of a function name");
        Assertions.assertFalse(JsonApiDatalistBinder.hasColumn(wrapped, "replace", false), "a function name");
        Assertions.assertFalse(JsonApiDatalistBinder.hasColumn("lower(code) like lower(?)", "lower", false), "a function name");
        Assertions.assertFalse(JsonApiDatalistBinder.hasColumn("cast(amount as big_decimal) >= cast(? as big_decimal)", "cast", false), "a function name");
        Assertions.assertFalse(JsonApiDatalistBinder.hasColumn("lower(code2) like lower(?)", "code", false), "part of a longer name");
        Assertions.assertTrue(JsonApiDatalistBinder.hasColumn("code = ?", "code", true));
        Assertions.assertFalse(JsonApiDatalistBinder.hasColumn("code = ?", "", false));
        Assertions.assertTrue(JsonApiDatalistBinder.hasColumn("lower(code) like lower(?)", "like", false), "a keyword");
        Assertions.assertFalse(JsonApiDatalistBinder.hasColumn("lower(code) like lower(?)", "like", true), "a keyword is not in a column position");

        // a key that is also a SQL keyword is not the column, even when it is tried first
        Assertions.assertEquals("code", JsonApiDatalistBinder.findColumn("lower(code) like lower(?)", Arrays.asList("like", "code")));
        Assertions.assertEquals("amount", JsonApiDatalistBinder.findColumn("cast(amount as big_decimal) >= cast(? as big_decimal)", Arrays.asList("big_decimal", "amount", "as")));
        Assertions.assertEquals("dateVal", JsonApiDatalistBinder.findColumn("CONCAT(SUBSTRING(dateVal, 1, 4), '-', SUBSTRING(dateVal, 6, 2)) >= ?", Arrays.asList("SUBSTRING", "dateVal")));
        // without a key in a column position, a key elsewhere is still found
        Assertions.assertEquals("code", JsonApiDatalistBinder.findColumn("? = code", Arrays.asList("code")));
        Assertions.assertEquals("", JsonApiDatalistBinder.findColumn("lower(code) like lower(?)", Arrays.asList("notes")));

        // with the longest key tried first, the full nested key is found
        Map<String, Object> sample = new HashMap<String, Object>();
        sample.put("data.KEY", "a");
        sample.put("KEY", "b");
        String query = "lower(data.KEY) like lower(?)";
        Assertions.assertEquals("data.KEY_lower", JsonApiDatalistBinder.createAttribute(query, query.toLowerCase(), Arrays.asList("data.KEY", "KEY"), sample, new HashMap()).getAttributeName());
    }

    @Test
    public void testJsonApiFilterIgnoresWhitespace() {
        DataListCollection rows = rows();

        // case, search type, search value, ids found with the option unticked, ids found with the option ticked
        Object[][] cases = {
            {"any", "any", CODE, "r2", "r1,r2"},
            {"starts with", "startsWith", "MC-PC-SP-25-0038085", "r2", "r1,r2"},
            {"ends with", "endsWith", "0038085-00-D", "r2", "r1,r2"},
            {"exact", "exact", CODE, "r2", "r1,r2"},
            {"any, stored value has a space", "any", "ABC", NO_ROWS, "r3"},
            {"any, input typed as stored", "any", "AB C", "r3", "r3"},
            {"exact, input typed as stored", "exact", "AB C", "r3", "r3"},
            {"any, lower case input", "any", CODE.toLowerCase(), "r2", "r1,r2"},
            {"any, spaces only", "any", "   ", NO_ROWS, "r1,r2,r3,r4,r5,r6"},
            {"any, stored value has U+00A0", "any", "NBSP-01", NO_ROWS, NO_ROWS}, // only ASCII whitespace is removed
            {"any, stored value has U+3000", "any", "ZHCN-02", NO_ROWS, NO_ROWS}  // only ASCII whitespace is removed
        };
        for (Object[] c : cases) {
            Assertions.assertEquals(c[3], filter(rows, query((String) c[2], (String) c[1], false, "")), c[0] + ", option unticked");
            Assertions.assertEquals(c[4], filter(rows, query((String) c[2], (String) c[1], true, "")), c[0] + ", option ticked");
        }

        // the option also applies to Additional Search Fields, here the line feed in notes
        Assertions.assertEquals(NO_ROWS, filter(rows, query("oneLine", "any", false, "notes")), "additional search field, option unticked");
        Assertions.assertEquals("r4", filter(rows, query("oneLine", "any", true, "notes")), "additional search field, option ticked");
    }

    @Test
    public void testJsonApiFilterOnNumericField() {
        // JSON numbers stay numbers, only string values have whitespace removed
        DataListCollection rows = new DataListCollection();
        rows.add(row("r1", "amount", 5));
        rows.add(row("r2", "amount", 50));

        for (boolean ignoreWhitespace : new boolean[]{false, true}) {
            Assertions.assertEquals("r1", filter(rows, query("amount", "5", "exact", ignoreWhitespace, "")));
        }
        Assertions.assertEquals("r1", filter(rows, query("amount", " 5 ", "exact", true, "")));
    }

    @Test
    public void testJsonApiFilterUsesFilteredColumnOnly() {
        // "place", "lace" and "replace" occur in the "replace(" calls that wrap the column, but are not the column
        DataListCollection rows = rows();
        for (Object row : rows) {
            Map<String, Object> map = (Map<String, Object>) row;
            map.put("place", "x");
            map.put("lace", "x");
            map.put("replace", "x");
        }

        Object[][] cases = {
            {"any", "any", CODE, "r2", "r1,r2"},
            {"exact", "exact", CODE, "r2", "r1,r2"},
            {"any, value only in code", "any", "XY", "r4", "r4"},
            {"any, value in place", "any", "x", "r4", "r4"}
        };
        for (Object[] c : cases) {
            Assertions.assertEquals(c[3], filter(rows, query((String) c[2], (String) c[1], false, "")), c[0] + ", option unticked");
            Assertions.assertEquals(c[4], filter(rows, query((String) c[2], (String) c[1], true, "")), c[0] + ", option ticked");
        }

        // a "like" key is as long as "code" and comes first in the sample keys, but is the SQL keyword, not the column
        DataListCollection keywordRows = new DataListCollection();
        keywordRows.add(row("r1", "like", "zzz", "code", "AB C"));
        keywordRows.add(row("r2", "like", "AB C", "code", "XY"));
        for (boolean ignoreWhitespace : new boolean[]{false, true}) {
            Assertions.assertEquals("r1", filter(keywordRows, query("AB C", "any", ignoreWhitespace, "")));
        }
    }

    @Test
    public void testJsonApiFilterOnKeyEndingWithSuffix() {
        // "code" with the option ticked and "code_nows" without it are two attributes, not one cached attribute
        DataListCollection rows = new DataListCollection();
        rows.add(row("r1", "code", "AB C", "code_nows", "zzz"));
        rows.add(row("r2", "code", "QQ", "code_nows", "AB C"));

        Assertions.assertEquals("r1", filter(rows, query("code", "ABC", "any", true, ""), query("code_nows", "zzz", "any", false, "")));
        Assertions.assertEquals("r2", filter(rows, query("code", "QQ", "any", true, ""), query("code_nows", "AB C", "any", false, "")));
    }

    private static DataListFilterQueryObject query(String value, String searchType, boolean ignoreWhitespace, String searchFields) {
        return query("code", value, searchType, ignoreWhitespace, searchFields);
    }

    /**
     * Builds the filter condition of a Text Field filter from the request parameters, as a list does
     */
    private static DataListFilterQueryObject query(String name, String value, String searchType, boolean ignoreWhitespace, String searchFields) {
        DataList datalist = new DataList();
        datalist.setId("wsList");
        datalist.setBinder(new JsonApiDatalistBinder());

        Map<String, String[]> params = new HashMap<String, String[]>();
        params.put(datalist.getDataListEncodedParamName(DataList.PARAMETER_FILTER_PREFIX + name), new String[]{value});
        params.put(datalist.getDataListEncodedParamName(DataList.PARAMETER_FILTER_PREFIX + name + "_searchType"), new String[]{searchType});
        datalist.setRequestParamMap(params);

        TextFieldDataListFilterType filter = new TextFieldDataListFilterType();
        filter.setProperty("filterSelection", "Number;String");
        filter.setProperty("searchFields", searchFields);
        if (ignoreWhitespace) {
            filter.setProperty("ignoreWhitespace", "true");
        }
        return filter.getQueryObject(datalist, name);
    }

    /**
     * Filters the rows in memory as the JSON API binder does and returns the sorted ids found. The sample keys are
     * sorted longest first as the binder does; keys of the same length keep the order of the first row.
     */
    private static String filter(DataListCollection rows, DataListFilterQueryObject... queries) {
        Map<String, Object> sample = new LinkedHashMap<String, Object>((Map<String, Object>) rows.get(0));
        List<String> sampleKeys = new ArrayList<String>(sample.keySet());
        Collections.sort(sampleKeys, (o1, o2) -> o2.length() - o1.length());

        List<DataListFilterQueryObject> filters = new ArrayList<DataListFilterQueryObject>();
        for (DataListFilterQueryObject query : queries) {
            if (query != null) {
                filters.add(query);
            }
        }
        List<String> ids = new ArrayList<String>();
        for (Object row : JsonApiDatalistBinder.filterResult(rows, filters.toArray(new DataListFilterQueryObject[0]), sampleKeys, sample)) {
            ids.add((String) ((Map) row).get("id"));
        }
        Collections.sort(ids);
        return String.join(",", ids);
    }

    private static DataListCollection rows() {
        DataListCollection rows = new DataListCollection();
        rows.add(row("r1", "MC-PC-SP-25- 0038085- 00-D", "", "5"));
        rows.add(row("r2", CODE, "", "50"));
        rows.add(row("r3", "AB C", "", ""));
        rows.add(row("r4", "XY-99", "Line one\nLine two", ""));
        rows.add(row("r5", "NB\u00A0SP-01", "", ""));
        rows.add(row("r6", "ZH\u3000CN-02", "", ""));
        return rows;
    }

    private static Map<String, Object> row(String id, String code, String notes, String amount) {
        return row(id, "code", code, "notes", notes, "amount", amount);
    }

    /**
     * A row with the given id and key/value pairs, in that key order
     */
    private static Map<String, Object> row(String id, Object... keysAndValues) {
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("id", id);
        for (int i = 0; i < keysAndValues.length; i += 2) {
            row.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return row;
    }
}
