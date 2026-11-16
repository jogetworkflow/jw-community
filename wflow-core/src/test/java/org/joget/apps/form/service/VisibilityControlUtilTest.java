package org.joget.apps.form.service;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.io.IOUtils;
import org.joget.apps.form.lib.TextField;
import org.joget.apps.form.model.Element;
import org.joget.apps.form.model.Form;
import org.joget.apps.form.model.FormData;
import org.joget.apps.form.model.Section;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public class VisibilityControlUtilTest {

    @Test
    public void testMigratedRuleWithDuplicateNestedControlDoesNotRecurse() {
        FormData formData = new FormData();
        formData.addRequestParameterValues("control", new String[]{"show"});

        TextField nestedControl = textField("control");
        Section controlledSection = section("section1", nestedControl);
        controlledSection.setProperty("visibility_rules", appliedRules("rule1"));

        Section otherSection = section("section2", textField("control"));

        Form form = form("form1", controlledSection, otherSection);
        form.setProperty("visibility_rules", Arrays.asList(
                rule("rule1", "Migrated Section Rule", "control", "show", "", "", "")));

        Map<String, Element> controlElements = new HashMap<String, Element>();
        Collection<Map<String, String>> rules = VisibilityControlUtil.parseVisibilityRules(
                controlledSection, formData, controlElements);

        Assertions.assertEquals(1, rules.size(), "The migrated rule should still be parsed after the re-entrancy guard returns.");
        Assertions.assertTrue(controlElements.containsKey("control"), "The duplicated control field should be resolved for runtime evaluation.");
        Assertions.assertTrue(VisibilityControlUtil.evaluateVisibilityRules(rules, controlElements, formData), "The migrated visibility rule should evaluate normally.");
    }

    @Test
    public void testMultipleAppliedMigratedRulesAreCombinedWithOr() {
        FormData formData = new FormData();
        formData.addRequestParameterValues("control1", new String[]{"no"});
        formData.addRequestParameterValues("control2", new String[]{"yes"});

        TextField target = textField("target");
        target.setProperty("visibility_rules", appliedRules("rule1", "rule2"));

        Form form = form("form1", section("section1", textField("control1"), textField("control2"), target));
        form.setProperty("visibility_rules", Arrays.asList(
                rule("rule1", "First Rule", "control1", "yes", "", "", ""),
                rule("rule2", "Second Rule", "control2", "yes", "", "", "")));

        Map<String, Element> controlElements = new HashMap<String, Element>();
        Collection<Map<String, String>> rules = VisibilityControlUtil.parseVisibilityRules(
                target, formData, controlElements);
        List<Map<String, String>> ruleList = new ArrayList<Map<String, String>>(rules);

        Assertions.assertEquals(2, ruleList.size());
        Assertions.assertEquals("", ruleList.get(0).get("join"));
        Assertions.assertEquals("or", ruleList.get(1).get("join"), "Different migrated rules applied to one element should be OR-ed.");
        Assertions.assertTrue(VisibilityControlUtil.evaluateVisibilityRules(rules, controlElements, formData), "Second rule match should make the target visible even when the first rule is false.");
    }

    @Test
    public void testGroupedAppliedRulesAreCombinedWithOrAtOpeningGroup() {
        FormData formData = new FormData();
        formData.addRequestParameterValues("control1", new String[]{"no"});
        formData.addRequestParameterValues("control2", new String[]{"yes"});

        TextField target = textField("target");
        target.setProperty("visibility_rules", appliedRules("rule1", "rule2"));

        Form form = form("form1", section("section1", textField("control1"), textField("control2"), target));
        form.setProperty("visibility_rules", Arrays.asList(
                rule("rule1", "First Rule", "control1", "yes", "", "", ""),
                rule("rule2", "Grouped Rule", "(;control2;)", ";yes;", ";;", ";;", ";;")));

        Map<String, Element> controlElements = new HashMap<String, Element>();
        Collection<Map<String, String>> rules = VisibilityControlUtil.parseVisibilityRules(
                target, formData, controlElements);
        List<Map<String, String>> ruleList = new ArrayList<Map<String, String>>(rules);

        Assertions.assertEquals(4, ruleList.size());
        Assertions.assertEquals("(", ruleList.get(1).get("field"));
        Assertions.assertEquals("or", ruleList.get(1).get("join"), "A grouped rule must be OR-ed at its opening parenthesis.");
        Assertions.assertTrue(VisibilityControlUtil.evaluateVisibilityRules(rules, controlElements, formData), "The matching grouped rule should make the target visible.");
    }

    @Test
    public void testSectionLegacyAndMigratedRulesAreCombinedWithOr() {
        FormData formData = new FormData();
        formData.addRequestParameterValues("legacyControl", new String[]{"hide"});
        formData.addRequestParameterValues("migratedControl", new String[]{"show"});

        Section section = section("section1", textField("legacyControl"), textField("migratedControl"));
        section.setProperty("visibilityControl", "legacyControl");
        section.setProperty("visibilityValue", "show");
        section.setProperty("regex", "");
        section.setProperty("join", "");
        section.setProperty("reverse", "");
        section.setProperty("visibility_rules", appliedRules("rule1"));

        Form form = form("form1", section);
        form.setProperty("visibility_rules", Arrays.asList(
                rule("rule1", "Migrated Rule", "migratedControl", "show", "", "", "")));

        Map<String, Element> controlElements = new HashMap<String, Element>();
        Collection<Map<String, String>> rules = VisibilityControlUtil.parseVisibilityRules(
                section, formData, controlElements);
        List<Map<String, String>> ruleList = new ArrayList<Map<String, String>>(rules);

        Assertions.assertEquals("(", ruleList.get(0).get("field"), "Legacy section rules should be grouped before migrated rules.");
        Assertions.assertEquals("or", ruleList.get(3).get("join"), "Migrated section rules should be OR-ed with the legacy section rule group.");
        Assertions.assertTrue(VisibilityControlUtil.evaluateVisibilityRules(rules, controlElements, formData), "A matching migrated rule should show the section even when its legacy rule is false.");
    }

    @Test
    public void testAppliedRuleJsonStringIsSupported() {
        FormData formData = new FormData();
        formData.addRequestParameterValues("control", new String[]{"show"});

        TextField target = textField("target");
        target.setProperty("visibility_rules", "{\"rule1\":true}");

        Form form = form("form1", section("section1", textField("control"), target));
        form.setProperty("visibility_rules", Arrays.asList(
                rule("rule1", "Migrated Rule", "control", "show", "", "", "")));

        Map<String, Element> controlElements = new HashMap<String, Element>();
        Collection<Map<String, String>> rules = VisibilityControlUtil.parseVisibilityRules(
                target, formData, controlElements);

        Assertions.assertEquals(1, rules.size());
        Assertions.assertTrue(VisibilityControlUtil.evaluateVisibilityRules(rules, controlElements, formData));
    }

    @Test
    public void testMalformedAppliedRuleJsonIsIgnoredAndParsingGuardIsReleased() {
        FormData formData = new FormData();
        formData.addRequestParameterValues("control", new String[]{"show"});

        TextField target = textField("target");
        target.setProperty("visibility_rules", "{not-json");

        Form form = form("form1", section("section1", textField("control"), target));
        form.setProperty("visibility_rules", Arrays.asList(
                rule("rule1", "Migrated Rule", "control", "show", "", "", "")));

        Map<String, Element> controlElements = new HashMap<String, Element>();
        Collection<Map<String, String>> malformedRules = VisibilityControlUtil.parseVisibilityRules(
                target, formData, controlElements);

        Assertions.assertTrue(malformedRules.isEmpty(), "Malformed applied-rule JSON should not break form rendering.");
        Assertions.assertTrue(VisibilityControlUtil.evaluateVisibilityRules(malformedRules, controlElements, formData), "An ignored rule set should leave the element visible.");

        target.setProperty("visibility_rules", "{\"rule1\":true}");
        Collection<Map<String, String>> validRules = VisibilityControlUtil.parseVisibilityRules(
                target, formData, controlElements);

        Assertions.assertEquals(1, validRules.size(), "Parsing must work again after an earlier malformed value.");
        Assertions.assertTrue(VisibilityControlUtil.evaluateVisibilityRules(validRules, controlElements, formData));
    }

    @Test
    public void testFalseAndUnknownAppliedRuleKeysAreIgnored() {
        FormData formData = new FormData();
        TextField target = textField("target");
        Map<String, Object> applied = appliedRules("unknown");
        applied.put("rule1", false);
        applied.put("rule2", "false");
        target.setProperty("visibility_rules", applied);

        Form form = form("form1", section("section1", textField("control"), target));
        form.setProperty("visibility_rules", Arrays.asList(
                rule("rule1", "First Rule", "control", "show", "", "", ""),
                rule("rule2", "Second Rule", "control", "show", "", "", "")));

        Collection<Map<String, String>> rules = VisibilityControlUtil.parseVisibilityRules(
                target, formData, new HashMap<String, Element>());

        Assertions.assertTrue(rules.isEmpty(), "False and deleted rule references must not create conditions.");
    }

    @Test
    public void testFormRuleObjectArrayIsSupported() {
        FormData formData = new FormData();
        formData.addRequestParameterValues("control", new String[]{"show"});

        TextField target = textField("target");
        target.setProperty("visibility_rules", appliedRules("rule1"));

        Form form = form("form1", section("section1", textField("control"), target));
        form.setProperty("visibility_rules", new Object[]{
            "invalid entry",
            rule("rule1", "Migrated Rule", "control", "show", "", "", "")
        });

        Map<String, Element> controlElements = new HashMap<String, Element>();
        Collection<Map<String, String>> rules = VisibilityControlUtil.parseVisibilityRules(
                target, formData, controlElements);

        Assertions.assertEquals(1, rules.size(), "Object-array form properties should retain valid map entries.");
        Assertions.assertTrue(VisibilityControlUtil.evaluateVisibilityRules(rules, controlElements, formData));
    }

    @Test
    public void testFormRuleCollectionIgnoresInvalidEntries() {
        FormData formData = new FormData();
        formData.addRequestParameterValues("control", new String[]{"show"});

        TextField target = textField("target");
        target.setProperty("visibility_rules", appliedRules("rule1"));

        Form form = form("form1", section("section1", textField("control"), target));
        List<Object> storedRules = new ArrayList<Object>();
        storedRules.add(null);
        storedRules.add("invalid entry");
        storedRules.add(rule("rule1", "Migrated Rule", "control", "show", "", "", ""));
        form.setProperty("visibility_rules", storedRules);

        Map<String, Element> controlElements = new HashMap<String, Element>();
        Collection<Map<String, String>> rules = VisibilityControlUtil.parseVisibilityRules(
                target, formData, controlElements);

        Assertions.assertEquals(1, rules.size(), "Collection-backed form properties should skip malformed entries.");
        Assertions.assertTrue(VisibilityControlUtil.evaluateVisibilityRules(rules, controlElements, formData));
    }

    @Test
    public void testMigratedGroupedConditionsPreserveJoinsAndReverse() {
        FormData formData = new FormData();
        formData.addRequestParameterValues("control1", new String[]{"show"});
        formData.addRequestParameterValues("control2", new String[]{"safe"});

        TextField target = textField("target");
        target.setProperty("visibility_rules", appliedRules("rule1"));

        Form form = form("form1", section("section1",
                textField("control1"), textField("control2"), target));
        form.setProperty("visibility_rules", Arrays.asList(
                rule("rule1", "Grouped Rule",
                        "(;control1;control2;)",
                        ";show;blocked;",
                        ";;contains;",
                        ";;or;",
                        ";;true;")));

        Map<String, Element> controlElements = new HashMap<String, Element>();
        Collection<Map<String, String>> rules = VisibilityControlUtil.parseVisibilityRules(
                target, formData, controlElements);
        List<Map<String, String>> ruleList = new ArrayList<Map<String, String>>(rules);

        Assertions.assertEquals(4, ruleList.size());
        Assertions.assertEquals("(", ruleList.get(0).get("field"));
        Assertions.assertEquals("or", ruleList.get(2).get("join"));
        Assertions.assertEquals("true", ruleList.get(2).get("reverse"));
        Assertions.assertEquals(")", ruleList.get(3).get("field"));
        Assertions.assertTrue(VisibilityControlUtil.evaluateVisibilityRules(rules, controlElements, formData), "show OR NOT contains(blocked) should match.");

        formData.addRequestParameterValues("control1", new String[]{"hide"});
        formData.addRequestParameterValues("control2", new String[]{"blocked value"});
        Assertions.assertFalse(VisibilityControlUtil.evaluateVisibilityRules(rules, controlElements, formData), "hide OR NOT contains(blocked) should not match.");
    }

    @Test
    public void testMissingControlFieldDoesNotFailEvaluation() {
        FormData formData = new FormData();
        TextField target = textField("target");
        target.setProperty("visibility_rules", appliedRules("rule1"));

        Form form = form("form1", section("section1", target));
        form.setProperty("visibility_rules", Arrays.asList(
                rule("rule1", "Broken Rule", "deletedControl", "show", "", "", "")));

        Map<String, Element> controlElements = new HashMap<String, Element>();
        Collection<Map<String, String>> rules = VisibilityControlUtil.parseVisibilityRules(
                target, formData, controlElements);

        Assertions.assertTrue(rules.isEmpty(), "A deleted control field should be skipped instead of producing invalid JavaScript.");
        Assertions.assertTrue(VisibilityControlUtil.evaluateVisibilityRules(rules, controlElements, formData));
    }

    @Test
    public void testMalformedRuleExpressionFailsClosed() {
        Collection<Map<String, String>> malformedRules = Arrays.asList(
                condition("(", "", "", "", ""));

        Assertions.assertFalse(VisibilityControlUtil.evaluateVisibilityRules(malformedRules,
                        new HashMap<String, Element>(), new FormData()),
                "A malformed expression should hide the element.");
    }

    @Test
    public void testEmptyGroupFailsClosedAndIsSentToTheClient() {
        Collection<Map<String, String>> emptyGroupRules = Arrays.asList(
                condition("(", "", "", "", ""),
                condition(")", "", "", "", ""));

        Assertions.assertFalse(VisibilityControlUtil.evaluateVisibilityRules(emptyGroupRules,
                        new HashMap<String, Element>(), new FormData()),
                "An empty group left after a control field is deleted must fail closed.");
        Assertions.assertNotNull(VisibilityControlUtil.toJson(emptyGroupRules), "The same invalid expression must be sent to the client monitor.");
    }

    @Test
    public void testExcessivelyNestedRuleExpressionFailsClosedBeforeRhinoParsing() {
        List<Map<String, String>> deeplyNestedRules = new ArrayList<Map<String, String>>();
        for (int i = 0; i < 1000; i++) {
            deeplyNestedRules.add(condition("(", "", "", "", ""));
        }
        deeplyNestedRules.add(condition("missingControl", "", "", "", ""));
        for (int i = 0; i < 1000; i++) {
            deeplyNestedRules.add(condition(")", "", "", "", ""));
        }

        Assertions.assertFalse(VisibilityControlUtil.evaluateVisibilityRules(
                        deeplyNestedRules, new HashMap<String, Element>(), new FormData()),
                "Unsafe nesting should be rejected without overflowing Rhino's parser stack.");
    }

    @Test
    public void testVisibilityMetadataHelpersSupportLegacyAndMigratedFormats() {
        TextField element = textField("target");
        Assertions.assertFalse(VisibilityControlUtil.hasVisibilityControl(element));
        Assertions.assertNull(VisibilityControlUtil.toJson(new ArrayList<Map<String, String>>()));

        element.setProperty("visibilityControl", "legacyControl");
        Assertions.assertTrue(VisibilityControlUtil.hasVisibilityControl(element));

        element.setProperty("visibilityControl", "");
        element.setProperty("visibility_rules", appliedRules("rule1"));
        Assertions.assertTrue(VisibilityControlUtil.hasVisibilityControl(element));

        List<Map<String, String>> rules = Arrays.asList(
                condition("control", "show", "", "", ""));
        String json = VisibilityControlUtil.toJson(rules);
        Assertions.assertNotNull(json);
        Assertions.assertTrue(json.contains("\"rules\""));
        Assertions.assertTrue(json.contains("\"field\":\"control\""));
    }

    @Test
    public void testParsingGuardBlocksReentrantCallWithoutCorruptingOuterMarker() {
        FormData formData = new FormData();
        formData.addRequestParameterValues("control", new String[]{"show"});

        TextField target = textField("target");
        target.setProperty("visibility_rules", appliedRules("rule1"));

        Form form = form("form1", section("section1", textField("control"), target));
        form.setProperty("visibility_rules", Arrays.asList(
                rule("rule1", "Migrated Rule", "control", "show", "", "", "")));

        // Simulate the outer parse having already marked this element as in progress.
        Assertions.assertTrue(formData.addVisibilityRulesParsingInProgress(target), "The outer parse owns the in-progress marker.");

        Collection<Map<String, String>> reentrant = VisibilityControlUtil.parseVisibilityRules(
                target, formData, new HashMap<String, Element>());
        Assertions.assertTrue(reentrant.isEmpty(), "A re-entrant parse of the same element must break the cycle with an empty result.");

        // The blocked re-entrant call must NOT release the marker owned by the outer parse.
        Assertions.assertFalse(formData.addVisibilityRulesParsingInProgress(target), "Re-entrant guard must leave the outer parse's marker in place.");

        // Once the outer parse releases the marker, a fresh parse works normally.
        formData.removeVisibilityRulesParsingInProgress(target);
        Map<String, Element> controlElements = new HashMap<String, Element>();
        Collection<Map<String, String>> rules = VisibilityControlUtil.parseVisibilityRules(
                target, formData, controlElements);
        Assertions.assertEquals(1, rules.size(), "After the guard is released the element parses normally.");
        Assertions.assertTrue(VisibilityControlUtil.evaluateVisibilityRules(rules, controlElements, formData), "The released element evaluates its rule normally.");
    }

    @Test
    public void testSectionPropertyOptionsKeepVisibilitySummaryHook() throws Exception {
        String sectionJson = readResource("/properties/form/section.json");
        String sectionVisibilityEditor = readResource("/properties/form/sectionVisibilityEditor.js");

        Assertions.assertTrue(sectionJson.contains("sectionVisibilitySummary"));
        Assertions.assertTrue(sectionJson.contains("/web/json/app[APP_PATH]/plugin/org.joget.apps.form.model.Section/service"));
        Assertions.assertTrue(sectionVisibilityEditor.contains("isSectionVisibilitySummary"));
        Assertions.assertTrue(sectionVisibilityEditor.contains("renderSectionVisibilitySummaryField"));
        Assertions.assertTrue(sectionVisibilityEditor.contains("openVisibilityRule"));
    }

    private Form form(String id, Element... children) {
        Form form = new Form();
        form.setProperty(FormUtil.PROPERTY_ID, id);
        form.setChildren(Arrays.asList(children));
        return form;
    }

    private Section section(String id, Element... children) {
        Section section = new Section();
        section.setProperty(FormUtil.PROPERTY_ID, id);
        section.setChildren(Arrays.asList(children));
        return section;
    }

    private TextField textField(String id) {
        TextField textField = new TextField();
        textField.setProperty(FormUtil.PROPERTY_ID, id);
        return textField;
    }

    private Map<String, Object> appliedRules(String... keys) {
        Map<String, Object> appliedRules = new HashMap<String, Object>();
        for (String key : keys) {
            appliedRules.put(key, true);
        }
        return appliedRules;
    }

    private Map<String, Object> rule(String key, String name, String control, String value,
            String regex, String join, String reverse) {
        Map<String, Object> rule = new HashMap<String, Object>();
        rule.put("visibility_key", key);
        rule.put("visibility_name", name);
        rule.put("visibilityControl", control);
        rule.put("visibilityValue", value);
        rule.put("regex", regex);
        rule.put("join", join);
        rule.put("reverse", reverse);
        return rule;
    }

    private Map<String, String> condition(String field, String value, String regex,
            String join, String reverse) {
        Map<String, String> condition = new HashMap<String, String>();
        condition.put("field", field);
        condition.put("value", value);
        condition.put("regex", regex);
        condition.put("join", join);
        condition.put("reverse", reverse);
        return condition;
    }

    private String readResource(String path) throws Exception {
        InputStream input = getClass().getResourceAsStream(path);
        Assertions.assertNotNull(input, "Missing test resource " + path);
        try {
            return IOUtils.toString(input, StandardCharsets.UTF_8);
        } finally {
            IOUtils.closeQuietly(input);
        }
    }
}
