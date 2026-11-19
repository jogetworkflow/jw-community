package org.joget.apps.datalist.service;

import java.lang.reflect.Field;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.service.AppDevUtil;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.userview.service.UserviewUtil;
import org.joget.apps.workflow.security.EnhancedWorkflowUserManager;
import org.joget.directory.model.Group;
import org.joget.directory.model.Role;
import org.joget.directory.model.service.DirectoryManager;
import org.joget.directory.model.service.DirectoryManagerProxyImpl;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.joget.workflow.util.WorkflowUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.context.ApplicationContext;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * Who sees the detail of a list binder / page render error. Only a real system administrator or
 * the creator / a delegated designer of the current app does. The per-request ROLE_ADMIN that a
 * designer of any one app receives (faked here through WorkflowUserManager.isCurrentUserInRole and
 * the directory manager proxy) and a session memo saying "editable" must not reveal another app's
 * errors. Anonymous viewers get the generic message, and no session is created for them.
 */
public class DataListUtilAnonymousViewerTest {
    private ApplicationContext originalWorkflowUtilContext;
    private ApplicationContext originalAppUtilContext;

    private static Field appUtilContextField() throws ReflectiveOperationException {
        Field f = AppUtil.class.getDeclaredField("appContext");
        f.setAccessible(true);
        return f;
    }

    private static final String GENERIC = "Error generating the List";
    private static final String DETAIL = "Table 'jwdb.secret_table' doesn't exist";

    private WorkflowUserManager wum;
    private DirectoryManagerProxyImpl proxy;
    private DirectoryManager realDirectory;
    private MockedStatic<AppDevUtil> appDev;
    private AppDefinition appA;
    private AppDefinition appB;
    private MockHttpServletRequest request;

    private static Role role(String id) {
        Role r = new Role();
        r.setId(id);
        return r;
    }

    private static AppDefinition app(String id) {
        AppDefinition appDef = new AppDefinition();
        appDef.setAppId(id);
        appDef.setVersion(1L);
        appDef.setCreatedBy("admin");
        return appDef;
    }

    @BeforeEach
    public void setUp() throws Exception {
        // restored, not nulled: Spring injects this static once per cached test context, and later test
        // classes in the same JVM reuse that context
        originalWorkflowUtilContext = WorkflowUtil.getApplicationContext();
        originalAppUtilContext = (ApplicationContext) appUtilContextField().get(null);
        wum = mock(WorkflowUserManager.class);
        // the per-request elevation: every logged-in designer request reports ROLE_ADMIN
        when(wum.isCurrentUserInRole(anyString())).thenReturn(true);

        realDirectory = mock(DirectoryManager.class);
        when(realDirectory.getUserRoles("admin")).thenReturn(Arrays.asList(role(WorkflowUserManager.ROLE_ADMIN)));
        when(realDirectory.getUserRoles("cat")).thenReturn(Arrays.asList(role(WorkflowUserManager.ROLE_USER)));
        when(realDirectory.getUserRoles("clark")).thenReturn(Arrays.asList(role(WorkflowUserManager.ROLE_USER)));
        when(realDirectory.getGroupByUsername(anyString())).thenReturn(Collections.emptyList());
        Group designers = new Group();
        designers.setId("designers");
        when(realDirectory.getGroupByUsername("grpuser")).thenReturn(Arrays.asList(designers));
        when(realDirectory.getUserRoles("grpuser")).thenReturn(Arrays.asList(role(WorkflowUserManager.ROLE_USER)));
        when(realDirectory.getUserRoles("maker")).thenReturn(Arrays.asList(role(WorkflowUserManager.ROLE_APP_CREATOR)));
        when(realDirectory.getUserRoles("maker2")).thenReturn(Arrays.asList(role(WorkflowUserManager.ROLE_USER)));
        when(realDirectory.getUserRoles("sysad")).thenReturn(Arrays.asList(role(EnhancedWorkflowUserManager.ROLE_SYSADMIN)));
        when(realDirectory.getUserRoles("sysmgr")).thenReturn(Arrays.asList(role(WorkflowUserManager.ROLE_SYSTEM_MANAGER)));
        // the proxy (what the "directoryManager" bean is) reports the elevated roles
        proxy = mock(DirectoryManagerProxyImpl.class);
        when(proxy.getDirectoryManagerImpl()).thenReturn(realDirectory);
        when(proxy.getUserRoles(anyString())).thenReturn(Arrays.asList(role(WorkflowUserManager.ROLE_ADMIN)));

        StaticApplicationContext ctx = new StaticApplicationContext();
        ctx.getBeanFactory().registerSingleton("workflowUserManager", wum);
        ctx.getBeanFactory().registerSingleton("directoryManager", proxy);
        ctx.refresh();
        new WorkflowUtil().setApplicationContext(ctx);
        new AppUtil().setApplicationContext(ctx);

        // cat is the delegated designer of app A only
        appA = app("appA");
        appB = app("appB");
        Properties propsA = new Properties();
        propsA.setProperty(WorkflowUserManager.ROLE_ADMIN, "cat");
        propsA.setProperty(EnhancedWorkflowUserManager.ROLE_ADMIN_GROUP, "designers");
        appDev = mockStatic(AppDevUtil.class);
        appDev.when(() -> AppDevUtil.readAppDevPropertiesIfPresent(any())).thenAnswer(inv ->
                "appA".equals(((AppDefinition) inv.getArgument(0)).getAppId()) ? propsA : new Properties());
    }

