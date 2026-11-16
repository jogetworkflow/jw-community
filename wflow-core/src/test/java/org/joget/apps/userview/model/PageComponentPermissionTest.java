package org.joget.apps.userview.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import org.joget.apps.userview.lib.HtmlPage;
import org.joget.apps.userview.lib.component.ContainerComponent;
import org.joget.apps.userview.lib.component.ParagraphComponent;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Page component permission for a user who satisfies one or more userview permission rules. A component is only
 * resolved against the rules under which every parent component is visible, so it stays hidden when it is requested
 * on its own as an ajax component (UserviewPage.renderComponent) while a parent component is hidden.
 */
public class PageComponentPermissionTest {

    protected Userview userview(String... satisfiedKeys) {
        Userview userview = new Userview();
        userview.setParams(new HashMap<String, Object>());
        userview.setSatisfiedPermissionKeys(new LinkedHashSet<String>(Arrays.asList(satisfiedKeys)));
        return userview;
    }

    /**
     * Page component permission_rules, e.g. rules("A", true, "B", false) hides the component under rule A only
     */
    protected Map<String, Object> rules(Object... keyAndHidden) {
        Map<String, Object> rules = new HashMap<String, Object>();
        for (int i = 0; i < keyAndHidden.length; i += 2) {
            Map<String, Object> rule = new HashMap<String, Object>();
            rule.put("hidden", Boolean.TRUE.equals(keyAndHidden[i + 1]) ? "true" : "");
            rules.put((String) keyAndHidden[i], rule);
        }
        return rules;
    }

    protected <T extends PageComponent> T add(T component, String id, Map<String, Object> rules, Userview userview, PageComponent parent) {
        component.setProperty("id", id);
        component.setProperty("textContent", id + "-content");
        if (rules != null) {
            component.setProperty("permission_rules", rules);
        }
        component.setUserview(userview);
        if (parent != null) {
            component.setParent(parent);
            Collection<PageComponent> children = new ArrayList<PageComponent>(parent.getChildren());
            children.add(component);
            parent.setChildren(children);
        }
        return component;
    }

    protected String renderComponent(String id, PageComponent... components) {
        return new UserviewPage(new HtmlPage()).renderComponent(id, new ArrayList<PageComponent>(Arrays.asList(components)));
    }

    @Test
    public void testChildOfContainersVisibleUnderDifferentRulesIsNotRenderedAsAjaxComponent() {
        Userview userview = userview("A", "B");
        ContainerComponent outer = add(new ContainerComponent(), "outer", rules("A", false, "B", true), userview, null);
        ContainerComponent inner = add(new ContainerComponent(), "inner", rules("A", true, "B", false), userview, outer);
        ParagraphComponent child = add(new ParagraphComponent(), "child", rules("A", true, "B", true), userview, inner);

        String page = outer.render();
        Assertions.assertTrue(page.contains("outer-content"));
        Assertions.assertFalse(page.contains("inner-content"));
        Assertions.assertFalse(page.contains("child-content"));

        Assertions.assertTrue(child.isPermissionHidden());
        Assertions.assertEquals("", renderComponent("pc-child", outer));
    }

    @Test
    public void testChildWithoutOwnRulesUnderContainersHiddenUnderEveryRuleIsNotRenderedAsAjaxComponent() {
        Userview userview = userview("A", "B");
        ContainerComponent outer = add(new ContainerComponent(), "outer", rules("A", false, "B", true), userview, null);
        ContainerComponent inner = add(new ContainerComponent(), "inner", rules("A", true, "B", false), userview, outer);
        ParagraphComponent child = add(new ParagraphComponent(), "child", null, userview, inner);

        Assertions.assertTrue(child.isPermissionHidden());
        Assertions.assertEquals("", renderComponent("pc-child", outer));
    }

    @Test
    public void testChildOfContainerHiddenUnderTheOnlyRuleIsNotRenderedAsAjaxComponent() {
        Userview userview = userview("A");
        ContainerComponent container = add(new ContainerComponent(), "container", rules("A", true), userview, null);
        ParagraphComponent child = add(new ParagraphComponent(), "child", rules("A", false), userview, container);

        Assertions.assertEquals("", container.render());
        Assertions.assertTrue(child.isPermissionHidden());
        Assertions.assertEquals("", renderComponent("pc-child", container));
    }

