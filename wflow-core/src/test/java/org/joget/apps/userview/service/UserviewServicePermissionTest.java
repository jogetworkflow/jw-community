package org.joget.apps.userview.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.userview.lib.HtmlPage;
import org.joget.apps.userview.model.Userview;
import org.joget.apps.userview.model.UserviewCategory;
import org.joget.apps.userview.model.UserviewMenu;
import org.joget.apps.userview.service.UserviewUtilPermissionTest.CountingPermission;
import org.joget.apps.userview.service.UserviewUtilPermissionTest.FixedPermission;
import org.joget.plugin.base.PluginManager;
import org.joget.plugin.property.service.PropertyUtil;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

import static org.mockito.Mockito.when;

/**
 * Categories and menus built by createUserview for a user who satisfies several userview permission rules. A UI
 * category rule can carry its own permission plugin, so a rule only reaches the category when that plugin also
 * authorizes the user, and menus are only resolved against the rules that reach their category.
 */
public class UserviewServicePermissionTest {

    protected static final String ALLOW = "allow";
    protected static final String DENY = "deny";
    protected static final String COUNT = "count";
    protected static final String FIRST_ONLY = "firstOnly";

    protected Userview createUserview(String json, String menuId, boolean preview) {
        return createUserview(json, menuId, preview, new HashMap());
    }

    protected Userview createUserview(String json, String menuId, boolean preview, Map requestParameters) {
        try (MockedStatic<AppUtil> appUtil = Mockito.mockStatic(AppUtil.class);
                MockedStatic<PropertyUtil> propertyUtil = Mockito.mockStatic(PropertyUtil.class, Mockito.CALLS_REAL_METHODS)) {
            ApplicationContext context = Mockito.mock(ApplicationContext.class);
            PluginManager pluginManager = Mockito.mock(PluginManager.class);
            when(context.getBean("pluginManager")).thenReturn(pluginManager);
            when(pluginManager.getPlugin(ALLOW)).thenAnswer(i -> new FixedPermission(true));
            when(pluginManager.getPlugin(DENY)).thenAnswer(i -> new FixedPermission(false));
            when(pluginManager.getPlugin(COUNT)).thenAnswer(i -> new CountingPermission(Integer.MAX_VALUE));
            when(pluginManager.getPlugin(FIRST_ONLY)).thenAnswer(i -> new CountingPermission(1));
            when(pluginManager.getPlugin(HtmlPage.class.getName())).thenAnswer(i -> new HtmlPage());
            appUtil.when(AppUtil::getApplicationContext).thenReturn(context);
            appUtil.when(() -> AppUtil.replaceAppMessages(ArgumentMatchers.anyString(), ArgumentMatchers.anyString())).thenAnswer(i -> i.getArgument(0));
            propertyUtil.when(() -> PropertyUtil.getHashVariableSupportedMap(ArgumentMatchers.any())).thenAnswer(i -> i.getArgument(0));

            UserviewService service = new UserviewService();
            ReflectionTestUtils.setField(service, "pluginManager", pluginManager);
            ReflectionTestUtils.setField(service, "workflowUserManager", Mockito.mock(WorkflowUserManager.class));

            AppDefinition appDef = new AppDefinition();
            appDef.setAppId("userviewPermissionTest");
            appDef.setVersion(1L);
            Userview userview = service.createUserview(appDef, json.replace('\'', '"'), menuId, preview, "/jw", requestParameters, null, false);
            Assertions.assertNotNull(userview.getCategories(), "userview creation failed");
            return userview;
        }
    }

    protected String userview(String[] rules, String... categories) {
        return "{'className':'org.joget.apps.userview.model.Userview','properties':{'id':'uv','name':'UV'},"
                + "'setting':{'properties':{'permission_rules':[" + String.join(",", rules) + "]}},"
                + "'categories':[" + String.join(",", categories) + "]}";
    }

    protected String[] rules(String... keyAndPlugin) {
        List<String> rules = new ArrayList<String>();
        for (int i = 0; i < keyAndPlugin.length; i += 2) {
            rules.add("{'permission_key':'" + keyAndPlugin[i] + "','permission':{'className':'" + keyAndPlugin[i + 1] + "'}}");
        }
        return rules.toArray(new String[0]);
    }

    protected String category(String id, String permissionRules, String... menus) {
        return "{'className':'org.joget.apps.userview.model.UserviewCategory','properties':{'id':'" + id + "','label':'" + id + "'"
                + (permissionRules != null ? ",'permission_rules':" + permissionRules : "") + "},"
                + "'menus':[" + String.join(",", menus) + "]}";
    }

