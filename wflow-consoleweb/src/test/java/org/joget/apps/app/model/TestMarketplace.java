package org.joget.apps.app.model;

import org.joget.apps.app.service.MarketplaceUtil;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringJUnitConfig
@ContextConfiguration(locations = {"classpath:testAppsApplicationContext.xml"})
class TestMarketplace {
    
    
    @Test
    void testCompareVersion() {
        //test equals
        assertEquals(0, MarketplaceUtil.compareVersion("9.0.0", "9.0.0"));
        assertEquals(0, MarketplaceUtil.compareVersion("9.0.1", "9.0.1"));
        assertEquals(0, MarketplaceUtil.compareVersion("9.0-SNAPSHOT", "9.0-SNAPSHOT"));
        
        //test having update
        assertEquals(-1, MarketplaceUtil.compareVersion("8.0.0", "9.0.1"));
        assertEquals(-1, MarketplaceUtil.compareVersion("9.0.0", "9.0.1"));
        assertEquals(-1, MarketplaceUtil.compareVersion("9.0.1", "9.1.1"));
        assertEquals(-1, MarketplaceUtil.compareVersion("9.0.1.1", "9.0.2"));
        assertEquals(-1, MarketplaceUtil.compareVersion("9.0-SNAPSHOT", "9.0.0"));
        assertEquals(-1, MarketplaceUtil.compareVersion("9.0-BETA", "9.0.0"));
        assertEquals(-1, MarketplaceUtil.compareVersion("9.0-SNAPSHOT", "9.0-BETA"));
        assertEquals(-1, MarketplaceUtil.compareVersion("9.0-BETA", "9.0-BETA1"));
        assertEquals(-1, MarketplaceUtil.compareVersion("9.0-BETA1", "9.0-BETA2"));
        
        //test latest
        assertEquals(1, MarketplaceUtil.compareVersion("9.0.0", "8.0.1"));
        assertEquals(1, MarketplaceUtil.compareVersion("9.0.1", "9.0.0"));
        assertEquals(1, MarketplaceUtil.compareVersion("9.1.1", "9.1.0"));
        assertEquals(1, MarketplaceUtil.compareVersion("9.0.2", "9.0.1.1"));
        assertEquals(1, MarketplaceUtil.compareVersion("9.0.0", "9.0-SNAPSHOT"));
        assertEquals(1, MarketplaceUtil.compareVersion("9.0.0", "9.0-BETA"));
        assertEquals(1, MarketplaceUtil.compareVersion("9.0-BETA", "9.0-SNAPSHOT"));
        assertEquals(1, MarketplaceUtil.compareVersion("9.0-BETA1", "9.0-BETA"));
        assertEquals(1, MarketplaceUtil.compareVersion("9.0-BETA2", "9.0-BETA1"));
    }
    
}