    @Test
    public void testChildReachedThroughOneRuleIsRenderedByPageAndAjaxComponent() {
        Userview userview = userview("A", "B");
        ContainerComponent container = add(new ContainerComponent(), "container", rules("A", false, "B", true), userview, null);
        ParagraphComponent child = add(new ParagraphComponent(), "child", rules("A", false, "B", true), userview, container);

        Assertions.assertTrue(container.render().contains("child-content"));
        Assertions.assertFalse(child.isPermissionHidden());
        Assertions.assertTrue(renderComponent("pc-child", container).contains("child-content"));
    }

    @Test
    public void testChildHiddenUnderTheOnlyRuleThatReachesItIsHidden() {
        Userview userview = userview("A", "B");
        ContainerComponent container = add(new ContainerComponent(), "container", rules("A", true, "B", false), userview, null);
        ParagraphComponent child = add(new ParagraphComponent(), "child", rules("A", false, "B", true), userview, container);

        Assertions.assertTrue(container.render().contains("container-content"));
        Assertions.assertFalse(container.render().contains("child-content"));
        Assertions.assertTrue(child.isPermissionHidden());
        Assertions.assertEquals("", renderComponent("pc-child", container));
    }

    @Test
    public void testComponentOnlyConsidersRulesThatReachTheCurrentMenu() {
        Userview userview = userview("A", "B");
        userview.setCurrentPermissionKeys(new LinkedHashSet<String>(Arrays.asList("B")));
        ParagraphComponent paragraph = add(new ParagraphComponent(), "paragraph", rules("A", false, "B", true), userview, null);

        Assertions.assertTrue(paragraph.isPermissionHidden());
    }

    @Test
    public void testComponentConsidersEverySatisfiedRuleWhenCurrentMenuRulesAreNotResolved() {
        Userview userview = userview("A", "B");
        ParagraphComponent paragraph = add(new ParagraphComponent(), "paragraph", rules("A", false, "B", true), userview, null);

        Assertions.assertFalse(paragraph.isPermissionHidden());
    }

    @Test
    public void testComponentIsHiddenWhenNoSatisfiedRuleReachesTheCurrentMenu() {
        Userview userview = userview("A");
        userview.setCurrentPermissionKeys(new LinkedHashSet<String>());
        ParagraphComponent paragraph = add(new ParagraphComponent(), "paragraph", null, userview, null);

        Assertions.assertTrue(paragraph.isPermissionHidden());
    }

    @Test
    public void testOwnHiddenSettingAppliesWhenNoRuleIsSatisfied() {
        Userview userview = userview();
        ParagraphComponent hidden = add(new ParagraphComponent(), "hidden", null, userview, null);
        hidden.setProperty("hidden", "true");
        ParagraphComponent shown = add(new ParagraphComponent(), "shown", null, userview, null);

        Assertions.assertTrue(hidden.isPermissionHidden());
        Assertions.assertFalse(shown.isPermissionHidden());
    }

    @Test
    public void testChildOfHiddenContainerIsNotRenderedAsAjaxComponentWhenNoRuleIsSatisfied() {
        Userview userview = userview();
        ContainerComponent container = add(new ContainerComponent(), "container", null, userview, null);
        container.setProperty("hidden", "true");
        ParagraphComponent child = add(new ParagraphComponent(), "child", null, userview, container);

        Assertions.assertEquals("", container.render());
        Assertions.assertTrue(child.isPermissionHidden());
        Assertions.assertEquals("", renderComponent("pc-child", container));
    }

    @Test
    public void testCachedMenuUnderHiddenContainerIsNotRenderedFromTheCache() {
        Userview userview = userview("A");
        ContainerComponent container = add(new ContainerComponent(), "container", rules("A", true), userview, null);
        CachedUserviewMenu menu = new CachedUserviewMenu(new HtmlPage());
        menu.setRequestParameters(new HashMap<String, Object>());
        add(menu, "menu", null, userview, container);

        // returns before the cache is looked up, which needs the application context
        Assertions.assertEquals("", menu.render());
        Assertions.assertEquals("", renderComponent("pc-menu", container));
    }

    @Test
    public void testComponentsAreShownInBuilder() {
        Userview userview = userview("A");
        userview.getParams().put("isBuilder", "true");
        ContainerComponent container = add(new ContainerComponent(), "container", rules("A", true), userview, null);
        ParagraphComponent child = add(new ParagraphComponent(), "child", rules("A", true), userview, container);

        Assertions.assertFalse(container.isPermissionHidden());
        Assertions.assertFalse(child.isPermissionHidden());
    }
}
