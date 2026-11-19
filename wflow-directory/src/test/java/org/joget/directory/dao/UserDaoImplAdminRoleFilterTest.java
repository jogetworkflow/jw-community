package org.joget.directory.dao;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import org.joget.directory.model.Role;
import org.joget.directory.model.User;
import org.joget.directory.model.service.DirectoryManager;
import org.joget.directory.model.service.DirectoryManagerProxyImpl;
import org.joget.directory.model.service.DirectoryUtil;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.springframework.context.ApplicationContext;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * GitLab #2476 (8.2): {@link UserDaoImpl#adminRoleFilter(User)} must stop a non-administrator from persisting an
 * admin-equivalent role through any user-write path, because the login/real-admin gates read the actual directory
 * roles. On 8.2 the system-admin roles are ROLE_ADMIN and ROLE_SYSADMIN only (see
 * {@code EnhancedWorkflowUserManager.hasSystemAdminRole}); ROLE_SYSTEM_MANAGER is NOT a system-admin role on 8.2, so
 * it is intentionally not stripped. The security-critical point the earlier fix missed is that an app designer carries
 * a per-request ROLE_ADMIN elevation for requests to their own app (userview / console/app / json/app URLs), so a
 * {@code DirectoryUserFormBinder} store from such a page must NOT count as administrator here. The exemption therefore
 * reads the real roles from the UNWRAPPED directory manager, not the elevated current roles.
 */
public class UserDaoImplAdminRoleFilterTest {
    private ApplicationContext originalDirectoryUtilContext;

    private UserDaoImpl userDao;
    private RoleDao roleDao;
    private WorkflowUserManager wum;
    private DirectoryManager unwrappedDm;
    private DirectoryManagerProxyImpl proxyDm;
    private ApplicationContext ac;

    private static Role role(String id) {
        Role r = new Role();
        r.setId(id);
        r.setName(id);
        return r;
    }

    @Before
    public void setUp() {
        // restored, not nulled: Spring injects this static once per cached test context, and later test
        // classes in the same JVM reuse that context
        originalDirectoryUtilContext = DirectoryUtil.getApplicationContext();
        roleDao = mock(RoleDao.class);
        for (String id : new String[]{"ROLE_ADMIN", "ROLE_SYSADMIN", "ROLE_SYSTEM_MANAGER", "ROLE_USER"}) {
            when(roleDao.getRole(id)).thenReturn(role(id));
        }
        wum = mock(WorkflowUserManager.class);
        unwrappedDm = mock(DirectoryManager.class);
        proxyDm = mock(DirectoryManagerProxyImpl.class);
        when(proxyDm.getDirectoryManagerImpl()).thenReturn(unwrappedDm);

        ac = mock(ApplicationContext.class);
        when(ac.getBean("workflowUserManager")).thenReturn(wum);
        when(ac.getBean("directoryManager")).thenReturn(proxyDm);
        new DirectoryUtil().setApplicationContext(ac);

        userDao = new UserDaoImpl();
        userDao.setRoleDao(roleDao);
    }

    @After
    public void tearDown() {
        new DirectoryUtil().setApplicationContext(originalDirectoryUtilContext);
    }

    private void currentUser(String username, String... realRoleIds) {
        when(wum.isSystemUser()).thenReturn(false);
        when(wum.getCurrentUsername()).thenReturn(username);
        when(unwrappedDm.getUserRoles(username)).thenReturn((Collection) Arrays.asList(rolesOf(realRoleIds)));
    }

    private static Role[] rolesOf(String... ids) {
        Role[] r = new Role[ids.length];
        for (int i = 0; i < ids.length; i++) {
            r[i] = role(ids[i]);
        }
        return r;
    }

    private static User userWith(String... roleIds) {
        User u = new User();
        u.setUsername("target");
        Set roles = new HashSet();
        roles.addAll(Arrays.asList(rolesOf(roleIds)));
        u.setRoles(roles);
        return u;
    }

    private static boolean hasRole(User u, String id) {
        for (Object o : u.getRoles()) {
            if (o instanceof Role && id.equals(((Role) o).getId())) {
                return true;
            }
        }
        return false;
    }

    // --- the escalation this closes (8.2 admin roles: ROLE_ADMIN, ROLE_SYSADMIN) --------------------------------

