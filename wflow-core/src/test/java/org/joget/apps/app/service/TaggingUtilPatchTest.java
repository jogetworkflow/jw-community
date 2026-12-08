package org.joget.apps.app.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.fge.jsonpatch.JsonPatch;
import com.github.fge.jsonpatch.JsonPatchException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.joget.apps.app.dao.BuilderDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.BuilderDefinition;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Checks the tagging patch validator, and that TaggingUtil applies accepted patches exactly as json-patch 1.9 does.
 */
public class TaggingUtilPatchTest {

    private static final ObjectMapper OM = new ObjectMapper();

    private static final String POPULATED = "{\"labels\":{"
            + "\"t01\":{\"color\":\"red\"},"
            + "\"t02\":{\"color\":\"pink\",\"label\":\"Urgent\"},"
            + "\"t1733212345678\":{\"label\":\"My &lt;tag&gt;\",\"color\":\"blue\"}},"
            + "\"datas\":{"
            + "\"form\":{\"hr_leave\":[\"t01\"],\"hr_claim\":[\"t01\",\"t02\"],\"hr_staff\":[\"t02\",\"t1733212345678\",\"t01\"]},"
            + "\"list\":{\"list_leave\":[\"t02\"]},"
            + "\"userview\":{\"v\":[\"t01\",\"t02\"]},"
            + "\"process\":{\"process1\":[\"t1733212345678\"]},"
            + "\"api\":{\"API-123\":[\"t01\"]}}}";

    // --- helpers -----------------------------------------------------------------------------------------------

    /** json-patch's result, pretty printed, or null when it refuses the patch. */
    private static String reference(String doc, String patch) throws Exception {
        try {
            JsonNode patched = OM.readValue(patch, JsonPatch.class).apply(OM.readTree(doc));
            return OM.writerWithDefaultPrettyPrinter().writeValueAsString(patched);
        } catch (JsonPatchException e) {
            return null;
        }
    }

    /** TaggingUtil's result, or null when applying fails. */
    private static String ours(String doc, String patch) throws Exception {
        String copy = new String(doc);
        try {
            return TaggingUtil.patchDefinition(doc, patch);
        } catch (TaggingUtil.PatchFailedException e) {
            return null;
        } finally {
            Assertions.assertEquals(copy, doc);
        }
    }

    /** Asserts both implementations agree; returns true when the patch applied. */
    private static boolean assertSameAsReference(String doc, String patch) throws Exception {
        String expected = reference(doc, patch);
        String actual = ours(doc, patch);
        if (expected == null) {
            Assertions.assertNull(actual, "json-patch refused but TaggingUtil applied: " + patch + " on " + doc);
            return false;
        }
        Assertions.assertNotNull(actual, "json-patch applied but TaggingUtil refused: " + patch + " on " + doc);
        Assertions.assertEquals(OM.readTree(expected), OM.readTree(actual), patch);
        Assertions.assertEquals(expected, actual, patch);
        return true;
    }

    private static void assertApplies(String doc, String patch) throws Exception {
        Assertions.assertTrue(assertSameAsReference(doc, patch), "expected the patch to apply: " + patch);
    }

    private static void assertApplyFails(String doc, String patch) throws Exception {
        Assertions.assertFalse(assertSameAsReference(doc, patch), "expected the patch to fail: " + patch);
    }

    private static void assertRejected(String patch) throws Exception {
        try {
            TaggingUtil.validatePatch(patch);
            Assertions.fail("expected validatePatch to reject: " + abbreviate(patch));
        } catch (TaggingUtil.PatchRejectedException e) {
            assertNoPatchContent(e, patch);
        }
        String doc = TaggingUtil.DEFAULT;
        try {
            TaggingUtil.patchDefinition(doc, patch);
            Assertions.fail("expected patchDefinition to reject: " + abbreviate(patch));
        } catch (TaggingUtil.PatchRejectedException e) {
            Assertions.assertEquals(TaggingUtil.DEFAULT, doc);
        }
    }

    private static void assertNoPatchContent(Exception e, String patch) {
        Assertions.assertNotNull(e.getMessage());
        Assertions.assertFalse(e.getMessage().contains("/"), e.getMessage());
        Assertions.assertFalse(e.getMessage().contains("\""), e.getMessage());
    }

    private static String abbreviate(String s) {
        return (s == null || s.length() <= 200) ? s : s.substring(0, 200) + "...";
    }

    private static String repeat(char c, int n) {
        char[] chars = new char[n];
        Arrays.fill(chars, c);
        return new String(chars);
    }

    private static String op(String op, String path) {
        return "{\"op\":\"" + op + "\",\"path\":\"" + path + "\"}";
    }

    private static String op(String op, String path, String valueJson) {
        return "{\"op\":\"" + op + "\",\"path\":\"" + path + "\",\"value\":" + valueJson + "}";
    }

    private static String patch(String... ops) {
        return "[" + String.join(",", ops) + "]";
    }

    private static String patch(List<String> ops) {
        return "[" + String.join(",", ops) + "]";
    }

    /** A JSON array of n tag ids. */
    private static String tagIds(int n) {
        List<String> tags = new ArrayList<String>();
        for (int i = 0; i < n; i++) {
            tags.add("\"t" + i + "\"");
        }
        return "[" + String.join(",", tags) + "]";
    }

    // --- 1. shapes the App Builder sends ----------------------------------------------------------------------

