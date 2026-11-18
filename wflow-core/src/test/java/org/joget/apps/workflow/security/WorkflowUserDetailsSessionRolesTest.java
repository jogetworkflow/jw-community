package org.joget.apps.workflow.security;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import org.joget.directory.model.Role;
import org.joget.directory.model.User;
import org.joget.directory.model.service.DirectoryManager;
import org.joget.directory.model.service.DirectoryManagerProxyImpl;
import org.joget.workflow.util.WorkflowUtil;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.context.ApplicationContext;
import org.springframework.security.core.GrantedAuthority;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The roles a session's WorkflowUserDetails caches must not depend on the request that first asks
 * for them. The directory manager proxy adds ROLE_ADMIN for the delegated designer of the app in the
 * current URL; if that were cached, a designer whose first role lookup happened on their own app's
 * URL would keep ROLE_ADMIN on every other app's URL for the rest of the session.
 */
public class WorkflowUserDetailsSessionRolesTest {

    private static Role role(String id) {
        Role r = new Role();
        r.setId(id);
        r.setName(id);
        return r;
    }

    /** A proxy that elevates like the designer's own app URL does, over a directory with the given roles. */
    private static DirectoryManagerProxyImpl elevatingProxy(String... directoryRoles) {
        DirectoryManager impl = mock(DirectoryManager.class);
        Collection<Role> roles = new ArrayList<Role>();
        for (String id : directoryRoles) {
            roles.add(role(id));
        }
        when(impl.getUserRoles("cat")).thenReturn(roles);
        DirectoryManagerProxyImpl proxy = mock(DirectoryManagerProxyImpl.class);
        when(proxy.getDirectoryManagerImpl()).thenReturn(impl);
        when(proxy.getUserRoles(anyString())).thenReturn(new ArrayList<Role>(Arrays.asList(role("ROLE_USER"), role("ROLE_ADMIN"))));
        return proxy;
    }

    private static Set<String> authorities(DirectoryManager directoryManager, boolean sysAdminRoleAvailable) {
        ApplicationContext ctx = mock(ApplicationContext.class);
        when(ctx.getBean("directoryManager")).thenReturn(directoryManager);
        User user = new User();
        user.setUsername("cat");
        try (MockedStatic<WorkflowUtil> wu = mockStatic(WorkflowUtil.class, Mockito.CALLS_REAL_METHODS);
                MockedStatic<EnhancedWorkflowUserManager> ewum = mockStatic(EnhancedWorkflowUserManager.class, Mockito.CALLS_REAL_METHODS)) {
            wu.when(WorkflowUtil::getApplicationContext).thenReturn(ctx);
            ewum.when(EnhancedWorkflowUserManager::isSysAdminRoleAvailable).thenReturn(sysAdminRoleAvailable);
            Set<String> result = new HashSet<String>();
            for (GrantedAuthority ga : new WorkflowUserDetails(user).getAuthorities()) {
                result.add(ga.getAuthority());
            }
            return result;
        }
    }

    @Test
    public void designerElevationOfTheCurrentUrlIsNotCached() {
        DirectoryManagerProxyImpl proxy = elevatingProxy("ROLE_USER");
        assertEquals(new HashSet<String>(Arrays.asList("ROLE_USER")), authorities(proxy, false));
        verify(proxy, never()).getUserRoles(anyString());
    }

    @Test
    public void directoryAdminGetsSysAdminWhenThereIsNoSeparateSysAdminRole() {
        assertEquals(new HashSet<String>(Arrays.asList("ROLE_ADMIN", "ROLE_SYSADMIN")), authorities(elevatingProxy("ROLE_ADMIN"), false));
    }

    @Test
    public void directoryAdminDoesNotGetSysAdminWhenASeparateSysAdminRoleExists() {
        assertEquals(new HashSet<String>(Arrays.asList("ROLE_ADMIN")), authorities(elevatingProxy("ROLE_ADMIN"), true));
    }

    @Test
    public void aPlainDirectoryManagerIsReadDirectly() {
        DirectoryManager dm = mock(DirectoryManager.class);
        when(dm.getUserRoles("cat")).thenReturn(new ArrayList<Role>(Arrays.asList(role("ROLE_USER"))));
        assertEquals(new HashSet<String>(Arrays.asList("ROLE_USER")), authorities(dm, false));
    }

    @Test
    public void aMissingDirectoryOrNoRolesGiveNoRoles() {
        DirectoryManagerProxyImpl noImpl = mock(DirectoryManagerProxyImpl.class);
        assertEquals(new HashSet<String>(), authorities(noImpl, false));
        DirectoryManager impl = mock(DirectoryManager.class);
        when(impl.getUserRoles("cat")).thenReturn(null);
        DirectoryManagerProxyImpl proxy = mock(DirectoryManagerProxyImpl.class);
        when(proxy.getDirectoryManagerImpl()).thenReturn(impl);
        assertEquals(new HashSet<String>(), authorities(proxy, false));
    }

    @Test
    public void anExistingSysAdminRoleIsNotDuplicatedAndTheDirectoryCollectionIsNotChanged() {
        DirectoryManager impl = mock(DirectoryManager.class);
        Collection<Role> directoryRoles = new ArrayList<Role>(Arrays.asList(role("ROLE_ADMIN"), role("ROLE_SYSADMIN")));
        when(impl.getUserRoles("cat")).thenReturn(directoryRoles);
        DirectoryManagerProxyImpl proxy = mock(DirectoryManagerProxyImpl.class);
        when(proxy.getDirectoryManagerImpl()).thenReturn(impl);
        assertEquals(2, WorkflowUserDetails.getSessionUserRoles(proxy, "cat").size());
        assertEquals(2, directoryRoles.size());

        Collection<Role> adminOnly = new ArrayList<Role>(Arrays.asList(role("ROLE_ADMIN")));
        when(impl.getUserRoles("cat")).thenReturn(adminOnly);
        try (MockedStatic<EnhancedWorkflowUserManager> ewum = mockStatic(EnhancedWorkflowUserManager.class, Mockito.CALLS_REAL_METHODS)) {
            ewum.when(EnhancedWorkflowUserManager::isSysAdminRoleAvailable).thenReturn(false);
            assertEquals(2, WorkflowUserDetails.getSessionUserRoles(proxy, "cat").size());
        }
        assertEquals(1, adminOnly.size(), "the directory's own collection must not be modified");
    }
}