    @Test
    public void designerCannotAssignAdmin() {
        currentUser("designer", "ROLE_USER");
        User u = userWith("ROLE_ADMIN");
        userDao.adminRoleFilter(u);
        assertFalse("designer must not persist ROLE_ADMIN", hasRole(u, "ROLE_ADMIN"));
        assertTrue("stripped user falls back to ROLE_USER", hasRole(u, "ROLE_USER"));
    }

    @Test
    public void designerCannotAssignSysadmin() {
        currentUser("designer", "ROLE_USER");
        User u = userWith("ROLE_SYSADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse("designer must not persist ROLE_SYSADMIN", hasRole(u, "ROLE_SYSADMIN"));
    }

    @Test
    public void elevatedDesignerIsStrippedEvenWhenCurrentRoleIsAdmin() {
        // on a request to their own app the designer's CURRENT roles include ROLE_ADMIN, but their REAL directory
        // roles are only ROLE_USER; the earlier exemption trusted the current role and skipped stripping.
        currentUser("designer", "ROLE_USER");
        when(wum.isCurrentUserInRole(WorkflowUserManager.ROLE_ADMIN)).thenReturn(true);
        User u = userWith("ROLE_SYSADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse("a per-request ROLE_ADMIN elevation must not permit assigning admin roles",
                hasRole(u, "ROLE_SYSADMIN"));
    }

    // --- non-regression -----------------------------------------------------------------------------------------

    @Test
    public void realAdminCanAssignSysadmin() {
        currentUser("admin", "ROLE_ADMIN");
        User u = userWith("ROLE_SYSADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertTrue("a real administrator may assign ROLE_SYSADMIN", hasRole(u, "ROLE_SYSADMIN"));
    }

    @Test
    public void systemUserWriteIsExempt() {
        when(wum.isSystemUser()).thenReturn(true);
        User u = userWith("ROLE_SYSADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertTrue("system writes are exempt", hasRole(u, "ROLE_SYSADMIN"));
    }

    @Test
    public void systemManagerRoleIsNotStrippedOn82() {
        // ROLE_SYSTEM_MANAGER is not a system-admin role on 8.2, so assigning it is not an escalation and must not
        // be filtered even for a non-admin designer.
        currentUser("designer", "ROLE_USER");
        User u = userWith("ROLE_SYSTEM_MANAGER", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertTrue("ROLE_SYSTEM_MANAGER is not a privileged role on 8.2 and is left in place",
                hasRole(u, "ROLE_SYSTEM_MANAGER"));
    }

    @Test
    public void failsClosedWhenApplicationContextUnset() {
        new DirectoryUtil().setApplicationContext(null);
        User u = userWith("ROLE_ADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse("must fail closed when authorization cannot be resolved", hasRole(u, "ROLE_ADMIN"));
        assertTrue(hasRole(u, "ROLE_USER"));
    }

    @Test
    public void stripsEvenWhenRoleDaoLookupReturnsNull() {
        when(roleDao.getRole("ROLE_SYSADMIN")).thenReturn(null);
        currentUser("designer", "ROLE_USER");
        User u = userWith("ROLE_SYSADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse("strip must not depend on roleDao.getRole succeeding", hasRole(u, "ROLE_SYSADMIN"));
    }

    @Test
    public void nonAdminRolesAreUntouched() {
        currentUser("designer", "ROLE_USER");
        User u = userWith("ROLE_USER");
        userDao.adminRoleFilter(u);
        assertTrue("a plain user record is saved unchanged", hasRole(u, "ROLE_USER"));
        assertFalse(hasRole(u, "ROLE_ADMIN"));
    }

    @Test
    public void failsClosedWhenBeanResolutionThrows() {
        when(ac.getBean("workflowUserManager")).thenThrow(new RuntimeException("bean factory down"));
        User u = userWith("ROLE_ADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse("must strip (not throw) when authorization resolution fails", hasRole(u, "ROLE_ADMIN"));
        assertTrue(hasRole(u, "ROLE_USER"));
    }

    @Test
    public void caseVariantAdminRoleIdIsStripped() {
        currentUser("designer", "ROLE_USER");
        User u = userWith("role_admin ", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse("a case/whitespace variant admin id must be stripped", hasRole(u, "role_admin "));
    }

    @Test
    public void anonymousCannotAssignAdmin() {
        when(wum.isSystemUser()).thenReturn(false);
        when(wum.getCurrentUsername()).thenReturn(WorkflowUserManager.ROLE_ANONYMOUS);
        User u = userWith("ROLE_ADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse("anonymous is never a real admin", hasRole(u, "ROLE_ADMIN"));
    }
}
