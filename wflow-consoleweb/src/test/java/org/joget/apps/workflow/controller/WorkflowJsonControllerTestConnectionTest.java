package org.joget.apps.workflow.controller;

import java.io.StringWriter;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Properties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.SecurityUtil;
import org.joget.directory.model.Role;
import org.joget.directory.model.service.DirectoryManager;
import org.joget.directory.model.service.DirectoryManagerProxyImpl;
import org.joget.workflow.model.service.WorkflowUserManager;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mockStatic;
import org.mockito.MockedStatic;
import org.mockito.stubbing.Answer;
import org.joget.apps.workflow.security.EnhancedWorkflowUserManager;

/**
 * Guards for /json/workflow/testConnection: a real system-admin check that is NOT satisfied by the
 * per-request app-designer ROLE_ADMIN elevation, and a stored-password substitution that only
 * happens when the submitted driver/url/user match the saved datasource profile.
 */
public class WorkflowJsonControllerTestConnectionTest {

    // The role rule itself (ROLE_SYSADMIN / ROLE_SYSTEM_MANAGER, ROLE_ADMIN only when no separate
    // ROLE_SYSADMIN) is covered by wflow-core EnhancedWorkflowUserManagerRealSystemAdminTest; these
    // tests cover the controller's wiring to it.

    private static Role role(String id) {
        Role r = new Role();
        r.setId(id);
        return r;
    }


    /**
     * A static-mock answer that returns {@code values[i+1]} for the method named {@code values[i]}
     * and runs the real method for every other one. Unlike CALLS_REAL_METHODS plus when(..), the
     * stubbed methods are never run for real, not even while stubbing.
     */
    private static Answer<Object> stubbing(Object... values) {
        return invocation -> {
            String name = invocation.getMethod().getName();
            for (int i = 0; i < values.length; i += 2) {
                if (values[i].equals(name)) {
                    return values[i + 1];
                }
            }
            return invocation.callRealMethod();
        };
    }

    private static boolean asSystemAdmin(WorkflowJsonController controller, boolean sysAdminRoleAvailable) {
        try (MockedStatic<EnhancedWorkflowUserManager> ewum = mockStatic(EnhancedWorkflowUserManager.class,
                stubbing("isSysAdminRoleAvailable", sysAdminRoleAvailable))) {
            return controller.isCurrentUserSystemAdmin();
        }
    }





