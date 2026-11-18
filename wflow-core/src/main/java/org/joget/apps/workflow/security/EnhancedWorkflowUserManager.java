package org.joget.apps.workflow.security;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.servlet.http.HttpServletRequest;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.app.service.AppDevUtil;
import org.joget.commons.util.LogUtil;
import org.joget.directory.dao.RoleDao;
import org.joget.directory.dao.UserDao;
import org.joget.directory.model.Group;
import org.joget.directory.model.Role;
import org.joget.directory.model.User;
import org.joget.directory.model.service.DirectoryManager;
import org.joget.directory.model.service.DirectoryManagerProxyImpl;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.joget.workflow.util.WorkflowUtil;
import org.springframework.util.StringUtils;

public class EnhancedWorkflowUserManager extends WorkflowUserManager {

    public static final String ROLE_SYSADMIN = "ROLE_SYSADMIN";
    public static final String ROLE_APPADMIN = "ROLE_APPADMIN";
    public static final String ROLE_ADMIN_GROUP = "ROLE_ADMIN_GROUP";
    public static final String ROLE_ADMIN_ORG = "ROLE_ADMIN_ORG";
    
    public static boolean checkCustomAppAdmin() {
        boolean isAppAdmin = false;
        AppDefinition appDef = null;
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null) {
            // determine appId from request path
            String url = (String)request.getAttribute("javax.servlet.forward.request_uri");
            if (url == null || url.isEmpty()) {
                url = request.getRequestURI();
            }
            // extract appDef from /web/userview, /web/embed/userview, /web/console/app or /web/json/console/app or /web/json/app
            String pattern = request.getContextPath() + "\\/web\\/(userview|embed\\/userview|console\\/app|json\\/console\\/app|json\\/app)\\/(.*)\\/(.*)";
            Matcher m = Pattern.compile(pattern).matcher(url);
            if (m.find()) {
                String appPath = m.group(2);
                String[] appPathElements = appPath.split("/");
                String appId = appPathElements[0];
                if (!"screenshot".equals(appId)) { // ignore screenshot preview URL
                    String appVersion = (appPathElements.length > 1) ? appPathElements[1] : null;                
                    AppService appService = (AppService)AppUtil.getApplicationContext().getBean("appService");
                    appDef = appService.getAppDefinition(appId, appVersion);
                }
            }
            if (appDef != null) {
                // check for custom app admin role assignments
                Collection<String> adminUserSet = new HashSet<>();
                Properties props = AppDevUtil.getAppDevProperties(appDef);
                String roleAdmin = props.getProperty(ROLE_ADMIN);
                String roleAdminGroup = props.getProperty(ROLE_ADMIN_GROUP);
                if ((roleAdmin != null && !roleAdmin.isEmpty()) || (roleAdminGroup != null && !roleAdminGroup.isEmpty())) {
                    String[] adminUsers = StringUtils.tokenizeToStringArray(roleAdmin, ";,", true, true);
                    if (adminUsers != null && adminUsers.length > 0) {
                        adminUserSet.addAll(Arrays.asList(adminUsers));
                    }
                    String[] adminGroups = StringUtils.tokenizeToStringArray(roleAdminGroup, ";,", true, true);
                    if (adminGroups != null && adminGroups.length > 0) {
                        UserDao userDao = (UserDao)AppUtil.getApplicationContext().getBean("userDao");
                        for (String groupId: adminGroups) {
                            Collection<User> groupUsers = userDao.getUsers(null, null, null, null, groupId, null, "1", null, null, null, null);
                            for (User user: groupUsers) {
                                adminUserSet.add(user.getUsername());
                            }
                        }
                    }
                    String currentUsername = WorkflowUtil.getCurrentUsername();
                    isAppAdmin = adminUserSet.contains(currentUsername);
                }
            }
            if (isAppAdmin) {
                // add app admin role to session
                String key = EnhancedWorkflowUserManager.ROLE_APPADMIN;
                request.getSession().setAttribute(key, "true");
            }
        }

        return isAppAdmin;
    }    
    
    public static boolean isAppAdminRole() {
        boolean isAppAdmin = false;
        // check session for app admin role
        String key = EnhancedWorkflowUserManager.ROLE_APPADMIN;
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null && request.getSession() != null && request.getSession().getAttribute(key) != null) {
            isAppAdmin = Boolean.valueOf((String)request.getSession().getAttribute(key));
        }
        return isAppAdmin;        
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
     * the current roles carry the per-request app-designer elevation (ROLE_ADMIN / ROLE_APPADMIN
     * granted to any one app's delegated designer). Use this for platform-wide administrative
     * actions that must not be reachable by an app designer.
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
     * True when the user is a delegated designer (user or group in the app's dev settings) of this
     * specific app, evaluated directly and uncached. This line has no app creator role or app owner,
     * so unlike later versions only the delegated designer assignments are checked; the name is kept
     * for API compatibility.
     *
     * Unlike {@link AppUtil#isAppEditableByCurrentUser(AppDefinition)} it does not trust the
     * current request's ROLE_ADMIN, which any one app's designer is granted per request, and it
     * does not use the per-session memo of that method, which can hold a decision made while the
     * user carried that elevation. Groups come from the unwrapped directory manager.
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
     * settings: ROLE_SYSADMIN always qualifies, and ROLE_ADMIN qualifies when sysAdminRoleAvailable
     * is false. Note that {@link #isSysAdminRoleAvailable()} reads a session flag during a web
     * request and that flag is normally not set, so on the web path a directory ROLE_ADMIN counts as
     * a system administrator - the same rule {@link #getCurrentRoles()} applies.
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
        Collection<String> result = (Collection<String>)WorkflowUtil.readRequestCache(key);
        if (result != null) {
            return result;
        }
        
        Collection<String> roles = super.getCurrentRoles();

        // check for sys admin role, add if not in db
        if (roles.contains(ROLE_ADMIN) && !EnhancedWorkflowUserManager.isSysAdminRoleAvailable()) {
            roles.add(ROLE_SYSADMIN);
        }
        
        // add app admin role configured for specific users, should not check for admin & anonymous user
        if (!roles.contains(ROLE_ADMIN) && !isCurrentUserAnonymous() && EnhancedWorkflowUserManager.checkCustomAppAdmin()) {
            roles.add(ROLE_ADMIN);
        }
        if (EnhancedWorkflowUserManager.isAppAdminRole()) {
            roles.add(EnhancedWorkflowUserManager.ROLE_APPADMIN);

            // set admin role for backward compatibility on plugin webService calls checking for ROLE_ADMIN
            HttpServletRequest request = WorkflowUtil.getHttpServletRequest();            
            String url = (String)request.getAttribute("javax.servlet.forward.request_uri");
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

}
