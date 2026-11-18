package org.joget.apps.userview.service;

import org.joget.apps.datalist.service.DataListUtil;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.apache.commons.io.FileUtils;
import org.joget.apps.app.dao.UserviewDefinitionDao;
import org.joget.apps.app.model.*;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.datalist.model.DataList;
import org.joget.apps.datalist.model.DataListAction;
import org.joget.apps.datalist.model.DataListCollection;
import org.joget.apps.datalist.model.DataListColumn;
import org.joget.apps.datalist.service.DataListDecorator;
import org.joget.apps.userview.lib.AjaxUniversalTheme;
import org.joget.apps.userview.model.*;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.ResourceBundleUtil;
import org.joget.commons.util.SecurityUtil;
import org.joget.commons.util.SetupManager;
import org.joget.commons.util.StringUtil;
import org.joget.directory.model.User;
import org.joget.plugin.base.Plugin;
import org.joget.plugin.base.PluginManager;
import org.joget.plugin.property.service.PropertyUtil;
import org.joget.workflow.util.WorkflowUtil;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.springframework.beans.BeansException;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.stereotype.Service;
import org.springframework.util.ClassUtils;
import org.springframework.web.context.ServletContextAware;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import jakarta.servlet.jsp.JspTagException;
import java.io.File;
import java.io.StringWriter;
import org.joget.apps.app.service.AppDevUtil;

/**
 * Utility methods used by userview for rendering
 * 
 */
@Service("userviewUtil")
public class UserviewUtil implements ApplicationContextAware, ServletContextAware {

    static ApplicationContext appContext;
    static ServletContext servletContext;

    public void setApplicationContext(ApplicationContext ac) throws BeansException {
        appContext = ac;
    }

    public static ApplicationContext getApplicationContext() {
        return appContext;
    }

    public void setServletContext(ServletContext sc) throws BeansException {
        servletContext = sc;
    }

    public static ServletContext getServletContext() {
        return servletContext;
    }

    /**
     * Method used to retrieve HTML template of an userview theme
     * @param theme
     * @param data
     * @param templatePath
     * @return 
     */
    public static String getTemplate(UserviewTheme theme, Map data, String templatePath) {
        return getTemplate(theme, data, templatePath, null);
    }

    /**
     * Method used to retrieve HTML template of an userview theme with i18n supported
     * @param theme
     * @param data
     * @param templatePath
     * @return 
     */
    public static String getTemplate(UserviewTheme theme, Map data, String templatePath, String translationPath) {
        PluginManager pluginManager = (PluginManager) AppUtil.getApplicationContext().getBean("pluginManager");

        if (data == null) {
            data = new HashMap();
        }

        data.put("theme", theme);

        String content = pluginManager.getPluginFreeMarkerTemplate(data, theme.getClassName(), templatePath, translationPath);
        return content;
    }
    
    /**
     * Returns the root cause of a page render error (class and message) for users who can design
     * the current app, so they keep their debugging information, or null for everyone else, who
     * only see the generic error page. The full error is logged by the caller.
     * @param error the render error
     * @return the detail to show, or null
     */
    public static String getMenuErrorDetail(Throwable error) {
        return getMenuErrorDetail(error, DataListUtil.canCurrentUserViewErrorDetail());
    }

    static String getMenuErrorDetail(Throwable error, boolean showDetail) {
        if (!showDetail || error == null) {
            return null;
        }
        Throwable cause = error;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause.toString();
    }

    /**
     * Method used to retrieve HTML template of an userview menu
     * @param menu
     * @return
     * @throws RuntimeException 
     */
    public static String getUserviewMenuHtml(UserviewMenu menu) throws RuntimeException {
        String content = UserviewCache.getCachedContent(menu, UserviewCache.CACHE_TYPE_PAGE);
        if (content == null) {
            String jspPage = menu.getReadyJspPage();
            if (jspPage != null && !jspPage.isEmpty()) {
                Map<String, Object> modelMap = new HashMap<String, Object>();
                modelMap.put("properties", menu.getProperties());
                modelMap.put("requestParameters", menu.getRequestParameters());
                content = UserviewUtil.renderJspAsString(jspPage, modelMap);
            } else {
                content = menu.getReadyRenderPage();
            }
            UserviewCache.setCachedContent(menu, UserviewCache.CACHE_TYPE_PAGE, content);
        }
        return content;
    }
    
