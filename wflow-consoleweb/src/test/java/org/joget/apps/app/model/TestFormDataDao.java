package org.joget.apps.app.model;

import java.io.IOException;
import java.util.Collection;
import org.joget.apps.app.dao.AppDefinitionDao;
import org.joget.apps.app.dao.FormDefinitionDao;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.form.dao.FormDataDao;
import org.joget.apps.form.model.FormColumnCache;
import org.joget.apps.form.model.FormRow;
import org.joget.apps.form.model.FormRowSet;
import org.joget.apps.form.service.CustomFormDataTableUtil;
import org.joget.apps.form.service.FormService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.junit.jupiter.api.Assertions.*;

@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testAppsApplicationContext.xml"})
class TestFormDataDao {
    
    @Autowired
    private FormDataDao formDataDao;
    
    @Autowired
    private FormService formService;
    
    @Autowired
    private AppService appService;
    
    @Autowired
    private FormDefinitionDao formDefinitionDao;
    
    @Autowired
    private AppDefinitionDao appDefinitionDao;
    
    @Test
    void testGetFormDefinitionColumnNames() throws IOException {
        String tableName = "sametable";
        
        TestUtil.deleteAllVersions("testFormDefinition");
        TestUtil.deleteAllVersions("testFormDefinition2");
        
        try {
            FormColumnCache cache = (FormColumnCache) AppUtil.getApplicationContext().getBean("formColumnCache");
            cache.remove(tableName);
            assertNull(cache.get(tableName));

            AppDefinition appDef = TestUtil.createAppDefinition("testFormDefinition", 1l);
            TestUtil.createFormDefinition(appDef, "sameTable1", "sametable", "sameTable1");
            TestUtil.createFormDefinition(appDef, "sameTable2", "sametable", "sameTable2");
            TestUtil.createFormDefinition(appDef, "sameTable3", "sametable", "sameTable3");

            Collection<String> columns = formDataDao.getFormDefinitionColumnNames(tableName);
            while (columns == null) {
                columns = formDataDao.getFormDefinitionColumnNames(tableName);
            }
            assertEquals(11, columns.size());
            assertTrue(columns.contains("field1"));
            assertTrue(columns.contains("field2"));
            assertTrue(columns.contains("field3"));
            assertTrue(columns.contains("field4"));
            assertTrue(columns.contains("field5"));
            assertTrue(columns.contains("field6"));
            assertTrue(columns.contains("custom_field1"));
            assertTrue(columns.contains("custom_field2"));
            assertTrue(columns.contains("custom_field3"));
            assertTrue(columns.contains("custom_field4"));
            assertTrue(columns.contains("custom_field5"));

            cache.remove(tableName);
            assertNull(cache.get(tableName));

            AppDefinition appDef2 = appService.createNewAppDefinitionVersion("testFormDefinition", 1l);
            FormDefinition formDef = formDefinitionDao.loadById("sameTable3", appDef2);
            formDef.setJson(TestUtil.readFile("/forms/sameTable3a.json"));
            formDefinitionDao.update(formDef);

            columns = formDataDao.getFormDefinitionColumnNames(tableName);
            while (columns == null) {
                columns = formDataDao.getFormDefinitionColumnNames(tableName);
            }
            assertEquals(13, columns.size());
            assertTrue(columns.contains("field1"));
            assertTrue(columns.contains("field2"));
            assertTrue(columns.contains("field3"));
            assertTrue(columns.contains("field4"));
            assertTrue(columns.contains("field5"));
            assertTrue(columns.contains("field6")); //here is different lettercase, both must survive
            assertTrue(columns.contains("fielD6")); //here is different lettercase, both must survive
            assertTrue(columns.contains("field7"));
            assertTrue(columns.contains("custom_field1"));
            assertTrue(columns.contains("custom_field2"));
            assertTrue(columns.contains("custom_field3"));
            assertTrue(columns.contains("custom_field4"));
            assertTrue(columns.contains("custom_field5"));

            cache.remove(tableName);
            assertNull(cache.get(tableName));

            AppDefinition appDef3 = TestUtil.createAppDefinition("testFormDefinition2", 1l);
            TestUtil.createFormDefinition(appDef3, "sameTable4", "sametable", "sameTable4");

            columns = formDataDao.getFormDefinitionColumnNames(tableName);
            while (columns == null) {
                columns = formDataDao.getFormDefinitionColumnNames(tableName);
            }
            assertEquals(14, columns.size());
            assertTrue(columns.contains("field1"));
            assertTrue(columns.contains("field2"));
            assertTrue(columns.contains("field3"));
            assertTrue(columns.contains("field4"));
            assertTrue(columns.contains("field5"));
            assertTrue(columns.contains("field6")); //here is different lettercase, both must survive
            assertTrue(columns.contains("fielD6")); //here is different lettercase, both must survive
            assertTrue(columns.contains("field7"));
            assertTrue(columns.contains("custom_field1"));
            assertTrue(columns.contains("custom_field2"));
            assertTrue(columns.contains("custom_field3"));
            assertTrue(columns.contains("custom_field4"));
            assertTrue(columns.contains("custom_field5"));
            assertTrue(columns.contains("2field"));

            cache.remove(tableName);
            assertNull(cache.get(tableName));

            CustomFormDataTableUtil.createTable(appDef2, tableName, new String[]{"ctField1", "ctField2"});

            AppUtil.setCurrentAppDefinition(appDef2);
            columns = formDataDao.getFormDefinitionColumnNames(tableName);
            while (columns == null) {
                columns = formDataDao.getFormDefinitionColumnNames(tableName);
            }
            assertEquals(16, columns.size());
            assertTrue(columns.contains("field1"));
            assertTrue(columns.contains("field2"));
            assertTrue(columns.contains("field3"));
            assertTrue(columns.contains("field4"));
            assertTrue(columns.contains("field5"));
            assertTrue(columns.contains("field6")); //here is different lettercase, both must survive
            assertTrue(columns.contains("fielD6")); //here is different lettercase, both must survive
            assertTrue(columns.contains("field7"));
            assertTrue(columns.contains("custom_field1"));
            assertTrue(columns.contains("custom_field2"));
            assertTrue(columns.contains("custom_field3"));
            assertTrue(columns.contains("custom_field4"));
            assertTrue(columns.contains("custom_field5"));
            assertTrue(columns.contains("2field"));
            assertTrue(columns.contains("ctField1"));
            assertTrue(columns.contains("ctField2"));
        } finally {
            TestUtil.deleteAllVersions("testFormDefinition");
            TestUtil.deleteAllVersions("testFormDefinition2");
        }
    }
    