    @Test
    public void uiShapesMatchJsonPatch() throws Exception {
        String[] patches = {
            patch(op("add", "/labels/t1733212345678", "{\"label\":\"My &lt;tag&gt;\",\"color\":\"red\"}")),
            patch(op("add", "/labels/t02", "{\"label\":\"Renamed\",\"color\":\"green\"}")),
            patch(op("remove", "/labels/t01")),
            patch(op("add", "/datas/api", "{}")),
            patch(op("add", "/datas/form/new_form", "[]")),
            patch(op("remove", "/datas/list/list_leave")),
        };
        for (String p : patches) {
            assertApplies(POPULATED, p);
            if (!p.contains("list_leave")) {
                assertApplies(TaggingUtil.DEFAULT, p);
            }
        }

        assertApplies(POPULATED, patch(op("add", "/datas/form/hr_leave/-", "\"t02\"")));
        assertApplies(POPULATED, patch(op("remove", "/datas/form/hr_staff/1")));
        assertApplies(POPULATED, patch(op("remove", "/datas/form/hr_claim/0")));
        assertApplies(POPULATED, patch(op("remove", "/datas/process/process1")));

        // addTag on a type that has no entry yet, as one batch
        String addTag = patch(
                op("add", "/datas/api", "{}"),
                op("add", "/datas/api/API-123", "[]"),
                op("add", "/datas/api/API-123/-", "\"t01\""));
        assertApplies(TaggingUtil.DEFAULT, addTag);
        assertApplies(POPULATED, addTag);

        // a mixed batch: new tag, tag two items, untag one, delete an item, rename a tag
        String mixed = patch(
                op("add", "/labels/t1733212349999", "{\"label\":\"New\",\"color\":\"lime\"}"),
                op("add", "/datas/process/process2", "[]"),
                op("add", "/datas/process/process2/-", "\"t1733212349999\""),
                op("add", "/datas/form/hr_leave/-", "\"t1733212349999\""),
                op("remove", "/datas/form/hr_staff/2"),
                op("remove", "/datas/userview/v"),
                op("add", "/labels/t02", "{\"label\":\"Later\",\"color\":\"pink\"}"));
        assertApplies(POPULATED, mixed);

        // the delete-tag batch removeLabel sends
        String deleteTag = patch(
                op("remove", "/datas/form/hr_leave/0"),
                op("remove", "/datas/form/hr_claim/0"),
                op("remove", "/datas/form/hr_staff/2"),
                op("remove", "/datas/userview/v/0"),
                op("remove", "/datas/api/API-123/0"),
                op("remove", "/labels/t01"));
        assertApplies(POPULATED, deleteTag);

        // replace is not sent by the UI but is accepted
        assertApplies(POPULATED, patch(op("replace", "/labels/t01", "{\"color\":\"black\"}")));
        assertApplies(POPULATED, patch(op("replace", "/datas/form/hr_claim/1", "\"t01\"")));
        assertApplies(POPULATED, patch(op("replace", "/datas/form", "{\"a\":[\"t01\"],\"b\":[]}")));
        assertApplies(POPULATED, patch(op("add", "/datas/form/hr_claim/0", "\"t1733212345678\"")));
        assertApplies(POPULATED, patch(op("add", "/datas/form/hr_claim/2", "\"t1733212345678\"")));

        // an empty patch is a no-op, as with json-patch
        assertApplies(TaggingUtil.DEFAULT, "[]");
        assertApplies(POPULATED, "[]");
    }

    // --- 2. rejections ---------------------------------------------------------------------------------------

