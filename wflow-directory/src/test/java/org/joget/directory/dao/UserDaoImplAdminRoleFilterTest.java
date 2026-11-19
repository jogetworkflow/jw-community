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
 * GitLab #2476: {@link UserDaoImpl#adminRoleFilter(User)} must stop a non-administrator from persisting an
 * admin-equivalent role (ROLE_ADMIN / ROLE_SYSTEM_MANAGER / ROLE_SYSADMIN) through any user-write path, because the
 * login/real-admin gates read the actual directory roles. The security-critical point the earlier fix missed is that
 * an app designer carries a per-request ROLE_ADMIN elevation for requests to their own app (userview / console/app /
 * json/app URLs), so a {@code DirectoryUserFormBinder} store from such a page must NOT count as administrator here.
 * The exemption therefore reads the real roles from the UNWRAPPED directory manager, not the elevated current roles.
 * A real administrator, a real system manager, and internal system writes must still be able to assign these roles.
 */
public class UserDaoImplAdminRoleFilterTest {
    private ApplicationContext originalDirectoryUtilContext;

    private UserDaoImpl userDao;
    private RoleDao roleDao;
    private WorkflowUserManager wum;
    private DirectoryManager unwrappedDm;          // the real, non-elevating directory manager impl
    private DirectoryManagerProxyImpl proxyDm;     // the bean registered as "directoryManager"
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
        for (String id : new String[]{"ROLE_ADMIN", "ROLE_SYSTEM_MANAGER", "ROLE_SYSADMIN", "ROLE_USER"}) {
            when(roleDao.getRole(id)).thenReturn(role(id));
        }
        wum = mock(WorkflowUserManager.class);
        unwrappedDm = mock(DirectoryManager.class);
        proxyDm = mock(DirectoryManagerProxyImpl.class);
        // the proxy unwraps to the real impl; getUserRoles on the proxy itself would add the designer elevation,
        // which is exactly why the code unwraps first - the test stubs only the unwrapped impl's roles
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

    /** Current user: real directory roles, not a system (internal) write. */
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

    // --- the escalation this closes -------------------------------------------------------------------------------

    @Test
    public void designerCannotAssignSystemManager() {
        // an app designer: real directory roles are only ROLE_USER (the ROLE_ADMIN they hold is the per-request
        // app-designer elevation, which getUserRoles on the unwrapped impl does not include)
        currentUser("designer", "ROLE_USER");
        User u = userWith("ROLE_SYSTEM_MANAGER", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse("designer must not persist ROLE_SYSTEM_MANAGER", hasRole(u, "ROLE_SYSTEM_MANAGER"));
        assertTrue("ROLE_USER is retained", hasRole(u, "ROLE_USER"));
    }

    @Test
    public void elevatedDesignerIsStrippedEvenWhenCurrentRoleIsAdmin() {
        // Reproduces the exact gap the earlier fix missed: on a request to their own app the designer's CURRENT roles
        // include ROLE_ADMIN (isCurrentUserInRole(ROLE_ADMIN) == true), but their REAL directory roles are only
        // ROLE_USER. The earlier exemption trusted the current role and skipped stripping; this must not.
        currentUser("designer", "ROLE_USER");
        when(wum.isCurrentUserInRole(WorkflowUserManager.ROLE_ADMIN)).thenReturn(true);
        User u = userWith("ROLE_SYSTEM_MANAGER", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse("a per-request ROLE_ADMIN elevation must not permit assigning admin roles",
                hasRole(u, "ROLE_SYSTEM_MANAGER"));
    }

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

    // --- non-regression: legitimate assignment still works --------------------------------------------------------

    @Test
    public void realAdminCanAssignSystemManager() {
        currentUser("admin", "ROLE_ADMIN");
        User u = userWith("ROLE_SYSTEM_MANAGER", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertTrue("a real administrator may assign ROLE_SYSTEM_MANAGER", hasRole(u, "ROLE_SYSTEM_MANAGER"));
    }

    @Test
    public void realSystemManagerIsNotDemotedNorBlocked() {
        // a real system manager saving a user (incl. their own profile) must keep/assign the admin role
        currentUser("sysmgr", "ROLE_SYSTEM_MANAGER");
        User u = userWith("ROLE_SYSTEM_MANAGER", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertTrue("a real system manager is a real admin and is exempt", hasRole(u, "ROLE_SYSTEM_MANAGER"));
    }

    @Test
    public void systemUserWriteIsExempt() {
        // internal/sync writes run as the system user (e.g. LDAP sync) and must keep admin roles
        when(wum.isSystemUser()).thenReturn(true);
        User u = userWith("ROLE_SYSADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertTrue("system writes are exempt", hasRole(u, "ROLE_SYSADMIN"));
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
    public void failsClosedWhenApplicationContextUnset() {
        // authorization cannot be established (no Spring context) while an admin role is being assigned -> strip
        new DirectoryUtil().setApplicationContext(null);
        User u = userWith("ROLE_ADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse("must fail closed when authorization cannot be resolved", hasRole(u, "ROLE_ADMIN"));
        assertTrue(hasRole(u, "ROLE_USER"));
    }

    @Test
    public void stripsEvenWhenRoleDaoLookupReturnsNull() {
        // a DAO that returns null for the admin role must not leave the privileged role in place: stripping is by id
        when(roleDao.getRole("ROLE_SYSTEM_MANAGER")).thenReturn(null);
        currentUser("designer", "ROLE_USER");
        User u = userWith("ROLE_SYSTEM_MANAGER", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse("strip must not depend on roleDao.getRole succeeding", hasRole(u, "ROLE_SYSTEM_MANAGER"));
    }

    @Test
    public void failsClosedWhenBeanResolutionThrows() {
        // adminRoleFilter must never throw out of the save path while a privileged role is pending: a throwing bean
        // lookup must fall through to the strip, not propagate (the caller would swallow it and the managed entity
        // could still be flushed with the unstripped role).
        when(ac.getBean("workflowUserManager")).thenThrow(new RuntimeException("bean factory down"));
        User u = userWith("ROLE_ADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse("must strip (not throw) when authorization resolution fails", hasRole(u, "ROLE_ADMIN"));
        assertTrue(hasRole(u, "ROLE_USER"));
    }

    @Test
    public void caseVariantAdminRoleIdIsStripped() {
        // a role id that differs only in case/whitespace still joins to ROLE_ADMIN at login on a case-insensitive
        // collation, so it must be treated as an admin role here.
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