    @Test
    void testPartiallyStoreData() throws IOException {
        String tableName = "sametable";
        
        TestUtil.deleteAllVersions("testFormDefinition");
        
        try {
            FormColumnCache cache = (FormColumnCache) AppUtil.getApplicationContext().getBean("formColumnCache");
            cache.remove(tableName);
            assertNull(cache.get(tableName));

            AppDefinition appDef = TestUtil.createAppDefinition("testFormDefinition", 1l);
            TestUtil.createFormDefinition(appDef, "sameTable1", tableName, "sameTable1");
            TestUtil.createFormDefinition(appDef, "sameTable2", tableName, "sameTable2");
            TestUtil.createFormDefinition(appDef, "sameTable3", tableName, "sameTable3");

            String id = "dummy_record_id_for_testing";
            String formDefId = "sameTable1";
            formDataDao.delete(formDefId, tableName, new String[]{id});
            
            //make sure record is not exist
            FormRow row = formDataDao.load(formDefId, tableName, id);
            assertNull(row);
            
            //create a record
            FormRowSet rows = new FormRowSet();
            row = new FormRow();
            row.setId(id);
            row.setProperty("field1", "field1");
            row.setProperty("field2", "field2");
            rows.add(row);
            formDataDao.saveOrUpdate(formDefId, tableName, rows);
            row = formDataDao.load(formDefId, tableName, id);
            assertNotNull(row);
            assertEquals(id, row.getId());
            assertEquals("field1", row.getProperty("field1"));
            assertEquals("field2", row.getProperty("field2"));
            assertNull(row.getProperty("field3"), "field3");
            
            //partially update the record and make sure the other field data is still merged correctly
            rows = new FormRowSet();
            FormRow row2 = new FormRow();
            row2.setId(id);
            row2.setProperty("field3", "field3");
            row2.setProperty("field4", "field4");
            rows.add(row2);
            formDataDao.saveOrUpdate(formDefId, tableName, rows);
            row = formDataDao.load(formDefId, tableName, id);
            assertNotNull(row);
            assertEquals(id, row.getId());
            assertEquals("field1", row.getProperty("field1"));
            assertEquals("field2", row.getProperty("field2"));
            assertEquals("field3", row.getProperty("field3"));
            assertEquals("field4", row.getProperty("field4"));
            
            //remove the record
            formDataDao.delete(formDefId, tableName, new String[]{id});
        } finally {
            TestUtil.deleteAllVersions("testFormDefinition");
        }
    }
}
