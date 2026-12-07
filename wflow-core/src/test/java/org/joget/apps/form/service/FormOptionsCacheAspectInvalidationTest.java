package org.joget.apps.form.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

public class FormOptionsCacheAspectInvalidationTest {

    // built by the same helper as the real cache keys, so the tests break if the key shape changes
    private static final String PREFIX = FormOptionsCacheAspect.buildCacheKeyPrefix("default", "app1");

    private static String key(String formDefId) {
        return key("1", formDefId);
    }

    private static String key(String version, String formDefId) {
        return PREFIX + version + "::org.joget.apps.form.lib.FormOptionsBinder::{\"formDefId\":\"" + formDefId + "\",\"labelColumn\":\"name\"}";
    }

    private static FormOptionsCacheAspect.TableNameResolver resolver() {
        final Map<String, String> tables = new HashMap<String, String>();
        tables.put("lbl", "lbl");
        tables.put("lbl2", "lbl");
        tables.put("other", "other_table");
        return new FormOptionsCacheAspect.TableNameResolver() {
            public String getTableName(String formDefId) {
                return tables.get(formDefId);
            }
        };
    }

    @Test
    public void matchesSavedForm() {
        assertTrue(FormOptionsCacheAspect.isKeyAffectedBySave(key("lbl"), PREFIX, "1", "lbl", "lbl", resolver()));
    }

    @Test
    public void matchesOtherFormSharingTheSameTable() {
        assertTrue(FormOptionsCacheAspect.isKeyAffectedBySave(key("lbl2"), PREFIX, "1", "lbl", "lbl", resolver()));
    }

    @Test
    public void ignoresFormOnDifferentTable() {
        assertFalse(FormOptionsCacheAspect.isKeyAffectedBySave(key("other"), PREFIX, "1", "lbl", "lbl", resolver()));
    }

    @Test
    public void ignoresOtherAppKeys() {
        String otherApp = FormOptionsCacheAspect.buildCacheKeyPrefix("default", "app2") + "1::org.joget.apps.form.lib.FormOptionsBinder::{\"formDefId\":\"lbl\"}";
        assertFalse(FormOptionsCacheAspect.isKeyAffectedBySave(otherApp, PREFIX, "1", "lbl", "lbl", resolver()));
    }

    @Test
    public void matchesTheSavedFormInEveryVersionOfTheApp() {
        assertTrue(FormOptionsCacheAspect.isKeyAffectedBySave(key("2", "lbl"), PREFIX, "1", "lbl", "lbl", resolver()));
    }

    @Test
    public void anotherVersionsKeyOnAnyFormIsAffected() {
        // the resolver only knows the saving version's forms; version 2 may map "other" to the saved table
        assertTrue(FormOptionsCacheAspect.isKeyAffectedBySave(key("2", "other"), PREFIX, "1", "lbl", "lbl", resolver()));
        assertFalse(FormOptionsCacheAspect.isKeyAffectedBySave(key("1", "other"), PREFIX, "1", "lbl", "lbl", resolver()));
    }

    @Test
    public void anotherVersionsKeyWithoutAFormIsNotAffected() {
        String jdbc = PREFIX + "2::org.joget.plugin.enterprise.JdbcOptionsBinder::{\"sql\":\"select 1\"}";
        assertFalse(FormOptionsCacheAspect.isKeyAffectedBySave(jdbc, PREFIX, "1", "lbl", "lbl", resolver()));
    }

    @Test
    public void propertyValueHoldingTheKeySeparatorStillMatchesByTable() {
        String key = PREFIX + "1::org.joget.apps.form.lib.FormOptionsBinder::{\"emptyLabel\":\"a::b\",\"formDefId\":\"lbl2\"}";
        assertTrue(FormOptionsCacheAspect.isKeyAffectedBySave(key, PREFIX, "1", "lbl", "lbl", resolver()));
    }

    @Test
    public void withoutTableNameOnlyExactFormMatches() {
        assertFalse(FormOptionsCacheAspect.isKeyAffectedBySave(key("lbl2"), PREFIX, "1", "lbl", null, resolver()));
        assertTrue(FormOptionsCacheAspect.isKeyAffectedBySave(key("lbl"), PREFIX, "1", "lbl", null, resolver()));
    }
}
