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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
    private DirectoryManager unwrappedDm;
    private DirectoryManagerProxyImpl proxyDm;
    private ApplicationContext ac;

    private static Role role(String id) {
        Role r = new Role();
        r.setId(id);
        r.setName(id);
        return r;
    }

    @BeforeEach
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
        when(proxyDm.getDirectoryManagerImpl()).thenReturn(unwrappedDm);

        ac = mock(ApplicationContext.class);
        when(ac.getBean("workflowUserManager")).thenReturn(wum);
        when(ac.getBean("directoryManager")).thenReturn(proxyDm);
        new DirectoryUtil().setApplicationContext(ac);

        userDao = new UserDaoImpl();
        userDao.setRoleDao(roleDao);
    }

    @AfterEach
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

    // --- the escalation this closes -----------------------------------------------------------------------------

    @Test
    public void designerCannotAssignSystemManager() {
        currentUser("designer", "ROLE_USER");
        User u = userWith("ROLE_SYSTEM_MANAGER", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse(hasRole(u, "ROLE_SYSTEM_MANAGER"), "designer must not persist ROLE_SYSTEM_MANAGER");
        assertTrue(hasRole(u, "ROLE_USER"), "ROLE_USER is retained");
    }

    @Test
    public void elevatedDesignerIsStrippedEvenWhenCurrentRoleIsAdmin() {
        currentUser("designer", "ROLE_USER");
        when(wum.isCurrentUserInRole(WorkflowUserManager.ROLE_ADMIN)).thenReturn(true);
        User u = userWith("ROLE_SYSTEM_MANAGER", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse(hasRole(u, "ROLE_SYSTEM_MANAGER"),
                "a per-request ROLE_ADMIN elevation must not permit assigning admin roles");
    }

    @Test
    public void designerCannotAssignAdmin() {
        currentUser("designer", "ROLE_USER");
        User u = userWith("ROLE_ADMIN");
        userDao.adminRoleFilter(u);
        assertFalse(hasRole(u, "ROLE_ADMIN"), "designer must not persist ROLE_ADMIN");
        assertTrue(hasRole(u, "ROLE_USER"), "stripped user falls back to ROLE_USER");
    }

    @Test
    public void designerCannotAssignSysadmin() {
        currentUser("designer", "ROLE_USER");
        User u = userWith("ROLE_SYSADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse(hasRole(u, "ROLE_SYSADMIN"), "designer must not persist ROLE_SYSADMIN");
    }

    // --- non-regression -----------------------------------------------------------------------------------------

    @Test
    public void realAdminCanAssignSystemManager() {
        currentUser("admin", "ROLE_ADMIN");
        User u = userWith("ROLE_SYSTEM_MANAGER", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertTrue(hasRole(u, "ROLE_SYSTEM_MANAGER"), "a real administrator may assign ROLE_SYSTEM_MANAGER");
    }

    @Test
    public void realSystemManagerIsNotDemotedNorBlocked() {
        currentUser("sysmgr", "ROLE_SYSTEM_MANAGER");
        User u = userWith("ROLE_SYSTEM_MANAGER", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertTrue(hasRole(u, "ROLE_SYSTEM_MANAGER"), "a real system manager is a real admin and is exempt");
    }

    @Test
    public void systemUserWriteIsExempt() {
        when(wum.isSystemUser()).thenReturn(true);
        User u = userWith("ROLE_SYSADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertTrue(hasRole(u, "ROLE_SYSADMIN"), "system writes are exempt");
    }

    @Test
    public void failsClosedWhenApplicationContextUnset() {
        new DirectoryUtil().setApplicationContext(null);
        User u = userWith("ROLE_ADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse(hasRole(u, "ROLE_ADMIN"), "must fail closed when authorization cannot be resolved");
        assertTrue(hasRole(u, "ROLE_USER"));
    }

    @Test
    public void stripsEvenWhenRoleDaoLookupReturnsNull() {
        when(roleDao.getRole("ROLE_SYSTEM_MANAGER")).thenReturn(null);
        currentUser("designer", "ROLE_USER");
        User u = userWith("ROLE_SYSTEM_MANAGER", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse(hasRole(u, "ROLE_SYSTEM_MANAGER"), "strip must not depend on roleDao.getRole succeeding");
    }

    @Test
    public void nonAdminRolesAreUntouched() {
        currentUser("designer", "ROLE_USER");
        User u = userWith("ROLE_USER");
        userDao.adminRoleFilter(u);
        assertTrue(hasRole(u, "ROLE_USER"), "a plain user record is saved unchanged");
        assertFalse(hasRole(u, "ROLE_ADMIN"));
    }

    @Test
    public void failsClosedWhenBeanResolutionThrows() {
        when(ac.getBean("workflowUserManager")).thenThrow(new RuntimeException("bean factory down"));
        User u = userWith("ROLE_ADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse(hasRole(u, "ROLE_ADMIN"), "must strip (not throw) when authorization resolution fails");
        assertTrue(hasRole(u, "ROLE_USER"));
    }

    @Test
    public void caseVariantAdminRoleIdIsStripped() {
        currentUser("designer", "ROLE_USER");
        User u = userWith("role_admin ", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse(hasRole(u, "role_admin "), "a case/whitespace variant admin id must be stripped");
    }

    @Test
    public void anonymousCannotAssignAdmin() {
        when(wum.isSystemUser()).thenReturn(false);
        when(wum.getCurrentUsername()).thenReturn(WorkflowUserManager.ROLE_ANONYMOUS);
        User u = userWith("ROLE_ADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse(hasRole(u, "ROLE_ADMIN"), "anonymous is never a real admin");
    }
}
