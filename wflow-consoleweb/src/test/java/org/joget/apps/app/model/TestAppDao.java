package org.joget.apps.app.model;

import java.util.Collection;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.joget.apps.app.dao.AppDefinitionDao;
import org.joget.apps.app.dao.FormDefinitionDao;
import org.joget.apps.app.dao.PackageDefinitionDao;
import org.joget.apps.app.service.AppService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import org.junit.jupiter.api.BeforeEach;

import static org.junit.jupiter.api.Assertions.*;

@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testAppsApplicationContext.xml"})
class TestAppDao {

    protected final String TEST_APP_ID = "awf_testApp";
    protected final Long TEST_APP_VERSION = Long.valueOf(1);
    protected final String TEST_FORM_ID = "awf_testForm";
    protected final String TEST_PACKAGE_ID = "awf_testPackage";
    protected final Long TEST_PACKAGE_VERSION = Long.valueOf(1);
    protected final String TEST_PROCESS_DEF_ID = "awf_testProcess";
    protected final String TEST_ACTIVITY_DEF_ID = "awf_testActivity";
    @Autowired
    private AppDefinitionDao appDefinitionDao;
    @Autowired
    private FormDefinitionDao formDefinitionDao;
    @Autowired
    private PackageDefinitionDao packageDefinitionDao;
    @Autowired
    private AppService appService;

    public TestAppDao() {
    }
    
    @BeforeEach
    public void makeSureDataIsClean() {
        deleteAppDefinition(TEST_APP_ID);
        TestAppService.cleanAppSrc(TEST_APP_ID);
    }

    @Test
    @Transactional
    void testCreateAppDefinition() {
        AppDefinition checkDef = loadAppDefinition(TEST_APP_ID);
        assertNull(checkDef);

        // create app definition
        AppDefinition appDef = createAppDefinition(TEST_APP_ID, TEST_APP_VERSION);

        // load and compare
        AppDefinition loadedDef = loadAppDefinitionVersion(TEST_APP_ID, TEST_APP_VERSION);
        assertEquals(appDef.getUid(), loadedDef.getUid());

        // search
        Collection<AppDefinition> list = listAppDefinitions(TEST_APP_ID);
        assertFalse(list.isEmpty());
        
        deleteAppDefinition(TEST_APP_ID);
    }

    @Test
    @Transactional
    void testCreateFormDefinition() {
        // create app definition
        AppDefinition appDef = createAppDefinition(TEST_APP_ID, TEST_APP_VERSION);

        // create form definition
        FormDefinition formDef = createFormDefinition(TEST_FORM_ID, appDef);

        // load and compare
        FormDefinition loadedDef = loadFormDefinitionVersion(TEST_FORM_ID, appDef);
        assertEquals(formDef.getId(), loadedDef.getId());

        // compare AppDefinition
        AppDefinition formAppDef = loadedDef.getAppDefinition();
        assertEquals(formAppDef.getUid(), appDef.getUid());
        
        deleteAppDefinition(TEST_APP_ID);
    }

    @Test
    @Transactional
    void testAppVersions() {
        // create app versions
        AppDefinition appDef1 = createAppDefinition(TEST_APP_ID, TEST_APP_VERSION);
        AppDefinition appDef2 = createAppDefinition(TEST_APP_ID, TEST_APP_VERSION + 1);
        AppDefinition appDef3 = createAppDefinition(TEST_APP_ID, TEST_APP_VERSION + 2);

        // list latest version
        Collection<AppDefinition> list = listAppDefinitions(TEST_APP_ID);
        assertEquals(1, list.size());
        AppDefinition loadedDef = list.iterator().next();
        assertEquals(appDef3.getVersion(), loadedDef.getVersion());

        // check version count
        Long versionCount = countAppDefinitionVersions(TEST_APP_ID);
        assertEquals(3, (long) versionCount);
        
        deleteAppDefinition(TEST_APP_ID);
    }
    
    @Test
    @Transactional
    void testPackageActivityFormMapping() {
        // create app definition
        AppDefinition appDef = createAppDefinition(TEST_APP_ID, TEST_APP_VERSION+3);

        // create form definition
        FormDefinition formDef = createFormDefinition(TEST_FORM_ID, appDef);

        // create package definition
        PackageDefinition packageDef = createPackageDefinition(appDef, TEST_PACKAGE_ID, TEST_PACKAGE_VERSION);

        // assign form and save
        PackageActivityForm paf = new PackageActivityForm();
        paf.setPackageDefinition(packageDef);
        paf.setFormId(TEST_PACKAGE_ID);
        paf.setProcessDefId(TEST_PROCESS_DEF_ID);
        paf.setActivityDefId(TEST_ACTIVITY_DEF_ID);
        packageDef.addPackageActivityForm(paf);
        updatePackageDefinition(packageDef);
        
        // load and verify
        AppDefinition loadedAppDef = loadAppDefinitionVersion(TEST_APP_ID, TEST_APP_VERSION+3);
        PackageDefinition loadedPackageDef = packageDefinitionDao.loadAppPackageDefinition(loadedAppDef.getAppId(), loadedAppDef.getVersion());
        Map<String, PackageActivityForm> activityFormMap = loadedPackageDef.getPackageActivityFormMap();
        String uid = paf.getUid();
        PackageActivityForm loadedPaf = activityFormMap.get(uid);
        assertEquals(paf.getFormId(), loadedPaf.getFormId());

        // update form
        loadedPaf.setPackageDefinition(packageDef);
        loadedPaf.setFormId(TEST_FORM_ID);
        loadedPaf.setProcessDefId(TEST_PROCESS_DEF_ID);
        loadedPaf.setActivityDefId(TEST_ACTIVITY_DEF_ID);
        packageDef.addPackageActivityForm(loadedPaf);
        updatePackageDefinition(packageDef);

        // reload and verify
        loadedPackageDef = loadPackageDefinition(TEST_PACKAGE_ID);
        activityFormMap = loadedPackageDef.getPackageActivityFormMap();
        uid = paf.getUid();
        loadedPaf = activityFormMap.get(uid);
        assertEquals(TEST_FORM_ID, loadedPaf.getFormId());

        // remove mapping
        loadedPackageDef = loadPackageDefinition(TEST_PACKAGE_ID);
        loadedPackageDef.removePackageActivityForm(TEST_PROCESS_DEF_ID, TEST_ACTIVITY_DEF_ID);
        updatePackageDefinition(loadedPackageDef);
        loadedPackageDef = loadPackageDefinition(TEST_PACKAGE_ID);
        activityFormMap = loadedPackageDef.getPackageActivityFormMap();
        assertTrue(activityFormMap.isEmpty());
    }

