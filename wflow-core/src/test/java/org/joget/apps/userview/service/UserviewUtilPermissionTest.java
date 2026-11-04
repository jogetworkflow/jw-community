package org.joget.apps.userview.service;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.userview.model.Permission;
import org.joget.plugin.base.PluginManager;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.context.ApplicationContext;

import static org.mockito.Mockito.when;

/**
 * Resolution of userview permission_rules for a user who satisfies several rules: every satisfied rule is
 * evaluated, and each element takes the least restrictive outcome among them (accessible, then hidden, then denied)
 * whatever the order of the rules.
 */
public class UserviewUtilPermissionTest {

    /** A permission plugin with a fixed outcome, or one that fails to evaluate when the outcome is null */
    public static class FixedPermission extends Permission {
        protected final Boolean authorized;

        public FixedPermission(Boolean authorized) {
            this.authorized = authorized;
        }

        public boolean isAuthorize() {
            if (authorized == null) {
                throw new IllegalStateException("permission plugin failed");
            }
            return authorized;
        }

        public String getName() { return "FixedPermission"; }
        public String getVersion() { return "1.0"; }
        public String getDescription() { return ""; }
        public String getLabel() { return "Fixed Permission"; }
        public String getClassName() { return getClass().getName(); }
        public String getPropertyOptions() { return "[]"; }
    }

    /** A permission plugin that counts its evaluations and only authorizes the first given number of them */
    public static class CountingPermission extends FixedPermission {
        public static final AtomicInteger EVALUATIONS = new AtomicInteger();
        protected final int authorizedEvaluations;

        public CountingPermission(int authorizedEvaluations) {
            super(true);
            this.authorizedEvaluations = authorizedEvaluations;
        }

        @Override
        public boolean isAuthorize() {
            return EVALUATIONS.incrementAndGet() <= authorizedEvaluations;
        }
    }

    /**
     * Stubs the plugin manager so that the permission plugins "allow", "deny", "fail" and "count" (always authorizes)
     * are available
     */
    protected void stubPermissionPlugins(MockedStatic<AppUtil> appUtil) {
        ApplicationContext context = Mockito.mock(ApplicationContext.class);
        PluginManager pluginManager = Mockito.mock(PluginManager.class);
        when(context.getBean("pluginManager")).thenReturn(pluginManager);
        when(pluginManager.getPlugin("allow")).thenAnswer(i -> new FixedPermission(true));
        when(pluginManager.getPlugin("deny")).thenAnswer(i -> new FixedPermission(false));
        when(pluginManager.getPlugin("fail")).thenAnswer(i -> new FixedPermission(null));
        when(pluginManager.getPlugin("count")).thenAnswer(i -> new CountingPermission(Integer.MAX_VALUE));
        appUtil.when(AppUtil::getApplicationContext).thenReturn(context);
    }

    protected Set<String> keys(String... keys) {
        return new LinkedHashSet<String>(Arrays.asList(keys));
    }

    protected JSONObject json(String json) throws Exception {
        return new JSONObject(json.replace('\'', '"'));
    }

    protected Map<String, Object> pageComponentRules(Object... keyAndHidden) {
        Map<String, Object> rules = new HashMap<String, Object>();
        for (int i = 0; i < keyAndHidden.length; i += 2) {
            Map<String, Object> rule = new HashMap<String, Object>();
            rule.put("hidden", Boolean.TRUE.equals(keyAndHidden[i + 1]) ? "true" : "");
            rules.put((String) keyAndHidden[i], rule);
        }
        return rules;
    }

    @Test
    public void testMenuRuleResolutionDoesNotDependOnRuleOrder() throws Exception {
        JSONObject rules = json("{'D':{'permissionHidden':'','permissionDeny':'true'},'H':{'permissionHidden':'true','permissionDeny':''},'A':{'permissionHidden':'','permissionDeny':''}}");

        for (Set<String> order : Arrays.asList(keys("D", "H", "A"), keys("A", "H", "D"), keys("H", "A", "D"))) {
            Assert.assertSame(rules.getJSONObject("A"), UserviewUtil.resolveEffectiveRule(rules, order));
        }
        Assert.assertSame(rules.getJSONObject("H"), UserviewUtil.resolveEffectiveRule(rules, keys("D", "H")));
        Assert.assertSame(rules.getJSONObject("H"), UserviewUtil.resolveEffectiveRule(rules, keys("H", "D")));
        Assert.assertSame(rules.getJSONObject("D"), UserviewUtil.resolveEffectiveRule(rules, keys("D")));
    }

    @Test
    public void testCategoryRuleResolutionDoesNotDependOnRuleOrder() throws Exception {
        JSONObject rules = json("{'D':{'hide':'','permissionDeny':'true'},'H':{'hide':'yes','permissionDeny':''}}");

        Assert.assertSame(rules.getJSONObject("H"), UserviewUtil.resolveEffectiveRule(rules, keys("D", "H")));
        Assert.assertSame(rules.getJSONObject("H"), UserviewUtil.resolveEffectiveRule(rules, keys("H", "D")));
    }