    @Test
    public void rejectsOutOfShapePatches() throws Exception {
        String seg256 = repeat('a', 256);
        String[] patches = {
            null,
            "",
            "   ",
            "not json",
            "[{\"op\":\"add\"",
            "{\"op\":\"add\",\"path\":\"/labels/a\",\"value\":{}}",
            "[1]",
            "[\"add\"]",
            "[[]]",
            "[null]",
            // ops
            patch("{\"op\":\"copy\",\"from\":\"/labels\",\"path\":\"/labels/x\"}"),
            patch("{\"op\":\"copy\",\"path\":\"/labels/x\"}"),
            patch("{\"op\":\"move\",\"from\":\"/labels/t01\",\"path\":\"/labels/x\"}"),
            patch("{\"op\":\"move\",\"path\":\"/labels/x\"}"),
            patch(op("test", "/labels/t01", "{\"color\":\"red\"}")),
            patch(op("delete", "/labels/t01")),
            patch(op("ADD", "/labels/t01", "{}")),
            patch("{\"op\":1,\"path\":\"/labels/t01\"}"),
            patch("{\"op\":null,\"path\":\"/labels/t01\"}"),
            patch("{\"path\":\"/labels/t01\"}"),
            patch("{\"op\":\"remove\",\"path\":1}"),
            patch("{\"op\":\"remove\",\"path\":[\"labels\"]}"),
            patch("{\"op\":\"remove\"}"),
            patch("{\"op\":\"add\",\"path\":\"/labels/x\",\"value\":{},\"from\":\"\"}"),
            patch("{\"op\":\"add\",\"path\":\"/datas/form/f1/-\",\"value\":\"t1\",\"from\":\"/labels\"}"),
            patch("{\"op\":\"remove\",\"path\":\"/labels/x\",\"extra\":1}"),
            // paths
            patch(op("add", "", "{}")),
            patch(op("replace", "", "{}")),
            patch(op("remove", "")),
            patch(op("add", "/", "{}")),
            patch(op("add", "/labels", "{}")),
            patch(op("replace", "/labels", "{}")),
            patch(op("remove", "/labels")),
            patch(op("add", "/datas", "{}")),
            patch(op("remove", "/datas")),
            patch(op("add", "/x", "{}")),
            patch(op("add", "/x/y", "{}")),
            patch(op("add", "labels/a", "{}")),
            patch(op("add", "/labels/a/b", "\"x\"")),
            patch(op("remove", "/labels/a/b")),
            patch(op("add", "/datas/t/i/0/x", "\"x\"")),
            patch(op("remove", "/datas/t/i/0/x")),
            patch(op("add", "/labels//a", "{}")),
            patch(op("add", "/labels/", "{}")),
            patch(op("add", "/datas/form/", "[]")),
            patch(op("add", "/datas//i", "[]")),
            patch(op("add", "/datas/form/i/", "\"t\"")),
            patch(op("add", "/labels/a~1b", "{}")),
            patch(op("add", "/labels/a~0b", "{}")),
            patch(op("add", "/datas/form/a~1b", "[]")),
            patch(op("add", "/labels/" + seg256, "{}")),
            patch(op("add", "/datas/" + seg256, "{}")),
            patch(op("add", "/datas/form/" + seg256, "[]")),
            // whole types are never removed
            patch(op("remove", "/datas/form")),
            // '-' is only for add
            patch(op("remove", "/datas/form/i/-")),
            patch(op("replace", "/datas/form/i/-", "\"t\"")),
            // indexes
            patch(op("remove", "/datas/form/i/-1")),
            patch(op("remove", "/datas/form/i/01")),
            patch(op("remove", "/datas/form/i/00")),
            patch(op("remove", "/datas/form/i/1.5")),
            patch(op("remove", "/datas/form/i/1e2")),
            patch(op("remove", "/datas/form/i/+1")),
            patch(op("add", "/datas/form/i/ 1", "\"t\"")),
            patch(op("add", "/datas/form/i/x", "\"t\"")),
            patch(op("add", "/datas/form/i/1234567890", "\"t\"")),
            // label values
            patch(op("add", "/labels/t1", "{\"label\":{\"a\":\"b\"}}")),
            patch(op("add", "/labels/t1", "{\"label\":[\"a\"]}")),
            patch(op("add", "/labels/t1", "{\"label\":1}")),
            patch(op("add", "/labels/t1", "{\"label\":null}")),
            patch(op("add", "/labels/t1", "{\"label\":true}")),
            patch(op("add", "/labels/t1", "{\"a\":{\"b\":[1,2,3]}}")),
            patch(op("add", "/labels/t1", "[]")),
            patch(op("add", "/labels/t1", "\"red\"")),
            patch(op("add", "/labels/t1", "null")),
            patch(op("replace", "/labels/t1", "1")),
            // type values
            patch(op("add", "/datas/form", "[]")),
            patch(op("add", "/datas/form", "{\"a\":\"t01\"}")),
            patch(op("add", "/datas/form", "{\"a\":[[\"t01\"]]}")),
            patch(op("add", "/datas/form", "{\"a\":[1]}")),
            patch(op("add", "/datas/form", "{\"a\":null}")),
            patch(op("add", "/datas/form", "null")),
            // item values
            patch(op("add", "/datas/form/f1", "{}")),
            patch(op("add", "/datas/form/f1", "[1]")),
            patch(op("add", "/datas/form/f1", "[\"t01\",[\"t02\"]]")),
            patch(op("add", "/datas/form/f1", "[[[[]]]]")),
            patch(op("add", "/datas/form/f1", "[null]")),
            patch(op("add", "/datas/form/f1", "\"t01\"")),
            patch(op("add", "/datas/form/f1", "null")),
            // entry values
            patch(op("add", "/datas/form/f1/-", "1")),
            patch(op("add", "/datas/form/f1/-", "[\"t01\"]")),
            patch(op("add", "/datas/form/f1/-", "{}")),
            patch(op("add", "/datas/form/f1/-", "null")),
            patch(op("replace", "/datas/form/f1/0", "true")),
            patch(op("add", "/datas/form/f1/-", "\"" + repeat('t', 256) + "\"")),
            patch(op("add", "/datas/form/f1/-", "\"\"")),
            patch(op("replace", "/datas/form/f1/0", "\"\"")),
            // tag ids and item ids inside values follow the path rules
            patch(op("add", "/datas/form/f1", "[\"\"]")),
            patch(op("add", "/datas/form/f1", "[\"t01\",\"\"]")),
            patch(op("add", "/datas/form/f1", "[\"" + repeat('t', 256) + "\"]")),
            patch(op("add", "/datas/form", "{\"a\":[\"\"]}")),
            patch(op("add", "/datas/form", "{\"a\":[\"" + repeat('t', 256) + "\"]}")),
            patch(op("add", "/datas/form", "{\"a/b\":[]}")),
            patch(op("add", "/datas/form", "{\"a~b\":[]}")),
            patch(op("add", "/datas/form", "{\"\":[]}")),
            patch(op("add", "/datas/form", "{\"" + seg256 + "\":[]}")),
            // tag list cap
            patch(op("add", "/datas/form/f1", tagIds(TaggingUtil.MAX_TAGS_PER_ITEM + 1))),
            patch(op("replace", "/datas/form/f1", tagIds(TaggingUtil.MAX_TAGS_PER_ITEM + 1))),
            patch(op("add", "/datas/form", "{\"a\":[],\"b\":" + tagIds(TaggingUtil.MAX_TAGS_PER_ITEM + 1) + "}")),
            patch(op("replace", "/datas/form", "{\"b\":" + tagIds(TaggingUtil.MAX_TAGS_PER_ITEM + 1) + "}")),
            // value presence
            patch(op("remove", "/labels/t01", "{}")),
            patch(op("remove", "/labels/t01", "null")),
            patch(op("remove", "/datas/form/f1/0", "\"t01\"")),
            patch(op("add", "/labels/t01")),
            patch(op("replace", "/datas/form/f1/0")),
            // one bad op rejects the whole batch
            patch(op("add", "/labels/ok", "{}"), op("move", "/labels/x"), op("remove", "/labels/ok")),
            // duplicate members, which json-patch and a lenient parser resolve differently
            "[{\"op\":\"remove\",\"path\":\"/labels/a\",\"op\":\"add\",\"value\":{\"color\":\"blue\"}}]",
            "[{\"op\":\"add\",\"path\":\"/labels/zz\",\"path\":\"/labels/a\",\"value\":{}}]",
            "[{\"op\":\"add\",\"path\":\"/labels/a\",\"value\":{},\"value\":{}}]",
            patch(op("add", "/labels/a", "{\"color\":\"red\",\"color\":\"blue\"}")),
            // trailing content after the array
            "[] junk",
            "[][]",
            "[] []",
            "[]]",
            patch(op("add", "/labels/a", "{}")) + " x",
            patch(op("add", "/labels/a", "{}")) + "{}",
        };
        for (String p : patches) {
            assertRejected(p);
        }

        // limits on the entry value and segment length are inclusive
        TaggingUtil.validatePatch(patch(op("add", "/datas/form/f1/-", "\"" + repeat('t', 255) + "\"")));
        TaggingUtil.validatePatch(patch(op("add", "/labels/" + repeat('a', 255), "{}")));
        TaggingUtil.validatePatch(patch(op("remove", "/datas/form/f1/123456789")));
        TaggingUtil.validatePatch(patch(op("add", "/datas/form/f1", "[\"" + repeat('t', 255) + "\"]")));
        TaggingUtil.validatePatch(patch(op("add", "/datas/form", "{\"" + repeat('a', 255) + "\":[\"" + repeat('t', 255) + "\"]}")));
        TaggingUtil.validatePatch(patch(op("add", "/datas/form/f1/-", "\"t\"")));
        // surrounding whitespace is not trailing content
        TaggingUtil.validatePatch(" " + patch(op("add", "/labels/a", "{}")) + "\n");

        // the tag list cap is inclusive
        TaggingUtil.validatePatch(patch(op("add", "/datas/form/f1", tagIds(TaggingUtil.MAX_TAGS_PER_ITEM))));
        TaggingUtil.validatePatch(patch(op("add", "/datas/form", "{\"a\":[],\"b\":" + tagIds(TaggingUtil.MAX_TAGS_PER_ITEM) + "}")));
        assertApplies(POPULATED, patch(op("add", "/datas/form/f1", tagIds(TaggingUtil.MAX_TAGS_PER_ITEM))));
        assertApplies(POPULATED, patch(op("replace", "/datas/form", "{\"b\":" + tagIds(TaggingUtil.MAX_TAGS_PER_ITEM) + "}")));
    }

