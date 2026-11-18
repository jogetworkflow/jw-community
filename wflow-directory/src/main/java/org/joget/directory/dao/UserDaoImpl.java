package org.joget.directory.dao;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.joget.commons.spring.model.AbstractSpringDao;
import org.joget.commons.util.LogUtil;
import org.joget.directory.model.Department;
import org.joget.directory.model.Employment;
import org.joget.directory.model.Group;
import org.joget.directory.model.Role;
import org.joget.directory.model.User;
import org.joget.directory.model.service.DirectoryManager;
import org.joget.directory.model.service.DirectoryManagerProxyImpl;
import org.joget.directory.model.service.DirectoryUtil;
import org.joget.directory.model.service.ExtUserDetails;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.springframework.context.ApplicationContext;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

public class UserDaoImpl extends AbstractSpringDao implements UserDao {

    private GroupDao groupDao;
    private RoleDao roleDao;
    private EmploymentDao employmentDao;
    private DepartmentDao departmentDao;
    private UserMetaDataDao userMetaDataDao;

    public DepartmentDao getDepartmentDao() {
        return departmentDao;
    }

    public void setDepartmentDao(DepartmentDao departmentDao) {
        this.departmentDao = departmentDao;
    }

    public EmploymentDao getEmploymentDao() {
        return employmentDao;
    }

    public void setEmploymentDao(EmploymentDao employmentDao) {
        this.employmentDao = employmentDao;
    }

    public GroupDao getGroupDao() {
        return groupDao;
    }

    public void setGroupDao(GroupDao groupDao) {
        this.groupDao = groupDao;
    }

    public RoleDao getRoleDao() {
        return roleDao;
    }

    public void setRoleDao(RoleDao roleDao) {
        this.roleDao = roleDao;
    }

    public UserMetaDataDao getUserMetaDataDao() {
        return userMetaDataDao;
    }

    public void setUserMetaDataDao(UserMetaDataDao userMetaDataDao) {
        this.userMetaDataDao = userMetaDataDao;
    }

    public Boolean addUser(User user) {
        try {
            
            adminRoleFilter(user);
            
            save("User", user);
            return true;
        } catch (Exception e) {
            LogUtil.error(UserDaoImpl.class.getName(), e, "Add User Error!");
            return false;
        }
    }

    public Boolean updateUser(User user) {
        try {
            adminRoleFilter(user);
            
            merge("User", user);
            
            //update the user object cached in thread 
            WorkflowUserManager userManager = (WorkflowUserManager) DirectoryUtil.getApplicationContext().getBean("workflowUserManager");
            if (userManager != null) {
                if (user.getUsername().equals(userManager.getCurrentUsername())) {
                    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
                    Object userObj = auth.getDetails();
                    if (userObj == null) {
                        userObj = auth.getPrincipal();
                    }
                    if (userObj instanceof ExtUserDetails) {
                        ((ExtUserDetails) userObj).updateUser(user);
                    }
                    
                    userManager.setCurrentThreadUser(user);
                }
            }
            
            return true;
        } catch (Exception e) {
            LogUtil.error(UserDaoImpl.class.getName(), e, "Update User Error!");
            return false;
        }
    }

    public Boolean updateUserEmploymentInfo(String username, Employment info) {
        try {
            User user = getUser(username);
            if (user != null) {
                if (user.getEmployments() != null && user.getEmployments().size() > 0) {
                    Employment employment = (Employment) user.getEmployments().iterator().next();
                    info.setId(employment.getId());
                    getEmploymentDao().updateEmployment(info);
                } else {
                    user.getEmployments().add(info);
                    saveOrUpdate("User", user);
                }
            }

            return true;
        } catch (Exception e) {
            LogUtil.error(UserDaoImpl.class.getName(), e, "Update User Employment Info Error!");
            return false;
        }
    }