    @Test
    public void testRuleWithoutOverrideAllowsTheElement() throws Exception {
        JSONObject rules = json("{'D':{'hide':'','permissionDeny':'true'}}");

        Assert.assertNull(UserviewUtil.resolveEffectiveRule(rules, keys("D", "X")));
        Assert.assertNull(UserviewUtil.resolveEffectiveRule((JSONObject) null, keys("D")));
    }

    @Test
    public void testValueThatIsNotARuleObjectIsNoOverrideInEitherOrder() throws Exception {
        JSONObject rules = json("{'D':{'permissionHidden':'','permissionDeny':'true'},'E':'','N':null}");

        for (Set<String> order : Arrays.asList(keys("D", "E"), keys("E", "D"), keys("D", "N"), keys("N", "D"))) {
            Assert.assertNull(UserviewUtil.resolveEffectiveRule(rules, order));
        }
        Assert.assertEquals(keys("E", "N"), UserviewUtil.getReachableKeys(rules, keys("D", "E", "N")));
    }

    @Test
    public void testCategoryIsAccessibleOnlyUnderRulesThatNeitherHideNorDenyIt() throws Exception {
        JSONObject rules = json("{'H':{'hide':'yes','permissionDeny':''},'D':{'hide':'','permissionDeny':'true'},'A':{'hide':'','permissionDeny':''},'E':{}}");

        Assert.assertEquals(keys("A", "E", "X"), UserviewUtil.getAccessibleKeys(rules, keys("H", "D", "A", "E", "X")));
        Assert.assertTrue(UserviewUtil.isRuleAccessible(null));
        Assert.assertTrue(UserviewUtil.isRuleAccessible(rules.getJSONObject("A")));
        Assert.assertFalse(UserviewUtil.isRuleAccessible(json("{'permissionHidden':'true','permissionDeny':''}")));
        Assert.assertFalse(UserviewUtil.isRuleAccessible(rules.getJSONObject("D")));
    }

    @Test
    public void testPageComponentIsHiddenOnlyWhenEveryRuleHidesIt() {
        Map<String, Object> rules = pageComponentRules("A", true, "B", false);

        Assert.assertEquals("", UserviewUtil.resolveEffectiveRule(rules, keys("A", "B")).get("hidden"));
        Assert.assertEquals("", UserviewUtil.resolveEffectiveRule(rules, keys("B", "A")).get("hidden"));
        Assert.assertEquals("true", UserviewUtil.resolveEffectiveRule(rules, keys("A")).get("hidden"));
        Assert.assertNull(UserviewUtil.resolveEffectiveRule(rules, keys("A", "X")));
    }

    @Test
    public void testElementIsReachableUnderEveryRuleThatDoesNotDenyIt() throws Exception {
        JSONObject rules = json("{'D':{'permissionHidden':'','permissionDeny':'true'},'H':{'permissionHidden':'true','permissionDeny':''},'A':{}}");

        Assert.assertEquals(keys("H", "A", "X"), UserviewUtil.getReachableKeys(rules, keys("D", "H", "A", "X")));
        Assert.assertEquals(keys(), UserviewUtil.getReachableKeys(rules, keys("D")));
    }

    @Test
    public void testCategoryIsNotReachableUnderRuleWhosePermissionPluginDoesNotAuthorize() throws Exception {
        try (MockedStatic<AppUtil> appUtil = Mockito.mockStatic(AppUtil.class)) {
            stubPermissionPlugins(appUtil);
            JSONObject rules = json("{'P':{'hide':'','permissionDeny':'','permission':{'className':'deny'}},"
                    + "'F':{'hide':'','permissionDeny':'','permission':{'className':'fail'}},"
                    + "'Y':{'hide':'yes','permissionDeny':'','permission':{'className':'allow'}},"
                    + "'N':{'hide':'','permissionDeny':'','permission':{'className':''}},"
                    + "'D':{'hide':'','permissionDeny':'true'},'A':{'hide':'','permissionDeny':''}}");

            Assert.assertEquals(keys("Y", "N", "A", "X"), UserviewUtil.getReachableKeys(rules, keys("P", "F", "Y", "N", "D", "A", "X"), new HashMap(), null));
            Assert.assertEquals(keys("A"), UserviewUtil.getReachableKeys(rules, keys("A", "P"), new HashMap(), null));
            Assert.assertEquals(keys("A"), UserviewUtil.getReachableKeys(rules, keys("P", "A"), new HashMap(), null));
            Assert.assertEquals(keys(), UserviewUtil.getReachableKeys(rules, keys("P", "F", "D"), new HashMap(), null));
        }
    }