    @Test
    public void rejectsTooManyOperations() throws Exception {
        List<String> ops = new ArrayList<String>();
        for (int i = 0; i < TaggingUtil.MAX_PATCH_OPERATIONS; i++) {
            ops.add("{\"op\":\"remove\",\"path\":\"/labels/a\"}");
        }
        Assertions.assertEquals(TaggingUtil.MAX_PATCH_OPERATIONS, TaggingUtil.validatePatch(patch(ops)).size());
        ops.add("{\"op\":\"remove\",\"path\":\"/labels/a\"}");
        assertRejected(patch(ops));
    }

    @Test
    public void rejectsTooLongPatch() throws Exception {
        String head = "[{\"op\":\"add\",\"path\":\"/labels/a\",\"value\":{\"label\":\"";
        String tail = "\"}}]";
        String atLimit = head + repeat('x', TaggingUtil.MAX_PATCH_LENGTH - head.length() - tail.length()) + tail;
        Assertions.assertEquals(TaggingUtil.MAX_PATCH_LENGTH, atLimit.length());
        TaggingUtil.validatePatch(atLimit);
        String overLimit = head + repeat('x', TaggingUtil.MAX_PATCH_LENGTH + 1 - head.length() - tail.length()) + tail;
        Assertions.assertEquals(TaggingUtil.MAX_PATCH_LENGTH + 1, overLimit.length());
        assertRejected(overLimit);
    }

    // --- 3. the issue's patches ------------------------------------------------------------------------------

    @Test
    public void rejectsTheIssuesCopyPatches() throws Exception {
        List<String> fromRoot = new ArrayList<String>();
        List<String> fromLabels = new ArrayList<String>();
        List<String> fromDatas = new ArrayList<String>();
        for (int i = 0; i < 6; i++) {
            fromRoot.add("{\"op\":\"copy\",\"from\":\"\",\"path\":\"/d" + i + "\"}");
            fromLabels.add("{\"op\":\"copy\",\"from\":\"/labels\",\"path\":\"/labels/d" + i + "\"}");
            fromDatas.add("{\"op\":\"copy\",\"from\":\"/datas\",\"path\":\"/datas/d" + i + "\"}");
        }
        assertRejected(patch(fromRoot));
        assertRejected(patch(fromLabels));
        assertRejected(patch(fromDatas));
    }

    // --- 4. apply failures -----------------------------------------------------------------------------------

    @Test
    public void applyFailuresMatchJsonPatch() throws Exception {
        // missing parents
        assertApplyFails(TaggingUtil.DEFAULT, patch(op("add", "/datas/api/API-1", "[]")));
        assertApplyFails(TaggingUtil.DEFAULT, patch(op("add", "/datas/form/missing/-", "\"t01\"")));
        assertApplyFails(TaggingUtil.DEFAULT, patch(op("add", "/datas/api/API-1/-", "\"t01\"")));
        // index beyond size (insert at size is allowed)
        assertApplies(POPULATED, patch(op("add", "/datas/form/hr_claim/2", "\"t01\"")));
        assertApplyFails(POPULATED, patch(op("add", "/datas/form/hr_claim/3", "\"t01\"")));
        // remove / replace of missing targets
        assertApplyFails(POPULATED, patch(op("remove", "/labels/missing")));
        assertApplyFails(POPULATED, patch(op("replace", "/labels/missing", "{}")));
        assertApplyFails(POPULATED, patch(op("remove", "/datas/form/missing")));
        assertApplyFails(POPULATED, patch(op("replace", "/datas/form/missing", "[]")));
        assertApplyFails(POPULATED, patch(op("replace", "/datas/missing", "{}")));
        assertApplyFails(POPULATED, patch(op("remove", "/datas/form/hr_claim/2")));
        assertApplyFails(POPULATED, patch(op("replace", "/datas/form/hr_claim/2", "\"t01\"")));
        assertApplyFails(POPULATED, patch(op("remove", "/datas/missing/x/0")));
        // the third op fails, so nothing from the first two is kept
        assertApplyFails(POPULATED, patch(
                op("add", "/labels/t09", "{\"color\":\"black\"}"),
                op("remove", "/datas/form/hr_leave/0"),
                op("remove", "/datas/form/hr_leave/0"),
                op("add", "/labels/t08", "{\"color\":\"sky\"}")));
        // a document without labels or datas
        assertApplyFails("{}", patch(op("add", "/labels/t01", "{}")));
        assertApplyFails("{}", patch(op("add", "/datas/form", "{}")));
        assertApplies("{\"labels\":{},\"datas\":{}}", patch(op("add", "/datas/form", "{}"), op("add", "/datas/form/f", "[]")));
    }

