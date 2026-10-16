package org.joget.apps.userview.service;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.StringTokenizer;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang.StringEscapeUtils;
import org.joget.apps.app.dao.BuilderDefinitionDao;
import org.joget.apps.app.dao.UserviewDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.BuilderDefinition;
import org.joget.apps.app.model.MobileElement;
import org.joget.apps.app.model.UserviewDefinition;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.app.service.MobileUtil;
import org.joget.apps.userview.lib.AjaxUniversalTheme;
import org.joget.apps.userview.lib.Dx8TrimedaTheme;
import org.joget.apps.userview.model.CachedUserviewMenu;
import org.joget.apps.userview.model.Userview;
import org.joget.apps.userview.model.UserviewCategory;
import org.joget.apps.userview.model.UserviewMenu;
import org.joget.apps.userview.model.UserviewSetting;
import org.joget.apps.userview.model.UserviewTheme;
import org.joget.commons.spring.model.Setting;
import org.joget.commons.util.DynamicDataSource;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.ResourceBundleUtil;
import org.joget.commons.util.SetupManager;
import org.joget.commons.util.StringUtil;
import org.joget.commons.util.UuidGenerator;
import org.joget.directory.model.User;
import org.joget.directory.model.service.ExtDirectoryManager;
import org.joget.plugin.base.PluginManager;
import org.joget.plugin.property.service.PropertyUtil;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.joget.workflow.util.WorkflowUtil;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Service methods used to parse userview json definition to create Userview
 * 
 */
@Service("userviewService")
@Lazy
public class UserviewService {

    /**
     * {@code BuilderDefinition.type} marker for the separately-persisted
     * page component content ({@code up-<menuId>}) of a userview page.
     * Referenced by {@link org.joget.apps.app.service.DependenciesUtil} to
     * tell these internal rows apart from real {@code CustomBuilder} plugin
     * definitions that also live in {@code BuilderDefinition}.
     */
    public final static String TYPE = "INTERNAL_USERVIEW_PAGE";

    @Autowired
    private PluginManager pluginManager;
    @Autowired
    private WorkflowUserManager workflowUserManager;
    @Autowired
    private AppService appService;
    @Autowired
    UserviewDefinitionDao userviewDefinitionDao;
    @Autowired
    BuilderDefinitionDao builderDefinitionDao;
    @Autowired
    private SetupManager setupManager;
    @Autowired
    @Qualifier("main")
    ExtDirectoryManager directoryManager;

    /**
     * Get userview setting object
     * @param appDef
     * @param json
     * @return setting
     */
    public UserviewSetting getUserviewSetting(AppDefinition appDef, String json) {
        UserviewSetting setting = null;
        
        User currentUser = workflowUserManager.getCurrentUser();
        
        Map<String, Object> requestParameters = new HashMap<String, Object>();
        requestParameters.put("appId", appDef.getAppId());
        requestParameters.put("appVersion", appDef.getVersion().toString());
        
        Userview userview = new Userview();
        
        try {
            //set userview properties
            JSONObject userviewObj = new JSONObject(json);
            userview.setProperties(PropertyUtil.getPropertiesValueFromJson(userviewObj.getJSONObject("properties").toString()));

            //set Setting
            JSONObject settingObj = userviewObj.getJSONObject("setting");
            setting = new UserviewSetting();
            setting.setProperties(PropertyUtil.getPropertiesValueFromJson(settingObj.getJSONObject("properties").toString()));

            //set theme & permission
            try {
                JSONObject themeObj = settingObj.getJSONObject("properties").getJSONObject("theme");
                UserviewTheme theme = getTheme(themeObj, requestParameters, userview, false);
                setting.setTheme(theme);
            } catch (Exception e) {
                LogUtil.debug(getClass().getName(), "set theme error.");
            }
            boolean userviewPermission = false;
            try {
                if (!"true".equals(setting.getPropertyString("tempDisablePermissionChecking"))) {
                    if (settingObj.getJSONObject("properties").has("permission_rules")) {
                        JSONArray permissionRules = settingObj.getJSONObject("properties").getJSONArray("permission_rules");
                        userviewPermission = UserviewUtil.isPermissionRuleSatisfied(permissionRules, requestParameters, currentUser);
                    }

                    if (!userviewPermission) {
                        if (settingObj.getJSONObject("properties").has("permission")) {
                            JSONObject permissionObj = settingObj.getJSONObject("properties").getJSONObject("permission");
                            userviewPermission = UserviewUtil.getPermisionResult(permissionObj, requestParameters, currentUser);
                        } else {
                            userviewPermission = true;
                        }
                    }
                } else {
                    userviewPermission = true;
                }
            } catch (Exception e) {
                LogUtil.warn(getClass().getName(), "set permission error: " + e.toString());
            }
            setting.setIsAuthorize(userviewPermission);
            userview.setSetting(setting);
        } catch (Exception ex) {
            LogUtil.debug(getClass().getName(), "set userview setting error.");
        }

        return setting;
    }
    
