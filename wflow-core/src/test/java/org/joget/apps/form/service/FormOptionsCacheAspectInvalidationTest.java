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
        return PREFIX + "org.joget.apps.form.lib.FormOptionsBinder::{\"formDefId\":\"" + formDefId + "\",\"labelColumn\":\"name\"}";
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
        assertTrue(FormOptionsCacheAspect.isKeyAffectedBySave(key("lbl"), PREFIX, "lbl", "lbl", resolver()));
    }

    @Test
    public void matchesOtherFormSharingTheSameTable() {
        assertTrue(FormOptionsCacheAspect.isKeyAffectedBySave(key("lbl2"), PREFIX, "lbl", "lbl", resolver()));
    }

    @Test
    public void ignoresFormOnDifferentTable() {
        assertFalse(FormOptionsCacheAspect.isKeyAffectedBySave(key("other"), PREFIX, "lbl", "lbl", resolver()));
    }

    @Test
    public void ignoresOtherAppKeys() {
        String otherApp = FormOptionsCacheAspect.buildCacheKeyPrefix("default", "app2") + "org.joget.apps.form.lib.FormOptionsBinder::{\"formDefId\":\"lbl\"}";
        assertFalse(FormOptionsCacheAspect.isKeyAffectedBySave(otherApp, PREFIX, "lbl", "lbl", resolver()));
    }

    @Test
    public void withoutTableNameOnlyExactFormMatches() {
        assertFalse(FormOptionsCacheAspect.isKeyAffectedBySave(key("lbl2"), PREFIX, "lbl", null, resolver()));
        assertTrue(FormOptionsCacheAspect.isKeyAffectedBySave(key("lbl"), PREFIX, "lbl", null, resolver()));
    }
}
