package org.joget.apps.app.dao;

import java.util.ArrayList;
import java.util.Collections;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.PackageActivityForm;
import org.joget.apps.app.model.PackageActivityPlugin;
import org.joget.apps.app.model.PackageDefinition;
import org.joget.apps.app.model.PackageParticipant;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.service.AppUtil;
import org.joget.workflow.model.service.WorkflowManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * Covers an app with no package row, the state a save interrupted inside its version change leaves.
 * A mapping creates the row on the process version an interrupted save recorded, since neither the
 * app's version nor the newest deployed version is necessarily its own, and linking creates the row
 * or moves an existing one.
 */
public class PackageDefinitionLinkTest {

    private static final String APP_ID = "testApp";
    private static final Long APP_VERSION = 1L;

    private MockedStatic<AppUtil> appUtil;
    private WorkflowManager workflowManager;
    private AppService appService;
    private TestDao dao;
    private AppDefinition appDef;

    private static class TestDao extends PackageDefinitionDaoImpl {

        private Long createdOn;
        private AppDefinition createdFor;
        private PackageDefinition saved;
        private Long movedTo;
        private PackageDefinition moved;
        private AppDefinitionDao appDefinitionDao;

        @Override
        public AppDefinitionDao getAppDefinitionDao() {
            return appDefinitionDao;
        }

        @Override
        public PackageDefinition loadAppPackageDefinition(String appId, Long appVersion) {
            return null;
        }

        @Override
        public PackageDefinition createPackageDefinition(AppDefinition appDef, Long packageVersion) {
            createdOn = packageVersion;
            createdFor = appDef;
            return new PackageDefinition();
        }

        @Override
        public PackageDefinition updatePackageDefinitionVersion(PackageDefinition packageDef, Long packageVersion) {
            moved = packageDef;
            movedTo = packageVersion;
            return packageDef;
        }

        @Override
        public void saveOrUpdate(PackageDefinition packageDef) {
            saved = packageDef;
        }
    }

    @BeforeEach
    public void setUp() {
        appDef = new AppDefinition();
        appDef.setAppId(APP_ID);
        appDef.setVersion(APP_VERSION);

        dao = new TestDao();
        dao.appDefinitionDao = mock(AppDefinitionDao.class);
        when(dao.appDefinitionDao.loadVersion(APP_ID, APP_VERSION)).thenReturn(appDef);

        workflowManager = mock(WorkflowManager.class);
        ApplicationContext context = mock(ApplicationContext.class);
        when(context.getBean("workflowManager")).thenReturn(workflowManager);
        //a Mockito mock answers 0 for a Long, not null as the real method does, so say "nothing recorded"
        appService = mock(AppService.class);
        when(appService.findRecordedProcessVersion(any(AppDefinition.class))).thenReturn(null);
        when(context.getBean("appService")).thenReturn(appService);
        appUtil = mockStatic(AppUtil.class);
        appUtil.when(AppUtil::getApplicationContext).thenReturn(context);
    }

    @AfterEach
    public void tearDown() {
        appUtil.close();
    }

    private void deployed(String version) {
        when(workflowManager.getCurrentPackageVersion(APP_ID)).thenReturn(version);
    }

    /** What an interrupted save recorded about the process version the app was moving to. */
    private void recorded(Long version) {
        when(appService.findRecordedProcessVersion(any(AppDefinition.class))).thenReturn(version);
    }

    @Test
    public void testRowGoesOnTheRecordedProcessVersion() {
        deployed("5");
        recorded(3L);

        dao.createPackageDefinitionForMapping(appDef);

        assertEquals(Long.valueOf(3L), dao.createdOn, "the recorded version, not the newest deployed one");
    }

    /**
     * The newest deployed version is not necessarily this app version's: it may belong to a newer app version.
     */
    @Test
    public void testNoRowIsCreatedWhenNothingIsRecordedAndSomethingIsDeployed() {
        deployed("3");

        try {
            dao.createPackageDefinitionForMapping(appDef);
            fail("no process version to put the row on");
        } catch (IllegalStateException expected) {
            assertEquals("App testApp version 1 has no process package, and no interrupted save records which process version it was moving to. "
                    + "Save its process design again before saving a mapping.", expected.getMessage());
        }
        assertNull(dao.createdOn);
    }

    /**
     * An app that has never had a process deployed has no process version to go by.
     */
    @Test
    public void testRowGoesOnTheAppVersionWithNothingDeployed() {
        for (String nothing : new String[] {null, ""}) {
            deployed(nothing);

            dao.createPackageDefinitionForMapping(appDef);

            assertEquals(APP_VERSION, dao.createdOn);
        }
    }

    @Test
    public void testLinkingAnAppWithNoRowCreatesOne() {
        dao.linkPackageVersion(APP_ID, APP_VERSION, 3L);

        assertEquals(Long.valueOf(3L), dao.createdOn);
        assertSame(appDef, dao.createdFor, "the app it read itself");
        assertNull(dao.movedTo);
    }

    @Test
    public void testLinkingAnAppWithARowMovesIt() {
        PackageDefinition row = new PackageDefinition();
        appDef.setPackageDefinitionList(new ArrayList<>(Collections.singletonList(row)));

        dao.linkPackageVersion(APP_ID, APP_VERSION, 3L);

        assertEquals(Long.valueOf(3L), dao.movedTo);
        assertSame(row, dao.moved);
        assertNull(dao.createdOn);
    }

    @Test
    public void testFormMappingUsesTheRecordedVersion() {
        deployed("5");
        recorded(3L);
        PackageActivityForm mapping = new PackageActivityForm();
        mapping.setProcessDefId("process1");
        mapping.setActivityDefId("activity1");

        dao.addAppActivityForm(APP_ID, APP_VERSION, mapping);
        assertEquals(Long.valueOf(3L), dao.createdOn);
        assertEquals(1, dao.saved.getPackageActivityFormMap().size(), "the new row is saved, with the mapping on it");

        dao.createdOn = null;
        dao.addAppActivityForm(null, APP_ID, APP_VERSION, mapping);
        assertEquals(Long.valueOf(3L), dao.createdOn);
    }

    @Test
    public void testPluginMappingUsesTheRecordedVersion() {
        deployed("5");
        recorded(3L);
        PackageActivityPlugin mapping = new PackageActivityPlugin();
        mapping.setProcessDefId("process1");
        mapping.setActivityDefId("activity1");

        dao.addAppActivityPlugin(APP_ID, APP_VERSION, mapping);
        assertEquals(Long.valueOf(3L), dao.createdOn);
        assertEquals(1, dao.saved.getPackageActivityPluginMap().size(), "the new row is saved, with the mapping on it");

        dao.createdOn = null;
        dao.addAppActivityPlugin(null, APP_ID, APP_VERSION, mapping);
        assertEquals(Long.valueOf(3L), dao.createdOn);
    }

    @Test
    public void testParticipantMappingUsesTheRecordedVersion() {
        deployed("5");
        recorded(3L);
        PackageParticipant mapping = new PackageParticipant();
        mapping.setProcessDefId("process1");
        mapping.setParticipantId("participant1");

        dao.addAppParticipant(APP_ID, APP_VERSION, mapping);
        assertEquals(Long.valueOf(3L), dao.createdOn);
        assertEquals(1, dao.saved.getPackageParticipantMap().size(), "the new row is saved, with the mapping on it");

        dao.createdOn = null;
        dao.addAppParticipant(null, APP_ID, APP_VERSION, mapping);
        assertEquals(Long.valueOf(3L), dao.createdOn);
    }
}