    /**
     * Create userview fron json
     * @return
     */
    public Userview createUserview(String json, String menuId, boolean preview, String contextPath, Map requestParameters, String key, Boolean embed) {
        AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        return createUserview(appDef, json, menuId, preview, contextPath, requestParameters, key, embed);
    }

    /**
     * Create userview fron json
     * @return
     */
    public Userview createUserview(AppDefinition appDef, String json, String menuId, boolean preview, String contextPath, Map requestParameters, String key, Boolean embed) {
        Set<String> satisfiedKeys = new HashSet<String>();

        if (key != null && key.trim().length() == 0) {
            key = null;
        }
        if (key != null) {
            key = StringEscapeUtils.escapeHtml(key);
        }

        //process json with hash variable
        json = AppUtil.replaceAppMessages(json, StringUtil.TYPE_JSON);

        User currentUser = workflowUserManager.getCurrentUser();

        if (requestParameters == null) {
            requestParameters = new HashMap<String, Object>();
        }
        requestParameters = convertRequestParamMap(requestParameters);
        // builder mode shows every page component regardless of permission, it is only set by the builder itself and never by a request
        requestParameters.remove("isBuilder");
        requestParameters.put("contextPath", contextPath);
        requestParameters.put("isPreview", Boolean.toString(preview));
        requestParameters.put("embed", Boolean.toString(embed));
        requestParameters.put("appId", appDef.getAppId());
        requestParameters.put("appVersion", appDef.getVersion().toString());
        requestParameters.put("key", (key != null)?key:Userview.USERVIEW_KEY_EMPTY_VALUE);

        String appId = appDef.getId();
        String appVersion = appDef.getVersion().toString();
        Userview userview = new Userview();
        userview.setParams(requestParameters);
        
        boolean userviewPermission = false;
        
        //if screenshot, set user to null (anonymous)
        User currentThreadUser = currentUser;
        boolean isScreenCapture = workflowUserManager.isCurrentUserInRole(WorkflowUserManager.ROLE_ADMIN) && "true".equalsIgnoreCase((String) requestParameters.get("_isScreenCapture"));
        if (isScreenCapture) {
            currentUser = null;
            workflowUserManager.setCurrentThreadUser(WorkflowUserManager.ROLE_ANONYMOUS);
        }

        try {
            //set userview properties
            JSONObject userviewObj = new JSONObject(json);
            userview.setProperties(PropertyUtil.getProperties(userviewObj.getJSONObject("properties")));

            //set Setting
            JSONObject settingObj = userviewObj.getJSONObject("setting");
            UserviewSetting setting = new UserviewSetting();
            setting.setProperties(PropertyUtil.getProperties(settingObj.getJSONObject("properties")));

            //set theme & permission
            try {
                JSONObject themeObj = settingObj.getJSONObject("properties").getJSONObject("theme");
                JSONObject themeProperties = themeObj.getJSONObject("properties");
                UserviewTheme theme = getTheme(themeObj, requestParameters, userview, preview);
                setting.setTheme(theme);
            } catch (Exception e) {
                LogUtil.debug(getClass().getName(), "set theme error.");
            }
            try {
                if (!"true".equals(setting.getPropertyString("tempDisablePermissionChecking"))) {
                    if (settingObj.getJSONObject("properties").has("permission_rules")) {
                        JSONArray permissionRules = settingObj.getJSONObject("properties").getJSONArray("permission_rules");
                        satisfiedKeys = UserviewUtil.getSatisfiedPermissionKeys(permissionRules, requestParameters, currentUser);
                        userviewPermission = !satisfiedKeys.isEmpty();
                    }

                    if (!userviewPermission) {
                        if (settingObj.getJSONObject("properties").has("permission")) {
                            JSONObject permissionObj = settingObj.getJSONObject("properties").getJSONObject("permission");
                            userviewPermission = UserviewUtil.getPermisionResult(permissionObj, requestParameters, currentUser);
                        } else {
                            userviewPermission = true;
                        }
                    }
                } else {
                    userviewPermission = true;
                }
                setting.setIsAuthorize(userviewPermission);
            } catch (Exception e) {
                LogUtil.warn(getClass().getName(), "set permission error: " + e.toString());
            }
            setting.setIsAuthorize(userviewPermission);
            userview.setSetting(setting);
            userview.setSatisfiedPermissionKeys(satisfiedKeys);

            //set categories
            Collection<UserviewCategory> categories = new ArrayList<UserviewCategory>();
            
            if (userviewPermission) {
                JSONArray categoriesArray = userviewObj.getJSONArray("categories");
                for (int i = 0; i < categoriesArray.length(); i++) {
                    JSONObject categoryObj = (JSONObject) categoriesArray.get(i);

                    UserviewCategory category = new UserviewCategory();
                    category.setProperties(PropertyUtil.getProperties(categoryObj.getJSONObject("properties")));
                    
                    //check for permission
                    JSONObject ruleObj = null;
                    Set<String> categoryKeys = satisfiedKeys;
                    Set<String> categoryAccessibleKeys = satisfiedKeys;
                    if (satisfiedKeys.isEmpty()) {
                        ruleObj = categoryObj.getJSONObject("properties");
                    } else if (!preview && categoryObj.getJSONObject("properties").has("permission_rules")) {
                        JSONObject permissionRules = categoryObj.getJSONObject("properties").getJSONObject("permission_rules");
                        // menus only consider the rules under which this category is reachable, including the permission plugin
                        // of each rule. Preview ignores the category permission, so its menus consider every satisfied rule
                        categoryKeys = UserviewUtil.getReachableKeys(permissionRules, satisfiedKeys, requestParameters, currentUser);
                        if (categoryKeys.isEmpty()) {
                            continue;
                        }
                        categoryAccessibleKeys = UserviewUtil.getAccessibleKeys(permissionRules, categoryKeys);
                        ruleObj = UserviewUtil.resolveEffectiveRule(permissionRules, categoryKeys);
                    }

                    boolean hasPermis = false;
                    if (preview || "true".equals(setting.getPropertyString("tempDisablePermissionChecking"))) {
                        hasPermis = true;
                    } else {
                        if (ruleObj != null) {
                            if (ruleObj.has("permissionDeny") && "true".equals(ruleObj.get("permissionDeny").toString())) {
                                hasPermis = false;
                            } else if (satisfiedKeys.isEmpty() && ruleObj.has("permission")) {
                                // with permission rules, the permission plugin of each rule was already evaluated by getReachableKeys
                                try {
                                    JSONObject permissionObj = ruleObj.getJSONObject("permission");
                                    hasPermis = UserviewUtil.getPermisionResult(permissionObj, requestParameters, currentUser);
                                } catch (Exception e) {
                                    LogUtil.debug(getClass().getName(), "set category permission error.");
                                }
                            } else {
                                hasPermis = true;
                            }
                            
                            //handle for permission rule to override the default setting
                            if (ruleObj.has("hide") && "yes".equals(ruleObj.get("hide").toString())) {
                                category.setProperty("hide", "yes");
                            } else { 
                                category.setProperty("hide", "");
                            }
                        } else { //when no properties found for the category object
                            hasPermis = true;
                            category.setProperty("hide", "");
                        }
                    }

                    if (hasPermis) {
                        //set menus
                        JSONArray menusArray = categoryObj.getJSONArray("menus");
                        Collection<UserviewMenu> menus = new ArrayList<UserviewMenu>();
                        for (int j = 0; j < menusArray.length(); j++) {
                            try {
                                //set menu
                                JSONObject menuObj = (JSONObject) menusArray.get(j);
                                UserviewMenu menu = (UserviewMenu) pluginManager.getPlugin(menuObj.getString("className"));

                                // check for mobile support
                                boolean isMobileView = MobileUtil.isMobileView();
                                if (isMobileView && (menu instanceof MobileElement) && !((MobileElement)menu).isMobileSupported()) {
                                    // mobile not supported, skip this menu
                                    continue;
                                }
                                
                                //check for deny
                                JSONObject menuRuleObj = null;
                                Set<String> menuKeys = categoryKeys;
                                boolean menuListed = true;
                                if (satisfiedKeys.isEmpty()) {
                                    menuRuleObj = menuObj.getJSONObject("properties");
                                } else if (menuObj.getJSONObject("properties").has("permission_rules")) {
                                    JSONObject permissionRules = menuObj.getJSONObject("properties").getJSONObject("permission_rules");
                                    menuRuleObj = UserviewUtil.resolveEffectiveRule(permissionRules, categoryKeys);
                                    menuKeys = UserviewUtil.getReachableKeys(permissionRules, categoryKeys);
                                    // a rule under which the category is hidden also hides its menus, so it cannot list a menu in the sidebar
                                    if (!categoryAccessibleKeys.isEmpty() && categoryAccessibleKeys.size() < categoryKeys.size()) {
                                        menuListed = UserviewUtil.isRuleAccessible(UserviewUtil.resolveEffectiveRule(permissionRules, categoryAccessibleKeys));
                                    }
                                }
                                if (menuRuleObj != null && menuRuleObj.has("permissionDeny") && "true".equals(menuRuleObj.get("permissionDeny").toString())) {
                                    continue;
                                }

                                menu.setProperties(PropertyUtil.getProperties(menuObj.getJSONObject("properties")));
                                menu.setRequestParameters(requestParameters);
                                menu.setUserview(userview);
                                String mId = getMenuId(menu);
                                menu.setProperty("menuId", mId);

                                if (preview) {
                                    menu.setUrl(contextPath + "/web/console/app/" + appId + "/" + appVersion + "/userview/builderPreview/" + userview.getPropertyString("id") + "/" + mId);
                                } else {
                                    menu.setKey(key);
                                    String prefix = "/web/userview/";

                                    if (embed) {
                                        prefix = "/web/embed/userview/";
                                    }

                                    menu.setUrl(contextPath + prefix + appId + "/" + userview.getPropertyString("id") + "/" + ((key != null) ? StringEscapeUtils.escapeHtml(key) : Userview.USERVIEW_KEY_EMPTY_VALUE) + "/" + mId);
                                }
                                
                                //set content placeholder
                                String cp = menu.getContentPlaceholderRules();
                                if (cp != null && !cp.isEmpty()) {
                                    userview.addContentPlaceholderRule(menu.getUrl(), cp);
                                }

                                //set Current, if current menu id is empty, search the 1st valid menu
                                if ((("".equals(menuId) || "index".equals(menuId) || menuId == null) && userview.getCurrent() == null && menu.isHomePageSupported())
                                        || (menuId != null && menuId.equals(mId))) {
                                    userview.setCurrent(new CachedUserviewMenu(menu));
                                    userview.setCurrentCategory(category);
                                    userview.setCurrentPermissionKeys(menuKeys);
                                }

                                //set home menu Id
                                if (userview.getPropertyString("homeMenuId") == null || userview.getPropertyString("homeMenuId").isEmpty() && menu.isHomePageSupported()) {
                                    userview.setProperty("homeMenuId", mId);
                                }
                                
                                //for preview
                                if (preview && menuObj.has("referencePage")) {
                                    menu.setProperty("REFERENCE_PAGE", menuObj.getJSONObject("referencePage"));
                                }
                                
                                if (menuListed && (menuRuleObj == null || !menuRuleObj.has("permissionHidden") || !"true".equals(menuRuleObj.get("permissionHidden").toString()))) {
                                    menu = new CachedUserviewMenu(menu);
                                    menus.add(menu);
                                }
                            } catch (Exception e) {
                                LogUtil.debug(getClass().getName(), "Userview Menu class file not found");
                            }
                        }

                        category.setMenus(menus);
                        if (!"yes".equals(category.getPropertyString("hide")) && menus.size() > 0) {
                            categories.add(category);
                        }
                    }
                }
            }
            userview.setCategories(categories);
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "Create Userview Error!!");
        } finally {
            if (isScreenCapture) {
                workflowUserManager.setCurrentThreadUser(currentThreadUser);
            }
        }
        return userview;
    }
    
    /**
     * Gets the id of an userview menu
     * @param menu
     * @return 
     */
    public String getMenuId(UserviewMenu menu) {
        String menuId = null;
        if (menu != null) {
            menuId = menu.getPropertyString("id");
            if (menu.getPropertyString("customId") != null && menu.getPropertyString("customId").trim().length() > 0) {
                menuId = menu.getPropertyString("customId");
            }
        }
        return menuId;
    }

    /**
     * Gets the name of a userview from json definition
     * @param json
     * @return 
     */
    public String getUserviewName(String json) {
        try {
            JSONObject userviewObj = new JSONObject(json);
            JSONObject settingObj = userviewObj.getJSONObject("setting");
            Object nameObj = PropertyUtil.getProperties(settingObj.getJSONObject("properties")).get("userviewName");
            
            String name = "";
            if (nameObj == null) {
                nameObj = PropertyUtil.getProperties(userviewObj.getJSONObject("properties")).get("name");
            }
            
            if (nameObj != null) {
                name = StringUtil.stripAllHtmlTag(nameObj.toString());
                if (name.length() > 255) {
                    name = name.substring(0, 255);
                }
                name = StringUtil.unescapeString(name,StringUtil.TYPE_HTML,null);
            }
            
            return name;
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "Get Userview Name Error!!");
        }
        return "";
    }
    
    /**
     * Gets the userview theme used by an userview
     * @param appId
     * @param userviewId
     * @return 
     */
    public UserviewTheme getUserviewTheme(String appId, String userviewId) {
        UserviewTheme theme = null;
        
        AppDefinition appDef = appService.getPublishedAppDefinition(appId);
        if (appDef == null) { // when the app is not published yet
            appDef = appService.getAppDefinition(appId, null);
        }
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (appDef != null && request != null) {
            Map requestParameters = convertRequestParamMap(request.getParameterMap());
            requestParameters.put("contextPath", request.getContextPath());
            requestParameters.put("appId", appDef.getAppId());
            requestParameters.put("appVersion", appDef.getVersion().toString());
                    
            if ("BUILDER_PREVIEW".equals(userviewId) || "BUILDER_PREVIEW_DARK".equals(userviewId) ) { //used by builder preview
                Userview userview = new Userview();
                
                theme = new AjaxUniversalTheme();
                theme.setRequestParameters(requestParameters);
                theme.setProperties(new HashMap());
                theme.setUserview(userview);
            } else {
                UserviewDefinition userviewDef = userviewDefinitionDao.loadById(userviewId, appDef);
                if (userviewDef != null) {
                    String json = userviewDef.getJson();
                    //process json with hash variable
                    json = AppUtil.processHashVariable(json, null, StringUtil.TYPE_JSON, null, appDef);

                    try {
                        Userview userview = new Userview();

                        //set userview properties
                        JSONObject userviewObj = new JSONObject(json);
                        userview.setProperties(PropertyUtil.getProperties(userviewObj.getJSONObject("properties")));

                        JSONObject settingObj = userviewObj.getJSONObject("setting");
                        JSONObject themeObj = settingObj.getJSONObject("properties").getJSONObject("theme");

                        theme = getTheme(themeObj, requestParameters, userview, false);
                    } catch (Exception e) {
                        LogUtil.debug(getClass().getName(), "get userview theme error.");
                    }
                }
            }
        }
        return theme;
    }

    /**
     * Gets userview description from json definition
     * @param json
     * @return 
     */
    public String getUserviewDescription(String json) {
        try {
            JSONObject userviewObj = new JSONObject(json);
            JSONObject settingObj = userviewObj.getJSONObject("setting");
            Object description = PropertyUtil.getProperties(settingObj.getJSONObject("properties")).get("userviewDescription");
            return (description != null) ? description.toString() : "";
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "Get Userview Description Error!!");
        }
        return "";
    }

    /**
     * Gets the userview theme used by an userview
     * @param appId
     * @param version
     * @param userviewId
     * @return 
     */
    public Set<String> getAllMenuIds(String appId, String version, String userviewId) {
        Set<String> ids = new HashSet<String>();
        
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        UserviewDefinition userviewDef = userviewDefinitionDao.loadById(userviewId, appDef);
        if (userviewDef != null) {
            String json = userviewDef.getJson();

            try {
                //set userview properties
                JSONObject userviewObj = new JSONObject(json);
                JSONArray categoriesArray = userviewObj.getJSONArray("categories");
                for (int i = 0; i < categoriesArray.length(); i++) {
                    JSONObject categoryObj = (JSONObject) categoriesArray.get(i);
                    JSONArray menusArray = categoryObj.getJSONArray("menus");
                    for (int j = 0; j < menusArray.length(); j++) {
                        JSONObject menuObj = (JSONObject) menusArray.get(j);
                        JSONObject props = menuObj.getJSONObject("properties");
                        String id = props.getString("id");
                        String customId = (props.has("customId"))?props.getString("customId"):null;
                        if (customId != null && !customId.isEmpty()) {
                            ids.add(customId);
                        } else {
                            ids.add(id);
                        }
                    }
                }
            } catch (Exception e) {
                LogUtil.debug(getClass().getName(), "get userview menu ids error.");
            }
        }
        
        return ids;
    }
    
    /**
     * Gets the userview menu tree
     * @param appId
     * @param version
     * @param userviewId
     * @return 
     */
    public JSONObject getMenuTree(AppDefinition appDef, String userviewId) {
        JSONObject obj = new JSONObject();
        
        Collection<UserviewDefinition> userviews = null;
        if (userviewId != null) {
            userviews = new ArrayList<UserviewDefinition>();
            UserviewDefinition userviewDef = userviewDefinitionDao.loadById(userviewId, appDef);
            if (userviewDef == null) {
                LogUtil.warn(getClass().getName(), "userview '" + userviewId + "' not found");
            } else {
                userviews.add(userviewDef);
            }
        } else {
            userviews = appDef.getUserviewDefinitionList();
        }
        
        if (userviews != null && !userviews.isEmpty()) {
            for (UserviewDefinition userviewDef : userviews) {
                JSONObject temp = new JSONObject();
                
                if (userviewDef != null) {
                    String json = userviewDef.getJson();
                    try {
                        //set userview properties
                        JSONObject userviewObj = new JSONObject(json);
                        JSONArray categoriesArray = userviewObj.getJSONArray("categories");
                        for (int i = 0; i < categoriesArray.length(); i++) {
                            JSONArray arr = new JSONArray();

                            JSONObject categoryObj = (JSONObject) categoriesArray.get(i);
                            JSONObject categoryPropObj = categoryObj.getJSONObject("properties");
                            JSONArray menusArray = categoryObj.getJSONArray("menus");
                            for (int j = 0; j < menusArray.length(); j++) {
                                JSONObject menuObj = (JSONObject) menusArray.get(j);
                                JSONObject props = menuObj.getJSONObject("properties");
                                String id = props.getString("id");
                                String customId = (props.has("customId"))?props.getString("customId"):null;
                                if (customId != null && !customId.isEmpty()) {
                                    id = customId;
                                }

                                Map opt = new HashMap();
                                opt.put("value", id);
                                opt.put("label", StringUtil.stripAllHtmlTag(AppUtil.processHashVariable(props.getString("label"), null, null, null)));
                                arr.put(opt);
                            }

                            if (arr.length() > 0) {
                                temp.put(StringUtil.stripAllHtmlTag(AppUtil.processHashVariable(categoryPropObj.getString("label"), null, null, null)), arr);
                            }
                        }

                        //if retreive specify userview or only 1 UI, replace the root object
                        if (userviewId != null || userviews.size() == 1) {
                            obj = temp;
                        } else {
                            obj.put(StringUtil.stripAllHtmlTag(AppUtil.processHashVariable(userviewDef.getName(), null, null, null)), temp);
                        }
                    } catch (Exception e) {
                        LogUtil.debug(getClass().getName(), "get userview menu tree error.");
                    }
                }
            }
        }
        
        return obj;
    }
    
    public Map convertRequestParamMap(Map params) {
        Map result = new HashMap();
        for (String key : (Set<String>) params.keySet()) {
            key = StringEscapeUtils.escapeHtml(key);
            String[] paramValue = (String[]) params.get(key);
            if (paramValue.length == 1) {
                result.put(key, paramValue[0]);
            } else {
                result.put(key, paramValue);
            }
        }
        return result;
    }
    
    public UserviewDefinition getDefaultUserview() {
        // check for app center userview setting
        String defaultUserviewProperty = "defaultUserview";
        UserviewDefinition defaultUserview = null;
        Setting defaultUserviewSetting = setupManager.getSettingByProperty(defaultUserviewProperty);
        if (defaultUserviewSetting != null) {
            // check app center userview is published
            String defaultUserviewValue = defaultUserviewSetting.getValue();
            StringTokenizer st = new StringTokenizer(defaultUserviewValue, "/");
            String appId = (st.hasMoreTokens()) ? st.nextToken() : null;
            String userviewId = (st.hasMoreTokens()) ? st.nextToken() : null;
            if (appId != null && userviewId != null) {
                AppDefinition appDef = appService.getPublishedAppDefinition(appId);
                if (appDef != null) {
                    defaultUserview = userviewDefinitionDao.loadById(userviewId, appDef);
                }
            }            
        } else {
            workflowUserManager.setSystemThreadUser(true);
            
            // import default app center app
            String path = "/setup/apps/APP_appcenter7-1.zip";
            LogUtil.info(getClass().getName(), "Import default app center " + path);
            InputStream in = null;
            try {
                in = getClass().getResourceAsStream(path);
                byte[] fileContent = IOUtils.toByteArray(in);
                final AppDefinition appDef = appService.importApp(fileContent);
                if (appDef != null) {
                    TransactionTemplate transactionTemplate = (TransactionTemplate) AppUtil.getApplicationContext().getBean("transactionTemplate");
                    transactionTemplate.execute(new TransactionCallback<Object>() {
                        public Object doInTransaction(TransactionStatus ts) {
                            appService.publishApp(appDef.getId(), null);
                            return null;
                        }
                    });
                    // get app center userview
                    Collection<UserviewDefinition> userviewList = userviewDefinitionDao.getList(appDef, null, null, null, null);
                    if (!userviewList.isEmpty()) {
                        String userviewId = userviewList.iterator().next().getId();
                        defaultUserview = userviewDefinitionDao.loadById(userviewId, appDef);

                        if (defaultUserview == null) {
                            LogUtil.warn(getClass().getName(), "default userview '" + userviewId + "' not found after app center import");
                        } else {
                            // save setting
                            String value = defaultUserview.getAppId() + "/" + defaultUserview.getId();
                            Setting newSetting = new Setting();
                            newSetting.setProperty(defaultUserviewProperty);
                            newSetting.setValue(value);
                            setupManager.saveSetting(newSetting);      
                        }
                    }
                }
            } catch (Exception ex) {
                LogUtil.error(getClass().getName(), ex, "Failed to import default app center " + path);
            } finally {
                try {
                    if (in != null) {
                        in.close();
                    }
                } catch (IOException e) {
                }
                
                workflowUserManager.setSystemThreadUser(false);
            }
        }
        return defaultUserview;
    }

    public boolean isDefaultUserview(String appId, String userviewId) {
        boolean result = false;
        String userviewPath = appId + "/" + userviewId;
        Setting defaultUserviewSetting = setupManager.getSettingByProperty("defaultUserview");
        if (defaultUserviewSetting != null) {
            // check app center userview is published
            String defaultUserviewValue = defaultUserviewSetting.getValue();
            result = userviewPath.equals(defaultUserviewValue);
        }
        return result;
    }
    
    public UserviewDefinition combinedUserviewDefinition(UserviewDefinition userviewDef) {
        return combinedUserviewDefinition(userviewDef, false);
    }
    
    public UserviewDefinition combinedUserviewDefinition(UserviewDefinition userviewDef, boolean isCopy) {
        try {
            JSONObject userviewObj = new JSONObject(userviewDef.getJson());
            JSONArray categoriesArray = userviewObj.getJSONArray("categories");
            for (int i = 0; i < categoriesArray.length(); i++) {
                JSONObject categoryObj = (JSONObject) categoriesArray.get(i);
                JSONArray menusArray = categoryObj.getJSONArray("menus");
                for (int j = 0; j < menusArray.length(); j++) {
                    JSONObject menuObj = (JSONObject) menusArray.get(j);
                    loadPageDefinition(menuObj, userviewDef.getAppDefinition(), isCopy);
                }
            }
            
            userviewDef.setJson(userviewObj.toString(0));
        } catch (Exception e) {
            LogUtil.error(UserviewService.class.getName(), e, "");
        }
        
        return userviewDef;
    } 
    
    public void loadPageDefinition(JSONObject menuObj, AppDefinition appDef, boolean isCopy) throws JSONException {
        JSONObject properties = menuObj.getJSONObject("properties");
        String id = properties.getString("id");
        String newId = id;
        if (isCopy) {
            newId = UuidGenerator.getInstance().getUuid();
            properties.put("id", newId);
        }
        
        BuilderDefinition page = builderDefinitionDao.loadById("up-"+id, appDef);
        if (page != null) {
            JSONObject pageObj = new JSONObject(page.getJson());
            if (isCopy) {
                pageObj.getJSONObject("properties").put("id", "up-" + newId);
            }
            menuObj.put("referencePage", pageObj);
        }
        
        if (menuObj.has("menus")) {
            JSONArray menusArray = menuObj.getJSONArray("menus");
            for (int j = 0; j < menusArray.length(); j++) {
                JSONObject mObj = (JSONObject) menusArray.get(j);
                loadPageDefinition(mObj, appDef, isCopy);
            }
        }
    }
    
    public String saveUserviewPages(String json, String userviewId, AppDefinition appDef) {
        try {
            Set<String> menuIds = new HashSet<>();

            JSONObject userviewObj = new JSONObject(json);
            JSONArray categoriesArray = userviewObj.getJSONArray("categories");
            for (int i = 0; i < categoriesArray.length(); i++) {
                JSONObject categoryObj = (JSONObject) categoriesArray.get(i);
                JSONArray menusArray = categoryObj.getJSONArray("menus");
                for (int j = 0; j < menusArray.length(); j++) {
                    JSONObject menuObj = (JSONObject) menusArray.get(j);
                    savePageDefinition(menuObj, userviewId, appDef, menuIds);
                }
            }

            // Detect DB driver from DynamicDataSourceManager
            Properties properties = DynamicDataSourceManager.getProperties();
            String driver = properties.getProperty("workflow" + DynamicDataSource.DRIVER);
            
            //clear removed page definition, find the page definition description is userview id and it is not appear in the found menu ids
            StringBuilder condition = new StringBuilder();
            condition.append("AND e.type = ? ");

            if (driver.startsWith("oracle.jdbc.")) {
                condition.append("AND TO_CHAR(e.description) = ?");
            } else {
                // MySQL, MSSQL, etc.
                condition.append("AND e.description = ?");
            }

            Collection<Object> params = new ArrayList<>();
            params.add(TYPE);
            params.add(userviewId);

            if (!menuIds.isEmpty()) {
                condition.append(" AND e.id NOT IN ?");
                params.add(menuIds);
            }

            Collection<BuilderDefinition> removed = builderDefinitionDao.find(condition.toString(), params.toArray(), appDef, null, null, null, null);

            if (removed != null && !removed.isEmpty()) {
                for (BuilderDefinition d : removed) {
                    builderDefinitionDao.delete(d);
                }
            }

            json = userviewObj.toString(0);
        } catch (Exception e) {
            LogUtil.error(UserviewService.class.getName(), e, "");
        }

        return json;
    }
    
    /**
     * Prepare the theme based on setting or fallback to default theme
     * 
     * @param themeObj
     * @param requestParameters
     * @param userview
     * @return 
     */
    public UserviewTheme getTheme(JSONObject themeObj, Map<String, Object> requestParameters, Userview userview, boolean preview) {
        UserviewTheme theme = null;
        JSONObject themeProperties = null;
        
        if (themeObj != null) {
            String themeClassName = themeObj.getString("className");
            
            if (isThemeBuilder(themeClassName)) {
                // If the Theme Builder is used, get the properties from the Theme Builder.
                String[] result = getBuilderTheme(themeClassName);
                themeClassName = result[0];
                if (!preview) {
                    themeProperties = getThemeProperties(result[1]);
                } else {
                    themeProperties = themeObj.getJSONObject("properties");
                }
                if (themeProperties != null) {
                    themeProperties.put("themeID", result[1]);
                }
            } else {
                themeProperties = themeObj.getJSONObject("properties");
            }

            if (themeProperties != null) {
                theme = (UserviewTheme) pluginManager.getPlugin(themeClassName);
            }
        }
        
        if (theme == null) {
            String defaultTheme = ResourceBundleUtil.getMessage("generator.userview.theme");
            theme = (UserviewTheme) pluginManager.getPlugin(defaultTheme);
            
            //just incase the message is override to an invalid theme class name.
            if (theme == null) {
                theme = new Dx8TrimedaTheme(); //use Trimeda as default
                defaultTheme = theme.getClassName();
            }
            
            //retrieve the properties for the default theme
            String defaultThemePropertiesKey = "generator.userview.theme." + defaultTheme + ".properties";
            String defaultThemeProperties = ResourceBundleUtil.getMessage(defaultThemePropertiesKey);
            if (defaultThemeProperties == null || defaultThemeProperties.isEmpty()) {
                defaultThemeProperties = ResourceBundleUtil.getMessage("generator.userview.theme.default.properties");
            }
            
            if (defaultThemeProperties == null) {
                defaultThemeProperties = "";
            }
            
            defaultThemeProperties = "{" + defaultThemeProperties + "}";
            themeProperties = new JSONObject(defaultThemeProperties);
        }
        
        theme.setProperties(PropertyUtil.getProperties(themeProperties));
        theme.setRequestParameters(requestParameters);
        theme.setUserview(userview);
                
        return theme;        
    }
    
    protected void savePageDefinition(JSONObject menuObj, String userviewId, AppDefinition appDef, Set<String> menuIds) throws JSONException {
        if (menuObj.has("referencePage")) {
            JSONObject properties = menuObj.getJSONObject("properties");
            String id = properties.getString("id");
            
            String name = StringUtil.stripAllHtmlTag(properties.getString("label"));
            if (name.length() > 255) {
                name = name.substring(0, 255);
            }
            name = StringUtil.unescapeString(name,StringUtil.TYPE_HTML,null);
            
            BuilderDefinition page = builderDefinitionDao.loadById("up-"+id, appDef);
            if (page != null) {
                page.setName(name);
                page.setJson(menuObj.getJSONObject("referencePage").toString(0));
                
                builderDefinitionDao.update(page);
            } else {
                page = new BuilderDefinition();
                page.setAppDefinition(appDef);
                page.setId("up-"+id);
                page.setName(name);
                page.setType(TYPE);
                page.setJson(menuObj.getJSONObject("referencePage").toString(0));
                page.setDescription(userviewId);

                builderDefinitionDao.add(page);
            }
            menuIds.add("up-"+id);
            
            menuObj.remove("referencePage");
        }
        
        if (menuObj.has("menus")) {
            JSONArray menusArray = menuObj.getJSONArray("menus");
            for (int j = 0; j < menusArray.length(); j++) {
                JSONObject mObj = (JSONObject) menusArray.get(j);
                savePageDefinition(mObj, userviewId, appDef, menuIds);
            }
        }
    }
    
    // Get theme builder properties by using theme builder ID
    public JSONObject getThemeProperties(String themeBuilderID) {
        JSONObject json = null;
        if (!themeBuilderID.isEmpty()) {
            AppDefinition appDef = AppUtil.getCurrentAppDefinition();

            BuilderDefinitionDao dao = (BuilderDefinitionDao) AppUtil.getApplicationContext().getBean("builderDefinitionDao");
            BuilderDefinition def = dao.loadById(themeBuilderID, appDef);
            if (def != null) {
                JSONObject themeProperties = new JSONObject(def.getJson());
                json = themeProperties.getJSONObject("theme").getJSONObject("properties");
            }
        }
        return json;
    }
    
    // Check if theme builder is used
    public boolean isThemeBuilder(String className) {
        return className.startsWith("org.joget.plugin.enterprise.BuilderTheme") && !className.equalsIgnoreCase("org.joget.plugin.enterprise.BuilderTheme");
    }
    
    //Seperate the classname to get theme classname and theme builder ID
    public static String[] getBuilderTheme(String className) {
        int lastIndex = className.lastIndexOf('.');

        if (lastIndex != -1) {
            String beforeLastDot = className.substring(0, lastIndex);     // Before the last dot
            String afterLastDot = className.substring(lastIndex + 1);     // After the last dot
            return new String[]{beforeLastDot, afterLastDot};
        }

        return new String[]{className, ""};
    }

    /**
     * If the stored theme class does not exist in the plugin manager,
     * replace it with the platform default theme so the UI Builder
     * settings panel shows a valid selection instead of a blank field.
     */
    public String normalizeDeprecatedTheme(String json) {
        try {
            JSONObject userviewObj = new JSONObject(json);
            JSONObject settingObj = userviewObj.getJSONObject("setting");
            JSONObject settingProperties = settingObj.getJSONObject("properties");

            if (settingProperties.has("theme")) {
                JSONObject themeObj = settingProperties.getJSONObject("theme");
                String themeClassName = themeObj.optString("className", "");

                // Skip Theme Builder entries — they use a composite className and have their own resolution path
                if (!isThemeBuilder(themeClassName) && !themeClassName.isEmpty()) {
                    if (pluginManager.getPlugin(themeClassName) == null) {
                        // Theme class not found — replace with the platform default (mirrors getTheme() fallback logic)
                        String defaultThemeClassName = ResourceBundleUtil.getMessage("generator.userview.theme");
                        if (pluginManager.getPlugin(defaultThemeClassName) == null) {
                            defaultThemeClassName = new Dx8TrimedaTheme().getClassName();
                        }
                        // Retrieve the default properties the same way getTheme() does
                        String defaultThemePropertiesKey = "generator.userview.theme." + defaultThemeClassName + ".properties";
                        String defaultThemeProperties = ResourceBundleUtil.getMessage(defaultThemePropertiesKey);
                        if (defaultThemeProperties == null || defaultThemeProperties.isEmpty()) {
                            defaultThemeProperties = ResourceBundleUtil.getMessage("generator.userview.theme.default.properties");
                        }
                        if (defaultThemeProperties == null) {
                            defaultThemeProperties = "";
                        }
                        themeObj.put("className", defaultThemeClassName);
                        themeObj.put("properties", new JSONObject("{" + defaultThemeProperties + "}"));
                        settingProperties.put("theme", themeObj);
                        settingObj.put("properties", settingProperties);
                        userviewObj.put("setting", settingObj);
                        return userviewObj.toString(0);
                    }
                }
            }
        } catch (Exception e) {
            LogUtil.debug(UserviewService.class.getName(), "normalizeDeprecatedTheme error.");
        }
        return json;
    }
}