    @AfterEach
    public void tearDown() {
        appDev.close();
        RequestContextHolder.resetRequestAttributes();
        AppUtil.setCurrentAppDefinition(null);
        new WorkflowUtil().setApplicationContext(originalWorkflowUtilContext);
        new AppUtil().setApplicationContext(originalAppUtilContext);
    }

    private void requestAs(String username, AppDefinition currentApp, boolean withSession) {
        when(wum.getCurrentUsername()).thenReturn(username);
        request = new MockHttpServletRequest();
        if (withSession) {
            request.getSession(true);
        }
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        AppUtil.setCurrentAppDefinition(currentApp);
    }

    private static Throwable failure() {
        return new RuntimeException(new SQLException(DETAIL));
    }

    @Test
    public void designerOfOtherAppGetsNoDetailDespiteElevation() {
        requestAs("cat", appB, true);
        // a memo left from an elevated request claiming app B is editable
        Map<String, Boolean> memo = new LinkedHashMap<>();
        memo.put("appB", Boolean.TRUE);
        request.getSession().setAttribute("USER_EDITABLE_APPS", memo);
        request.getSession().setAttribute("USER_EDITABLE_APPS_USERNAME", "cat");
        request.getSession().setAttribute("USER_EDITABLE_APPS_TIME", System.currentTimeMillis());

        assertFalse(DataListUtil.canCurrentUserViewErrorDetail());
        assertEquals(GENERIC, DataListUtil.getBinderErrorMessage(failure(), GENERIC));
        assertNull(UserviewUtil.getMenuErrorDetail(failure()));
    }

    @Test
    public void designerOfCurrentAppGetsDetail() {
        requestAs("cat", appA, true);
        assertTrue(DataListUtil.canCurrentUserViewErrorDetail());
        assertEquals(DETAIL, DataListUtil.getBinderErrorMessage(failure(), GENERIC));
        assertEquals("java.sql.SQLException: " + DETAIL, UserviewUtil.getMenuErrorDetail(failure()));
    }

    @Test
    public void realAdminGetsDetailOnAnyApp() {
        requestAs("admin", appB, true);
        assertTrue(DataListUtil.canCurrentUserViewErrorDetail());
        assertEquals(DETAIL, DataListUtil.getBinderErrorMessage(failure(), GENERIC));
    }

    @Test
    public void plainUserGetsGenericMessage() {
        requestAs("clark", appA, true);
        assertEquals(GENERIC, DataListUtil.getBinderErrorMessage(failure(), GENERIC));
        assertNull(UserviewUtil.getMenuErrorDetail(failure()));
    }

    @Test
    public void anonymousGetsGenericMessageAndNoSessionIsCreated() {
        requestAs(WorkflowUserManager.ROLE_ANONYMOUS, appA, false);
        assertFalse(DataListUtil.canCurrentUserViewErrorDetail());
        assertEquals(GENERIC, DataListUtil.getBinderErrorMessage(failure(), GENERIC));
        assertNull(UserviewUtil.getMenuErrorDetail(failure()));
        assertNull(request.getSession(false), "no session may be created");
    }

