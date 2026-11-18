package org.joget.apps.workflow.security;

import java.util.Collection;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import org.joget.apps.app.service.AppDevUtil;
import org.joget.directory.model.Group;
import org.springframework.util.StringUtils;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import jakarta.servlet.http.HttpServletRequest;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.service.AppUtil;
import org.joget.commons.util.LogUtil;
import org.joget.directory.dao.RoleDao;
import org.joget.directory.model.Role;
import org.joget.directory.model.service.DirectoryManager;
import org.joget.directory.model.service.DirectoryManagerProxyImpl;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.joget.workflow.util.WorkflowUtil;

public class EnhancedWorkflowUserManager extends WorkflowUserManager {

    public static final String ROLE_SYSADMIN = "ROLE_SYSADMIN";
    public static final String ROLE_APP_DESIGNER = "ROLE_APP_DESIGNER";
    public static final String ROLE_ADMIN_GROUP = "ROLE_ADMIN_GROUP";
    public static final String ROLE_ADMIN_ORG = "ROLE_ADMIN_ORG";
    
    public static boolean checkCustomAppDesigner(boolean isAppCreator) {
        boolean isAppDesigner = false;
        AppDefinition appDef = null;
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null) {
            String[] appPathElements = getCurrentAppPathElementsFromRequest(request);
            String appId = (appPathElements != null && appPathElements.length > 0)?appPathElements[0] : null;
            
            if (appId != null && !"screenshot".equals(appId)) { // ignore screenshot preview URL
                String appVersion = (appPathElements.length > 1) ? appPathElements[1] : null;                
                AppService appService = (AppService)AppUtil.getApplicationContext().getBean("appService");
                appDef = appService.getAppDefinition(appId, appVersion);
            }
            if (appDef != null) {
                isAppDesigner = AppUtil.isAppEditableByCurrentUser(appDef, false, isAppCreator);
            }
            if (isAppDesigner) {
                // add app designer role to session
                String key = EnhancedWorkflowUserManager.ROLE_APP_DESIGNER;
                request.getSession().setAttribute(key, "true");
            }
        }