    @Test
    public void testHiddenCategoryRuleIsChosenOverRuleWhosePermissionPluginDoesNotAuthorize() throws Exception {
        try (MockedStatic<AppUtil> appUtil = Mockito.mockStatic(AppUtil.class)) {
            stubPermissionPlugins(appUtil);
            JSONObject rules = json("{'P':{'hide':'','permissionDeny':'','permission':{'className':'deny'}},'H':{'hide':'yes','permissionDeny':''}}");

            for (Set<String> order : Arrays.asList(keys("P", "H"), keys("H", "P"))) {
                Set<String> reachableKeys = UserviewUtil.getReachableKeys(rules, order, new HashMap(), null);
                Assert.assertEquals(keys("H"), reachableKeys);
                Assert.assertSame(rules.getJSONObject("H"), UserviewUtil.resolveEffectiveRule(rules, reachableKeys));
            }
        }
    }

    @Test
    public void testPageComponentIsVisibleUnderEveryRuleThatDoesNotHideIt() {
        Map<String, Object> rules = pageComponentRules("A", true, "B", false);

        Assert.assertEquals(keys("B", "X"), UserviewUtil.getVisibleKeys(rules, keys("A", "B", "X")));
        Assert.assertEquals(keys("A", "B"), UserviewUtil.getVisibleKeys(null, keys("A", "B")));
    }

    @Test
    public void testEveryRuleIsEvaluatedAndAFailingRuleIsSkipped() throws Exception {
        try (MockedStatic<AppUtil> appUtil = Mockito.mockStatic(AppUtil.class)) {
            stubPermissionPlugins(appUtil);
            JSONArray rules = new JSONArray("[{'permission_key':'F','permission':{'className':'fail'}},{'permission_key':'A','permission':{'className':'allow'}},{'permission_key':'D','permission':{'className':'deny'}},{'permission_key':'B','permission':{'className':'allow'}}]".replace('\'', '"'));

            Assert.assertEquals(keys("A", "B"), UserviewUtil.getSatisfiedPermissionKeys(rules, new HashMap(), null));
        }
    }

    @Test
    public void testNoSatisfiedRuleIsEmptyUnlessARuleFailed() throws Exception {
        try (MockedStatic<AppUtil> appUtil = Mockito.mockStatic(AppUtil.class)) {
            stubPermissionPlugins(appUtil);
            JSONArray denied = new JSONArray("[{'permission_key':'D','permission':{'className':'deny'}}]".replace('\'', '"'));
            JSONArray failed = new JSONArray("[{'permission_key':'D','permission':{'className':'deny'}},{'permission_key':'F','permission':{'className':'fail'}}]".replace('\'', '"'));

            Assert.assertEquals(keys(), UserviewUtil.getSatisfiedPermissionKeys(denied, new HashMap(), null));
            try {
                UserviewUtil.getSatisfiedPermissionKeys(failed, new HashMap(), null);
                Assert.fail("A failed rule must deny the userview when no rule is satisfied");
            } catch (IllegalStateException e) {
                // expected
            }
        }
    }

    @Test
    public void testAnySatisfiedRuleStopsAtTheFirstSatisfiedRule() throws Exception {
        try (MockedStatic<AppUtil> appUtil = Mockito.mockStatic(AppUtil.class)) {
            stubPermissionPlugins(appUtil);
            JSONArray rules = new JSONArray("[{'permission_key':'D','permission':{'className':'deny'}},{'permission_key':'A','permission':{'className':'allow'}},{'permission_key':'C','permission':{'className':'count'}}]".replace('\'', '"'));

            CountingPermission.EVALUATIONS.set(0);
            Assert.assertTrue(UserviewUtil.isPermissionRuleSatisfied(rules, new HashMap(), null));
            Assert.assertEquals(0, CountingPermission.EVALUATIONS.get());

            Assert.assertEquals(keys("A", "C"), UserviewUtil.getSatisfiedPermissionKeys(rules, new HashMap(), null));
            Assert.assertEquals(1, CountingPermission.EVALUATIONS.get());
        }
    }

    @Test
    public void testAnySatisfiedRuleSkipsAFailingRuleAndFailsClosedWhenNoneIsSatisfied() throws Exception {
        try (MockedStatic<AppUtil> appUtil = Mockito.mockStatic(AppUtil.class)) {
            stubPermissionPlugins(appUtil);
            JSONArray failedThenAllowed = new JSONArray("[{'permission_key':'F','permission':{'className':'fail'}},{'permission_key':'A','permission':{'className':'allow'}}]".replace('\'', '"'));
            JSONArray denied = new JSONArray("[{'permission_key':'D','permission':{'className':'deny'}}]".replace('\'', '"'));
            JSONArray failed = new JSONArray("[{'permission_key':'D','permission':{'className':'deny'}},{'permission_key':'F','permission':{'className':'fail'}}]".replace('\'', '"'));

            Assert.assertTrue(UserviewUtil.isPermissionRuleSatisfied(failedThenAllowed, new HashMap(), null));
            Assert.assertFalse(UserviewUtil.isPermissionRuleSatisfied(denied, new HashMap(), null));
            try {
                UserviewUtil.isPermissionRuleSatisfied(failed, new HashMap(), null);
                Assert.fail("A failed rule must deny the userview when no rule is satisfied");
            } catch (IllegalStateException e) {
                // expected
            }
        }
    }
}