    /**
     * Method used to retrieve HTML template of an userview menu
     * @param menu
     * @return
     * @throws RuntimeException 
     */
    public static String getUserviewMenuHtmlWithoutCache(UserviewMenu menu) throws RuntimeException {
        String content = "";
        String jspPage = menu.getReadyJspPage();
        if (jspPage != null && !jspPage.isEmpty()) {
            Map<String, Object> modelMap = new HashMap<String, Object>();
            modelMap.put("properties", menu.getProperties());
            modelMap.put("requestParameters", menu.getRequestParameters());
            content = UserviewUtil.renderJspAsString(jspPage, modelMap);
        } else {
            content = menu.getReadyRenderPage();
        }
        return content;
    }

    /**
     * Method used to convert a jsp page as HTML template
     * @param viewName
     * @param modelMap
     * @return 
     */
    public static String renderJspAsString(String viewName, Map<String, Object> modelMap) {
        if (viewName == null) {
            return null;
        }

        String result = null;

        StringWriter sout = new StringWriter();
        StringBuffer sbuffer = sout.getBuffer();

        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        HttpServletResponse response = WorkflowUtil.getHttpServletResponse();
        HttpServletResponse swallowingResponse = new SwallowingHttpServletResponse(response, sout, "UTF-8");
        HttpServletResponse wrapper = new HttpServletResponseWrapper(swallowingResponse);

        try {
            //Add the modelMap to the request as attributes
            addModelAsRequestAttributes(request, modelMap);

            // Using UTF-8 for the rendered JSP
            swallowingResponse.setContentType("text/html; charset=utf-8");

            RequestDispatcher dispatcher = servletContext.getRequestDispatcher("/WEB-INF/jsp/" + viewName);
            
            dispatcher.include(request, wrapper);

            result = sbuffer.toString();
            
            //fix fmt:message labels become ???
            if (result != null && result.contains("???")) {
                PluginManager pluginManager = (PluginManager) AppUtil.getApplicationContext().getBean("pluginManager");
                result = result.replaceAll(StringUtil.escapeRegex("???"), StringUtil.escapeRegex("@@"));
                result = pluginManager.processPluginTranslation(result, "org.joget.apps.userview.lib.AjaxUniversalTheme", null); //using an exisitng theme plugin
                result = result.replaceAll(StringUtil.escapeRegex("@@"), StringUtil.escapeRegex("???"));
            }
        } catch (Exception e) {
            // get root cause
            Throwable cause = e.getCause();
            while (cause != null && cause.getCause() != null) {
                cause = cause.getCause();
            }
            if (cause instanceof JspTagException && cause.getMessage() == null) {
                // ignore JSP exceptions without any message to avoid log clutter
            } else {
                LogUtil.error("UserviewUtil", e, viewName);
            }
        }

        return result;
    }

    private static void addModelAsRequestAttributes(ServletRequest request, Map<String, Object> modelMap) {
        if (modelMap != null && request != null) {
            for (Map.Entry<String, Object> entry : modelMap.entrySet()) {
                String modelName = entry.getKey();
                Object modelValue = entry.getValue();
                if (modelValue != null) {
                    request.setAttribute(modelName, modelValue);
                } else {
                    request.removeAttribute(modelName);
                }
            }
        }
    }
    
    public static String appendPropertyOptions(String propertyOptions, String additionalProperties) {
        if (propertyOptions != null && !propertyOptions.isEmpty() && additionalProperties != null && !additionalProperties.isEmpty() ) {
            propertyOptions = propertyOptions.substring(0, propertyOptions.lastIndexOf("]")) + "," + additionalProperties + "]"; 
        }
        return propertyOptions;
    }
    