    @Test
    public void malformedStoredDefinitionFollowsJsonPatch() throws Exception {
        String malformed = "{\"labels\":{\"t01\":\"red\",\"t02\":[\"x\"]},\"datas\":{"
                + "\"form\":{\"obj\":{\"a\":\"t01\"},\"str\":\"t01\",\"num\":5,\"nul\":null,\"ok\":[\"t01\"]},"
                + "\"list\":[[\"t01\"],[\"t02\"]],"
                + "\"userview\":\"x\"}}";
        String[] patches = {
            // an object where an array is expected: '-' and indexes are member names
            patch(op("add", "/datas/form/obj/-", "\"t02\"")),
            patch(op("add", "/datas/form/obj/0", "\"t02\"")),
            patch(op("remove", "/datas/form/obj/0")),
            patch(op("replace", "/datas/form/obj/0", "\"t02\"")),
            // a scalar where an array is expected
            patch(op("add", "/datas/form/str/-", "\"t02\"")),
            patch(op("add", "/datas/form/str/0", "\"t02\"")),
            patch(op("remove", "/datas/form/str/0")),
            patch(op("add", "/datas/form/num/-", "\"t02\"")),
            patch(op("add", "/datas/form/nul/-", "\"t02\"")),
            patch(op("remove", "/datas/form/nul")),
            patch(op("replace", "/datas/form/nul", "[]")),
            // an array where an object is expected
            patch(op("add", "/datas/list/0", "[]")),
            patch(op("add", "/datas/list/2", "[]")),
            patch(op("add", "/datas/list/3", "[]")),
            patch(op("add", "/datas/list/x", "[]")),
            patch(op("add", "/datas/list/-", "[]")),
            patch(op("add", "/datas/list/00", "[]")),
            patch(op("add", "/datas/list/+1", "[]")),
            patch(op("remove", "/datas/list/1")),
            patch(op("remove", "/datas/list/2")),
            patch(op("remove", "/datas/list/+1")),
            patch(op("replace", "/datas/list/0", "[\"t09\"]")),
            patch(op("add", "/datas/list/0/-", "\"t09\"")),
            patch(op("add", "/datas/list/1/0", "\"t09\"")),
            patch(op("remove", "/datas/list/1/0")),
            patch(op("remove", "/datas/list/01/0")),
            patch(op("add", "/datas/list/+1/-", "\"t09\"")),
            // a scalar where an object is expected
            patch(op("add", "/datas/userview/v", "[]")),
            patch(op("remove", "/datas/userview/v")),
            patch(op("replace", "/labels/t02", "{}")),
        };
        for (String p : patches) {
            assertSameAsReference(malformed, p);
        }
        assertApplies(malformed, patches[0]);
        assertApplyFails(malformed, patches[4]);

        // stored JSON that is not an object
        assertSameAsReference("[]", patch(op("add", "/labels/t01", "{}")));
        assertSameAsReference("\"x\"", patch(op("add", "/labels/t01", "{}")));
        assertSameAsReference("null", patch(op("add", "/labels/t01", "{}")));
    }

    // --- 5. seeded differential test -------------------------------------------------------------------------

    private static final String[] TYPES = {"form", "list", "userview", "process", "api"};
    private static final String[] ITEMS = {"hr_leave", "hr_claim", "API-123", "process1"};
    private static final String[] TAGS = {"t01", "t02", "t03", "t1733212345678"};
    private static final String[] INDEXES = {"0", "1", "2", "3", "4", "-"};

    private static String pick(Random r, String[] values) {
        return values[r.nextInt(values.length)];
    }

    private static String tagArray(Random r, int max) {
        int n = r.nextInt(max + 1);
        List<String> tags = new ArrayList<String>();
        for (int i = 0; i < n; i++) {
            tags.add("\"" + pick(r, TAGS) + "\"");
        }
        return "[" + String.join(",", tags) + "]";
    }

    private static String typeObject(Random r) {
        List<String> members = new ArrayList<String>();
        for (String item : ITEMS) {
            if (r.nextInt(3) == 0) {
                members.add("\"" + item + "\":" + tagArray(r, 3));
            }
        }
        return "{" + String.join(",", members) + "}";
    }

    private static String labelObject(Random r) {
        if (r.nextBoolean()) {
            return "{\"color\":\"red\"}";
        }
        return "{\"label\":\"L" + r.nextInt(100) + "\",\"color\":\"blue\"}";
    }

    private static String randomDoc(Random r) {
        List<String> labels = new ArrayList<String>();
        for (String tag : TAGS) {
            if (r.nextInt(3) != 0) {
                labels.add("\"" + tag + "\":" + labelObject(r));
            }
        }
        List<String> datas = new ArrayList<String>();
        for (String type : TYPES) {
            if (r.nextInt(4) != 0) {
                List<String> items = new ArrayList<String>();
                for (String item : ITEMS) {
                    if (r.nextInt(3) != 0) {
                        items.add("\"" + item + "\":" + tagArray(r, 3));
                    }
                }
                datas.add("\"" + type + "\":{" + String.join(",", items) + "}");
            }
        }
        return "{\"labels\":{" + String.join(",", labels) + "},\"datas\":{" + String.join(",", datas) + "}}";
    }