    public Boolean deleteUser(String username) {
        try {
            User user = getUser(username);
            if (user != null) {
                Set<Group> groups = user.getGroups();
                Set<Role> roles = user.getRoles();
                Set<Employment> employments = user.getEmployments();

                if (groups != null && groups.size() > 0) {
                    user.getGroups().removeAll(groups);
                }
                if (roles != null && roles.size() > 0) {
                    user.getRoles().removeAll(roles);
                }
                if (employments != null && employments.size() > 0) {
                    for (Employment e : employments) {
                        getEmploymentDao().deleteEmployment(e.getId());
                    }
                    employments.clear();
                }
                delete("User", user);
                
                userMetaDataDao.deleteUserMetaDatas(username);
            }
            return true;
        } catch (Exception e) {
            LogUtil.error(UserDaoImpl.class.getName(), e, "Delete User Error!");
            return false;
        }
    }

    public User getUser(String username) {
        try {
            User user = new User();
            user.setUsername(username);
            List users = findByExample("User", user);

            if (users.size() > 0) {
                return (User) users.get(0);
            }
        } catch (Exception e) {
            LogUtil.error(UserDaoImpl.class.getName(), e, "Get User Error!");
        }

        return null;
    }

    public User getUserById(String id) {
        try {
            return (User) find("User", id);
        } catch (Exception e) {
            LogUtil.error(UserDaoImpl.class.getName(), e, "Get User By Id Error!");
            return null;
        }
    }

    public User getHodByDepartmentId(String departmentId) {
        try {
            if (departmentId != null) {
                Department department = departmentDao.getDepartment(departmentId);
                if (department != null && department.getHod() != null) {
                    Employment employment = department.getHod();
                    if (employment.getUser() != null) {
                        return getUserById(employment.getUserId());
                    }
                }
            }
        } catch (Exception e) {
            LogUtil.error(UserDaoImpl.class.getName(), e, "Get Hod By Department Id Error!");
        }

        return null;
    }

    public Collection<User> findUsers(String condition, Object[] params, String sort, Boolean desc, Integer start, Integer rows) {
        try {
            return find("User", condition, params, sort, desc, start, rows);
        } catch (Exception e) {
            LogUtil.error(UserDaoImpl.class.getName(), e, "Find Users Error!");
        }

        return null;
    }

    public Long countUsers(String condition, Object[] params) {
        try {
            return count("User", condition, params);
        } catch (Exception e) {
            LogUtil.error(UserDaoImpl.class.getName(), e, "Count Users Error!");
        }

        return 0L;
    }

    public Collection<User> getUsers(String filterString, String organizationId, String departmentId, String gardeId, String groupId, String roleId, String active, String sort, Boolean desc, Integer start, Integer rows) {
        try {
            if (filterString == null) {
                filterString = "";
            }
            Collection param = new ArrayList();
            String condition = "where (e.username like ? or e.firstName like ? or e.lastName like ? or e.email like ?)";
            param.add("%" + filterString + "%");
            param.add("%" + filterString + "%");
            param.add("%" + filterString + "%");
            param.add("%" + filterString + "%");

            if (organizationId != null || departmentId != null || gardeId != null) {
                condition += " and e.id in (select u.id from User u join u.employments em where 1=1";
                if (organizationId != null) {
                    condition += " and em.organization.id = ?";
                    param.add(organizationId);
                }
                if (departmentId != null) {
                    condition += " and em.department.id = ?";
                    param.add(departmentId);
                }
                if (gardeId != null) {
                    condition += " and em.grade.id = ?";
                    param.add(gardeId);
                }
                condition += ")";
            }
            if (groupId != null) {
                condition += " and e.id in (select u.id from User u join u.groups g where g.id = ?)";
                param.add(groupId);
            }
            if (roleId != null) {
                condition += " and e.id in (select u.id from User u join u.roles r where r.id = ?)";
                param.add(roleId);
            }
            if (active != null) {
                condition += " and e.active = ?";
                param.add(("1".equals(active) ? 1 : 0));
            }

            return find("User", condition, param.toArray(), sort, desc, start, rows);
        } catch (Exception e) {
            LogUtil.error(UserDaoImpl.class.getName(), e, "Get Users Error!");
        }

        return null;
    }