    public static boolean checkUserviewInboxEnabled(UserviewDefinition userviewDef) {
        boolean inboxEnabled = false;
        if (userviewDef != null) {
            try {
                String json = userviewDef.getJson();
                JSONObject userviewObj = new JSONObject(json);
                JSONObject settingObj = userviewObj.getJSONObject("setting");
                JSONObject themeObj = settingObj.getJSONObject("properties").getJSONObject("theme");
                String inboxSetting = themeObj.getJSONObject("properties").getString("inbox");
                if (inboxSetting != null) {
                    inboxEnabled = !"".equals(inboxSetting);
                }
            } catch (JSONException ex) {
                //ignore
            }
        }
        return inboxEnabled;
    }
    
    public static Boolean getPermisionResult(JSONObject permissionObj, Map requestParameters, User currentUser) throws JSONException {
        // if no permission plugin is specified in userview, we assume it as allow
        // return true if permissionObj is null or className does not exist or is empty
        if (permissionObj == null || !permissionObj.has("className")) {
            return true;
        }
        String permissionClassName = permissionObj.getString("className");
        if (permissionClassName.isEmpty()) {
            return true;
        }

        // only return false if the plugin is specified but not found in the system
        PluginManager pluginManager = (PluginManager) AppUtil.getApplicationContext().getBean("pluginManager");
        Permission permission = (Permission) pluginManager.getPlugin(permissionClassName);
        if (permission == null) {
            return false;
        }

        if (permissionObj.has("properties")) {
            permission.setProperties(PropertyUtil.getProperties(permissionObj.getJSONObject("properties")));
        }
        permission.setRequestParameters(requestParameters);
        permission.setCurrentUser(currentUser);
        return permission.isAuthorize();
    }

    /**
     * Method used to evaluate rules for a user with multiple assigned roles and return every
     * permission_key the current user satisfies. A rule that fails to evaluate is skipped, but when
     * no rule is satisfied and any rule failed, an exception is thrown so the caller denies the
     * userview instead of falling back to the default permission
     * @param permissionRules
     * @param requestParameters
     * @param currentUser
     * @return
     * @throws JSONException
     */
    public static Set<String> getSatisfiedPermissionKeys(JSONArray permissionRules, Map requestParameters, User currentUser) throws JSONException {
        return evaluatePermissionRules(permissionRules, requestParameters, currentUser, false);
    }

    /**
     * Method used to check whether the current user satisfies any of the userview permission_rules. Stops at the
     * first satisfied rule, and like getSatisfiedPermissionKeys, throws an exception when no rule is satisfied and
     * any rule failed to evaluate
     * @param permissionRules
     * @param requestParameters
     * @param currentUser
     * @return
     */
    public static boolean isPermissionRuleSatisfied(JSONArray permissionRules, Map requestParameters, User currentUser) {
        return !evaluatePermissionRules(permissionRules, requestParameters, currentUser, true).isEmpty();
    }

    private static Set<String> evaluatePermissionRules(JSONArray permissionRules, Map requestParameters, User currentUser, boolean stopAtFirstSatisfied) {
        Set<String> satisfiedKeys = new LinkedHashSet<String>();
        Exception evaluationError = null;
        if (permissionRules != null) {
            for (int i = 0; i < permissionRules.length(); i++) {
                // a rule that fails to evaluate is treated as not satisfied, so it cannot revoke access granted by other rules
                try {
                    JSONObject rule = permissionRules.getJSONObject(i);
                    if (rule.has("permission")) {
                        JSONObject permissionObj = rule.optJSONObject("permission");
                        if (getPermisionResult(permissionObj, requestParameters, currentUser)) {
                            satisfiedKeys.add(rule.getString("permission_key"));
                            if (stopAtFirstSatisfied) {
                                break;
                            }
                        }
                    }
                } catch (Exception e) {
                    if (evaluationError == null) {
                        evaluationError = e;
                    }
                    LogUtil.warn(UserviewUtil.class.getName(), "Skipped userview permission rule at index " + i + ", unable to evaluate: " + e.toString());
                }
            }
        }
        // without a satisfied rule, the failed rule may be the one meant to restrict this user, so fail closed
        if (satisfiedKeys.isEmpty() && evaluationError != null) {
            throw new IllegalStateException("No userview permission rule satisfied and at least one rule failed to evaluate", evaluationError);
        }
        return satisfiedKeys;
    }