    @Test
    public void anonymousWithExistingSessionGetsGenericMessage() {
        requestAs(WorkflowUserManager.ROLE_ANONYMOUS, appA, true);
        assertFalse(DataListUtil.canCurrentUserViewErrorDetail());
    }

    @Test
    public void nullUsernameGetsGenericMessage() {
        requestAs(null, appA, true);
        assertFalse(DataListUtil.canCurrentUserViewErrorDetail());
    }

    private static AppDefinition createdBy(String id, String creator) {
        AppDefinition appDef = app(id);
        appDef.setCreatedBy(creator);
        return appDef;
    }

    @Test
    public void creatorWithAppCreatorRoleGetsDetail() {
        requestAs("maker", createdBy("appC", "maker"), true);
        assertTrue(DataListUtil.canCurrentUserViewErrorDetail());
    }

    @Test
    public void creatorWithoutAppCreatorRoleGetsNoDetail() {
        requestAs("maker2", createdBy("appC", "maker2"), true);
        assertFalse(DataListUtil.canCurrentUserViewErrorDetail());
    }

    @Test
    public void designerGroupMemberGetsDetail() {
        requestAs("grpuser", appA, true);
        assertTrue(DataListUtil.canCurrentUserViewErrorDetail());
        requestAs("grpuser", appB, true);
        assertFalse(DataListUtil.canCurrentUserViewErrorDetail());
    }

    @Test
    public void sysadminAndSystemManagerGetDetail() {
        requestAs("sysad", appB, true);
        assertTrue(DataListUtil.canCurrentUserViewErrorDetail());
        requestAs("sysmgr", appB, true);
        assertTrue(DataListUtil.canCurrentUserViewErrorDetail());
        requestAs("sysad", appB, true);
        request.getSession().setAttribute(EnhancedWorkflowUserManager.ROLE_SYSADMIN + "_AVAILABLE", "true");
        assertTrue(DataListUtil.canCurrentUserViewErrorDetail());
    }

    @Test
    public void directoryAdminGetsDetailWhenSysadminIsSplitOut() {
        // with a separate ROLE_SYSADMIN deployed, a directory ROLE_ADMIN is no longer a system
        // admin, but it can still design every app, so it keeps seeing app error detail
        requestAs("admin", appB, true);
        request.getSession().setAttribute(EnhancedWorkflowUserManager.ROLE_SYSADMIN + "_AVAILABLE", "true");
        assertFalse(EnhancedWorkflowUserManager.isRealSystemAdmin(wum, proxy));
        assertTrue(DataListUtil.canCurrentUserViewErrorDetail());
        assertEquals(DETAIL, DataListUtil.getBinderErrorMessage(failure(), GENERIC));
        assertEquals("java.sql.SQLException: " + DETAIL, UserviewUtil.getMenuErrorDetail(failure()));
    }

    @Test
    public void elevatedDesignerOfOtherAppGetsNoDetailWhenSysadminIsSplitOut() {
        // cat designs app A only: the proxy reports ROLE_ADMIN (per-request elevation) but the
        // real directory role is ROLE_USER
        requestAs("cat", appB, true);
        request.getSession().setAttribute(EnhancedWorkflowUserManager.ROLE_SYSADMIN + "_AVAILABLE", "true");
        assertFalse(DataListUtil.canCurrentUserViewErrorDetail());
        assertEquals(GENERIC, DataListUtil.getBinderErrorMessage(failure(), GENERIC));
        assertNull(UserviewUtil.getMenuErrorDetail(failure()));
        requestAs("cat", appB, true);
        assertFalse(DataListUtil.canCurrentUserViewErrorDetail());
    }

    @Test
    public void nullUnwrappedDirectoryManagerGetsNoDetail() {
        when(proxy.getDirectoryManagerImpl()).thenReturn(null);
        requestAs("cat", appA, true);
        assertFalse(DataListUtil.canCurrentUserViewErrorDetail());
        requestAs("admin", appA, true);
        assertFalse(DataListUtil.canCurrentUserViewErrorDetail());
    }
}
