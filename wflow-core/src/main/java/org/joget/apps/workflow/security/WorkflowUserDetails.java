package org.joget.apps.workflow.security;

import org.joget.commons.util.LogUtil;
import org.joget.directory.model.Role;
import org.joget.directory.model.User;
import org.joget.directory.model.service.DirectoryManager;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.joget.directory.model.service.DirectoryManagerProxyImpl;
import org.joget.workflow.util.WorkflowUtil;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import jakarta.servlet.http.HttpServletRequest;
import org.joget.directory.model.service.ExtUserDetails;
import org.springframework.context.ApplicationContext;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

public class WorkflowUserDetails implements ExtUserDetails {

    private User user;
    private Collection<GrantedAuthority> authorities = null;

    public WorkflowUserDetails(User user) {
        super();
        this.user = user;
    }

    public Collection<? extends GrantedAuthority> getAuthorities() {
        if (authorities == null) {
            try {
                ApplicationContext appContext = WorkflowUtil.getApplicationContext();
                DirectoryManager directoryManager = (DirectoryManager) appContext.getBean("directoryManager");
                Collection<Role> roles = getSessionUserRoles(directoryManager, user.getUsername());
                List<GrantedAuthority> gaList = new ArrayList<GrantedAuthority>();

                if (roles != null && !roles.isEmpty()) {
                    for (Role role : roles) {
                        GrantedAuthority ga = new SimpleGrantedAuthority(role.getId());
                        gaList.add(ga);
                    }
                }

                authorities = gaList;
            } catch (Exception ex) {
                LogUtil.error(getClass().getName(), ex, "");
                authorities = new ArrayList<GrantedAuthority>();
            }
        }
        return authorities;
    }
    
    /**
     * The roles cached for the session: the user's roles in the actual directory, plus ROLE_SYSADMIN
     * for a directory ROLE_ADMIN when no separate ROLE_SYSADMIN role exists - what a login yields.
     *
     * The directory manager proxy also adds roles that depend on the current request (ROLE_ADMIN for
     * the delegated designer of the app in the request URL, and the session's app designer flag).
     * Those are added per request by EnhancedWorkflowUserManager.getCurrentRoles and must not be
     * cached here: the first lookup could happen on the designer's own app URL, and the cached
     * ROLE_ADMIN would then apply to every other app for the rest of the session.
     */
    public static Collection<Role> getSessionUserRoles(DirectoryManager directoryManager, String username) {
        DirectoryManager dm = directoryManager;
        if (dm instanceof DirectoryManagerProxyImpl) {
            DirectoryManager impl = ((DirectoryManagerProxyImpl) dm).getDirectoryManagerImpl();
            if (impl == null) {
                return new ArrayList<Role>();
            }
            Collection<Role> directoryRoles = impl.getUserRoles(username);
            List<Role> roles = (directoryRoles != null) ? new ArrayList<Role>(directoryRoles) : new ArrayList<Role>();
            boolean isAdmin = false;
            boolean hasSysAdmin = false;
            for (Role role : roles) {
                if (role != null && WorkflowUserManager.ROLE_ADMIN.equals(role.getId())) {
                    isAdmin = true;
                } else if (role != null && EnhancedWorkflowUserManager.ROLE_SYSADMIN.equals(role.getId())) {
                    hasSysAdmin = true;
                }
            }
            if (isAdmin && !hasSysAdmin && !EnhancedWorkflowUserManager.isSysAdminRoleAvailable()) {
                Role sa = new Role();
                sa.setId(EnhancedWorkflowUserManager.ROLE_SYSADMIN);
                sa.setName(EnhancedWorkflowUserManager.ROLE_SYSADMIN);
                roles.add(sa);
            }
            return roles;
        }
        return dm.getUserRoles(username);
    }

    public User getUser() {
        return user;
    }
    
    public void updateUser(User updatedUser) {
        //make sure it is same username before update
        if (updatedUser != null && this.user.getUsername().equals(updatedUser.getUsername())) {
            this.user = updatedUser;
        }
    }

    public String getPassword() {
        return user.getPassword();
    }

    public String getUsername() {
        return user.getUsername();
    }

    public boolean isAccountNonExpired() {
        return true;
    }

    public boolean isAccountNonLocked() {
        return true;
    }

    public boolean isCredentialsNonExpired() {
        return true;
    }

    public boolean isEnabled() {
        return user.getActive() == 1;
    }

    public String getSessionId() {
        String sessionId = getUsername();
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null) {
            sessionId = request.getSession().getId();
        }
        return sessionId;
    }
}
