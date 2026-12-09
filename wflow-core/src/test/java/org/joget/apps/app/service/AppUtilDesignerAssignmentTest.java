package org.joget.apps.app.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.Properties;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.workflow.security.EnhancedWorkflowUserManager;
import org.joget.directory.dao.UserDao;
import org.joget.directory.model.User;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.context.ApplicationContext;

/**
 * AppUtil.isAppDesignerAssignedTo reads an app's "Delegate app designer" users and groups fresh, with no session cache
 * and no per-request elevation, for callers that have no request of their own (the app log viewer socket).
 */
public class AppUtilDesignerAssignmentTest {

    private MockedStatic<AppDevUtil> appDevUtil;
    private MockedStatic<AppUtil> appUtil;
    private final Properties props = new Properties();

    @BeforeEach
    public void setUp() {
        UserDao userDao = mock(UserDao.class);
        User member = new User();
        member.setUsername("groupie");
        when(userDao.getUsers(null, null, null, null, "designers", null, "1", null, null, null, null))
                .thenReturn(Arrays.asList(member));
        ApplicationContext ctx = mock(ApplicationContext.class);
        when(ctx.getBean("userDao")).thenReturn(userDao);
        // only the context is stubbed; the method under test runs for real
        appUtil = Mockito.mockStatic(AppUtil.class, Mockito.CALLS_REAL_METHODS);
        appUtil.when(AppUtil::getApplicationContext).thenReturn(ctx);
        appDevUtil = Mockito.mockStatic(AppDevUtil.class);
        appDevUtil.when(() -> AppDevUtil.getAppDevProperties(any(AppDefinition.class))).thenReturn(props);
    }

    @AfterEach
    public void tearDown() {
        appDevUtil.close();
        appUtil.close();
    }

    private static AppDefinition app() {
        AppDefinition appDef = new AppDefinition();
        appDef.setAppId("crm");
        return appDef;
    }

    @Test
    public void listedUsersAndGroupMembersAreDesigners() {
        props.setProperty(WorkflowUserManager.ROLE_ADMIN, "cat; clark");
        props.setProperty(EnhancedWorkflowUserManager.ROLE_ADMIN_GROUP, "designers");
        assertTrue(AppUtil.isAppDesignerAssignedTo(app(), "cat"));
        assertTrue(AppUtil.isAppDesignerAssignedTo(app(), "clark"));
        assertTrue(AppUtil.isAppDesignerAssignedTo(app(), "groupie"));
        assertFalse(AppUtil.isAppDesignerAssignedTo(app(), "admin"));
    }

    @Test
    public void noAssignmentOrNoUserMeansNotADesigner() {
        assertFalse(AppUtil.isAppDesignerAssignedTo(app(), "cat"));
        props.setProperty(WorkflowUserManager.ROLE_ADMIN, "cat");
        assertFalse(AppUtil.isAppDesignerAssignedTo(null, "cat"));
        assertFalse(AppUtil.isAppDesignerAssignedTo(app(), null));
        assertFalse(AppUtil.isAppDesignerAssignedTo(app(), ""));
    }
}
