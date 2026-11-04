package org.joget.apps.userview.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.joget.apps.app.service.AppPluginUtil;
import org.joget.apps.userview.service.UserviewCache;
import org.joget.apps.userview.service.UserviewUtil;
import org.joget.apps.util.DefaultPropertyValuesCache;
import org.joget.commons.util.StringUtil;
import org.joget.commons.util.UuidGenerator;

public abstract class PageComponent extends ExtElement {

    private Collection<PageComponent> children = new ArrayList<PageComponent>();
    private PageComponent parent;
    private Userview userview;

    public PageComponent getParent() {
        return parent;
    }

    public void setParent(PageComponent parent) {
        this.parent = parent;
    }

    public Collection<PageComponent> getChildren() {
        return children;
    }

    public void setChildren(Collection<PageComponent> children) {
        if (children != null && !children.isEmpty()) {
            Collection<PageComponent> newChildren = new ArrayList<>();
            //check is userview menu and make sure it is a CachedUserviewMenu, mainly for Dashboard Menu
            for (PageComponent component : children) {
                newChildren.add(makeCacheable(component, this));
            }
            children = newChildren;
        }
        
        this.children = children;
    }
    
    public static PageComponent makeCacheable(PageComponent component, PageComponent thisObj) {
        if (component instanceof UserviewMenu && !(component instanceof CachedUserviewMenu)) {
            UserviewMenu menuComponent = (UserviewMenu)component;

            //only set the scope and duration when it is not set, this allow each component can having different cache duration in ajax refresh
            if (component.getPropertyString(UserviewCache.PROPERTY_SCOPE).isEmpty() && !thisObj.getPropertyString(UserviewCache.PROPERTY_SCOPE).isEmpty()) {
                component.setProperty(UserviewCache.PROPERTY_SCOPE, thisObj.getPropertyString(UserviewCache.PROPERTY_SCOPE));
                component.setProperty(UserviewCache.PROPERTY_DURATION, thisObj.getPropertyString(UserviewCache.PROPERTY_DURATION));
            }
            component = new CachedUserviewMenu(menuComponent);
        }
        return component;
    }

    public Userview getUserview() {
        return userview;
    }

    public void setUserview(Userview userview) {
        this.userview = userview;
    }
    
    public boolean isPermissionHidden() {
        if ("true".equals(userview.getParamString("isBuilder"))) {
            return false;
        }
        if (userview.getSatisfiedPermissionKeys().isEmpty()) {
            // a hidden parent component also hides this component when it is rendered on its own as an ajax component
            for (PageComponent c = this; c != null; c = c.getParent()) {
                if (c.getPropertyString("hidden").equalsIgnoreCase("true")) {
                    return true;
                }
            }
            return false;
        }
        Set<String> reachableKeys = getReachablePermissionKeys();
        if (reachableKeys.isEmpty()) {
            // no satisfied rule reaches this component, e.g. every rule hides one of its parent components
            return true;
        }
        if (getProperties().containsKey("permission_rules")) {
            Map<String, Object> permissionRules = (Map<String, Object>) getProperty("permission_rules");
            Map<String, Object> ruleObj = UserviewUtil.resolveEffectiveRule(permissionRules, reachableKeys);
            if (ruleObj != null) {
                return "true".equalsIgnoreCase((String) ruleObj.get("hidden"));
            }
        }
        return false;
    }

    /**
     * Returns the satisfied permission keys under which this component can be rendered: those under which the
     * current menu is reachable, minus those under which any parent component is hidden. The component cannot be
     * rendered when the set is empty
     * @return
     */
    protected Set<String> getReachablePermissionKeys() {
        List<PageComponent> ancestors = new ArrayList<PageComponent>();
        for (PageComponent p = getParent(); p != null; p = p.getParent()) {
            ancestors.add(0, p);
        }
        Set<String> keys = userview.getCurrentPermissionKeys();
        if (keys == null) {
            keys = userview.getSatisfiedPermissionKeys();
        }
        for (PageComponent ancestor : ancestors) {
            Object rules = ancestor.getProperty("permission_rules");
            keys = UserviewUtil.getVisibleKeys((rules instanceof Map) ? (Map<String, Object>) rules : null, keys);
        }
        return keys;
    }
    
