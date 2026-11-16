package org.joget.apps.app.service;

import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Properties;
import org.joget.apps.app.dao.FormDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.directory.dao.UserDao;
import org.joget.directory.model.Role;
import org.joget.directory.model.User;
import org.joget.directory.model.service.DirectoryManager;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.joget.workflow.util.WorkflowUtil;
import org.joget.apps.workflow.security.EnhancedWorkflowUserManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.context.ApplicationContext;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Who may export an app's form data (#1693): a real Admin always may, the app's App Creator is judged by the
 * App Creator setting alone (so adding themselves as a delegated App Designer cannot widen it), and a delegated
 * App Designer by the Delegated App Designer setting. Only the tables of the app's own forms may be exported, since
 * form tables are shared across apps. Refused attempts are audited with a sanitised client IP.
 */
public class AppDevUtilExportFormDataTest {

    protected MockedStatic<AppDevUtil> appDevUtil;
    protected MockedStatic<AppUtil> appUtil;
    protected MockedStatic<WorkflowUtil> workflowUtil;
    protected DirectoryManager directoryManager;
    protected UserDao userDao;
    protected AuditTrailManager auditTrailManager;
    protected Properties props;
    protected AppDefinition appDef;

    @BeforeEach
    public void setUp() {
        props = new Properties();
        appDef = new AppDefinition();
        appDef.setAppId("crm");
        appDef.setVersion(1L);
        appDef.setCreatedBy("clark");

        directoryManager = mock(DirectoryManager.class);
        userDao = mock(UserDao.class);
        auditTrailManager = mock(AuditTrailManager.class);
        ApplicationContext context = mock(ApplicationContext.class);
        when(context.getBean("directoryManager")).thenReturn(directoryManager);
        when(context.getBean("userDao")).thenReturn(userDao);
        when(context.getBean("auditTrailManager")).thenReturn(auditTrailManager);
        // the app's forms use these tables; any other table belongs to another app
        FormDefinitionDao formDefinitionDao = mock(FormDefinitionDao.class);
        when(formDefinitionDao.getTableNameList(appDef)).thenReturn(Arrays.asList("crm_account", "crm_contact"));
        when(context.getBean("formDefinitionDao")).thenReturn(formDefinitionDao);

        appUtil = Mockito.mockStatic(AppUtil.class, Mockito.CALLS_REAL_METHODS);
        appUtil.when(AppUtil::getApplicationContext).thenReturn(context);
        workflowUtil = Mockito.mockStatic(WorkflowUtil.class);
        appDevUtil = Mockito.mockStatic(AppDevUtil.class, Mockito.CALLS_REAL_METHODS);
        appDevUtil.when(() -> AppDevUtil.getAppDevProperties(any())).thenReturn(props);
    }

    @AfterEach
    public void tearDown() {
        appDevUtil.close();
        workflowUtil.close();
        appUtil.close();
    }

    protected void loginAs(String username, String... roleIds) {
        workflowUtil.when(WorkflowUtil::getCurrentUsername).thenReturn(username);
        Collection<Role> roles = new ArrayList<Role>();
        for (String roleId : roleIds) {
            Role role = new Role();
            role.setId(roleId);
            roles.add(role);
        }
        when(directoryManager.getUserRoles(username)).thenReturn(roles);
    }