        return isAppDesigner;
    }

    public static boolean isAppDesignerRole() {
        boolean isAppDesigner = false;
        // check session for app admin role
        String key = EnhancedWorkflowUserManager.ROLE_APP_DESIGNER;
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null && request.getSession() != null && request.getSession().getAttribute(key) != null) {
            isAppDesigner = Boolean.valueOf((String)request.getSession().getAttribute(key));
        }
        return isAppDesigner; 
    }

    public static boolean isSysAdminRoleAvailable() {
        boolean isSysAdminRoleAvailable = false;

        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null) {
            isSysAdminRoleAvailable = Boolean.valueOf((String)request.getSession().getAttribute(ROLE_SYSADMIN + "_AVAILABLE"));
        } else {
            RoleDao roleDao = (RoleDao)AppUtil.getApplicationContext().getBean("roleDao");
            Role role = roleDao.getRole(ROLE_SYSADMIN);
            isSysAdminRoleAvailable = (role != null);

            if (isSysAdminRoleAvailable && request != null && request.getSession() != null) {
                request.getSession().setAttribute(ROLE_SYSADMIN + "_AVAILABLE", true);
            }
        }

        return isSysAdminRoleAvailable;
    }

    /**
     * True only when the current user is a real system administrator according to the user's
     * actual directory roles, by the rule of {@link #hasSystemAdminRole(Collection, boolean)} (on the
     * web path this includes a directory ROLE_ADMIN, see there).
     *
     * The roles are read from the unwrapped directory manager, not from
     * {@link WorkflowUserManager#getCurrentRoles()} or the {@link DirectoryManagerProxyImpl}, because
     * the current roles carry the per-request app-designer elevation (ROLE_ADMIN / ROLE_SYSADMIN /
     * ROLE_APP_DESIGNER granted to any one app's delegated designer or creator). Use this for
     * platform-wide administrative actions that must not be reachable by an app designer.
     *
     * Returns false for anonymous users, when either argument is null, and on any error.
     *
     * @param workflowUserManager used to resolve the current username
     * @param directoryManager the directory manager; a {@link DirectoryManagerProxyImpl} is unwrapped
     */
    public static boolean isRealSystemAdmin(WorkflowUserManager workflowUserManager, DirectoryManager directoryManager) {
        try {
            Collection<Role> roles = getRealUserRoles(workflowUserManager, directoryManager);
            return roles != null && hasSystemAdminRole(roles, isSysAdminRoleAvailable());
        } catch (Exception e) {
            LogUtil.debug(EnhancedWorkflowUserManager.class.getName(), "Unable to resolve system administrator role: " + e.getMessage());
        }
        return false;
    }

    /**
     * True when the current user is a real system administrator ({@link #isRealSystemAdmin}) or
     * holds ROLE_ADMIN in the actual directory, whatever {@link #isSysAdminRoleAvailable()} reports.
     * A directory ROLE_ADMIN can design every app, so it qualifies for app-level
     * concerns such as seeing an app's error detail; the per-request ROLE_ADMIN elevation of an app
     * designer does not, because the roles are read from the unwrapped directory manager.
     *
     * Returns false for anonymous users, when either argument is null, and on any error.
     *
     * @param workflowUserManager used to resolve the current username
     * @param directoryManager the directory manager; a {@link DirectoryManagerProxyImpl} is unwrapped
     */
    public static boolean isRealSystemAdminOrDirectoryAdmin(WorkflowUserManager workflowUserManager, DirectoryManager directoryManager) {
        try {
            Collection<Role> roles = getRealUserRoles(workflowUserManager, directoryManager);
            if (roles == null) {
                return false;
            }
            if (hasSystemAdminRole(roles, isSysAdminRoleAvailable())) {
                return true;
            }
            for (Role role : roles) {
                if (role != null && ROLE_ADMIN.equals(role.getId())) {
                    return true;
                }
            }
        } catch (Exception e) {
            LogUtil.debug(EnhancedWorkflowUserManager.class.getName(), "Unable to resolve administrator role: " + e.getMessage());
        }
        return false;
    }

    /**
     * The current user's actual directory roles, read from the unwrapped directory manager so the
     * per-request designer elevation is not included. Null for anonymous or unknown users, or when
     * either argument or the unwrapped directory manager is null.
     */
    private static Collection<Role> getRealUserRoles(WorkflowUserManager workflowUserManager, DirectoryManager directoryManager) {
        if (workflowUserManager == null || directoryManager == null) {
            return null;
        }
        String username = workflowUserManager.getCurrentUsername();
        if (username == null || username.isEmpty() || WorkflowUserManager.ROLE_ANONYMOUS.equals(username)) {
            return null;
        }
        DirectoryManager dm = directoryManager;
        if (dm instanceof DirectoryManagerProxyImpl) {
            dm = ((DirectoryManagerProxyImpl) dm).getDirectoryManagerImpl();
        }
        if (dm == null) {
            return null;
        }
        return dm.getUserRoles(username);
    }

    /**
     * True when the user is the creator (holding ROLE_APP_CREATOR) or a delegated designer (user
     * or group in the app's dev settings) of this specific app, evaluated directly and uncached.
     *
     * Unlike {@link AppUtil#isAppEditableByCurrentUser(AppDefinition)} it does not trust the
     * current request's ROLE_ADMIN, which any one app's designer is granted per request, and it
     * does not use the per-session memo of that method, which can hold a decision made while the
     * user carried that elevation. Roles and groups come from the unwrapped directory manager.
     *
     * Returns false for anonymous or empty usernames, when any argument is null, and on any error.
     *
     * @param appDef the app to check
     * @param username the current username
     * @param directoryManager the directory manager; a {@link DirectoryManagerProxyImpl} is unwrapped
     */
    public static boolean isDelegatedDesignerOrCreator(AppDefinition appDef, String username, DirectoryManager directoryManager) {
        try {
            if (appDef == null || directoryManager == null || username == null || username.isEmpty()
                    || WorkflowUserManager.ROLE_ANONYMOUS.equals(username)) {
                return false;
            }
            DirectoryManager dm = directoryManager;
            if (dm instanceof DirectoryManagerProxyImpl) {
                dm = ((DirectoryManagerProxyImpl) dm).getDirectoryManagerImpl();
            }
            if (dm == null) {
                return false;
            }
            if (username.equals(appDef.getCreatedBy())) {
                Collection<Role> roles = dm.getUserRoles(username);
                if (roles != null) {
                    for (Role role : roles) {
                        if (role != null && WorkflowUserManager.ROLE_APP_CREATOR.equals(role.getId())) {
                            return true;
                        }
                    }
                }
            }
            // read-only: no project directory is created and the git password is not decrypted
            Properties props = AppDevUtil.readAppDevPropertiesIfPresent(appDef);
            String[] users = StringUtils.tokenizeToStringArray(props.getProperty(WorkflowUserManager.ROLE_ADMIN), ";,", true, true);
            if (users != null && Arrays.asList(users).contains(username)) {
                return true;
            }
            String[] groupIds = StringUtils.tokenizeToStringArray(props.getProperty(ROLE_ADMIN_GROUP), ";,", true, true);
            if (groupIds != null && groupIds.length > 0) {
                Collection<Group> groups = dm.getGroupByUsername(username);
                if (groups != null) {
                    Set<String> assigned = new HashSet<String>(Arrays.asList(groupIds));
                    for (Group group : groups) {
                        if (group != null && assigned.contains(group.getId())) {
                            return true;
                        }
                    }
                }
            }
        } catch (Exception e) {
            LogUtil.debug(EnhancedWorkflowUserManager.class.getName(), "Unable to resolve app designer: " + e.getMessage());
        }
        return false;
    }

    /**
     * True when the given directory roles satisfy the system-administrator rule used by the console
     * settings: ROLE_SYSADMIN or ROLE_SYSTEM_MANAGER always qualify, and ROLE_ADMIN qualifies when
     * sysAdminRoleAvailable is false. Note that {@link #isSysAdminRoleAvailable()} reads a session
     * flag during a web request and that flag is normally not set, so on the web path a directory
     * ROLE_ADMIN counts as a system administrator - the same rule {@link #getCurrentRoles()} applies.
     *
     * @param roles the user's actual directory roles (null entries are ignored)
     * @param sysAdminRoleAvailable whether a separate ROLE_SYSADMIN role exists, see {@link #isSysAdminRoleAvailable()}
     */
    public static boolean hasSystemAdminRole(Collection<Role> roles, boolean sysAdminRoleAvailable) {
        if (roles != null) {
            for (Role role : roles) {
                if (role == null) {
                    continue;
                }
                String id = role.getId();
                if (ROLE_SYSADMIN.equals(id)
                        || ROLE_SYSTEM_MANAGER.equals(id)
                        || (!sysAdminRoleAvailable && ROLE_ADMIN.equals(id))) {
                    return true;
                }
            }
        }
        return false;
    }
    
    @Override
    public Collection<String> getCurrentRoles() {
        String username = WorkflowUtil.getCurrentUsername();
        String key = "userRole_" + username;
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();

        // Ensure proper role reset for app switching
        if (request != null && request.getSession() != null) {
            String appId = getCurrentAppIdFromRequest(request);
            String cachedAppId = (String) request.getSession().getAttribute("currentAppId");

            if (appId != null && !appId.equals(cachedAppId)) {
                // Clear app-specific roles
                request.getSession().removeAttribute(ROLE_APP_DESIGNER);
                request.getSession().setAttribute("currentAppId", appId);
                WorkflowUtil.writeRequestCache(key, null); // Force role recalculation
            }
        }

        Collection<String> result = (Collection<String>) WorkflowUtil.readRequestCache(key);
        if (result != null) {
            return result;
        }

        Collection<String> roles = super.getCurrentRoles();

        // check for sys admin role, add if not in db
        if (roles.contains(ROLE_ADMIN) && !EnhancedWorkflowUserManager.isSysAdminRoleAvailable()) {
            roles.add(ROLE_SYSADMIN);
        }

        /* add admin role for app designer/app creator role configured for specific users and based on the app designer URL. 
           So that, they can access the app composer & builder
           should not check for admin & anonymous user 
        */
        if (!roles.contains(ROLE_ADMIN) && !isCurrentUserAnonymous() && EnhancedWorkflowUserManager.checkCustomAppDesigner(roles.contains(ROLE_APP_CREATOR))) {
            roles.add(ROLE_ADMIN);
        }

        if (EnhancedWorkflowUserManager.isAppDesignerRole()) {
            roles.add(EnhancedWorkflowUserManager.ROLE_APP_DESIGNER);

            // set admin role for backward compatibility on plugin webService calls checking for ROLE_ADMIN
            String url = (String)request.getAttribute("jakarta.servlet.forward.request_uri");
            if (url == null || url.isEmpty()) {
                url = request.getRequestURI();
            }
            if (url.startsWith(request.getContextPath() + "/web/json/plugin/")) {
                roles.add(ROLE_ADMIN);
            }
        }

        WorkflowUtil.writeRequestCache(key, roles);

        return roles;
    }

    private static String getCurrentAppIdFromRequest(HttpServletRequest request) {
        String[] parts = getCurrentAppPathElementsFromRequest(request);
        
        return (parts != null && parts.length > 0) ? parts[0] : null; // First element is the app ID
    }
        
    private static String[] getCurrentAppPathElementsFromRequest(HttpServletRequest request) {    
        if (request == null) {
            return null;
        }

        String url = (String) request.getAttribute("jakarta.servlet.forward.request_uri");
        if (url == null || url.isEmpty()) {
            url = request.getRequestURI();
        }

        String pattern = request.getContextPath() + "\\/web\\/(userview|embed\\/userview|console\\/app|json\\/console\\/app|json\\/app)\\/(.*)\\/(.*)";
        Matcher m = Pattern.compile(pattern).matcher(url);
        if (m.find()) {
            String appPath = m.group(2);
            return appPath.split("/");
        }

        return null;
    }

}