    protected String menu(String id, String permissionRules) {
        return "{'className':'" + HtmlPage.class.getName() + "','properties':{'id':'" + id + "','customId':'" + id + "','label':'" + id + "'"
                + (permissionRules != null ? ",'permission_rules':" + permissionRules : "") + "}}";
    }

    protected List<String> categoryIds(Userview userview) {
        List<String> ids = new ArrayList<String>();
        for (UserviewCategory category : userview.getCategories()) {
            ids.add(category.getPropertyString("id"));
        }
        return ids;
    }

    protected List<String> menuIds(Userview userview) {
        List<String> ids = new ArrayList<String>();
        for (UserviewCategory category : userview.getCategories()) {
            for (UserviewMenu menu : category.getMenus()) {
                ids.add(menu.getPropertyString("customId"));
            }
        }
        return ids;
    }

    protected String currentMenuId(Userview userview) {
        return (userview.getCurrent() != null) ? userview.getCurrent().getPropertyString("customId") : null;
    }

    @Test
    public void testCategoryDeniedByOneRulePermissionPluginIsAccessibleThroughAnotherRuleInEitherOrder() {
        String category = category("c1", "{'A':{'hide':'','permissionDeny':'','permission':{'className':'deny'}},'B':{'hide':'','permissionDeny':''}}", menu("m1", null));

        for (String[] rules : Arrays.asList(rules("A", ALLOW, "B", ALLOW), rules("B", ALLOW, "A", ALLOW))) {
            Userview userview = createUserview(userview(rules, category), "m1", false);
            Assertions.assertEquals(Arrays.asList("c1"), categoryIds(userview));
            Assertions.assertEquals("m1", currentMenuId(userview));
            Assertions.assertEquals(new LinkedHashSet<String>(Arrays.asList("B")), userview.getCurrentPermissionKeys());
        }
    }

    @Test
    public void testHiddenCategoryStaysReachableWhenAnotherRulePermissionPluginDenies() {
        String category = category("c1", "{'A':{'hide':'','permissionDeny':'','permission':{'className':'deny'}},'B':{'hide':'yes','permissionDeny':''}}", menu("m1", null));

        for (String[] rules : Arrays.asList(rules("A", ALLOW, "B", ALLOW), rules("B", ALLOW, "A", ALLOW))) {
            Userview userview = createUserview(userview(rules, category), "m1", false);
            Assertions.assertTrue(categoryIds(userview).isEmpty());
            Assertions.assertEquals("m1", currentMenuId(userview));
        }
    }

    @Test
    public void testMenuDeniedByTheOnlyRuleThatReachesItsCategoryIsNotReachable() {
        String category = category("c1", "{'A':{'hide':'','permissionDeny':'','permission':{'className':'deny'}}}",
                menu("m1", "{'A':{'permissionHidden':'','permissionDeny':''},'B':{'permissionHidden':'','permissionDeny':'true'}}"));

        for (String[] rules : Arrays.asList(rules("A", ALLOW, "B", ALLOW), rules("B", ALLOW, "A", ALLOW))) {
            Userview userview = createUserview(userview(rules, category), "m1", false);
            Assertions.assertTrue(menuIds(userview).isEmpty());
            Assertions.assertNull(currentMenuId(userview));
        }
    }

    @Test
    public void testCategoryPermissionPluginOfTheOnlySatisfiedRuleStillApplies() {
        String denied = category("c1", "{'A':{'hide':'','permissionDeny':'','permission':{'className':'deny'}}}", menu("m1", null));
        String hidden = category("c2", "{'A':{'hide':'yes','permissionDeny':'','permission':{'className':'allow'}}}", menu("m2", null));

        Userview userview = createUserview(userview(rules("A", ALLOW), denied, hidden), "m1", false);
        Assertions.assertNull(currentMenuId(userview));
        Assertions.assertTrue(categoryIds(userview).isEmpty());

        userview = createUserview(userview(rules("A", ALLOW), denied, hidden), "m2", false);
        Assertions.assertEquals("m2", currentMenuId(userview));
    }

    @Test
    public void testUserSatisfyingTwoRulesReachesCategoryDeniedToOneOfThem() {
        String home = category("home", "{'SM':{},'AC':{},'AD':{'hide':'','permissionDeny':''}}", menu("home", null));
        String admin = category("adminCategory", "{'SM':{},'AC':{'hide':'','permissionDeny':'true'},'AD':{}}", menu("admin", "{'SM':{},'AC':{},'AD':{}}"));

        Userview userview = createUserview(userview(rules("SM", DENY, "AC", ALLOW, "AD", ALLOW), home, admin), "admin", false);
        Assertions.assertEquals(Arrays.asList("home", "adminCategory"), categoryIds(userview));
        Assertions.assertEquals("admin", currentMenuId(userview));
        Assertions.assertEquals(new LinkedHashSet<String>(Arrays.asList("AD")), userview.getCurrentPermissionKeys());
    }

