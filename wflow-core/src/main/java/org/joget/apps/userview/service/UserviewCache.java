package org.joget.apps.userview.service;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Iterator;
import javax.cache.Cache;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.form.service.FormUtil;
import org.joget.apps.userview.model.Userview;
import org.joget.apps.userview.model.UserviewMenu;
import org.joget.commons.util.DynamicCacheElement;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.LogUtil;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.joget.workflow.util.WorkflowUtil;

public class UserviewCache {

    public static final String CACHE_KEY_PREFIX = "USERVIEW";
    public static final String CACHE_TYPE_MENU = "menu";
    public static final String CACHE_TYPE_PAGE = "page";
    public static final String CACHE_SCOPE_APPLICATION = "application";
    public static final String CACHE_SCOPE_USER = "user";
    public static final String PROPERTY_SCOPE = "userviewCacheScope";
    public static final String PROPERTY_DURATION = "userviewCacheDuration";
    
    public static void clearCachedContent(String userviewId, String menuId, String scope) {
        Cache cache = AppUtil.getCache("org.joget.cache.USERVIEW_CACHE");
        if (cache != null) {
            WorkflowUserManager workflowUserManager = (WorkflowUserManager) AppUtil.getApplicationContext().getBean("workflowUserManager");
            scope = (CACHE_SCOPE_APPLICATION.equals(scope)) ? CACHE_SCOPE_APPLICATION : workflowUserManager.getCurrentUsername();
            // must match getCacheKey's actual prefix, or startsWith below never matches any key
            String prefix = getCacheKeyPrefix() + userviewId + ":" + menuId + ":" + scope + ":";
            clearCachedContentByPrefix(cache, prefix);
        }
    }

    /** Clears every cached menu/page of the given userview, regardless of menu or scope. */
    public static void clearCachedContent(String userviewId) {
        Cache cache = AppUtil.getCache("org.joget.cache.USERVIEW_CACHE");
        if (cache != null) {
            String prefix = getCacheKeyPrefix() + userviewId + ":";
            clearCachedContentByPrefix(cache, prefix);
        }
    }

    private static void clearCachedContentByPrefix(Cache cache, String prefix) {
        try {
            for (Iterator i=cache.iterator(); i.hasNext();) {
                Cache.Entry entry = (Cache.Entry)i.next();
                if (entry != null) {
                    String key = entry.getKey().toString();
                    if (key.startsWith(prefix)) {
                        i.remove();
                        if (LogUtil.isDebugEnabled(UserviewCache.class.getName())) {
                            LogUtil.debug(UserviewCache.class.getName(), "clearCachedContent: " + key);
                        }
                    }
                }
            }
        } catch (SecurityException e) {
            // cache.iterator() enumerates every key across every tenant, so
            // MultiTenantPluginAspect blocks it outright for a restricted (OSGi/BeanShell)
            // caller -- there's no "own key" an enumeration could be scoped to. A non-admin
            // tenant's own userview content (rendered by an OSGi-loaded menu/form/formatter
            // plugin) is the normal case here, not an attack, so failing to clear just leaves
            // this menu's cached content until its TTL expires or a trusted caller clears it --
            // stale content, not new cross-tenant exposure -- so this degrades instead of
            // turning an ordinary content update into an uncaught 500. Logged at DEBUG rather
            // than WARN because, unlike AppWorkflowHelper.removeReplacementUsers(..) (which
            // guards a stale authorization input), this is plain rendered content and this
            // path fires on every ordinary restricted-caller request, so WARN would flood the
            // log for the expected case.
            if (LogUtil.isDebugEnabled(UserviewCache.class.getName())) {
                LogUtil.debug(UserviewCache.class.getName(), "clearCachedContent: could not enumerate "
                        + "org.joget.cache.USERVIEW_CACHE for prefix " + prefix + " from a restricted "
                        + "caller context -- cached content for this menu may be stale until it "
                        + "expires: " + e.getMessage());
            }
        }
    }

    private static String getCacheKeyPrefix() {
        String profile = DynamicDataSourceManager.getCurrentProfile();
        AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        String appId = (appDef != null) ? appDef.getAppId() : "";
        return CACHE_KEY_PREFIX + ":" + profile + ":" + appId + ":";
    }