    /**
     * Method used to resolve the effective permission_rules override for a user with multiple
     * assigned roles, using most-permissive-wins(Union) semantics. Returns null, the default allow,
     * also when no key is given, so callers must handle an element that no satisfied key reaches
     * @param permissionRulesMap
     * @param satisfiedKeys
     * @return
     * @throws JSONException
     */
    public static JSONObject resolveEffectiveRule(JSONObject permissionRulesMap, Set<String> satisfiedKeys) throws JSONException {
        JSONObject leastRestrictiveRule = null;
        int leastRestrictiveRank = Integer.MAX_VALUE;
        for (String key : satisfiedKeys) {
            // a value that is not a rule object is no override, the same as in getReachableKeys
            JSONObject ruleObj = (permissionRulesMap != null) ? permissionRulesMap.optJSONObject(key) : null;
            if (ruleObj == null) {
                return null;
            }
            int rank = getRuleRestrictiveness(ruleObj);
            if (rank == 0) {
                return ruleObj;
            }
            if (rank < leastRestrictiveRank) {
                leastRestrictiveRank = rank;
                leastRestrictiveRule = ruleObj;
            }
        }
        return leastRestrictiveRule;
    }

    /**
     * Ranks a category or menu permission rule: 0 accessible, 1 hidden (still reachable by URL), 2 denied.
     * Categories store hidden as hide:"yes", menus store it as permissionHidden:"true".
     * @param ruleObj
     * @return
     */
    private static int getRuleRestrictiveness(JSONObject ruleObj) {
        if ("true".equals(ruleObj.optString("permissionDeny"))) {
            return 2;
        }
        if ("yes".equals(ruleObj.optString("hide")) || "true".equals(ruleObj.optString("permissionHidden"))) {
            return 1;
        }
        return 0;
    }

    /**
     * Whether a resolved category or menu rule is accessible, i.e. neither hidden nor denied. Null, no override, is accessible
     * @param ruleObj
     * @return
     */
    public static boolean isRuleAccessible(JSONObject ruleObj) {
        return ruleObj == null || getRuleRestrictiveness(ruleObj) == 0;
    }

    /**
     * Returns the satisfied keys under which a category is accessible, i.e. neither hidden nor denied. A hidden category
     * also hides its menus, so a menu is only listed in the sidebar when it is accessible under one of these keys
     * @param permissionRulesMap
     * @param satisfiedKeys
     * @return
     */
    public static Set<String> getAccessibleKeys(JSONObject permissionRulesMap, Set<String> satisfiedKeys) {
        Set<String> accessibleKeys = new LinkedHashSet<String>();
        for (String key : satisfiedKeys) {
            if (isRuleAccessible((permissionRulesMap != null) ? permissionRulesMap.optJSONObject(key) : null)) {
                accessibleKeys.add(key);
            }
        }
        return accessibleKeys;
    }

    /**
     * Method used to resolve the effective page component permission_rules override for a user with
     * multiple assigned roles, using most-permissive-wins semantics. Only understands the page component
     * rule shape (hidden:"true"); category and menu rules must use the JSONObject overload. Returns null,
     * the default visible, also when no key is given, so callers must handle a component that no satisfied
     * key reaches
     * @param permissionRulesMap
     * @param satisfiedKeys
     * @return
     */
    public static Map<String, Object> resolveEffectiveRule(Map<String, Object> permissionRulesMap, Set<String> satisfiedKeys) {
        Map<String, Object> fallbackDenyRule = null;
        for (String key : satisfiedKeys) {
            Object ruleValue = (permissionRulesMap != null) ? permissionRulesMap.get(key) : null;
            Map<String, Object> ruleObj = (ruleValue instanceof Map) ? (Map<String, Object>) ruleValue : null;
            if (ruleObj == null) {
                return null;
            }
            boolean hides = "true".equalsIgnoreCase((String) ruleObj.get("hidden"));
            if (!hides) {
                return ruleObj;
            }
            if (fallbackDenyRule == null) {
                fallbackDenyRule = ruleObj;
            }
        }
        return fallbackDenyRule;
    }