    public Long getTotalUsers(String filterString, String organizationId, String departmentId, String gardeId, String groupId, String roleId, String active) {
        try {
            if (filterString == null) {
                filterString = "";
            }
            Collection param = new ArrayList();
            String condition = "where (e.username like ? or e.firstName like ? or e.lastName like ? or e.email like ?)";
            param.add("%" + filterString + "%");
            param.add("%" + filterString + "%");
            param.add("%" + filterString + "%");
            param.add("%" + filterString + "%");

            if (organizationId != null || departmentId != null || gardeId != null) {
                condition += " and e.id in (select u.id from User u join u.employments em where 1=1";
                if (organizationId != null) {
                    condition += " and em.organization.id = ?";
                    param.add(organizationId);
                }
                if (departmentId != null) {
                    condition += " and em.department.id = ?";
                    param.add(departmentId);
                }
                if (gardeId != null) {
                    condition += " and em.grade.id = ?";
                    param.add(gardeId);
                }
                condition += ")";
            }
            if (groupId != null) {
                condition += " and e.id in (select u.id from User u join u.groups g where g.id = ?)";
                param.add(groupId);
            }
            if (roleId != null) {
                condition += " and e.id in (select u.id from User u join u.roles r where r.id = ?)";
                param.add(roleId);
            }
            if (active != null) {
                condition += " and e.active = ?";
                param.add(("1".equals(active) ? 1 : 0));
            }

            return count("User", condition, param.toArray());
        } catch (Exception e) {
            LogUtil.error(UserDaoImpl.class.getName(), e, "Count Users Error!");
        }

        return 0L;
    }

    public Boolean assignUserToGroup(String userId, String groupId) {
        try {
            User user = getUserById(userId);
            Group group = getGroupDao().getGroup(groupId);
            if (user != null && group != null) {
                user.getGroups().add(group);
                saveOrUpdate("User", user);
                return true;
            }
        } catch (Exception e) {
            LogUtil.error(UserDaoImpl.class.getName(), e, "Assign User From Group Error!");
        }
        return false;
    }

    public Boolean unassignUserFromGroup(String userId, String groupId) {
        try {
            User user = getUserById(userId);
            Group group = getGroupDao().getGroup(groupId);
            if (user != null && group != null) {
                user.getGroups().remove(group);
                saveOrUpdate("User", user);
                return true;
            }
        } catch (Exception e) {
            LogUtil.error(UserDaoImpl.class.getName(), e, "Unassign User From Group Error!");
        }
        return false;
    }

    public Collection<User> getUsersNotInGroup(String filterString, String groupId, String sort, Boolean desc, Integer start, Integer rows) {
        try {
            if (filterString == null) {
                filterString = "";
            }
            Collection param = new ArrayList();
            String condition = "where (e.username like ? or e.firstName like ? or e.lastName like ? or e.email like ?)";
            param.add("%" + filterString + "%");
            param.add("%" + filterString + "%");
            param.add("%" + filterString + "%");
            param.add("%" + filterString + "%");

            if (groupId != null) {
                condition += " and e.id not in (select u.id from User u join u.groups g where g.id = ?)";
                param.add(groupId);
            }

            return find("User", condition, param.toArray(), sort, desc, start, rows);
        } catch (Exception e) {
            LogUtil.error(UserDaoImpl.class.getName(), e, "Get Users Not In Group Error!");
        }

        return null;
    }