    @Test
    @Transactional
    void deleteAppDefinition() {
        // delete app
        deleteAppDefinition(TEST_APP_ID);

        // verify forms deleted
        AppDefinition appDef = new AppDefinition();
        appDef.setId(TEST_APP_ID);
        appDef.setVersion(TEST_APP_VERSION);
        FormDefinition loadedDef = loadFormDefinitionVersion(TEST_FORM_ID, appDef);
        assertNull(loadedDef);

        // verify package deleted
        PackageDefinition loadedPackageDef = loadPackageDefinition(TEST_PACKAGE_ID);
        assertNull(loadedPackageDef);
    }
    
    @AfterEach
    public void clean() {
        TestAppService.cleanAppSrc(TEST_APP_ID);
    }

    protected AppDefinition createAppDefinition(String id, Long version) {
        // create test app
        AppDefinition appDef = new AppDefinition();
        appDef.setId(id);
        appDef.setVersion(version);
        appDef.setName(id);

        // save test app
        appDefinitionDao.saveOrUpdate(appDef);

        return loadAppDefinitionVersion(id, version);
    }

    protected AppDefinition loadAppDefinitionVersion(String id, Long version) {
        AppDefinition appDef = appService.loadAppDefinition(id, version.toString());
        return appDef;
    }

    protected AppDefinition loadAppDefinition(String id) {
        AppDefinition appDef = appService.loadAppDefinition(id, null);
        return appDef;
    }

    protected Long countAppDefinitionVersions(String id) {
        Long count = appDefinitionDao.countVersions(id);
        return count;
    }

    protected Collection<AppDefinition> listAppDefinitions(String id) {
        // query dao
        Collection<AppDefinition> resultList = appDefinitionDao.findLatestVersions(null, id, null, null, null, null, null);
        return resultList;
    }

    protected Long countAppDefinitions(String id) {
        // get substring to search for
        String nameFilter = id.substring(0, id.length() - 2);

        // query dao
        Long result = appDefinitionDao.countLatestVersions(id, null, nameFilter);
        return result;
    }

    protected void deleteAppDefinition(String id) {
        appDefinitionDao.deleteAllVersions(id);
    }

    protected FormDefinition createFormDefinition(String formId, AppDefinition appDef) {
        // create test form
        FormDefinition formDef = new FormDefinition();
        formDef.setId(formId);
        formDef.setAppDefinition(appDef);
        formDef.setName(formId);
        String json = "{\n" +
            "    \"className\": \"org.joget.apps.form.model.Form\",\n" +
            "    \"properties\": {\n" +
            "        \"id\": \"" + formId + "\",\n" +
            "        \"loadBinder\": {\n" +
            "            \"className\": \"org.joget.apps.form.lib.WorkflowFormBinder\"\n" +
            "        },\n" +
            "        \"name\": \"Test Form 1\",\n" +
            "        \"storeBinder\": {\n" +
            "            \"className\": \"org.joget.apps.form.lib.WorkflowFormBinder\"\n" +
            "        },\n" +
            "        \"tableName\": \"\"\n" +
            "    }\n" +
            "}";
        formDef.setJson(json);

        // save test form
        formDefinitionDao.add(formDef);

        return formDef;
    }

    protected FormDefinition loadFormDefinitionVersion(String id, AppDefinition appDef) {
        FormDefinition formDef = formDefinitionDao.loadById(id, appDef);
        return formDef;
    }

    protected Long countFormDefinition(AppDefinition appDef) {
        Long count = formDefinitionDao.getFormDefinitionListCount(null, appDef);
        return count;
    }

    protected void deleteFormDefinition(String id, AppDefinition appDef) {
        formDefinitionDao.delete(id, appDef);
    }

    protected PackageDefinition createPackageDefinition(AppDefinition appDef, String packageId, Long packageVersion) {
        // create test package
        PackageDefinition packageDef = new PackageDefinition();
        packageDef.setId(packageId);
        packageDef.setVersion(packageVersion);
        packageDef.setName(packageId);
        packageDef.setAppDefinition(appDef);

        // save test package
        packageDefinitionDao.saveOrUpdate(packageDef);
        
        return packageDefinitionDao.loadAppPackageDefinition(appDef.getAppId(), appDef.getVersion());
    }

    protected PackageDefinition updatePackageDefinition(PackageDefinition packageDef) {
        // update test package
        packageDefinitionDao.saveOrUpdate(packageDef);
        return packageDef;
    }

    protected PackageDefinition loadPackageDefinition(String id) {
        PackageDefinition packageDef = packageDefinitionDao.loadById(id);
        return packageDef;
    }

    protected void deletePackageDefinition(String packageId) {
        packageDefinitionDao.deleteAllVersions(packageId);
    }
}