    private static String randomOp(Random r) {
        String type = pick(r, TYPES);
        String item = pick(r, ITEMS);
        String tag = pick(r, TAGS);
        switch (r.nextInt(12)) {
            case 0:
                return op("add", "/labels/" + tag, labelObject(r));
            case 1:
                return op("remove", "/labels/" + tag);
            case 2:
                return op("replace", "/labels/" + tag, labelObject(r));
            case 3:
                return op(r.nextBoolean() ? "add" : "replace", "/datas/" + type, r.nextBoolean() ? "{}" : typeObject(r));
            case 4:
            case 5:
                return op(r.nextBoolean() ? "add" : "replace", "/datas/" + type + "/" + item, tagArray(r, 2));
            case 6:
                return op("remove", "/datas/" + type + "/" + item);
            case 7:
            case 8: {
                String index = pick(r, INDEXES);
                return op("add", "/datas/" + type + "/" + item + "/" + index, "\"" + tag + "\"");
            }
            case 9: {
                String index = pick(r, INDEXES);
                index = "-".equals(index) ? "0" : index;
                return op("replace", "/datas/" + type + "/" + item + "/" + index, "\"" + tag + "\"");
            }
            default: {
                String index = pick(r, INDEXES);
                index = "-".equals(index) ? "1" : index;
                return op("remove", "/datas/" + type + "/" + item + "/" + index);
            }
        }
    }

    @Test
    public void randomPatchesMatchJsonPatch() throws Exception {
        Random r = new Random(2549L);
        int cases = 4000;
        int applied = 0;
        int failed = 0;
        for (int c = 0; c < cases; c++) {
            String doc = randomDoc(r);
            // 1-20 ops, mostly short batches so that a good share applies cleanly
            double u = r.nextDouble();
            int n = 1 + (int) (20 * u * u * u);
            List<String> ops = new ArrayList<String>();
            for (int i = 0; i < n; i++) {
                ops.add(randomOp(r));
            }
            String p = patch(ops);
            TaggingUtil.validatePatch(p);
            if (assertSameAsReference(doc, p)) {
                applied++;
            } else {
                failed++;
            }
        }
        System.out.println("TaggingUtilPatchTest differential: " + cases + " cases, " + applied + " applied, " + failed + " failed in both");
        Assertions.assertTrue(applied >= cases / 5, "too few successful cases: " + applied);
        Assertions.assertTrue(failed >= cases / 5, "too few failing cases: " + failed);
    }

    // --- 6. size cap -----------------------------------------------------------------------------------------

