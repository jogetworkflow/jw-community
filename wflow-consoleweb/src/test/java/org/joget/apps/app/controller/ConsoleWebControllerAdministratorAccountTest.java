package org.joget.apps.app.controller;

import java.util.Arrays;
import java.util.Collections;
import org.joget.directory.model.Role;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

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
        assertTrue(ConsoleWebController.isAdministratorAccount(Arrays.asList(role("ROLE_USER"), role("ROLE_ADMIN"))), "ROLE_ADMIN");
        assertTrue(ConsoleWebController.isAdministratorAccount(Arrays.asList(role("ROLE_SYSADMIN"))), "ROLE_SYSADMIN");
        assertTrue(ConsoleWebController.isAdministratorAccount(Arrays.asList(role(" role_admin"))), "a case or whitespace variant");
    }

    @Test
    public void otherRolesDoNot() {
        assertFalse(ConsoleWebController.isAdministratorAccount(Arrays.asList(role("ROLE_SYSTEM_MANAGER"), role("ROLE_USER"))), "a System Manager is not an administrator account");
        assertFalse(ConsoleWebController.isAdministratorAccount(Collections.<Role>emptyList()), "no roles");
        assertFalse(ConsoleWebController.isAdministratorAccount(Arrays.asList(role(null))), "a role without an id");
    }

    @Test
    public void unreadableRolesFailClosed() {
        assertTrue(ConsoleWebController.isAdministratorAccount(null), "roles that could not be read count as an administrator account");
    }
}