    public String render() {
        if (isPermissionHidden()) {
            return "";
        }
        
        String id = "pc-" + getPropertyString("id");
        if (!getPropertyString("customId").isEmpty()) {
            id = getPropertyString("customId");
        }
        
        Map<String, String> styles = AppPluginUtil.generateAttrAndStyles(getProperties(), "");
        
        String desktopStyle = styles.get("desktopStyle");
        String tabletStyle = styles.get("tabletStyle");
        String mobileStyle = styles.get("mobileStyle");
        String hoverDesktopStyle = styles.get("hoverDesktopStyle");
        String hoverTabletStyle = styles.get("hoverTabletStyle");
        String hoverMobileStyle = styles.get("hoverMobileStyle");
        String cssClass = styles.get("cssClass");
        String attr = styles.get("attr"); 
        
        cssClass += " " + getName().replaceAll(" ", "_");
        
        String styleClass = "builder-style-"+UuidGenerator.getInstance().getUuid();
        String additionalStyle = getAdditionalStyle(styleClass);
        String builderStyles = "";
        
        if (!desktopStyle.isEmpty() || !tabletStyle.isEmpty() || !mobileStyle.isEmpty() || !additionalStyle.isEmpty()) {
            cssClass += " " + styleClass;

            builderStyles = "<style id=\""+styleClass+"\">";
            if (!desktopStyle.isEmpty()) {
                builderStyles += "." + styleClass + "{" + desktopStyle + "} ";
            }
            if (!tabletStyle.isEmpty()) {
                builderStyles += "@media (max-width: 991px) {." + styleClass + "{" + tabletStyle + "}} ";
            }
            if (!mobileStyle.isEmpty()) {
                builderStyles += "@media (max-width: 767px) {." + styleClass + "{" + mobileStyle + "}} ";
            }
            if (!hoverDesktopStyle.isEmpty()) {
                builderStyles += "." + styleClass + ":hover{" + hoverDesktopStyle + "} ";
            }
            if (!hoverTabletStyle.isEmpty()) {
                builderStyles += "@media (max-width: 991px) {." + styleClass + ":hover{" + hoverTabletStyle + "}} ";
            }
            if (!hoverMobileStyle.isEmpty()) {
                builderStyles += "@media (max-width: 767px) {." + styleClass + ":hover{" + hoverMobileStyle + "}} ";
            }
            
            builderStyles += additionalStyle;
            
            builderStyles += "</style>";
        }
        
        boolean isBuilder = "true".equalsIgnoreCase(getRequestParameterString("isBuilder"));
        if (isBuilder) {
            attr += " data-cbuilder-classname=\"" + StringUtil.escapeString(getClassName(), StringUtil.TYPE_HTML) + "\" data-cbuilder-id=\"" + StringUtil.escapeString(getPropertyString("id"), StringUtil.TYPE_HTML) + "\" data-cbuilder-label=\"" + StringUtil.escapeString(getI18nLabel(), StringUtil.TYPE_HTML) + "\"";
        }

        return render(id, cssClass, builderStyles, attr, isBuilder);
    }
    
    public String getAdditionalStyle(String styleClass) {
        return "";
    }
    
    public String getAdditionalStyle(String styleClass, String selector, String prefix) {
        Map<String, String> styles = AppPluginUtil.generateAttrAndStyles(getProperties(), prefix);
        
        String desktopStyle = styles.get("desktopStyle");
        String tabletStyle = styles.get("tabletStyle");
        String mobileStyle = styles.get("mobileStyle");
        String hoverDesktopStyle = styles.get("hoverDesktopStyle");
        String hoverTabletStyle = styles.get("hoverTabletStyle");
        String hoverMobileStyle = styles.get("hoverMobileStyle");
        
        String builderStyles = "";
        
        if (!desktopStyle.isEmpty() || !tabletStyle.isEmpty() || !mobileStyle.isEmpty()) {
            if (!desktopStyle.isEmpty()) {
                builderStyles += "." + styleClass + " " + selector + "{" + desktopStyle + "} ";
            }
            if (!tabletStyle.isEmpty()) {
                builderStyles += "@media (max-width: 991px) {." + styleClass + " " + selector + "{" + tabletStyle + "}} ";
            }
            if (!mobileStyle.isEmpty()) {
                builderStyles += "@media (max-width: 767px) {." + styleClass + " " + selector + "{" + mobileStyle + "}} ";
            }
            if (!hoverDesktopStyle.isEmpty()) {
                builderStyles += "." + styleClass + " " + selector + ":hover{" + hoverDesktopStyle + "} ";
            }
            if (!hoverTabletStyle.isEmpty()) {
                builderStyles += "@media (max-width: 991px) {." + styleClass + " " + selector + ":hover{" + hoverTabletStyle + "}} ";
            }
            if (!hoverMobileStyle.isEmpty()) {
                builderStyles += "@media (max-width: 767px) {." + styleClass + " " + selector + ":hover{" + hoverMobileStyle + "}} ";
            }
        }
        
        return builderStyles;
    }
    
    public String renderChildren() {
        String html = "";
        
        if (getChildren() != null) {
            for (PageComponent p : getChildren()) {
                String temp = p.render();
                if (temp != null) {
                    html += temp;
                }
            }
        }
        html += getPropertyString("textContent");
        
        return html;
    }
    
    public String getDefaultPropertyValues() {
        return DefaultPropertyValuesCache.getDefaultPropertyValues(this);
    }
    
    public boolean isUiMenu() {
        return this instanceof UserviewMenu;
    }
    
    /**
     * Category to be displayed in Userview Builder palette 
     * @return
     */
    public abstract String getCategory();
    
    @Override
    public String getPluginIcon() {
        return getIcon();
    }

    /**
     * Icon path to be displayed in Userview Builder palette 
     * @return
     */
    public abstract String getIcon();

    public abstract String render(String id, String cssClass, String style, String attributes, boolean isBuilder);

    public abstract String getBuilderJavaScriptTemplate();
}