    /**
     * Returns the satisfied keys under which a category or menu does not deny access, so the elements under it
     * are only resolved against the rules that can actually reach them. A key without a rule for the element
     * reaches it, and a hidden element still reaches its children because their pages remain accessible by URL
     * @param permissionRulesMap
     * @param satisfiedKeys
     * @return
     */
    public static Set<String> getReachableKeys(JSONObject permissionRulesMap, Set<String> satisfiedKeys) {
        Set<String> reachableKeys = new LinkedHashSet<String>();
        for (String key : satisfiedKeys) {
            JSONObject ruleObj = (permissionRulesMap != null) ? permissionRulesMap.optJSONObject(key) : null;
            if (ruleObj == null || getRuleRestrictiveness(ruleObj) < 2) {
                reachableKeys.add(key);
            }
        }
        return reachableKeys;
    }

    /**
     * Returns the satisfied keys under which a category does not deny access. Unlike a menu rule, a category rule
     * can carry its own permission plugin, which denies the category under that key when it does not authorize the
     * current user
     * @param permissionRulesMap
     * @param satisfiedKeys
     * @param requestParameters
     * @param currentUser
     * @return
     */
    public static Set<String> getReachableKeys(JSONObject permissionRulesMap, Set<String> satisfiedKeys, Map requestParameters, User currentUser) {
        Set<String> reachableKeys = new LinkedHashSet<String>();
        for (String key : getReachableKeys(permissionRulesMap, satisfiedKeys)) {
            JSONObject ruleObj = (permissionRulesMap != null) ? permissionRulesMap.optJSONObject(key) : null;
            if (ruleObj != null && ruleObj.has("permission")) {
                try {
                    if (!getPermisionResult(ruleObj.getJSONObject("permission"), requestParameters, currentUser)) {
                        continue;
                    }
                } catch (Exception e) {
                    LogUtil.debug(UserviewUtil.class.getName(), "set category permission error.");
                    continue;
                }
            }
            reachableKeys.add(key);
        }
        return reachableKeys;
    }

    /**
     * Returns the satisfied keys under which a page component is not hidden, so its child components are only
     * resolved against the rules under which they can be rendered
     * @param permissionRulesMap
     * @param satisfiedKeys
     * @return
     */
    public static Set<String> getVisibleKeys(Map<String, Object> permissionRulesMap, Set<String> satisfiedKeys) {
        Set<String> visibleKeys = new LinkedHashSet<String>();
        for (String key : satisfiedKeys) {
            Object ruleValue = (permissionRulesMap != null) ? permissionRulesMap.get(key) : null;
            if (!(ruleValue instanceof Map) || !"true".equalsIgnoreCase((String) ((Map) ruleValue).get("hidden"))) {
                visibleKeys.add(key);
            }
        }
        return visibleKeys;
    }

    public static String getManifest(String appId, String userviewId) {
        String manifest = "";
        AppService appService = (AppService)AppUtil.getApplicationContext().getBean("appService");
        UserviewService userviewService = (UserviewService)AppUtil.getApplicationContext().getBean("userviewService");
        UserviewDefinitionDao userviewDefinitionDao = (UserviewDefinitionDao)AppUtil.getApplicationContext().getBean("userviewDefinitionDao");
        AppDefinition appDef = appService.getPublishedAppDefinition(appId);
        if (appDef != null) {
            UserviewDefinition userviewDef = userviewDefinitionDao.loadById(userviewId, appDef);
            if (userviewDef != null) {
                String json = userviewDef.getJson();
                UserviewSetting userviewSetting = userviewService.getUserviewSetting(appDef, json);
                UserviewTheme theme = userviewSetting.getTheme();
                if (theme instanceof UserviewPwaTheme) {
                    manifest = ((UserviewPwaTheme)theme).getManifest(appId, userviewId);
                }
            }
        }
        return manifest;    
    }
    