    @Test
    public void substitutionMatchesOnlyExactSavedProfile() {
        Properties p = new Properties();
        p.setProperty("workflowDriver", "com.mysql.jdbc.Driver");
        p.setProperty("workflowUrl", "jdbc:mysql://jogetdb:3306/jwdb");
        p.setProperty("workflowUser", "joget");

        assertTrue(WorkflowJsonController.matchesSavedProfile("com.mysql.jdbc.Driver", "jdbc:mysql://jogetdb:3306/jwdb", "joget", p));
        // attacker-chosen URL must NOT match -> no stored password substitution
        assertFalse(WorkflowJsonController.matchesSavedProfile("com.mysql.jdbc.Driver", "jdbc:mysql://evil:13306/jwdb", "joget", p));
        // different driver / user also fail
        assertFalse(WorkflowJsonController.matchesSavedProfile("org.other.Driver", "jdbc:mysql://jogetdb:3306/jwdb", "joget", p));
        assertFalse(WorkflowJsonController.matchesSavedProfile("com.mysql.jdbc.Driver", "jdbc:mysql://jogetdb:3306/jwdb", "root", p));
        assertFalse(WorkflowJsonController.matchesSavedProfile(null, null, null, p));
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = WorkflowJsonController.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    /**
     * The real-admin check must read roles from the UNWRAPPED directory manager, so a designer
     * whose elevated proxy would report ROLE_ADMIN is still rejected when their actual directory
     * roles are only ROLE_USER.
     */
    @Test
    public void designerElevationDoesNotCountAsSystemAdmin() throws Exception {
        WorkflowJsonController controller = new WorkflowJsonController();
        WorkflowUserManager wum = mock(WorkflowUserManager.class);
        when(wum.getCurrentUsername()).thenReturn("cat");

        DirectoryManager realImpl = mock(DirectoryManager.class);
        when(realImpl.getUserRoles("cat")).thenReturn((Collection) Arrays.asList(role("ROLE_USER")));
        DirectoryManagerProxyImpl proxy = mock(DirectoryManagerProxyImpl.class);
        when(proxy.getDirectoryManagerImpl()).thenReturn(realImpl);
        // if the code wrongly used the elevating proxy, this would make cat look like an admin
        when(proxy.getUserRoles("cat")).thenReturn((Collection) Arrays.asList(role(WorkflowUserManager.ROLE_ADMIN)));

        setField(controller, "workflowUserManager", wum);
        setField(controller, "directoryManager", proxy);

        assertFalse(asSystemAdmin(controller, false));
    }

    @Test
    public void realAdminIsSystemAdmin() throws Exception {
        WorkflowJsonController controller = new WorkflowJsonController();
        WorkflowUserManager wum = mock(WorkflowUserManager.class);
        when(wum.getCurrentUsername()).thenReturn("admin");

        DirectoryManager realImpl = mock(DirectoryManager.class);
        when(realImpl.getUserRoles("admin")).thenReturn((Collection) Arrays.asList(role(WorkflowUserManager.ROLE_ADMIN)));
        DirectoryManagerProxyImpl proxy = mock(DirectoryManagerProxyImpl.class);
        when(proxy.getDirectoryManagerImpl()).thenReturn(realImpl);

        setField(controller, "workflowUserManager", wum);
        setField(controller, "directoryManager", proxy);

        assertTrue(asSystemAdmin(controller, false));
        // with a separate ROLE_SYSADMIN role in the deployment, plain ROLE_ADMIN is not enough
        assertFalse(asSystemAdmin(controller, true));
    }

    @Test
    public void anonymousIsNotSystemAdmin() throws Exception {
        WorkflowJsonController controller = new WorkflowJsonController();
        WorkflowUserManager wum = mock(WorkflowUserManager.class);
        when(wum.getCurrentUsername()).thenReturn(WorkflowUserManager.ROLE_ANONYMOUS);
        // even if the directory returned admin roles for the anonymous name, it must not count
        DirectoryManager realImpl = mock(DirectoryManager.class);
        when(realImpl.getUserRoles(WorkflowUserManager.ROLE_ANONYMOUS)).thenReturn((Collection) Arrays.asList(role(WorkflowUserManager.ROLE_ADMIN)));
        DirectoryManagerProxyImpl proxy = mock(DirectoryManagerProxyImpl.class);
        when(proxy.getDirectoryManagerImpl()).thenReturn(realImpl);
        setField(controller, "workflowUserManager", wum);
        setField(controller, "directoryManager", proxy);
        assertFalse(asSystemAdmin(controller, false));
    }


    @Test
    public void systemManagerIsSystemAdminInSplitDeployment() throws Exception {
        WorkflowJsonController controller = new WorkflowJsonController();
        WorkflowUserManager wum = mock(WorkflowUserManager.class);
        when(wum.getCurrentUsername()).thenReturn("sm");
        DirectoryManager realImpl = mock(DirectoryManager.class);
        when(realImpl.getUserRoles("sm")).thenReturn((Collection) Arrays.asList(role(WorkflowUserManager.ROLE_SYSTEM_MANAGER)));
        DirectoryManagerProxyImpl proxy = mock(DirectoryManagerProxyImpl.class);
        when(proxy.getDirectoryManagerImpl()).thenReturn(realImpl);
        setField(controller, "workflowUserManager", wum);
        setField(controller, "directoryManager", proxy);
        assertTrue(asSystemAdmin(controller, true));
    }

    // Handler-level tests: drive testConnection itself, so removing or weakening the gate (not just
    // the helper methods above) fails the suite.

    private static final String CSRF_NAME = "OWASP_CSRFTOKEN";
    private static final String CSRF_VALUE = "expected-csrf-token";
    private static final String SAVED_DRIVER = "com.mysql.jdbc.Driver";
    private static final String SAVED_URL = "jdbc:mysql://jogetdb:3306/jwdb";
    private static final String SAVED_USER = "joget";
    private static final String STORED_PASSWORD = "stored-platform-password";

    /**
     * A controller whose current user is {@code username}. The elevating proxy always reports
     * ROLE_ADMIN (as it does for an app designer); the actual directory reports {@code realRole}.
     */
    private static WorkflowJsonController controllerAs(String username, String realRole) throws Exception {
        WorkflowJsonController controller = new WorkflowJsonController();
        WorkflowUserManager wum = mock(WorkflowUserManager.class);
        when(wum.getCurrentUsername()).thenReturn(username);
        DirectoryManager realImpl = mock(DirectoryManager.class);
        when(realImpl.getUserRoles(username)).thenReturn((Collection) Arrays.asList(role(realRole)));
        DirectoryManagerProxyImpl proxy = mock(DirectoryManagerProxyImpl.class);
        when(proxy.getDirectoryManagerImpl()).thenReturn(realImpl);
        when(proxy.getUserRoles(username)).thenReturn((Collection) Arrays.asList(role(WorkflowUserManager.ROLE_ADMIN)));
        setField(controller, "workflowUserManager", wum);
        setField(controller, "directoryManager", proxy);
        return controller;
    }

    /** A POST request that carries the CSRF token as a parameter when {@code token} is not null. */
    private static HttpServletRequest requestWithToken(String token) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getParameter(CSRF_NAME)).thenReturn(token);
        return request;
    }

    /** A POST request that carries the CSRF token only as a request header. */
    private static HttpServletRequest requestWithTokenHeader(String token) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader(CSRF_NAME)).thenReturn(token);
        return request;
    }

    /**
     * DynamicDataSourceManager with the saved profile and the connection test stubbed; neither
     * reads wflow.home nor opens a connection, not even while being set up.
     */
    private static MockedStatic<DynamicDataSourceManager> mockDataSourceManager() {
        return mockStatic(DynamicDataSourceManager.class, invocation -> {
            switch (invocation.getMethod().getName()) {
                case "getProperties":
                    return savedProfile();
                case "testConnection":
                    return true;
                default:
                    return invocation.callRealMethod();
            }
        });
    }

    private static Properties savedProfile() {
        Properties p = new Properties();
        p.setProperty("workflowDriver", SAVED_DRIVER);
        p.setProperty("workflowUrl", SAVED_URL);
        p.setProperty("workflowUser", SAVED_USER);
        p.setProperty(DynamicDataSourceManager.SECURE_FIELD, STORED_PASSWORD);
        return p;
    }

    /**
     * Calls the real handler with only the CSRF token name / expected value (normally from
     * CSRFGuard) and the sysadmin-role lookup stubbed: the real admin check, the real request-level
     * validateCsrfToken and the real constant-time comparison run. The datasource profile and the
     * connection test come from {@code ddsm} (see mockDataSourceManager).
     */
    private static void callTestConnection(WorkflowJsonController controller, HttpServletRequest request,
            HttpServletResponse response, StringWriter writer, MockedStatic<DynamicDataSourceManager> ddsm,
            String driver, String url, String user, String password) throws Exception {
        try (MockedStatic<EnhancedWorkflowUserManager> ewum = mockStatic(EnhancedWorkflowUserManager.class,
                    stubbing("isSysAdminRoleAvailable", false));
                MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class,
                    stubbing("getCsrfTokenName", CSRF_NAME, "getCsrfTokenValue", CSRF_VALUE))) {
            controller.testConnection(request, response, writer, null, "default", driver, url, user, password);
        }
    }

    @Test
    public void handlerRejectsDesignerElevationWithValidCsrfToken() throws Exception {
        WorkflowJsonController controller = controllerAs("cat", "ROLE_USER");
        HttpServletRequest request = requestWithToken(CSRF_VALUE);
        HttpServletResponse response = mock(HttpServletResponse.class);
        StringWriter writer = new StringWriter();
        try (MockedStatic<DynamicDataSourceManager> ddsm = mockDataSourceManager()) {
            callTestConnection(controller, request, response, writer, ddsm, SAVED_DRIVER, "jdbc:mysql://evil:13306/x", "root", "pw");
            verify(response).sendError(HttpServletResponse.SC_UNAUTHORIZED);
            ddsm.verify(() -> DynamicDataSourceManager.testConnection(anyString(), anyString(), anyString(), anyString()), never());
        }
        assertEquals("", writer.toString());
    }

    @Test
    public void handlerRejectsRealAdminWithoutOrWithWrongCsrfToken() throws Exception {
        for (String token : new String[]{null, "", "wrong-token"}) {
            WorkflowJsonController controller = controllerAs("admin", WorkflowUserManager.ROLE_ADMIN);
            HttpServletRequest request = requestWithToken(token);
            HttpServletResponse response = mock(HttpServletResponse.class);
            StringWriter writer = new StringWriter();
            try (MockedStatic<DynamicDataSourceManager> ddsm = mockDataSourceManager()) {
                callTestConnection(controller, request, response, writer, ddsm, SAVED_DRIVER, SAVED_URL, SAVED_USER, "pw");
                verify(response).sendError(HttpServletResponse.SC_UNAUTHORIZED);
                ddsm.verify(() -> DynamicDataSourceManager.testConnection(anyString(), anyString(), anyString(), anyString()), never());
            }
            assertEquals("", writer.toString(), "token=" + token);
        }
    }

    @Test
    public void handlerAllowsRealAdminWithCsrfToken() throws Exception {
        WorkflowJsonController controller = controllerAs("admin", WorkflowUserManager.ROLE_ADMIN);
        HttpServletRequest request = requestWithToken(CSRF_VALUE);
        HttpServletResponse response = mock(HttpServletResponse.class);
        StringWriter writer = new StringWriter();
        try (MockedStatic<DynamicDataSourceManager> ddsm = mockDataSourceManager()) {
            callTestConnection(controller, request, response, writer, ddsm, SAVED_DRIVER, "jdbc:mysql://other:3306/x", "someone", "typed-password");
            verify(response, never()).sendError(anyInt());
            ddsm.verify(() -> DynamicDataSourceManager.testConnection(SAVED_DRIVER, "jdbc:mysql://other:3306/x", "someone", "typed-password"));
        }
        assertTrue(writer.toString().contains("\"success\":true"), writer.toString());
    }

    @Test
    public void handlerAcceptsCsrfTokenFromRequestHeader() throws Exception {
        WorkflowJsonController controller = controllerAs("admin", WorkflowUserManager.ROLE_ADMIN);
        HttpServletRequest request = requestWithTokenHeader(CSRF_VALUE);
        HttpServletResponse response = mock(HttpServletResponse.class);
        StringWriter writer = new StringWriter();
        try (MockedStatic<DynamicDataSourceManager> ddsm = mockDataSourceManager()) {
            callTestConnection(controller, request, response, writer, ddsm, SAVED_DRIVER, "jdbc:mysql://other:3306/x", "someone", "typed-password");
            verify(response, never()).sendError(anyInt());
            ddsm.verify(() -> DynamicDataSourceManager.testConnection(SAVED_DRIVER, "jdbc:mysql://other:3306/x", "someone", "typed-password"));
        }
        assertTrue(writer.toString().contains("\"success\":true"), writer.toString());

        // a wrong token in the header is refused like a wrong parameter
        HttpServletRequest wrong = requestWithTokenHeader("wrong-token");
        HttpServletResponse refused = mock(HttpServletResponse.class);
        try (MockedStatic<DynamicDataSourceManager> ddsm = mockDataSourceManager()) {
            callTestConnection(controller, wrong, refused, new StringWriter(), ddsm, SAVED_DRIVER, SAVED_URL, SAVED_USER, "pw");
            verify(refused).sendError(HttpServletResponse.SC_UNAUTHORIZED);
            ddsm.verify(() -> DynamicDataSourceManager.testConnection(anyString(), anyString(), anyString(), anyString()), never());
        }
    }

    @Test
    public void handlerSubstitutesStoredPasswordOnlyForSavedProfile() throws Exception {
        // masked placeholder with a caller-chosen URL / driver / user: the stored password must
        // never be sent anywhere, and no connection is attempted
        String[][] mismatches = {
            {SAVED_DRIVER, "jdbc:mysql://evil:13306/jwdb", SAVED_USER},
            {"org.other.Driver", SAVED_URL, SAVED_USER},
            {SAVED_DRIVER, SAVED_URL, "root"},
        };
        for (String[] m : mismatches) {
            WorkflowJsonController controller = controllerAs("admin", WorkflowUserManager.ROLE_ADMIN);
            HttpServletRequest request = requestWithToken(CSRF_VALUE);
            HttpServletResponse response = mock(HttpServletResponse.class);
            StringWriter writer = new StringWriter();
            try (MockedStatic<DynamicDataSourceManager> ddsm = mockDataSourceManager()) {
                callTestConnection(controller, request, response, writer, ddsm, m[0], m[1], m[2], DynamicDataSourceManager.SECURE_VALUE);
                verify(response, never()).sendError(anyInt());
                ddsm.verify(() -> DynamicDataSourceManager.testConnection(anyString(), anyString(), anyString(), org.mockito.ArgumentMatchers.eq(STORED_PASSWORD)), never());
                ddsm.verify(() -> DynamicDataSourceManager.testConnection(anyString(), anyString(), anyString(), anyString()), never());
            }
            assertTrue(writer.toString().contains("\"success\":false"), Arrays.toString(m) + " -> " + writer);
        }

        // masked placeholder with the saved driver / URL / user: the stored password is used
        WorkflowJsonController controller = controllerAs("admin", WorkflowUserManager.ROLE_ADMIN);
        HttpServletRequest request = requestWithToken(CSRF_VALUE);
        HttpServletResponse response = mock(HttpServletResponse.class);
        StringWriter writer = new StringWriter();
        try (MockedStatic<DynamicDataSourceManager> ddsm = mockDataSourceManager()) {
            callTestConnection(controller, request, response, writer, ddsm, SAVED_DRIVER, SAVED_URL, SAVED_USER, DynamicDataSourceManager.SECURE_VALUE);
            ddsm.verify(() -> DynamicDataSourceManager.testConnection(SAVED_DRIVER, SAVED_URL, SAVED_USER, STORED_PASSWORD));
        }
        assertTrue(writer.toString().contains("\"success\":true"), writer.toString());
    }
}
