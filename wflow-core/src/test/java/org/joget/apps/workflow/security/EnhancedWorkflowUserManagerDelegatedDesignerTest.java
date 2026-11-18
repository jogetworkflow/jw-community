package org.joget.apps.workflow.security;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.Properties;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.service.AppDevUtil;
import org.joget.directory.model.Group;
import org.joget.directory.model.Role;
import org.joget.directory.model.service.DirectoryManager;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;
import org.mockito.MockedStatic;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * isDelegatedDesignerOrCreator with the real AppDevUtil properties parsing against a temporary
 * base directory: it reads the stored designers, and it is read-only, so an app without dev
 * properties gets no project directory created.
 */
public class EnhancedWorkflowUserManagerDelegatedDesignerTest {

    private File baseDir;
    private MockedStatic<AppDevUtil> appDev;
    private DirectoryManager dm;

    private static AppDefinition app(String id) {
        AppDefinition appDef = new AppDefinition();
        appDef.setAppId(id);
        appDef.setVersion(1L);
        return appDef;
    }

    @Before
    public void setUp() throws Exception {
        baseDir = Files.createTempDirectory("app-src").toFile();
        // real AppDevUtil, only the base directory redirected to the temp dir
        appDev = Mockito.mockStatic(AppDevUtil.class, Mockito.CALLS_REAL_METHODS);
        appDev.when(AppDevUtil::getAppDevBaseDirectory).thenReturn(baseDir.getAbsolutePath());
        dm = mock(DirectoryManager.class);
        Role user = new Role();
        user.setId(WorkflowUserManager.ROLE_USER);
        when(dm.getUserRoles(anyString())).thenReturn(Arrays.asList(user));
        when(dm.getGroupByUsername(anyString())).thenReturn(Collections.emptyList());
    }

    @After
    public void tearDown() throws Exception {
        appDev.close();
        try (java.util.stream.Stream<java.nio.file.Path> paths = Files.walk(baseDir.toPath())) {
            paths.sorted(java.util.Comparator.reverseOrder()).map(java.nio.file.Path::toFile).forEach(File::delete);
        }
    }

    @Test
    public void storedDesignerIsRecognised() throws Exception {
        File projectDir = new File(baseDir, "appA");
        assertTrue(projectDir.mkdirs());
        Properties props = new Properties();
        props.setProperty(WorkflowUserManager.ROLE_ADMIN, "cat;dora");
        props.setProperty(AppDevUtil.PROPERTY_GIT_PASSWORD, "%%%%not-decrypted%%%%");
        try (FileOutputStream out = new FileOutputStream(new File(projectDir, AppDevUtil.FILE_APP_PROPERTIES))) {
            props.store(out, "");
        }
        assertTrue(EnhancedWorkflowUserManager.isDelegatedDesignerOrCreator(app("appA"), "cat", dm));
        assertTrue(EnhancedWorkflowUserManager.isDelegatedDesignerOrCreator(app("appA"), "dora", dm));
        assertFalse(EnhancedWorkflowUserManager.isDelegatedDesignerOrCreator(app("appA"), "clark", dm));
    }

    @Test
    public void appWithoutDevPropertiesCreatesNoDirectory() {
        assertFalse(EnhancedWorkflowUserManager.isDelegatedDesignerOrCreator(app("appNone"), "cat", dm));
        assertFalse("no app_src project directory may be created", new File(baseDir, "appNone").exists());
        assertFalse(EnhancedWorkflowUserManager.isDelegatedDesignerOrCreator(app("appNone"), WorkflowUserManager.ROLE_ANONYMOUS, dm));
        assertFalse(EnhancedWorkflowUserManager.isDelegatedDesignerOrCreator(app("appNone"), null, dm));
    }

    @Test
    public void onlyMembersOfAnAssignedGroupAreRecognised() throws Exception {
        File projectDir = new File(baseDir, "appG");
        assertTrue(projectDir.mkdirs());
        Properties props = new Properties();
        props.setProperty(EnhancedWorkflowUserManager.ROLE_ADMIN_GROUP, "grpA");
        try (FileOutputStream out = new FileOutputStream(new File(projectDir, AppDevUtil.FILE_APP_PROPERTIES))) {
            props.store(out, "");
        }
        Group assigned = new Group();
        assigned.setId("grpA");
        Group other = new Group();
        other.setId("grpB");
        when(dm.getGroupByUsername("gina")).thenReturn(Arrays.asList(assigned));
        when(dm.getGroupByUsername("otto")).thenReturn(Arrays.asList(other));
        assertTrue(EnhancedWorkflowUserManager.isDelegatedDesignerOrCreator(app("appG"), "gina", dm));
        assertFalse(EnhancedWorkflowUserManager.isDelegatedDesignerOrCreator(app("appG"), "otto", dm));
    }
}