    public static String getServiceWorker(String appId, String userviewId, String userviewKey) {
        String serviceWorkerJs = "";
        AppService appService = (AppService)AppUtil.getApplicationContext().getBean("appService");
        UserviewService userviewService = (UserviewService)AppUtil.getApplicationContext().getBean("userviewService");
        UserviewDefinitionDao userviewDefinitionDao = (UserviewDefinitionDao)AppUtil.getApplicationContext().getBean("userviewDefinitionDao");
        AppDefinition appDef = appService.getPublishedAppDefinition(appId);
        if (appDef != null) {
            UserviewDefinition userviewDef = userviewDefinitionDao.loadById(userviewId, appDef);
            if (userviewDef != null) {
                String json = userviewDef.getJson();
                JSONObject userviewJsonObj = new JSONObject(json);
                UserviewSetting userviewSetting = userviewService.getUserviewSetting(appDef, json);
                UserviewTheme theme = userviewSetting.getTheme();
                if (theme instanceof AjaxUniversalTheme) {
                    HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
                    Map requestParameters = new HashMap<String, Object>();
                    requestParameters = userviewService.convertRequestParamMap(request.getParameterMap());
                    requestParameters.put("contextPath", request.getContextPath());
                    requestParameters.put("isPreview",false);
                    requestParameters.put("embed", false);
                    requestParameters.put("appId", appDef.getAppId());
                    requestParameters.put("appVersion", appDef.getVersion().toString());

                    Userview userview = new Userview();
                    userview.setParams(requestParameters);

                    try {
                        //set userview properties
                        userview.setProperties(PropertyUtil.getProperties(userviewJsonObj.getJSONObject("properties")));

                        userview.setCategories(new ArrayList<UserviewCategory>());
                    } catch (Exception ex) {
                        LogUtil.error(UserviewUtil.class.getName(), ex, "Create Userview Error!!");
                    }
                    
                    userview.setSetting(userviewSetting);
                    theme.setUserview(userview);
                }
                if (theme instanceof UserviewPwaTheme) {
                    int themeHash = userviewJsonObj
                            .getJSONObject("setting")
                            .getJSONObject("properties")
                            .getJSONObject("theme")
                            .toMap()
                            .hashCode();
                    theme.setProperty("themeHash", themeHash);
                    serviceWorkerJs = ((UserviewPwaTheme)theme).getServiceWorker(appId, userviewId, userviewKey);
                } else {
                    serviceWorkerJs = "self.addEventListener('install',function(event){self.skipWaiting();});";
                }
            }
        }
        return serviceWorkerJs;
    }
    