    public Long getTotalUsersNotInGroup(String filterString, String groupId) {
        try {
            if (filterString == null) {
                filterString = "";
            }
            Collection param = new ArrayList();
            String condition = "where (e.username like ? or e.firstName like ? or e.lastName like ? or e.email like ?)";
            param.add("%" + filterString + "%");
            param.add("%" + filterString + "%");
            param.add("%" + filterString + "%");
            param.add("%" + filterString + "%");

            if (groupId != null) {
                condition += " and e.id not in (select u.id from User u join u.groups g where g.id = ?)";
                param.add(groupId);
            }

            return count("User", condition, param.toArray());
        } catch (Exception e) {
            LogUtil.error(UserDaoImpl.class.getName(), e, "Get Total Users Not In Group Error!");
        }

        return 0L;
    }

    public Collection<User> getUsersSubordinate(String username, String sort, Boolean desc, Integer start, Integer rows) {
        try {
            Collection param = new ArrayList();
            String condition = "where e.id in (select t.subordinate.user.id from EmploymentReportTo t where t.reportTo.user.id = ?)";
            param.add(username);

            return find("User", condition, param.toArray(), sort, desc, start, rows);
        } catch (Exception e) {
            LogUtil.error(UserDaoImpl.class.getName(), e, "Get Users Subordinate Error!");
        }

        return null;
    }

    public Long getTotalUsersSubordinate(String username) {
        try {
            Collection param = new ArrayList();
            String condition = "where e.id in (select t.subordinate.user.id from EmploymentReportTo t where t.reportTo.user.id = ?)";
            param.add(username);

            return count("User", condition, param.toArray());
        } catch (Exception e) {
            LogUtil.error(UserDaoImpl.class.getName(), e, "Get Total Users Not In Group Error!");
        }

        return 0L;
    }
    
    // Role ids that grant system-administrator authority. A non-administrator writing the directory (e.g. through a
    // DirectoryUserFormBinder form an app designer built) must not be able to assign any of them: the login role
    // checks read the actual directory roles, so a persisted ROLE_ADMIN/ROLE_SYSADMIN would pass the real-admin gates.
    // This matches EnhancedWorkflowUserManager.hasSystemAdminRole on 8.2 (ROLE_SYSADMIN, and ROLE_ADMIN when no separate
    // ROLE_SYSADMIN exists); ROLE_SYSTEM_MANAGER is not a system-admin role on 8.2. ROLE_SYSADMIN is a string literal
    // because its constant lives in wflow-core.
    private static final String[] SYSTEM_ADMIN_ROLE_IDS = new String[] {
        WorkflowUserManager.ROLE_ADMIN, "ROLE_SYSADMIN"
    };

    private static boolean isSystemAdminRoleId(String id) {
        if (id == null) {
            return false;
        }
        // Trim and compare case-insensitively: the directory role id is the login authority, and on a
        // case-insensitive database collation a variant such as "role_admin" or a trailing space would still
        // join to ROLE_ADMIN at login, so it must not slip past this filter.
        String trimmed = id.trim();
        for (String adminRoleId : SYSTEM_ADMIN_ROLE_IDS) {
            if (adminRoleId.equalsIgnoreCase(trimmed)) {
                return true;
            }
        }
        return false;
    }

