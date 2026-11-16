package org.joget.apps.app.model;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.Collection;
import org.hibernate.Hibernate;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.joget.apps.app.dao.AppDefCache;
import org.joget.apps.app.dao.PackageDefinitionDao;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.form.model.FormData;
import org.joget.apps.workflow.lib.AssignmentCompleteButton;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.workflow.model.WorkflowActivity;
import org.joget.workflow.model.WorkflowAssignment;
import org.joget.workflow.model.WorkflowProcessResult;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.util.WorkflowUtil;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit4.SpringJUnit4ClassRunner;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Runs a process end to end on a cold definition cache, with no test transaction around it, so
 * that its definitions are first loaded inside the workflow engine's own transactions: there the
 * caller keeps its copy and another copy is loaded for sharing in a transaction of its own, which
 * suspends and resumes the workflow transaction. The process must still run to its end, the
 * package and forms must be shared with their app loaded once it has, and a second run must cost
 * fewer app-definition queries than the first. That other threads get a copy while the workflow
 * transaction is still open is checked by TestCachedDefinitionProxyConcurrency.
 */
@RunWith(SpringJUnit4ClassRunner.class)
@ContextConfiguration(locations = {"classpath:testAppsApplicationContext.xml"})
public class TestSharedCopiesInsideWorkflow {

    private static final String APP_ID = "workflow_patterns";
    private static final Long VERSION = 1L;
    private static final String PROCESS_DEF_ID = "WfBCP1_Sequence";
    private static final String[] FORMS = {"workflow_patterns_form0", "workflow_patterns_form1", "workflow_patterns_form2"};
    private static final String[] ACTIVITIES = {WorkflowUtil.ACTIVITY_DEF_ID_RUN_PROCESS, "A", "B"};

    @Autowired
    private AppService appService;
    @Autowired
    private PackageDefinitionDao packageDefinitionDao;
    @Autowired
    private WorkflowManager workflowManager;

    private AppDefinition appDef;

    @Before
    public void deploy() throws Exception {
        clean();
        appDef = new AppDefinition();
        appDef.setId(APP_ID);
        appDef.setVersion(VERSION);
        appDef.setName(APP_ID);
        appService.createAppDefinition(appDef);
        PackageDefinition packageDef = appService.deployWorkflowPackage(APP_ID, VERSION.toString(), readFile("/workflow_patterns.xpdl").getBytes(), true);
        appDef = appService.loadAppDefinition(APP_ID, VERSION.toString());
        for (int i = 0; i < FORMS.length; i++) {
            FormDefinition formDef = new FormDefinition();
            formDef.setId(FORMS[i]);
            formDef.setAppDefinition(appDef);
            formDef.setName(FORMS[i]);
            formDef.setTableName(FORMS[i]);
            formDef.setJson("{ \"className\":\"org.joget.apps.form.model.Form\" }");
            appService.createFormDefinition(appDef, formDef);
            PackageActivityForm paf = new PackageActivityForm();
            paf.setPackageDefinition(packageDef);
            paf.setFormId(FORMS[i]);
            paf.setProcessDefId(PROCESS_DEF_ID);
            paf.setActivityDefId(ACTIVITIES[i]);
            paf.setAutoContinue(i == 0);
            packageDefinitionDao.addAppActivityForm(APP_ID, VERSION, paf);
        }
    }

    @After
    public void clean() {
        workflowManager.processDeleteAndUnload(APP_ID);
        appService.deleteAllAppDefinitionVersions(APP_ID);
        org.apache.commons.io.FileUtils.deleteQuietly(new java.io.File(org.joget.commons.util.SetupManager.getBaseDirectory(), "app_src/" + APP_ID));
        try (java.sql.Connection c = ((javax.sql.DataSource) AppUtil.getApplicationContext().getBean("setupDataSource")).getConnection();
             java.sql.PreparedStatement audit = c.prepareStatement("DELETE FROM wf_audit_trail WHERE appId = ?")) {
            audit.setString(1, APP_ID);
            audit.executeUpdate();
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private void emptyCaches() {
        ((AppDefCache) AppUtil.getApplicationContext().getBean("appFluCache")).removeAll(appService.loadAppDefinition(APP_ID, VERSION.toString()));
        ((SessionFactory) AppUtil.getApplicationContext().getBean("appSessionFactory")).getCache().evictAllRegions();
        AppUtil.resetAppDefinition();
    }

    private long runProcess() {
        Statistics stats = ((SessionFactory) AppUtil.getApplicationContext().getBean("appSessionFactory")).getStatistics();
        stats.setStatisticsEnabled(true);
        stats.clear();
        FormData data = new FormData();
        data.addRequestParameterValues(AssignmentCompleteButton.DEFAULT_ID, new String[]{AssignmentCompleteButton.DEFAULT_ID});
        WorkflowProcessResult result = appService.submitFormToStartProcess(APP_ID, VERSION.toString(), PROCESS_DEF_ID, data, null, null, null);
        String processId = result.getProcess().getInstanceId();
        Collection<WorkflowActivity> activities = result.getActivities();
        assertTrue(activities != null && activities.size() == 1);
        assertEquals(FORMS[1], appService.viewAssignmentForm(APP_ID, VERSION.toString(), activities.iterator().next().getId(), null, null).getFormId());
        assertTrue(appService.completeAssignmentForm(APP_ID, VERSION.toString(), activities.iterator().next().getId(), null, null).getFormErrors().isEmpty());
        for (int i = 0; i < 2; i++) {
            WorkflowAssignment assignment = workflowManager.getAssignmentByProcess(processId);
            assertNotNull("the process must reach its next task", assignment);
            assertTrue(appService.completeAssignmentForm(APP_ID, VERSION.toString(), assignment.getActivityId(), null, null).getFormErrors().isEmpty());
        }
        return stats.getPrepareStatementCount();
    }

    @Test
    public void processRunsToItsEndWhileCopiesAreLoadedForSharing() {
        emptyCaches();
        long first = runProcess();

        AppDefCache cache = (AppDefCache) AppUtil.getApplicationContext().getBean("appFluCache");
        String prefix = DynamicDataSourceManager.getCurrentProfile() + "_" + APP_ID + "_" + VERSION;
        AppDefinition app = appService.loadAppDefinition(APP_ID, VERSION.toString());
        Object packageDef = cache.getObject(prefix + "_PACKAGE", app);
        assertTrue("the package is shared", packageDef instanceof PackageDefinition);
        assertTrue(Hibernate.isInitialized(((PackageDefinition) packageDef).getAppDefinition()));
        for (String form : FORMS) {
            Object formDef = cache.getObject(prefix + "_FORM_" + form, app);
            assertTrue(form + " is shared", formDef instanceof FormDefinition);
            assertTrue(Hibernate.isInitialized(((FormDefinition) formDef).getAppDefinition()));
        }

        AppUtil.resetAppDefinition();
        long second = runProcess();
        System.out.println("[shared copies in workflow] app-definition statements: first run " + first + ", second run " + second);
        assertTrue("a second run reuses shared definitions", second < first);
    }

    private String readFile(String path) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (InputStream in = getClass().getResourceAsStream(path); BufferedReader reader = new BufferedReader(new InputStreamReader(in))) {
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }
}
