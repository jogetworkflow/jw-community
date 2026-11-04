package org.joget.apps.userview.model;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

public class Userview extends Element {
    public static String USERVIEW_KEY_NAME = "keyName";
    public static String USERVIEW_KEY_VALUE = "keyValue";
    public static String USERVIEW_KEY_EMPTY_VALUE = "_";

    private Collection<UserviewCategory> categories;
    private UserviewSetting setting;
    private UserviewMenu current;
    private UserviewCategory currentCategory;
    private Map<String, Object> params;
    private Map<String, String> contentPlaceholderRules = new LinkedHashMap();
    private Set<String> satisfiedPermissionKeys = new LinkedHashSet<String>();
    private Set<String> currentPermissionKeys;

    public Collection<UserviewCategory> getCategories() {
        return categories;
    }

    public void setCategories(Collection<UserviewCategory> categories) {
        this.categories = categories;
    }

    public UserviewSetting getSetting() {
        return setting;
    }

    public void setSetting(UserviewSetting setting) {
        this.setting = setting;
    }

    public UserviewMenu getCurrent() {
        return current;
    }

    public void setCurrent(UserviewMenu current) {
        this.current = current;
    }

    public UserviewCategory getCurrentCategory() {
        return currentCategory;
    }

    public void setCurrentCategory(UserviewCategory currentCategory) {
        this.currentCategory = currentCategory;
    }

    public String getPropertyOptions() {
        return "";
    }

    public Map<String, Object> getParams() {
        return params;
    }

    public void setParams(Map<String, Object> params) {
        this.params = params;
    }
    
    public Object getParam (String key) {
        if (params != null) {
            return params.get(key);
        }
        return null;
    }
    
    public String getParamString (String key) {
        if (params != null && params.containsKey(key)) {
            return params.get(key).toString();
        }
        return "";
    }
    
    public void addContentPlaceholderRule(String url, String rule) {
        contentPlaceholderRules.put(url, rule);
    }
    
    public Map<String, String> getContentPlaceholderRules() {
        return contentPlaceholderRules;
    }

    public Set<String> getSatisfiedPermissionKeys() {
        return satisfiedPermissionKeys;
    }

    public void setSatisfiedPermissionKeys(Set<String> satisfiedPermissionKeys) {
        this.satisfiedPermissionKeys = satisfiedPermissionKeys;
    }

    /**
     * The satisfied permission keys under which the current menu is reachable, i.e. neither its category nor
     * the menu itself denies access. Null when not resolved, in which case all satisfied keys apply.
     * @return
     */
    public Set<String> getCurrentPermissionKeys() {
        return currentPermissionKeys;
    }

    public void setCurrentPermissionKeys(Set<String> currentPermissionKeys) {
        this.currentPermissionKeys = currentPermissionKeys;
    }

    /**
     * @deprecated A user may satisfy several permission rules, use {@link #getSatisfiedPermissionKeys()}.
     * Returns the first satisfied key in rule order, the same key the former first-match resolution picked.
     * @return
     */
    @Deprecated
    public String getPermissionKey() {
        if (satisfiedPermissionKeys == null || satisfiedPermissionKeys.isEmpty()) {
            return Permission.DEFAULT;
        }
        return satisfiedPermissionKeys.iterator().next();
    }

    /**
     * @deprecated use {@link #setSatisfiedPermissionKeys(Set)}
     * @param permissionKey
     */
    @Deprecated
    public void setPermissionKey(String permissionKey) {
        Set<String> keys = new LinkedHashSet<String>();
        if (permissionKey != null && !Permission.DEFAULT.equals(permissionKey)) {
            keys.add(permissionKey);
        }
        this.satisfiedPermissionKeys = keys;
    }
}
