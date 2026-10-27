package org.joget.commons.util;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.joget.commons.spring.model.Setting;

public class TestSetupManager extends SetupManager {

    private final ConcurrentMap<String, Setting> settingsByProperty = new ConcurrentHashMap<String, Setting>();

    @Override
    public Setting getSettingByProperty(String property) {
        Setting setting = settingsByProperty.get(property);
        return setting == null ? null : setting.copy();
    }

    @Override
    void cacheSetting(Setting setting) {
        if (setting == null || setting.getProperty() == null) {
            return;
        }
        if (setting.getValue() == null) {
            settingsByProperty.remove(setting.getProperty());
        } else {
            settingsByProperty.put(setting.getProperty(), setting.copy());
        }
    }
}
