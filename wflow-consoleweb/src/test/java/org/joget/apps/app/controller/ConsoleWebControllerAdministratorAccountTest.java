package org.joget.apps.app.controller;

import java.util.Arrays;
import java.util.Collections;
import org.joget.directory.model.Role;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

/**
 * Setup Users refuses a user who is not a system administrator changing or deleting an administrator account; this is
 * the role test behind it. A user without the administrator or System Manager role could otherwise reset an administrator's password and log in as them.
 */
public class ConsoleWebControllerAdministratorAccountTest {

    private static Role role(String id) {
        Role r = new Role();
        r.setId(id);
        return r;
    }

    @Test
    public void administratorRolesMakeAnAdministratorAccount() {
        assertTrue("ROLE_ADMIN", ConsoleWebController.isAdministratorAccount(Arrays.asList(role("ROLE_USER"), role("ROLE_ADMIN"))));
        assertTrue("ROLE_SYSADMIN", ConsoleWebController.isAdministratorAccount(Arrays.asList(role("ROLE_SYSADMIN"))));
        assertTrue("a case or whitespace variant", ConsoleWebController.isAdministratorAccount(Arrays.asList(role(" role_admin"))));
    }

    @Test
    public void otherRolesDoNot() {
        assertFalse("a System Manager is not an administrator account", ConsoleWebController.isAdministratorAccount(Arrays.asList(role("ROLE_SYSTEM_MANAGER"), role("ROLE_USER"))));
        assertFalse("no roles", ConsoleWebController.isAdministratorAccount(Collections.<Role>emptyList()));
        assertFalse("a role without an id", ConsoleWebController.isAdministratorAccount(Arrays.asList(role(null))));
    }

    @Test
    public void unreadableRolesFailClosed() {
        assertTrue("roles that could not be read count as an administrator account", ConsoleWebController.isAdministratorAccount(null));
    }
}
