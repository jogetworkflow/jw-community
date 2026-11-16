package org.joget.apps.app.controller;

import java.io.StringWriter;
import java.util.Properties;
import org.joget.apps.app.dao.AppDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.service.AppDevUtil;
import org.joget.apps.app.service.AppService;
import org.joget.apps.workflow.security.EnhancedWorkflowUserManager;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The App Composer settings save (#1693) only lets a real Admin change the export form data permissions, apart
 * from the delegated designer one, which the app's App Creator may change when the stored settings allow it.
 * Keys the caller may not change keep their stored value, so a restricted user cannot re-grant themselves.
 * Likewise only a real Admin or the App Creator may change the delegated App Designer users and groups, as on the
 * settings page, so a delegated App Designer cannot give others App Composer access.
 */
public class ConsoleWebControllerDevSubmitTest {

    protected MockedStatic<AppDevUtil> appDevUtil;
    protected ConsoleWebController controller;
    protected AppDefinition appDef;
    protected Properties stored;

    @Before
    public void setUp() {
        appDef = new AppDefinition();
        appDef.setAppId("crm");
        appDef.setVersion(1L);
        appDef.setName("CRM");
        appDef.setCreatedBy("clark");

        controller = new ConsoleWebController();
        controller.appService = mock(AppService.class);
        controller.appDefinitionDao = mock(AppDefinitionDao.class);
        when(controller.appService.getAppDefinition("crm", "1")).thenReturn(appDef);

        // Admin has restricted both roles and not let the App Creator manage the delegated designer setting
        stored = new Properties();
        stored.setProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_APP_CREATOR, "");
        stored.setProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_DELEGATED_DESIGNER, "");
        stored.setProperty(AppDevUtil.PROPERTY_ALLOW_APP_CREATOR_MANAGE_EXPORT_PERMISSIONS, "");

        appDevUtil = Mockito.mockStatic(AppDevUtil.class);
        appDevUtil.when(() -> AppDevUtil.getAppDevProperties(any())).thenReturn(stored);
    }

    @After
    public void tearDown() {
        appDevUtil.close();
    }

    protected void loginAs(boolean realAdmin, boolean appCreatorOfApp) {
        appDevUtil.when(AppDevUtil::isCurrentUserNativeAdmin).thenReturn(realAdmin);
        appDevUtil.when(() -> AppDevUtil.isCurrentUserAppCreatorOf(appDef)).thenReturn(appCreatorOfApp);
    }

    /** Submits all three export permissions as granted, and returns the properties the save writes */
    protected Properties submitAllGranted() throws Exception {
        JSONObject json = new JSONObject();
        json.put("name", "CRM");
        json.put(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_APP_CREATOR, "true");
        json.put(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_DELEGATED_DESIGNER, "true");
        json.put(AppDevUtil.PROPERTY_ALLOW_APP_CREATOR_MANAGE_EXPORT_PERMISSIONS, "true");
        return submit(json);
    }

    /** Submits a changed delegated App Designer users, groups and organization, and returns the properties the save writes */
    protected Properties submitDelegatedDesigners() throws Exception {
        JSONObject json = new JSONObject();
        json.put("name", "CRM");
        json.put(WorkflowUserManager.ROLE_ADMIN, "cat;dave");
        json.put(EnhancedWorkflowUserManager.ROLE_ADMIN_GROUP, "everyone");
        json.put("orgId", "org1");
        return submit(json);
    }

    protected Properties submit(JSONObject json) throws Exception {
        StringWriter writer = new StringWriter();
        controller.consoleDevSubmit(writer, null, "crm", "1", json.toString());
        Assert.assertTrue(writer.toString(), writer.toString().contains("\"success\":true"));

        ArgumentCaptor<Properties> saved = ArgumentCaptor.forClass(Properties.class);
        appDevUtil.verify(() -> AppDevUtil.setAppDevProperties(Mockito.eq(appDef), saved.capture()));
        return saved.getValue();
    }

    @Test
    public void testAdminCanChangeAllExportPermissions() throws Exception {
        loginAs(true, false);

        Properties saved = submitAllGranted();

        Assert.assertEquals("true", saved.getProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_APP_CREATOR));
        Assert.assertEquals("true", saved.getProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_DELEGATED_DESIGNER));
        Assert.assertEquals("true", saved.getProperty(AppDevUtil.PROPERTY_ALLOW_APP_CREATOR_MANAGE_EXPORT_PERMISSIONS));
    }

    @Test
    public void testRestrictedAppCreatorCannotChangeExportPermissions() throws Exception {
        loginAs(false, true);

        Properties saved = submitAllGranted();

        // left out, so the stored restriction is kept by the merging save
        Assert.assertNull(saved.getProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_APP_CREATOR));
        Assert.assertNull(saved.getProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_DELEGATED_DESIGNER));
        Assert.assertNull(saved.getProperty(AppDevUtil.PROPERTY_ALLOW_APP_CREATOR_MANAGE_EXPORT_PERMISSIONS));
    }

    @Test
    public void testAppCreatorAllowedToManageCanOnlyChangeDelegatedDesignerPermission() throws Exception {
        stored.setProperty(AppDevUtil.PROPERTY_ALLOW_APP_CREATOR_MANAGE_EXPORT_PERMISSIONS, "true");
        loginAs(false, true);

        Properties saved = submitAllGranted();

        Assert.assertNull(saved.getProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_APP_CREATOR));
        Assert.assertEquals("true", saved.getProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_DELEGATED_DESIGNER));
        Assert.assertNull(saved.getProperty(AppDevUtil.PROPERTY_ALLOW_APP_CREATOR_MANAGE_EXPORT_PERMISSIONS));
    }

    @Test
    public void testDelegatedDesignerCannotChangeExportPermissions() throws Exception {
        stored.setProperty(AppDevUtil.PROPERTY_ALLOW_APP_CREATOR_MANAGE_EXPORT_PERMISSIONS, "true");
        loginAs(false, false);

        Properties saved = submitAllGranted();

        Assert.assertNull(saved.getProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_APP_CREATOR));
        Assert.assertNull(saved.getProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_DELEGATED_DESIGNER));
        Assert.assertNull(saved.getProperty(AppDevUtil.PROPERTY_ALLOW_APP_CREATOR_MANAGE_EXPORT_PERMISSIONS));
    }

    @Test
    public void testAdminCanChangeDelegatedDesigners() throws Exception {
        loginAs(true, false);

        Properties saved = submitDelegatedDesigners();

        Assert.assertEquals("cat;dave", saved.getProperty(WorkflowUserManager.ROLE_ADMIN));
        Assert.assertEquals("everyone", saved.getProperty(EnhancedWorkflowUserManager.ROLE_ADMIN_GROUP));
        Assert.assertEquals("org1", saved.getProperty(EnhancedWorkflowUserManager.ROLE_ADMIN_ORG));
    }

    @Test
    public void testAppCreatorCanChangeDelegatedDesigners() throws Exception {
        // independent of whether the App Creator may manage the export permissions
        loginAs(false, true);

        Properties saved = submitDelegatedDesigners();

        Assert.assertEquals("cat;dave", saved.getProperty(WorkflowUserManager.ROLE_ADMIN));
        Assert.assertEquals("everyone", saved.getProperty(EnhancedWorkflowUserManager.ROLE_ADMIN_GROUP));
        Assert.assertEquals("org1", saved.getProperty(EnhancedWorkflowUserManager.ROLE_ADMIN_ORG));
    }

    @Test
    public void testDelegatedDesignerCannotChangeDelegatedDesigners() throws Exception {
        loginAs(false, false);

        Properties saved = submitDelegatedDesigners();

        // left out, so the stored users, groups and organization are kept by the merging save
        Assert.assertNull(saved.getProperty(WorkflowUserManager.ROLE_ADMIN));
        Assert.assertNull(saved.getProperty(EnhancedWorkflowUserManager.ROLE_ADMIN_GROUP));
        Assert.assertNull(saved.getProperty(EnhancedWorkflowUserManager.ROLE_ADMIN_ORG));
    }
}
