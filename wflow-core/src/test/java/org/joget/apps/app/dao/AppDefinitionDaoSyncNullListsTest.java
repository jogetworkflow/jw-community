package org.joget.apps.app.dao;

import java.util.ArrayList;
import java.util.Arrays;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.AppResource;
import org.joget.apps.app.model.Message;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * An app definition saved without its child collections (as the git-source import does) must still
 * sync: every missing collection starts empty instead of failing with a NullPointerException.
 */
public class AppDefinitionDaoSyncNullListsTest {

    private static AppDefinition app(String id, Long version) {
        AppDefinition appDef = new AppDefinition();
        appDef.setAppId(id);
        appDef.setVersion(version);
        return appDef;
    }

    @Test
    public void everyMissingCollectionStartsEmpty() {
        AppDefinition appDef = app("imported", 1L);
        AppDefinitionDaoImpl.initMissingCollections(appDef);
        assertNotNull(appDef.getPackageDefinitionList());
        assertNotNull(appDef.getFormDefinitionList());
        assertNotNull(appDef.getDatalistDefinitionList());
        assertNotNull(appDef.getUserviewDefinitionList());
        assertNotNull(appDef.getBuilderDefinitionList());
        assertNotNull(appDef.getEnvironmentVariableList());
        assertNotNull(appDef.getPluginDefaultPropertiesList());
        assertNotNull(appDef.getMessageList());
        assertNotNull(appDef.getResourceList());
    }

    @Test
    public void existingCollectionsAreKept() {
        AppDefinition appDef = app("imported", 1L);
        ArrayList<Message> messages = new ArrayList<Message>();
        appDef.setMessageList(messages);
        AppDefinitionDaoImpl.initMissingCollections(appDef);
        assertSame(messages, appDef.getMessageList());
    }

    @Test
    public void syncIntoADefinitionWithoutListsWorks() {
        AppDefinitionDaoImpl dao = new AppDefinitionDaoImpl();
        AppDefinition target = app("imported", 1L);
        AppDefinition source = app("imported", 2L);
        Message message = new Message();
        AppResource resource = new AppResource();
        source.setMessageList(new ArrayList<Message>(Arrays.asList(message)));
        source.setResourceList(new ArrayList<AppResource>(Arrays.asList(resource)));

        AppDefinitionDaoImpl.initMissingCollections(target);
        dao.syncMessages(target, source);
        dao.syncResources(target, source);
        dao.syncForms(target, source);

        assertEquals(1, target.getMessageList().size());
        assertSame(target, message.getAppDefinition());
        assertEquals(1, target.getResourceList().size());
        // forms are re-read from the app's files on disk, not copied from the source definition
        assertNotNull(target.getFormDefinitionList());
    }
}