    public static Set<String> getAppStaticResources(AppDefinition appDef) {
        Set<String> urls = new HashSet<String>();
        
        try {
            String resourceFilePath = SecurityUtil.normalizedFileName(SetupManager.getBaseDirectory() + "/app_pwa/" + appDef.getAppId() + "/resources.json");
            Gson gson = new Gson();
            Map<Long, Set<String>> data = null;
            if ((new File(resourceFilePath)).exists()) {
                String json = FileUtils.readFileToString(new File(resourceFilePath), "UTF-8");
                data = gson.fromJson(json, new TypeToken<Map<Long, Set<String>>>(){}.getType());
            } else {
                (new File(resourceFilePath)).getParentFile().mkdirs();
            }
            
            Long lastModified = null;
            Date appLastModified = appDef.getDateModified();
            if (appLastModified != null) {
                lastModified = appLastModified.getTime();
            } else {
                // git folder not available yet
                return urls;
            }
            if (data != null && !data.isEmpty()) {
                //check date
                Long resourceLastModified = data.keySet().iterator().next();
                String bn = ResourceBundleUtil.getMessage("build.number");
                boolean hasOldBuild = false;
                if (bn != null) {
                    hasOldBuild = data.get(resourceLastModified)
                            .stream()
                            .filter(url -> url.contains("build="))
                            .anyMatch(url -> !url.contains(bn));
                }
                if (lastModified.compareTo(resourceLastModified) != 0 || hasOldBuild) {
                    data = null;
                } else {
                    return data.get(resourceLastModified);
                }
            }
            
            if (data == null) {
                data = new HashMap<Long, Set<String>>();
                
                PluginManager pluginManager = (PluginManager)AppUtil.getApplicationContext().getBean("pluginManager");
                Collection<Plugin> pluginList = pluginManager.list(PwaOfflineResources.class);

                if (pluginList != null && !pluginList.isEmpty()) {
                    String concatAppDef = AppDevUtil.getConcatAppDef(appDef);
                    
                    // look for plugins used in any definition file
                    Set<String> temp = null;
                    for (Plugin plugin: pluginList) {
                        String pluginClassName = ClassUtils.getUserClass(plugin).getName();
                        if (concatAppDef.contains(pluginClassName)) {
                            temp = ((PwaOfflineResources) plugin).getOfflineStaticResources();
                            if (temp != null) {
                                urls.addAll(temp);
                            }
                        }                
                    }
                }
                
                data.put(lastModified, urls);
                String json = gson.toJson(data, new TypeToken<Map<Long, Set<String>>>(){}.getType());
                FileUtils.writeStringToFile(new File(resourceFilePath), json, "UTF-8");
            }
        } catch (Exception e) {
            LogUtil.error(UserviewUtil.class.getName(), e, "");
        }
        return urls;
    }
       
