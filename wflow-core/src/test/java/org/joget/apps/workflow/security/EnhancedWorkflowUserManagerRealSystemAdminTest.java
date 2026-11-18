package org.joget.apps.workflow.security;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import org.joget.directory.model.Role;
import org.joget.directory.model.service.DirectoryManager;
import org.joget.directory.model.service.DirectoryManagerProxyImpl;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * Coverage for the shared "real system administrator" check used by platform-wide admin endpoints
 * ({@link EnhancedWorkflowUserManager#isRealSystemAdmin} and
 * {@link EnhancedWorkflowUserManager#hasSystemAdminRole}). The per-request app-designer elevation
 * (ROLE_ADMIN reported by the directory proxy / current roles) must never satisfy it.
 */
public class EnhancedWorkflowUserManagerRealSystemAdminTest {

    private static Role role(String id) {
        Role r = new Role();
        r.setId(id);
        return r;
    }

    // ---- role rule ----

    @Test
    public void adminQualifiesOnlyWhenNoSeparateSysadminRole() {
        assertTrue(EnhancedWorkflowUserManager.hasSystemAdminRole(Collections.singletonList(role(WorkflowUserManager.ROLE_ADMIN)), false));
        assertFalse(EnhancedWorkflowUserManager.hasSystemAdminRole(Collections.singletonList(role(WorkflowUserManager.ROLE_ADMIN)), true));
    }

    @Test
    public void sysadminAndSystemManagerAlwaysQualify() {
        for (boolean split : new boolean[]{true, false}) {
            assertTrue(EnhancedWorkflowUserManager.hasSystemAdminRole(Collections.singletonList(role(EnhancedWorkflowUserManager.ROLE_SYSADMIN)), split));
            assertTrue(EnhancedWorkflowUserManager.hasSystemAdminRole(Collections.singletonList(role(WorkflowUserManager.ROLE_SYSTEM_MANAGER)), split));
        }
    }

    @Test
    public void designerCreatorAndUserRolesDoNotQualify() {
        assertFalse(EnhancedWorkflowUserManager.hasSystemAdminRole(Collections.singletonList(role(EnhancedWorkflowUserManager.ROLE_APP_DESIGNER)), false));
        assertFalse(EnhancedWorkflowUserManager.hasSystemAdminRole(Collections.singletonList(role(WorkflowUserManager.ROLE_APP_CREATOR)), false));
        assertFalse(EnhancedWorkflowUserManager.hasSystemAdminRole(Collections.singletonList(role(WorkflowUserManager.ROLE_USER)), false));
    }

    @Test
    public void nullEmptyAndNullEntries() {
        assertFalse(EnhancedWorkflowUserManager.hasSystemAdminRole(null, false));
        assertFalse(EnhancedWorkflowUserManager.hasSystemAdminRole(Collections.<Role>emptyList(), false));
        assertTrue(EnhancedWorkflowUserManager.hasSystemAdminRole(Arrays.asList(null, role("ROLE_USER"), role(WorkflowUserManager.ROLE_ADMIN)), false));
    }

    // ---- current-user resolution ----

    private static boolean check(WorkflowUserManager wum, DirectoryManager dm, boolean sysAdminRoleAvailable) {
        try (MockedStatic<EnhancedWorkflowUserManager> ewum = mockStatic(EnhancedWorkflowUserManager.class, Mockito.CALLS_REAL_METHODS)) {
            ewum.when(EnhancedWorkflowUserManager::isSysAdminRoleAvailable).thenReturn(sysAdminRoleAvailable);
            return EnhancedWorkflowUserManager.isRealSystemAdmin(wum, dm);
        }
    }

    private static WorkflowUserManager user(String username) {
        WorkflowUserManager wum = mock(WorkflowUserManager.class);
        when(wum.getCurrentUsername()).thenReturn(username);
        return wum;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static DirectoryManagerProxyImpl proxy(String username, Collection realRoles, Collection elevatedRoles) {
        DirectoryManager realImpl = mock(DirectoryManager.class);
        when(realImpl.getUserRoles(username)).thenReturn(realRoles);
        DirectoryManagerProxyImpl proxy = mock(DirectoryManagerProxyImpl.class);
        when(proxy.getDirectoryManagerImpl()).thenReturn(realImpl);
        when(proxy.getUserRoles(username)).thenReturn(elevatedRoles);
        return proxy;
    }

    @Test
    public void designerElevationOnProxyIsIgnored() {
        DirectoryManagerProxyImpl dm = proxy("cat", Arrays.asList(role("ROLE_USER")), Arrays.asList(role(WorkflowUserManager.ROLE_ADMIN)));
        assertFalse(check(user("cat"), dm, false));
    }

    @Test
    public void realAdminQualifiesUnlessSysadminSplit() {
        DirectoryManagerProxyImpl dm = proxy("admin", Arrays.asList(role(WorkflowUserManager.ROLE_ADMIN)), Arrays.asList(role(WorkflowUserManager.ROLE_ADMIN)));
        assertTrue(check(user("admin"), dm, false));
        assertFalse(check(user("admin"), dm, true));
    }

    @Test
    public void nonProxyDirectoryManagerIsUsedDirectly() {
        DirectoryManager dm = mock(DirectoryManager.class);
        when(dm.getUserRoles("sm")).thenReturn((Collection) Arrays.asList(role(WorkflowUserManager.ROLE_SYSTEM_MANAGER)));
        assertTrue(check(user("sm"), dm, true));
    }

    @Test
    public void anonymousNullAndErrorsAreNotSystemAdmin() {
        DirectoryManagerProxyImpl dm = proxy(WorkflowUserManager.ROLE_ANONYMOUS, Arrays.asList(role(WorkflowUserManager.ROLE_ADMIN)), null);
        assertFalse(check(user(WorkflowUserManager.ROLE_ANONYMOUS), dm, false));
        assertFalse(check(user(null), dm, false));
        assertFalse(check(user(""), dm, false));
        assertFalse(check(null, dm, false));
        assertFalse(check(user("admin"), null, false));

        DirectoryManager failing = mock(DirectoryManager.class);
        when(failing.getUserRoles("admin")).thenThrow(new RuntimeException("directory down"));
        assertFalse(check(user("admin"), failing, false));
    }
}