    @Test
    public void testPreviewIgnoresCategoryPermissionButKeepsMenuRules() {
        String category = category("c1", "{'A':{'hide':'','permissionDeny':'true'}}",
                menu("m1", "{'A':{'permissionHidden':'','permissionDeny':'true'}}"), menu("m2", null));

        Userview userview = createUserview(userview(rules("A", ALLOW), category), "m2", true);
        Assertions.assertEquals(Arrays.asList("m2"), menuIds(userview));
        Assertions.assertEquals("m2", currentMenuId(userview));
        Assertions.assertEquals(new LinkedHashSet<String>(Arrays.asList("A")), userview.getCurrentPermissionKeys());
    }

    @Test
    public void testCategoryRulePermissionPluginIsEvaluatedOncePerCategory() {
        String category = category("c1", "{'A':{'hide':'','permissionDeny':'','permission':{'className':'" + COUNT + "'}}}", menu("m1", null));

        CountingPermission.EVALUATIONS.set(0);
        Userview userview = createUserview(userview(rules("A", ALLOW), category), "m1", false);
        Assertions.assertEquals(Arrays.asList("c1"), categoryIds(userview));
        Assertions.assertEquals(1, CountingPermission.EVALUATIONS.get());
    }

    @Test
    public void testCategoryAuthorizedByItsRulePermissionPluginIsNotEvaluatedAgain() {
        String category = category("c1", "{'A':{'hide':'','permissionDeny':'','permission':{'className':'" + FIRST_ONLY + "'}}}", menu("m1", null));

        CountingPermission.EVALUATIONS.set(0);
        Userview userview = createUserview(userview(rules("A", ALLOW), category), "m1", false);
        Assertions.assertEquals(Arrays.asList("c1"), categoryIds(userview));
        Assertions.assertEquals("m1", currentMenuId(userview));
    }

    @Test
    public void testMenuIsNotListedThroughARuleUnderWhichItsCategoryIsHidden() {
        String category = category("c1", "{'A':{'hide':'yes','permissionDeny':''},'B':{}}",
                menu("m1", "{'A':{},'B':{'permissionHidden':'','permissionDeny':'true'}}"), menu("m2", null));

        for (String[] rules : Arrays.asList(rules("A", ALLOW, "B", ALLOW), rules("B", ALLOW, "A", ALLOW))) {
            Userview userview = createUserview(userview(rules, category), "m1", false);
            Assertions.assertEquals(Arrays.asList("m2"), menuIds(userview));
            Assertions.assertEquals("m1", currentMenuId(userview));
        }

        // each rule on its own: hidden category with the menu reachable by URL, and a denied menu
        Userview userview = createUserview(userview(rules("A", ALLOW, "B", DENY), category), "m1", false);
        Assertions.assertTrue(categoryIds(userview).isEmpty());
        Assertions.assertEquals("m1", currentMenuId(userview));
        userview = createUserview(userview(rules("A", DENY, "B", ALLOW), category), "m1", false);
        Assertions.assertEquals(Arrays.asList("m2"), menuIds(userview));
        Assertions.assertNull(currentMenuId(userview));
    }

    @Test
    public void testMenuIsListedWhenAccessibleUnderARuleUnderWhichItsCategoryIsAccessible() {
        String category = category("c1", "{'A':{'hide':'yes','permissionDeny':''},'B':{}}",
                menu("m1", "{'A':{'permissionHidden':'true','permissionDeny':''},'B':{}}"));

        Userview userview = createUserview(userview(rules("A", ALLOW, "B", ALLOW), category), "m1", false);
        Assertions.assertEquals(Arrays.asList("m1"), menuIds(userview));
    }

    @Test
    public void testBuilderModeCannotBeRequestedByARequestParameter() {
        String category = category("c1", null, menu("m1", null));
        Map requestParameters = new HashMap();
        requestParameters.put("isBuilder", new String[]{"true"});

        Userview userview = createUserview(userview(rules("A", ALLOW), category), "m1", false, requestParameters);
        Assertions.assertNotEquals("true", userview.getParamString("isBuilder"));
        Assertions.assertNotEquals("true", userview.getCurrent().getRequestParameterString("isBuilder"));
    }

    @Test
    public void testFirstSatisfiedRuleIsStillReportedAsThePermissionKey() {
        String category = category("c1", null, menu("m1", null));

        Userview userview = createUserview(userview(rules("X", DENY, "B", ALLOW, "A", ALLOW), category), "m1", false);
        Assertions.assertEquals(new LinkedHashSet<String>(Arrays.asList("B", "A")), userview.getSatisfiedPermissionKeys());
        Assertions.assertEquals("B", userview.getPermissionKey());
    }
}