    public static String getCacheUrls(String appId, String userviewId, String userviewKey, String contextPath) {
        AppService appService = (AppService)AppUtil.getApplicationContext().getBean("appService");
        UserviewService userviewService = (UserviewService)AppUtil.getApplicationContext().getBean("userviewService");
        UserviewDefinitionDao userviewDefinitionDao = (UserviewDefinitionDao)AppUtil.getApplicationContext().getBean("userviewDefinitionDao");
        AppDefinition appDef = appService.getPublishedAppDefinition(appId);
        if (appDef != null) {
            UserviewDefinition userviewDef = userviewDefinitionDao.loadById(userviewId, appDef);
            if (userviewDef != null) {
                String json = userviewDef.getJson();
                Userview userview = userviewService.createUserview(appDef, json, null, false, contextPath, null, userviewKey, false);
                Set<String> cacheUrls = new HashSet<String>();
                
                JSONObject returnJson = new JSONObject();
                
                try {
                    UserviewTheme theme = userview.getSetting().getTheme();
                    if (theme instanceof UserviewPwaTheme) {
                        returnJson.accumulate("static", getAppStaticResources(appDef));
                        
                        Set<String> themeUrls = ((UserviewPwaTheme) theme).getCacheUrls(appId, userviewId, userviewKey);
                        if (themeUrls != null && !themeUrls.isEmpty()) {
                            for (String u : themeUrls) {
                                cacheUrls.add(processUrl(u, appId, userviewId, userviewKey, null, contextPath));
                            }
                        }      
                        if (userview.getCategories() != null) {
                            for (UserviewCategory c : userview.getCategories()) {
                                if (c.getMenus() != null) {
                                    for (UserviewMenu m : c.getMenus()) {
                                        Set<String> urls = m.getOfflineCacheUrls();
                                        if (urls != null && !urls.isEmpty()) {
                                            for (String u : urls) {
                                                cacheUrls.add(processUrl(u, appId, userviewId, userviewKey, userviewService.getMenuId(m), contextPath));
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    
                    returnJson.accumulate("app", cacheUrls);
                    return returnJson.toString();
                } catch (Exception e) {
                    LogUtil.error(UserviewUtil.class.getName(), e, appId + ":" + userviewId);
                }
            }
        }
        return "{\"app\":[],\"static\":[]}";
    }
    
    protected static String processUrl(String url, String appId, String userviewId, String userviewKey, String menuId, String contextPath) {
        if (url.startsWith("?") && menuId != null && !menuId.isEmpty()) {
            url = menuId + url;
        }
        
        if (url.startsWith(contextPath) || url.startsWith("http://") || url.startsWith("https://")) {
            return url;
        } else {
            url = contextPath + "/web/userview/"+appId+"/"+userviewId+"/"+userviewKey+"/"+url;
        }
        return url;
    }
    
    public static Set<String> getDatalistCacheUrls(DataList list, boolean cacheListAction, boolean cacheAllLinks){
        Set<String> urls = new HashSet<String>();
        
        if (list != null) {
            if (cacheListAction) {
                DataListAction[] actions = list.getActions();
                if (actions != null) {
                    for (DataListAction ac : actions) {
                        String href = ac.getHref();
                        String hrefParam = ac.getHrefParam();
                        String hrefTarget = ac.getTarget();
                        if (!"post".equalsIgnoreCase(hrefTarget) 
                                && href != null && !href.isEmpty() 
                                && (hrefParam == null || hrefParam.isEmpty())) {
                            urls.add(href);
                        }
                    }
                }
            }
            if (cacheAllLinks) {
                DataListAction[] rowActions = list.getRowActions();
                DataListColumn[] columns = list.getColumns();
                if ((rowActions != null && rowActions.length > 0) || (columns != null && columns.length > 0)) {
                    DataListCollection rows = list.getRows();
                    if (rows != null) {
                        for (Object r : rows) {
                            if (columns != null) {
                                for (DataListColumn c : columns) {
                                    if (c.getAction() != null) {
                                        addDatalistRowCacheUrl(urls, c.getAction(), list, r);
                                    }
                                }
                            }
                            if (rowActions != null) {
                                for (DataListAction rac : rowActions) {
                                    addDatalistRowCacheUrl(urls, rac, list, r);
                                }
                            }
                        }
                    }
                }
            }
        }
        
        return urls;
    }
    
    protected static void addDatalistRowCacheUrl(Set<String> urls, DataListAction a, DataList list, Object row) {
        String href = a.getHref();
        if (href != null && !href.isEmpty()) {
            if (href.startsWith("?" + list.getActionParamName() + "=")) {
                return;
            }
            
            String hrefParam = a.getHrefParam();
            String hrefColumn = a.getHrefColumn();

            href = DataListDecorator.generateLinkAndMergeParams(hrefParam, hrefColumn, href, "", row);
            urls.add(href);
        }
    }

    /**
     * Ensures that the JSON's ID is equal to the definition's ID.
     *
     * <p>If not equal, updates the JSON with the definition's ID.
     *
     * @param definition the object to validate
     */
    public static void validateDefinitionIdWithJson(UserviewDefinition definition) {
        Objects.requireNonNull(definition, "UserviewDefinition cannot be null");
        Objects.requireNonNull(definition.getJson(), "UserviewDefinition JSON cannot be null");

        JSONObject jsonObject = new JSONObject(definition.getJson());
        JSONObject properties = getOrCreateJSONObject(jsonObject, "properties");
        properties.put("id", definition.getId());

        JSONObject setting = getOrCreateJSONObject(jsonObject, "setting");
        JSONObject settingProperties = getOrCreateJSONObject(setting, "properties");
        settingProperties.put("userviewId", definition.getId());

        definition.setJson(jsonObject.toString());
    }

    /**
     * Returns the child JSONObject for the given key, creating and attaching a new one if absent.
     *
     * @param parent JSONObject to operate on
     * @param key    the key to access
     * @return the JSONObject associated with the key
     */
    private static JSONObject getOrCreateJSONObject(JSONObject parent, String key) {
        JSONObject value = parent.optJSONObject(key);
        if (value == null) {
            value = new JSONObject();
            parent.put(key, value);
        }
        return value;
    }
}