    protected void adminRoleFilter(User user) {
        if (user == null || user.getRoles() == null || user.getRoles().isEmpty()) {
            return;
        }

        // Nothing to guard unless an admin-equivalent role is being assigned.
        boolean assigningAdminRole = false;
        for (Object roleObj : user.getRoles()) {
            if (roleObj instanceof Role && isSystemAdminRoleId(((Role) roleObj).getId())) {
                assigningAdminRole = true;
                break;
            }
        }
        if (!assigningAdminRole) {
            return;
        }

        // An admin-equivalent role is being assigned: permit it only for a system user (internal/sync writes) or a
        // real system administrator; otherwise strip. Authorization that cannot be established fails CLOSED (strip),
        // because the write is already assigning a privileged role. The earlier isCurrentUserInRole(ROLE_ADMIN) check
        // trusted the per-request app-designer elevation: an app designer carries ROLE_ADMIN for requests to their own
        // app (userview/console/app/json/app URLs), so a DirectoryUserFormBinder store from such a page passed this
        // gate and let the designer persist a real admin role to any account. isCurrentUserRealSystemAdmin reads the
        // ACTUAL directory roles from the unwrapped directory manager, excluding that elevation.
        //
        // Resolution is wrapped so this method never throws on the save path while a privileged role is pending:
        // the caller (addUser/updateUser) swallows an exception and returns false, but the managed User would keep
        // the unstripped roles and could still be flushed by the enclosing form transaction. Any failure to confirm
        // authorization therefore falls through to the strip (fail closed).
        boolean authorized = false;
        try {
            ApplicationContext ac = DirectoryUtil.getApplicationContext();
            WorkflowUserManager workflowUserManager = (ac != null)
                    ? (WorkflowUserManager) ac.getBean("workflowUserManager") : null;
            authorized = workflowUserManager != null
                    && (workflowUserManager.isSystemUser() || isCurrentUserRealSystemAdmin(ac, workflowUserManager));
        } catch (Exception e) {
            LogUtil.debug(UserDaoImpl.class.getName(),
                    "Admin-role authorization could not be resolved; stripping privileged roles: " + e.getMessage());
            authorized = false;
        }
        if (authorized) {
            return;
        }

        // Strip by role id directly off the user's own collection, independent of roleDao.getRole succeeding (a DAO
        // lookup that returned null would otherwise silently leave the privileged role in place - fail open).
        boolean removed = false;
        for (java.util.Iterator<?> it = user.getRoles().iterator(); it.hasNext();) {
            Object roleObj = it.next();
            if (roleObj instanceof Role && isSystemAdminRoleId(((Role) roleObj).getId())) {
                it.remove();
                removed = true;
            }
        }
        if (removed) {
            boolean hasUserRole = false;
            for (Object roleObj : user.getRoles()) {
                if (roleObj instanceof Role && "ROLE_USER".equals(((Role) roleObj).getId())) {
                    hasUserRole = true;
                    break;
                }
            }
            if (!hasUserRole) {
                // Add the managed ROLE_USER so a stripped account keeps an ordinary role. If it cannot be resolved,
                // leave the collection as stripped rather than attach a transient Role (which Hibernate could try to
                // insert): the privileged roles are already gone, so this still fails closed.
                Role userRole = (roleDao != null) ? roleDao.getRole("ROLE_USER") : null;
                if (userRole != null) {
                    user.getRoles().add(userRole);
                }
            }
        }
    }

    /**
     * True when the current user holds an admin-equivalent role in the ACTUAL directory (not the per-request
     * app-designer elevation). The directory manager proxy is unwrapped first because the enterprise proxy adds
     * ROLE_SYSADMIN for an elevated designer; the unwrapped implementation reads only the persisted roles. Returns
     * false for anonymous/unknown users and on any error (fail closed).
     */
    protected boolean isCurrentUserRealSystemAdmin(ApplicationContext ac, WorkflowUserManager workflowUserManager) {
        try {
            String username = workflowUserManager.getCurrentUsername();
            if (username == null || username.isEmpty() || WorkflowUserManager.ROLE_ANONYMOUS.equals(username)) {
                return false;
            }
            DirectoryManager directoryManager = (DirectoryManager) ac.getBean("directoryManager");
            if (directoryManager instanceof DirectoryManagerProxyImpl) {
                directoryManager = ((DirectoryManagerProxyImpl) directoryManager).getDirectoryManagerImpl();
            }
            if (directoryManager == null) {
                return false;
            }
            Collection<Role> realRoles = directoryManager.getUserRoles(username);
            if (realRoles != null) {
                for (Role role : realRoles) {
                    if (role != null && isSystemAdminRoleId(role.getId())) {
                        return true;
                    }
                }
            }
        } catch (Exception e) {
            LogUtil.debug(UserDaoImpl.class.getName(), "Unable to resolve real system administrator role: " + e.getMessage());
        }
        return false;
    }
}