    private static String labelsDoc(int count, int labelLength) throws Exception {
        String text = repeat('x', labelLength);
        StringBuilder sb = new StringBuilder("{\"labels\":{");
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("\"l").append(String.format("%05d", i)).append("\":{\"label\":\"").append(text).append("\"}");
        }
        sb.append("},\"datas\":{\"form\":{}}}");
        return OM.writerWithDefaultPrettyPrinter().writeValueAsString(OM.readTree(sb.toString()));
    }

    @Test
    public void definitionSizeCap() throws Exception {
        int labelLength = 1000;
        int one = labelsDoc(1, labelLength).length();
        int perLabel = labelsDoc(2, labelLength).length() - one;
        int underCount = (TaggingUtil.MAX_DEFINITION_LENGTH - 3000 - one) / perLabel;

        String under = labelsDoc(underCount, labelLength);
        Assertions.assertTrue(under.length() < TaggingUtil.MAX_DEFINITION_LENGTH);
        Assertions.assertTrue(under.length() > TaggingUtil.MAX_DEFINITION_LENGTH - 5000);

        // a small growth that stays under the cap is accepted
        String small = patch(op("add", "/labels/new", "{\"label\":\"x\"}"));
        Assertions.assertTrue(TaggingUtil.patchDefinition(under, small).length() > under.length());

        // growth past the cap is rejected
        String grow = patch(op("add", "/labels/big", "{\"label\":\"" + repeat('y', 10000) + "\"}"));
        try {
            TaggingUtil.patchDefinition(under, grow);
            Assertions.fail("expected the size cap to reject the patch");
        } catch (TaggingUtil.PatchRejectedException e) {
            assertNoPatchContent(e, grow);
        }

        // an oversized definition can still shrink, but not grow
        String over = labelsDoc(underCount + 10, labelLength);
        Assertions.assertTrue(over.length() > TaggingUtil.MAX_DEFINITION_LENGTH);
        String shrunk = TaggingUtil.patchDefinition(over, patch(op("remove", "/labels/l00000")));
        Assertions.assertTrue(shrunk.length() < over.length());
        Assertions.assertTrue(shrunk.length() > TaggingUtil.MAX_DEFINITION_LENGTH);
        try {
            TaggingUtil.patchDefinition(over, small);
            Assertions.fail("expected the size cap to reject the patch");
        } catch (TaggingUtil.PatchRejectedException e) {
            // expected
        }

        // a small definition grows freely
        Assertions.assertTrue(TaggingUtil.patchDefinition(TaggingUtil.DEFAULT, grow).length() > TaggingUtil.DEFAULT.length());
    }

    // --- 7. tag list cap -------------------------------------------------------------------------------------

    private static String itemDoc(int tags) throws Exception {
        return OM.writerWithDefaultPrettyPrinter().writeValueAsString(OM.readTree(
                "{\"labels\":{\"t01\":{\"color\":\"red\"}},\"datas\":{\"form\":{\"f1\":" + tagIds(tags) + ",\"f2\":[]}}}"));
    }

    private static void assertCapRejects(String doc, String patch) throws Exception {
        try {
            TaggingUtil.patchDefinition(doc, patch);
            Assertions.fail("expected the tag list cap to reject: " + abbreviate(patch));
        } catch (TaggingUtil.PatchRejectedException e) {
            assertNoPatchContent(e, patch);
        }
    }

    @Test
    public void tagListCap() throws Exception {
        int max = TaggingUtil.MAX_TAGS_PER_ITEM;
        String belowCap = itemDoc(max - 1);
        String atCap = itemDoc(max);
        String overCap = itemDoc(max + 1);

        // growing to the cap is accepted
        assertApplies(belowCap, patch(op("add", "/datas/form/f1/-", "\"t01\"")));
        assertApplies(belowCap, patch(op("add", "/datas/form/f1/0", "\"t01\"")));

        // growing past it is rejected, at any position, also when a later op would shrink it again
        assertCapRejects(atCap, patch(op("add", "/datas/form/f1/-", "\"t01\"")));
        assertCapRejects(atCap, patch(op("add", "/datas/form/f1/0", "\"t01\"")));
        assertCapRejects(atCap, patch(op("add", "/datas/form/f1/" + max, "\"t01\"")));
        assertCapRejects(belowCap, patch(op("add", "/datas/form/f1/-", "\"t01\""), op("add", "/datas/form/f1/-", "\"t02\"")));
        assertCapRejects(atCap, patch(op("add", "/datas/form/f1/-", "\"t01\""), op("remove", "/datas/form/f1/0")));
        assertCapRejects(atCap, patch(op("add", "/labels/t02", "{}"), op("add", "/datas/form/f1/-", "\"t02\"")));

        // other items, removes and replaces are not affected, so a list over the cap can still shrink
        assertApplies(atCap, patch(op("add", "/datas/form/f2/-", "\"t01\"")));
        assertApplies(atCap, patch(op("remove", "/datas/form/f1/0")));
        assertApplies(atCap, patch(op("replace", "/datas/form/f1/0", "\"t01\"")));
        assertApplies(overCap, patch(op("remove", "/datas/form/f1/" + max)));
        assertApplies(overCap, patch(op("replace", "/datas/form/f1/0", "\"t01\"")));
        assertApplies(overCap, patch(op("remove", "/datas/form/f1")));
        assertApplies(overCap, patch(op("replace", "/datas/form/f1", "[]")));
        assertCapRejects(overCap, patch(op("add", "/datas/form/f1/-", "\"t01\"")));
    }

    // --- 8. updateDefinitionWithPatch ------------------------------------------------------------------------

    /** A BuilderDefinitionDao that holds at most one row and records every call. */
    private static class RecordingDao implements InvocationHandler {
        final List<String> calls = new ArrayList<String>();
        final List<BuilderDefinition> saved = new ArrayList<BuilderDefinition>();
        final List<String> savedJson = new ArrayList<String>();
        final BuilderDefinition row;

        RecordingDao(String storedJson) {
            if (storedJson != null) {
                row = new BuilderDefinition();
                row.setId(TaggingUtil.ID);
                row.setType("internal");
                row.setName("Tagging");
                row.setJson(storedJson);
            } else {
                row = null;
            }
        }

        BuilderDefinitionDao dao() {
            return (BuilderDefinitionDao) Proxy.newProxyInstance(BuilderDefinitionDao.class.getClassLoader(),
                    new Class<?>[] {BuilderDefinitionDao.class}, this);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if (method.getDeclaringClass() == Object.class) {
                if ("equals".equals(name)) {
                    return proxy == args[0];
                } else if ("hashCode".equals(name)) {
                    return System.identityHashCode(proxy);
                }
                return "RecordingDao";
            }
            calls.add(name);
            if ("loadById".equals(name)) {
                Assertions.assertEquals(TaggingUtil.ID, args[0]);
                return row;
            } else if ("add".equals(name) || "update".equals(name)) {
                BuilderDefinition def = (BuilderDefinition) args[0];
                saved.add(def);
                savedJson.add(def.getJson());
                return Boolean.TRUE;
            }
            throw new UnsupportedOperationException(name);
        }
    }

    private static AppDefinition appDefinition() {
        AppDefinition appDef = new AppDefinition();
        appDef.setAppId("app");
        appDef.setVersion(1L);
        return appDef;
    }

    private static void assertUpdateRejected(AppDefinition appDef, RecordingDao recorder, String patch, String... expectedCalls) {
        try {
            TaggingUtil.updateDefinitionWithPatch(appDef, patch, recorder.dao());
            Assertions.fail("expected a rejection: " + abbreviate(patch));
        } catch (TaggingUtil.PatchRejectedException e) {
            assertNoPatchContent(e, patch);
        }
        Assertions.assertEquals(Arrays.asList(expectedCalls), recorder.calls);
        Assertions.assertTrue(recorder.saved.isEmpty());
    }

    @Test
    public void updateRejectsInvalidPatchBeforeTheDao() throws Exception {
        String copyFromRoot = patch("{\"op\":\"copy\",\"from\":\"\",\"path\":\"/d0\"}");
        RecordingDao recorder = new RecordingDao(TaggingUtil.DEFAULT);
        assertUpdateRejected(appDefinition(), recorder, copyFromRoot);
        Assertions.assertEquals(TaggingUtil.DEFAULT, recorder.row.getJson());

        // an unknown app or version gives a null app definition; the rejection must still be a rejection
        assertUpdateRejected(null, new RecordingDao(TaggingUtil.DEFAULT), copyFromRoot);
        assertUpdateRejected(null, new RecordingDao(null), null);
    }

    @Test
    public void updateRejectsSizeCapWithoutSaving() throws Exception {
        int labelLength = 1000;
        int one = labelsDoc(1, labelLength).length();
        int perLabel = labelsDoc(2, labelLength).length() - one;
        String nearCap = labelsDoc((TaggingUtil.MAX_DEFINITION_LENGTH - 3000 - one) / perLabel, labelLength);
        String grow = patch(op("add", "/labels/big", "{\"label\":\"" + repeat('y', 10000) + "\"}"));

        RecordingDao recorder = new RecordingDao(nearCap);
        assertUpdateRejected(appDefinition(), recorder, grow, "loadById");
        Assertions.assertEquals(nearCap, recorder.row.getJson());
    }

    @Test
    public void updateRejectsTagListCapWithoutSaving() throws Exception {
        String atCap = itemDoc(TaggingUtil.MAX_TAGS_PER_ITEM);
        RecordingDao recorder = new RecordingDao(atCap);
        assertUpdateRejected(appDefinition(), recorder, patch(op("add", "/datas/form/f1/-", "\"t01\"")), "loadById");
        Assertions.assertEquals(atCap, recorder.row.getJson());
    }

    @Test
    public void updateKeepsTheRowWhenApplyFails() throws Exception {
        String stored = itemDoc(2);
        RecordingDao recorder = new RecordingDao(stored);
        String stale = patch(op("add", "/labels/t02", "{}"), op("remove", "/labels/missing"));
        String result = TaggingUtil.updateDefinitionWithPatch(appDefinition(), stale, recorder.dao());
        Assertions.assertEquals(Arrays.asList("loadById", "update"), recorder.calls);
        Assertions.assertSame(recorder.row, recorder.saved.get(0));
        Assertions.assertEquals(stored, recorder.savedJson.get(0));
        Assertions.assertEquals(stored, result);
    }

    @Test
    public void updateSavesThePatchedRow() throws Exception {
        String stored = itemDoc(2);
        RecordingDao recorder = new RecordingDao(stored);
        String p = patch(op("add", "/datas/form/f2/-", "\"t01\""), op("remove", "/datas/form/f1/0"));
        String expected = TaggingUtil.patchDefinition(stored, p);
        Assertions.assertNotEquals(stored, expected);
        String result = TaggingUtil.updateDefinitionWithPatch(appDefinition(), p, recorder.dao());
        Assertions.assertEquals(Arrays.asList("loadById", "update"), recorder.calls);
        Assertions.assertSame(recorder.row, recorder.saved.get(0));
        Assertions.assertEquals(expected, recorder.savedJson.get(0));
        Assertions.assertEquals(expected, result);
    }

    @Test
    public void updateAddsTheFirstRow() throws Exception {
        AppDefinition appDef = appDefinition();
        RecordingDao recorder = new RecordingDao(null);
        String p = patch(op("add", "/labels/t11", "{\"label\":\"New\",\"color\":\"red\"}"));
        String expected = TaggingUtil.patchDefinition(TaggingUtil.DEFAULT, p);
        String result = TaggingUtil.updateDefinitionWithPatch(appDef, p, recorder.dao());
        Assertions.assertEquals(Arrays.asList("loadById", "add"), recorder.calls);
        BuilderDefinition added = recorder.saved.get(0);
        Assertions.assertEquals(TaggingUtil.ID, added.getId());
        Assertions.assertEquals("internal", added.getType());
        Assertions.assertEquals("Tagging", added.getName());
        Assertions.assertSame(appDef, added.getAppDefinition());
        Assertions.assertNotNull(added.getDateCreated());
        Assertions.assertEquals(expected, recorder.savedJson.get(0));
        Assertions.assertEquals(expected, result);
    }

    // --- 9. scale --------------------------------------------------------------------------------------------

    private static String bigDoc(int items) throws Exception {
        StringBuilder sb = new StringBuilder("{\"labels\":{\"t01\":{\"color\":\"red\"},\"t02\":{\"label\":\"Keep\",\"color\":\"blue\"}},\"datas\":{");
        int perType = items / TYPES.length;
        for (int t = 0; t < TYPES.length; t++) {
            if (t > 0) {
                sb.append(',');
            }
            sb.append('"').append(TYPES[t]).append("\":{");
            for (int i = 0; i < perType; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append('"').append(TYPES[t]).append("_hr_leave_application_").append(i).append("\":[\"t01\",\"t02\"]");
            }
            sb.append('}');
        }
        sb.append("}}");
        return OM.writerWithDefaultPrettyPrinter().writeValueAsString(OM.readTree(sb.toString()));
    }

    private static String deleteTagPatch(int items) {
        List<String> ops = new ArrayList<String>();
        int perType = items / TYPES.length;
        for (String type : TYPES) {
            for (int i = 0; i < perType; i++) {
                ops.add(op("remove", "/datas/" + type + "/" + type + "_hr_leave_application_" + i + "/0"));
            }
        }
        ops.add(op("remove", "/labels/t01"));
        return patch(ops);
    }

    @Test
    public void deleteTagAcrossManyItems() throws Exception {
        String smallDoc = bigDoc(2000);
        String smallPatch = deleteTagPatch(2000);
        Assertions.assertEquals(2001, TaggingUtil.validatePatch(smallPatch).size());
        assertApplies(smallDoc, smallPatch);

        String doc = bigDoc(20000);
        String p = deleteTagPatch(20000);
        Assertions.assertTrue(p.length() <= TaggingUtil.MAX_PATCH_LENGTH);
        Assertions.assertEquals(20001, TaggingUtil.validatePatch(p).size());
        long start = System.nanoTime();
        String result = TaggingUtil.patchDefinition(doc, p);
        long elapsedMs = (System.nanoTime() - start) / 1000000L;
        System.out.println("TaggingUtilPatchTest scale: 20,000 items, " + doc.length() + " chars, 20,001 ops ("
                + p.length() + " chars) applied in " + elapsedMs + " ms");

        JsonNode patched = OM.readTree(result);
        Assertions.assertFalse(patched.get("labels").has("t01"));
        Assertions.assertTrue(patched.get("labels").has("t02"));
        for (String type : TYPES) {
            JsonNode items = patched.get("datas").get(type);
            Assertions.assertEquals(20000 / TYPES.length, items.size());
            JsonNode first = items.get(type + "_hr_leave_application_0");
            Assertions.assertEquals(1, first.size());
            Assertions.assertEquals("t02", first.get(0).textValue());
        }
    }
}