    @Test
    public void testAdminIsAlwaysAllowed() {
        loginAs("admin", WorkflowUserManager.ROLE_ADMIN);
        props.setProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_APP_CREATOR, "");
        props.setProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_DELEGATED_DESIGNER, "");
        props.setProperty(WorkflowUserManager.ROLE_ADMIN, "admin");

        Assertions.assertTrue(AppDevUtil.isExportFormDataAllowedForCurrentUser(appDef));
    }

    @Test
    public void testMissingSettingsAllowAppCreatorAndDelegatedDesigner() {
        props.setProperty(WorkflowUserManager.ROLE_ADMIN, "cat");

        loginAs("clark", WorkflowUserManager.ROLE_APP_CREATOR);
        Assertions.assertTrue(AppDevUtil.isExportFormDataAllowedForCurrentUser(appDef));

        loginAs("cat", WorkflowUserManager.ROLE_USER);
        Assertions.assertTrue(AppDevUtil.isExportFormDataAllowedForCurrentUser(appDef));
    }

    @Test
    public void testAppCreatorFollowsAppCreatorSetting() {
        loginAs("clark", WorkflowUserManager.ROLE_APP_CREATOR);

        props.setProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_APP_CREATOR, "");
        Assertions.assertFalse(AppDevUtil.isExportFormDataAllowedForCurrentUser(appDef));

        props.setProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_APP_CREATOR, "true");
        Assertions.assertTrue(AppDevUtil.isExportFormDataAllowedForCurrentUser(appDef));
    }

    @Test
    public void testAppCreatorCannotRegainExportBySelfDelegation() {
        loginAs("clark", WorkflowUserManager.ROLE_APP_CREATOR);
        props.setProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_APP_CREATOR, "");
        props.setProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_DELEGATED_DESIGNER, "true");

        props.setProperty(WorkflowUserManager.ROLE_ADMIN, "cat;clark");
        Assertions.assertFalse(AppDevUtil.isExportFormDataAllowedForCurrentUser(appDef));

        // nor through a group they belong to
        props.setProperty(WorkflowUserManager.ROLE_ADMIN, "cat");
        props.setProperty(EnhancedWorkflowUserManager.ROLE_ADMIN_GROUP, "designers");
        User clark = new User();
        clark.setUsername("clark");
        when(userDao.getUsers(isNull(), isNull(), isNull(), isNull(), eq("designers"), isNull(), eq("1"), isNull(), isNull(), isNull(), isNull()))
                .thenReturn(Arrays.asList(clark));
        Assertions.assertFalse(AppDevUtil.isExportFormDataAllowedForCurrentUser(appDef));
    }

    @Test
    public void testAppCreatorOfAnotherAppIsJudgedAsDelegatedDesigner() {
        loginAs("cat", WorkflowUserManager.ROLE_APP_CREATOR);
        props.setProperty(WorkflowUserManager.ROLE_ADMIN, "cat");
        props.setProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_APP_CREATOR, "");
        props.setProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_DELEGATED_DESIGNER, "true");

        Assertions.assertTrue(AppDevUtil.isExportFormDataAllowedForCurrentUser(appDef));
    }

    @Test
    public void testDelegatedDesignerFollowsDelegatedSetting() {
        loginAs("cat", WorkflowUserManager.ROLE_USER);
        props.setProperty(WorkflowUserManager.ROLE_ADMIN, "cat");

        props.setProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_DELEGATED_DESIGNER, "");
        Assertions.assertFalse(AppDevUtil.isExportFormDataAllowedForCurrentUser(appDef));

        props.setProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_DELEGATED_DESIGNER, "true");
        Assertions.assertTrue(AppDevUtil.isExportFormDataAllowedForCurrentUser(appDef));
    }

    @Test
    public void testUserWhoIsNeitherCreatorNorDelegatedIsDenied() {
        loginAs("dave", WorkflowUserManager.ROLE_USER);
        props.setProperty(WorkflowUserManager.ROLE_ADMIN, "cat");

        Assertions.assertFalse(AppDevUtil.isExportFormDataAllowedForCurrentUser(appDef));
    }

    @Test
    public void testRefusedAttemptAuditsSanitisedClientIp() {
        loginAs("clark", WorkflowUserManager.ROLE_APP_CREATOR);
        props.setProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_APP_CREATOR, "");
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getParameterValues("tablenames")).thenReturn(new String[]{"crm_account"});
        when(request.getHeader("X-FORWARDED-FOR")).thenReturn("10.6.6.6) <xxx> (");

        Assertions.assertTrue(AppDevUtil.isExportFormDataRequestRefused(request, appDef, "TestClass", "testMethod"));

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(auditTrailManager).addAuditTrail(eq("TestClass"), eq("testMethod"), message.capture(), any(), any(), any());
        Assertions.assertTrue(message.getValue().contains("user clark (10.6.6.6) : app crm version 1, tables crm_account"), message.getValue());
    }

    @Test
    public void testRequestWithoutFormDataIsNotRefused() {
        loginAs("clark", WorkflowUserManager.ROLE_APP_CREATOR);
        props.setProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_APP_CREATOR, "");
        HttpServletRequest request = mock(HttpServletRequest.class);

        Assertions.assertFalse(AppDevUtil.isExportFormDataRequestRefused(request, appDef, "TestClass", "testMethod"));
    }

    protected HttpServletRequest exportRequest(String... tableNames) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getParameterValues("tablenames")).thenReturn(tableNames);
        return request;
    }

    @Test
    public void testPermittedUserCanExportAppTables() {
        loginAs("clark", WorkflowUserManager.ROLE_APP_CREATOR);

        Assertions.assertFalse(AppDevUtil.isExportFormDataRequestRefused(exportRequest("crm_account", "crm_contact"), appDef, "TestClass", "testMethod"));
    }

    @Test
    public void testPermittedUserCannotExportAnotherAppTable() {
        loginAs("clark", WorkflowUserManager.ROLE_APP_CREATOR);

        Assertions.assertTrue(AppDevUtil.isExportFormDataRequestRefused(exportRequest("crm_account", "hr_salary"), appDef, "TestClass", "testMethod"));

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(auditTrailManager).addAuditTrail(eq("TestClass"), eq("testMethod"), message.capture(), any(), any(), any());
        Assertions.assertTrue(message.getValue().contains("tables crm_account,hr_salary"), message.getValue());
    }

    @Test
    public void testAdminCannotExportAnotherAppTable() {
        loginAs("admin", WorkflowUserManager.ROLE_ADMIN);

        Assertions.assertTrue(AppDevUtil.isExportFormDataRequestRefused(exportRequest("hr_salary"), appDef, "TestClass", "testMethod"));
    }
}