    public static void setCachedContent(UserviewMenu userviewMenu, String type, String content) {
        Cache cache = AppUtil.getCache("org.joget.cache.USERVIEW_CACHE");
        if (cache != null) {
            String scope = userviewMenu.getPropertyString(PROPERTY_SCOPE);
            if (scope == null || scope.isEmpty()) {
                return;
            }
            HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
            if (request != null && !"GET".equals(request.getMethod())) {
                UserviewService userviewService = (UserviewService) AppUtil.getApplicationContext().getBean("userviewService");
                Userview userview = userviewMenu.getUserview();
                String userviewId = userview.getPropertyString(FormUtil.PROPERTY_ID);
                String menuId = userviewService.getMenuId(userviewMenu);
                
                //clear cache for the ajax component
                if (CACHE_TYPE_PAGE.equals(type)) {
                    String currentPageMenuId = userviewService.getMenuId(userview.getCurrent());
                    String componentId = getComponentId(userviewMenu, menuId, currentPageMenuId);
                    if (componentId != null) {
                        menuId = currentPageMenuId; // to make sure all components in current page are clear together in post request
                    }
                }
                
                clearCachedContent(userviewId, menuId, scope);
                return;
            }
            Long duration = null;
            String durationStr = userviewMenu.getPropertyString(PROPERTY_DURATION);
            if (durationStr != null && !durationStr.isEmpty()) {
                try {
                    duration = Long.parseLong(durationStr);
                } catch(Exception e) {
                    // ignore
                }
            }
            String cacheKey = getCacheKey(userviewMenu, type, scope);
            DynamicCacheElement element = new DynamicCacheElement(content, duration);
            cache.put(cacheKey, element);
            if (LogUtil.isDebugEnabled(UserviewCache.class.getName())) {    
                LogUtil.debug(UserviewCache.class.getName(), "setCachedContent: " + cacheKey + ", duration " + duration + "s");
            }
        }
    }

    public static String getCachedContent(UserviewMenu userviewMenu, String type) {
        String content = null;
        Cache cache = AppUtil.getCache("org.joget.cache.USERVIEW_CACHE");
        if (cache != null) {
            String scope = userviewMenu.getPropertyString(PROPERTY_SCOPE);
            if (scope == null || scope.isEmpty()) {
                return null;
            }
            HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
            if (request != null && !"GET".equals(request.getMethod())) {
                return null;
            }
            String cacheKey = getCacheKey(userviewMenu, type, scope);
            DynamicCacheElement cacheElement = (DynamicCacheElement)cache.get(cacheKey);
            if (cacheElement != null) {
                content = (String) cacheElement.getValue();
            }
            if (content != null) {
                if (LogUtil.isDebugEnabled(UserviewCache.class.getName())) {    
                    LogUtil.debug(UserviewCache.class.getName(), "getCachedContent: " + cacheKey);
                }
            }
        }
        return content;
    }

    public static String getCacheKey(UserviewMenu userviewMenu, String type, String scope) {
        String profile = DynamicDataSourceManager.getCurrentProfile();
        AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        UserviewService userviewService = (UserviewService) AppUtil.getApplicationContext().getBean("userviewService");
        Userview userview = userviewMenu.getUserview();
        String userviewKey = userview.getPropertyString(Userview.USERVIEW_KEY_VALUE);
        WorkflowUserManager workflowUserManager = (WorkflowUserManager) AppUtil.getApplicationContext().getBean("workflowUserManager");
        String userviewId = userview.getPropertyString(FormUtil.PROPERTY_ID);
        String menuId = userviewService.getMenuId(userviewMenu);
        scope = (CACHE_SCOPE_APPLICATION.equals(scope)) ? CACHE_SCOPE_APPLICATION : workflowUserManager.getCurrentUsername();
        String params = "";
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null) {
            params = request.getQueryString();
            if (params == null) {
                params = (String)request.getAttribute("jakarta.servlet.forward.query_string");
            }
        }
        
        //cache for the ajax component
        if (CACHE_TYPE_PAGE.equals(type)) {
            String currentPageMenuId = userviewService.getMenuId(userview.getCurrent());
            String componentId = getComponentId(userviewMenu, menuId, currentPageMenuId);
            if (componentId != null) {
                params += ":" + componentId;
                menuId = currentPageMenuId; // to make sure it is clear together in clearCachedContent 
            }
        }
        
        return getCacheKeyPrefix() + userviewId + ":" + menuId + ":" + scope + ":" + userviewKey + ":" + type + ":" + params;
    }
    
    /**
     * Retrieve componentId from header or compare it with the menuId of current page menu.
     * @param userviewMenu
     * @param menuId
     * @param currentPageMenuId
     * @return 
     */
    public static String getComponentId(UserviewMenu userviewMenu, String menuId, String currentPageMenuId) {
        String componentId = WorkflowUtil.getHttpServletRequest().getHeader("ajax-component");
        if (componentId == null && !menuId.equals(currentPageMenuId)) {
            componentId = "pc-" + userviewMenu.getPropertyString("id");
            if (!userviewMenu.getPropertyString("customId").isEmpty()) {
                componentId = userviewMenu.getPropertyString("customId");
            }
        }
        return componentId;
    }
}
