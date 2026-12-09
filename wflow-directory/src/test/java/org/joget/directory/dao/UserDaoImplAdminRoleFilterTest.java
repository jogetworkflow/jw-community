package org.joget.directory.dao;

import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import org.hibernate.FlushMode;
import org.hibernate.Session;
import org.mockito.InOrder;
import org.mockito.Mockito;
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
 * GitLab #2476: {@link UserDaoImpl#adminRoleFilter(User)} must stop a writer who is not an administrator from
 * persisting an admin-equivalent role (ROLE_ADMIN / ROLE_SYSTEM_MANAGER / ROLE_SYSADMIN; for a system manager only
 * ROLE_ADMIN) through any user-write path, because the
 * login/real-admin gates read the actual directory roles. The security-critical point the earlier fix missed is that
 * an app designer carries a per-request ROLE_ADMIN elevation for requests to their own app (userview / console/app /
 * json/app URLs), so a {@code DirectoryUserFormBinder} store from such a page must NOT count as administrator here.
 * The exemption therefore reads the real roles from the UNWRAPPED directory manager, not the elevated current roles.
 * A real administrator and internal system writes must still be able to assign these roles. A real system manager is
 * treated as below an administrator: they keep ROLE_SYSTEM_MANAGER and an existing ROLE_SYSADMIN, and cannot assign
 * ROLE_ADMIN or grant ROLE_SYSADMIN.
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
        u.setId("target");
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
    public void systemManagerCannotAssignAdmin() {
        // a system manager ranks below an administrator: keeping their own role must not let them create admins
        currentUser("sysmgr", "ROLE_SYSTEM_MANAGER");
        User u = userWith("ROLE_ADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse("a system manager must not persist ROLE_ADMIN", hasRole(u, "ROLE_ADMIN"));
        assertTrue("ROLE_USER is retained", hasRole(u, "ROLE_USER"));
    }

    @Test
    public void systemManagerSaveDoesNotStripSysadmin() {
        // a user who already holds ROLE_SYSADMIN (as stored) is not demoted by a system manager's save
        currentUser("sysmgr", "ROLE_SYSTEM_MANAGER");
        when(roleDao.getUserRoles("target", null, null, null, null)).thenReturn((Collection) Arrays.asList(rolesOf("ROLE_SYSADMIN", "ROLE_USER")));
        User u = userWith("ROLE_SYSADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertTrue("a system manager's save keeps an existing ROLE_SYSADMIN", hasRole(u, "ROLE_SYSADMIN"));
    }

    @Test
    public void systemManagerCannotGrantSysadmin() {
        // a ROLE_SYSADMIN holder may assign ROLE_ADMIN, so a system manager must not grant it, to anyone or themselves
        currentUser("sysmgr", "ROLE_SYSTEM_MANAGER");
        when(roleDao.getUserRoles("target", null, null, null, null)).thenReturn((Collection) Arrays.asList(rolesOf("ROLE_USER")));
        User u = userWith("ROLE_SYSADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertFalse("a system manager cannot grant ROLE_SYSADMIN", hasRole(u, "ROLE_SYSADMIN"));
        User v = userWith(" role_sysadmin", "ROLE_USER");
        userDao.adminRoleFilter(v);
        assertFalse("nor a case or whitespace variant of it", hasRole(v, " role_sysadmin"));
    }

    @Test
    public void systemManagerSaveOfAnAdminKeepsAdmin() {
        // a system manager saving an administrator (say, a name change) does not demote them: ROLE_ADMIN is kept when
        // the user already holds it as stored, as ROLE_SYSADMIN is
        currentUser("sysmgr", "ROLE_SYSTEM_MANAGER");
        when(roleDao.getUserRoles("target", null, null, null, null)).thenReturn((Collection) Arrays.asList(rolesOf("ROLE_ADMIN", "ROLE_USER")));
        User u = userWith("ROLE_ADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertTrue("a system manager's save keeps an existing ROLE_ADMIN", hasRole(u, "ROLE_ADMIN"));
        User v = userWith("role_admin ", "ROLE_USER");
        userDao.adminRoleFilter(v);
        assertTrue("and a case or whitespace variant of it", hasRole(v, "role_admin "));
    }

    @Test
    public void systemManagerCannotBorrowAnotherAccountsStoredAdminRole() {
        // the stored roles are read by username: a user whose username names another (admin) account does not keep
        // ROLE_ADMIN or ROLE_SYSADMIN through that account's roles
        currentUser("sysmgr", "ROLE_SYSTEM_MANAGER");
        when(roleDao.getUserRoles("target", null, null, null, null)).thenReturn((Collection) Arrays.asList(rolesOf("ROLE_ADMIN", "ROLE_SYSADMIN")));
        User u = userWith("ROLE_ADMIN", "ROLE_SYSADMIN", "ROLE_USER");
        u.setId("ordinaryUser");
        userDao.adminRoleFilter(u);
        assertFalse("ROLE_ADMIN is not kept through another account's roles", hasRole(u, "ROLE_ADMIN"));
        assertFalse("nor ROLE_SYSADMIN", hasRole(u, "ROLE_SYSADMIN"));
    }

    @Test
    public void systemManagerKeepsAdminOnlyWhenIdAndUsernameMatchExactly() {
        // the id and username of the saved user must match exactly (both writers keep them equal); a case variant or a
        // missing id does not borrow the stored roles read by username
        currentUser("sysmgr", "ROLE_SYSTEM_MANAGER");
        when(roleDao.getUserRoles("target", null, null, null, null)).thenReturn((Collection) Arrays.asList(rolesOf("ROLE_ADMIN", "ROLE_USER")));
        User variant = userWith("ROLE_ADMIN", "ROLE_USER");
        variant.setId("Target");
        userDao.adminRoleFilter(variant);
        assertFalse("an id that differs in case from the username keeps nothing", hasRole(variant, "ROLE_ADMIN"));
        User noId = userWith("ROLE_ADMIN", "ROLE_USER");
        noId.setId(null);
        userDao.adminRoleFilter(noId);
        assertFalse("nor does a user without an id", hasRole(noId, "ROLE_ADMIN"));
    }

    @Test
    public void systemManagerCannotGrantAdminToAUserWhoLacksIt() {
        // the role is kept only for a user who holds it as stored: a system manager still cannot grant it, to another
        // user or to themselves (their own stored roles have no ROLE_ADMIN)
        currentUser("sysmgr", "ROLE_SYSTEM_MANAGER");
        when(roleDao.getUserRoles("target", null, null, null, null)).thenReturn((Collection) Arrays.asList(rolesOf("ROLE_USER")));
        User u = userWith("ROLE_ADMIN");
        userDao.adminRoleFilter(u);
        assertFalse("ROLE_ADMIN is not granted by a system manager", hasRole(u, "ROLE_ADMIN"));
        assertTrue("the user falls back to ROLE_USER", hasRole(u, "ROLE_USER"));
        when(roleDao.getUserRoles("sysmgr", null, null, null, null)).thenReturn((Collection) Arrays.asList(rolesOf("ROLE_SYSTEM_MANAGER", "ROLE_USER")));
        User self = userWith("ROLE_ADMIN", "ROLE_SYSTEM_MANAGER");
        self.setUsername("sysmgr");
        self.setId("sysmgr");
        userDao.adminRoleFilter(self);
        assertFalse("nor to themselves", hasRole(self, "ROLE_ADMIN"));
        assertTrue("their own role is kept", hasRole(self, "ROLE_SYSTEM_MANAGER"));
    }

    @Test
    public void systemManagerTargetIdVariantIsKept() {
        currentUser("sysmgr", "ROLE_SYSTEM_MANAGER");
        User u = userWith("role_system_manager ", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertTrue("a case or whitespace variant of ROLE_SYSTEM_MANAGER is kept for a system manager",
                hasRole(u, "role_system_manager "));
    }

    @Test
    public void systemManagerCannotAssignAdminVariant() {
        currentUser("sysmgr", "ROLE_SYSTEM_MANAGER");
        User u = userWith(" role_admin");
        userDao.adminRoleFilter(u);
        assertFalse("a case or whitespace variant of ROLE_ADMIN is stripped", hasRole(u, " role_admin"));
    }

    @Test
    public void systemManagerKeepsSystemManagerWhileAdminIsStripped() {
        currentUser("sysmgr", "role_system_manager ");
        User u = userWith("ROLE_SYSTEM_MANAGER", "ROLE_ADMIN");
        userDao.adminRoleFilter(u);
        assertTrue("ROLE_SYSTEM_MANAGER is kept for a real system manager", hasRole(u, "ROLE_SYSTEM_MANAGER"));
        assertFalse("ROLE_ADMIN is stripped for a system manager", hasRole(u, "ROLE_ADMIN"));
    }

    @Test
    public void realAdminCanAssignAdmin() {
        currentUser("admin", "ROLE_ADMIN");
        User u = userWith("ROLE_ADMIN", "ROLE_SYSADMIN");
        userDao.adminRoleFilter(u);
        assertTrue("a real administrator may assign ROLE_ADMIN", hasRole(u, "ROLE_ADMIN"));
        assertTrue("a real administrator may assign ROLE_SYSADMIN", hasRole(u, "ROLE_SYSADMIN"));
    }

    @Test
    public void realSystemManagerIsNotDemotedNorBlocked() {
        // a real system manager saving a user (incl. their own profile) keeps ROLE_SYSTEM_MANAGER
        currentUser("sysmgr", "ROLE_SYSTEM_MANAGER");
        User u = userWith("ROLE_SYSTEM_MANAGER", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertTrue("a real system manager keeps ROLE_SYSTEM_MANAGER", hasRole(u, "ROLE_SYSTEM_MANAGER"));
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

    @Test
    public void sysadminWriterIsFullyAuthorized() {
        currentUser("root", "ROLE_SYSADMIN");
        User u = userWith("ROLE_ADMIN", "ROLE_SYSTEM_MANAGER");
        userDao.adminRoleFilter(u);
        assertTrue("a ROLE_SYSADMIN writer may assign ROLE_ADMIN", hasRole(u, "ROLE_ADMIN"));
    }

    @Test
    public void systemManagerWhoIsAlsoAdminKeepsAdmin() {
        currentUser("both", "ROLE_SYSTEM_MANAGER", "ROLE_ADMIN");
        User u = userWith("ROLE_ADMIN", "ROLE_USER");
        userDao.adminRoleFilter(u);
        assertTrue("a writer holding ROLE_ADMIN as well is fully authorized", hasRole(u, "ROLE_ADMIN"));
    }

    @Test
    public void systemManagerWhoseRolesCannotBeReadIsStrippedOfAll() {
        when(wum.isSystemUser()).thenReturn(false);
        when(wum.getCurrentUsername()).thenReturn("sysmgr");
        when(unwrappedDm.getUserRoles("sysmgr")).thenThrow(new RuntimeException("directory down"));
        User u = userWith("ROLE_SYSTEM_MANAGER", "ROLE_SYSADMIN", "ROLE_ADMIN");
        userDao.adminRoleFilter(u);
        assertFalse("fails closed: ROLE_SYSTEM_MANAGER stripped", hasRole(u, "ROLE_SYSTEM_MANAGER"));
        assertFalse("fails closed: ROLE_SYSADMIN stripped", hasRole(u, "ROLE_SYSADMIN"));
        assertFalse("fails closed: ROLE_ADMIN stripped", hasRole(u, "ROLE_ADMIN"));
    }

    /** A filter whose session is a mock, to observe the flush mode around the stored-role reads. */
    private UserDaoImpl daoWithSession(final Session session) {
        UserDaoImpl dao = new UserDaoImpl() {
            @Override
            public Session findSession() {
                return session;
            }
        };
        dao.setRoleDao(roleDao);
        return dao;
    }

    @Test
    public void storedRolesAreReadWithoutFlushingThePendingChange() {
        // the caller may already have put the new role on a managed User: an automatic flush before the reads would
        // store it first and make it look already held, so the reads run with the session not flushing
        Session session = mock(Session.class);
        when(session.getHibernateFlushMode()).thenReturn(FlushMode.AUTO);
        currentUser("sysmgr", "ROLE_SYSTEM_MANAGER");
        when(roleDao.getUserRoles("target", null, null, null, null)).thenReturn((Collection) Arrays.asList(rolesOf("ROLE_USER")));
        User u = userWith("ROLE_SYSADMIN", "ROLE_USER");
        daoWithSession(session).adminRoleFilter(u);
        InOrder order = Mockito.inOrder(session, unwrappedDm, roleDao);
        order.verify(session).setHibernateFlushMode(FlushMode.MANUAL);
        order.verify(unwrappedDm).getUserRoles("sysmgr");
        order.verify(roleDao).getUserRoles("target", null, null, null, null);
        order.verify(session).setHibernateFlushMode(FlushMode.AUTO);
        assertFalse(hasRole(u, "ROLE_SYSADMIN"));
    }

    @Test
    public void flushModeIsRestoredWhenTheRoleReadFails() {
        Session session = mock(Session.class);
        when(session.getHibernateFlushMode()).thenReturn(FlushMode.COMMIT);
        when(wum.isSystemUser()).thenReturn(false);
        when(wum.getCurrentUsername()).thenReturn("sysmgr");
        when(unwrappedDm.getUserRoles("sysmgr")).thenThrow(new RuntimeException("directory down"));
        User u = userWith("ROLE_ADMIN", "ROLE_USER");
        daoWithSession(session).adminRoleFilter(u);
        Mockito.verify(session).setHibernateFlushMode(FlushMode.MANUAL);
        Mockito.verify(session).setHibernateFlushMode(FlushMode.COMMIT);
        assertFalse(hasRole(u, "ROLE_ADMIN"));
    }
}
