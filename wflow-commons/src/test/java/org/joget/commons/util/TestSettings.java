package org.joget.commons.util;

import java.util.Collection;
import org.joget.commons.spring.model.Setting;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Test Setting CRUD and setup manager helper
 */
@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testCommonsApplicationContext.xml"})
class TestSettings {
    
    @Autowired
    SetupDao setupDao;
    
    @Autowired
    SetupManager setupManager;
    
    @Autowired
    SetupManagerHelper setupManagerHelper;
    
    @Test
    @Transactional
    void testSetupManagerHelper() throws Exception {
        //make sure it start clean
        cleanProperty("testingSetting");
        
        assertTrue(((TestSetupManagerHelperImpl) setupManagerHelper).audits.isEmpty());
        assertTrue(((TestSetupManagerHelperImpl) setupManagerHelper).cacheSettingMaps.isEmpty());
        
        //retrieve dummy setting
        String testingSetting = setupManager.getSettingValue("testingSetting");
        assertNull(testingSetting);
        
        //add setting
        Setting setting = new Setting();
        setting.setProperty("testingSetting");
        setting.setValue("1");
        setupManager.saveSetting(setting);
        
        //check audit trail
        assertTrue(((TestSetupManagerHelperImpl) setupManagerHelper).audits.containsKey("testingSetting"));
        
        //retrieve again
        testingSetting = setupManager.getSettingValue("testingSetting");
        assertTrue(testingSetting != null && testingSetting.equals("1"));
        
        //check SetupManagerHelper.checkSettingChanges is triggerred with new value
        assertTrue(((TestSetupManagerHelperImpl) setupManagerHelper).cacheSettingMaps.containsKey("testingSetting"));
        assertEquals("1", ((TestSetupManagerHelperImpl) setupManagerHelper).cacheSettingMaps.get("testingSetting").getValue());
        
        //delete the setting
        setupManager.deleteSetting("testingSetting");
        testingSetting = setupManager.getSettingValue("testingSetting");
        assertNull(testingSetting);
        
        //check SetupManagerHelper.auditSettingChange is with null valye
        assertNull(((TestSetupManagerHelperImpl) setupManagerHelper).audits.get("testingSetting").getValue());
    }
    
    
    @Test
    @Transactional
    void testSetupDao() throws Exception {
        //make sure it start clean
        cleanProperty("testSetupDao");
        
        //create
        Setting setting = new Setting();
        setting.setProperty("testSetupDao");
        setting.setValue("1");
        setting = (Setting) setupDao.save(setting);
        
        //Retrieve, check value is saved
        setting = (Setting) setupDao.find(setting.getId());
        assertTrue(setting != null && setting.getValue().equals("1"));
        
        //update
        setting.setValue("2");
        setupDao.saveOrUpdate(setting);
        
        //Retrieve, check value is saved
        setting = (Setting) setupDao.find(setting.getId());
        assertTrue(setting != null && setting.getValue().equals("2"));
        
        //Retrieve with conditions
        Collection settings = setupDao.find("where property=?", new Object[]{"testSetupDao"}, null, null, null, null);
        assertFalse(settings.isEmpty());
        
        //Delete
        setupDao.delete(setting);
        setting = (Setting) setupDao.find(setting.getId());
        assertNull(setting);
    }
    
    @AfterEach
    public void clearHelper() {
        ((TestSetupManagerHelperImpl) setupManagerHelper).audits.clear();
        ((TestSetupManagerHelperImpl) setupManagerHelper).cacheSettingMaps.clear();
    }
    
    private void cleanProperty(String property) {
        Collection<Setting> found = setupDao.find("where property=?", new Object[]{property}, null, null, null, null);
        if (found != null && !found.isEmpty()) {
            for (Setting f : found) {
                setupDao.delete(f);
            }
        }
    }
}
