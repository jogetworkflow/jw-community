package org.joget.apps.app.controller;

import java.util.Arrays;
import org.joget.apps.workflow.security.EnhancedWorkflowUserManager;
import org.joget.directory.model.service.DirectoryUtil;
import org.joget.directory.dao.RoleDao;
import org.joget.directory.dao.UserDao;
import org.joget.directory.model.Role;
import org.joget.directory.model.User;
import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.ui.ModelMap;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A System Manager may not add an administrator to a group, or remove one, from the group page: the user page already
 * refuses it, and group membership drives app and userview permissions.
 */
public class ConsoleWebControllerGroupMembershipAdminTest {

    private static Role role(String id) {
        Role r = new Role();
        r.setId(id);
        return r;
    }

    private static User user(String id) {
        return user(id, id);
    }

    private static User user(String id, String username) {
        User u = new User();
        u.setId(id);
        u.setUsername(username);
        return u;
    }

    private ConsoleWebController controller(UserDao userDao) {
        RoleDao roleDao = mock(RoleDao.class);
        when(roleDao.getUserRoles(any(), any(), any(), any(), any())).thenAnswer(i -> {
            return "fx_adm".equals(i.getArgument(0)) ? Arrays.asList(role("ROLE_ADMIN")) : Arrays.asList(role("ROLE_USER"));
        });
        ConsoleWebController c = new ConsoleWebController();
        c.userDao = userDao;
        c.roleDao = roleDao;
        return c;
    }

    @Test
    public void nonAdministratorCannotAssignOrUnassignAnAdministrator() {
        UserDao userDao = mock(UserDao.class);
        when(userDao.getUserById("fx_adm")).thenReturn(user("fx_adm"));
        when(userDao.getUserById("bob")).thenReturn(user("bob"));
        ConsoleWebController c = controller(userDao);
        try (MockedStatic<DirectoryUtil> du = Mockito.mockStatic(DirectoryUtil.class);
             MockedStatic<EnhancedWorkflowUserManager> em = Mockito.mockStatic(EnhancedWorkflowUserManager.class)) {
            du.when(DirectoryUtil::isCustomDirectoryManager).thenReturn(false);
            em.when(() -> EnhancedWorkflowUserManager.isRealSystemAdmin(any(), any())).thenReturn(false);
            // the administrator is skipped, the ordinary user in the same selection is still assigned
            assertEquals("console/directory/groupUserAssign", c.consoleGroupUserAssignSubmit(new ModelMap(), "fx_grp", "bob,fx_adm"));
            verify(userDao).assignUserToGroup("bob", "fx_grp");
            verify(userDao, never()).assignUserToGroup("fx_adm", "fx_grp");
            c.consoleGroupUserUnassign("fx_grp", "fx_adm,bob");
            verify(userDao).unassignUserFromGroup("bob", "fx_grp");
            verify(userDao, never()).unassignUserFromGroup("fx_adm", "fx_grp");
        }
    }

    @Test
    public void administratorCanAssignAnAdministrator() {
        UserDao userDao = mock(UserDao.class);
        when(userDao.getUserById("fx_adm")).thenReturn(user("fx_adm"));
        ConsoleWebController c = controller(userDao);
        try (MockedStatic<DirectoryUtil> du = Mockito.mockStatic(DirectoryUtil.class);
             MockedStatic<EnhancedWorkflowUserManager> em = Mockito.mockStatic(EnhancedWorkflowUserManager.class)) {
            du.when(DirectoryUtil::isCustomDirectoryManager).thenReturn(false);
            em.when(() -> EnhancedWorkflowUserManager.isRealSystemAdmin(any(), any())).thenReturn(true);
            assertEquals("console/directory/groupUserAssign", c.consoleGroupUserAssignSubmit(new ModelMap(), "fx_grp", "fx_adm"));
            verify(userDao).assignUserToGroup("fx_adm", "fx_grp");
        }
    }

    @Test
    public void administratorIsFoundByUsernameWhenTheIdDiffers() {
        UserDao userDao = mock(UserDao.class);
        // the id the page submits (u123) is not the username the roles are stored under
        when(userDao.getUserById("u123")).thenReturn(user("u123", "fx_adm"));
        ConsoleWebController c = controller(userDao);
        try (MockedStatic<DirectoryUtil> du = Mockito.mockStatic(DirectoryUtil.class);
             MockedStatic<EnhancedWorkflowUserManager> em = Mockito.mockStatic(EnhancedWorkflowUserManager.class)) {
            du.when(DirectoryUtil::isCustomDirectoryManager).thenReturn(false);
            em.when(() -> EnhancedWorkflowUserManager.isRealSystemAdmin(any(), any())).thenReturn(false);
            c.consoleGroupUserAssignSubmit(new ModelMap(), "fx_grp", "u123");
            verify(userDao, never()).assignUserToGroup(anyString(), anyString());
        }
    }

    @Test
    public void administratorCanUnassignAnAdministrator() {
        UserDao userDao = mock(UserDao.class);
        when(userDao.getUserById("fx_adm")).thenReturn(user("fx_adm"));
        ConsoleWebController c = controller(userDao);
        try (MockedStatic<DirectoryUtil> du = Mockito.mockStatic(DirectoryUtil.class);
             MockedStatic<EnhancedWorkflowUserManager> em = Mockito.mockStatic(EnhancedWorkflowUserManager.class)) {
            du.when(DirectoryUtil::isCustomDirectoryManager).thenReturn(false);
            em.when(() -> EnhancedWorkflowUserManager.isRealSystemAdmin(any(), any())).thenReturn(true);
            assertEquals("console/directory/groupList", c.consoleGroupUserUnassign("fx_grp", "fx_adm"));
            verify(userDao).unassignUserFromGroup("fx_adm", "fx_grp");
        }
    }

    @Test
    public void deleteSkipsAnAdministratorWhetherTheTokenIsItsUsernameOrItsId() {
        UserDao userDao = mock(UserDao.class);
        // administrator: id u1, username fx_adm. ordinary user: id fx_adm, username bob (the keys cross over)
        when(userDao.getUserById("u1")).thenReturn(user("u1", "fx_adm"));
        when(userDao.getUserById("fx_adm")).thenReturn(user("fx_adm", "bob"));
        when(userDao.getUserById("bob")).thenReturn(user("bob"));
        ConsoleWebController c = controller(userDao);
        c.workflowUserManager = mock(org.joget.workflow.model.service.WorkflowUserManager.class);
        try (MockedStatic<DirectoryUtil> du = Mockito.mockStatic(DirectoryUtil.class);
             MockedStatic<EnhancedWorkflowUserManager> em = Mockito.mockStatic(EnhancedWorkflowUserManager.class)) {
            du.when(DirectoryUtil::isCustomDirectoryManager).thenReturn(false);
            em.when(() -> EnhancedWorkflowUserManager.isRealSystemAdmin(any(), any())).thenReturn(false);
            c.consoleUserDelete("fx_adm,u1");
            verify(userDao, never()).deleteUser("fx_adm");
            verify(userDao, never()).deleteUser("u1");
            c.consoleUserDelete("bob");
            verify(userDao).deleteUser("bob");
        }
    }
}
