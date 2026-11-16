package org.joget.apps.app.model;

import java.util.Collection;
import org.hibernate.Hibernate;
import org.hibernate.collection.internal.AbstractPersistentCollection;
import org.simpleframework.xml.Element;
import org.simpleframework.xml.ElementList;
import org.simpleframework.xml.Path;
import org.simpleframework.xml.Root;

/**
 * Metadata definition for an App. An App that consists of a workflow package, forms, lists, userviews.
 */
@Root
public class AppDefinition extends AbstractVersionedObject {

    @Path("packageDefinitionList")
    @ElementList(required = false,inline=true)
    private Collection<PackageDefinition> packageDefinitionList;

    @Path("formDefinitionList")
    @ElementList(required = false,inline=true)
    private Collection<FormDefinition> formDefinitionList;

    @Path("userviewDefinitionList")
    @ElementList(required = false,inline=true)
    private Collection<UserviewDefinition> userviewDefinitionList;

    @Path("datalistDefinitionList")
    @ElementList(required = false,inline=true)
    private Collection<DatalistDefinition> datalistDefinitionList;

    @Path("builderDefinitionList")
    @ElementList(required = false,inline=true)
    private Collection<BuilderDefinition> builderDefinitionList;

    @Path("pluginDefaultPropertiesList")
    @ElementList(required = false,inline=true)
    private Collection<PluginDefaultProperties> pluginDefaultPropertiesList;

    @Path("environmentVariableList")
    @ElementList(required = false,inline=true)
    private Collection<EnvironmentVariable> environmentVariableList;

    @Path("messageList")
    @ElementList(required = false,inline=true)
    private Collection<Message> messageList;
    
    @Path("resourceList")
    @ElementList(required = false,inline=true)
    private Collection<AppResource> resourceList;
    
    private Boolean published;
    @Element(required = false)
    private String license;
    @Element(required = false)
    private String description;
    @Element(required = false)
    private String meta;

    /**
     * For an App, the package ID is equivalent to the ID.
     * @return
     */
    @Override
    public String getAppId() {
        return getId();
    }

    @Override
    public void setAppId(String id) {
        super.setAppId(id);
        setId(id);
    }

    /**
     * Convenience method to return the first package definition for this app.
     * @return null if there is none defined.
     */
    public PackageDefinition getPackageDefinition() {
        PackageDefinition packageDef = null;
        Collection<PackageDefinition> list = getPackageDefinitionList();
        if (list != null && !list.isEmpty()) {
            packageDef = list.iterator().next();
        }
        return packageDef;
    }

    /**
     * The lists below are lazy, and one AppDefinition can be read by many threads at once: it is
     * reachable from the definitions cached in {@link org.joget.apps.app.dao.AppDefCache}.
     * Hibernate collections are not safe to load from several threads at once (concurrent first
     * reads fail, or corrupt the session they load through and leak its connection), so a list is
     * loaded under this instance's lock, one thread at a time per AppDefinition. Once loaded, it is
     * read without the lock: {@link #loadedLists} records, after the load, which list instances are
     * loaded, and a getter that finds its list there returns it as it is. So a slow first load (a big
     * app, a stalled database) holds up only the readers of lists that are not loaded yet.
     * Hibernate itself reads and writes the fields directly ({@code access="field"} in
     * AppDefinition.hbm.xml), so flushing never loads them through here.
     * <p>
     * The load takes a connection while it holds the lock. When the pool is exhausted, the other
     * threads that need a list of this instance not loaded yet wait for the lock, then for a
     * connection, one after another; the pool's wait timeout bounds each.
     * </p>
     */
    private static final int PACKAGES = 0, FORMS = 1, DATALISTS = 2, USERVIEWS = 3, BUILDERS = 4,
            ENVIRONMENT_VARIABLES = 5, PLUGIN_DEFAULT_PROPERTIES = 6, MESSAGES = 7, RESOURCES = 8;

    /**
     * The list instances loaded under the lock, one slot per list, published by replacing the whole
     * array after the load: a thread that finds its list here also sees it loaded. A list that is
     * replaced later (a setter, a refresh) is not here until it is loaded under the lock in turn.
     * Not persisted, not written to XML.
     */
    private transient volatile Collection<?>[] loadedLists;

    /**
     * True if the list can be returned without the lock: it is not a Hibernate collection (nothing
     * to load), or this very instance was loaded under the lock.
     */
    private static boolean isReadable(Collection<?> list, Collection<?>[] loaded, int slot) {
        return !(list instanceof AbstractPersistentCollection) || (loaded != null && loaded[slot] == list);
    }

    /**
     * Loads the list, under the lock, and records this instance as loaded.
     */
    private void publishLoaded(Collection<?> list, int slot) {
        Collection<?>[] loaded = loadedLists;
        if (list instanceof AbstractPersistentCollection && (loaded == null || loaded[slot] != list)) {
            Collection<?>[] next = loaded == null ? new Collection<?>[RESOURCES + 1] : loaded.clone();
            next[slot] = list;
            loadedLists = next;
        }
    }

    private <C extends Collection<?>> C load(C collection, int slot) {
        if (collection instanceof AbstractPersistentCollection && !Hibernate.isInitialized(collection)) {
            Hibernate.initialize(collection);
        }
        publishLoaded(collection, slot);
        return collection;
    }

    /**
     * A copy of this app's own fields, without its lists, to write XML from: the XML writers set
     * on the copy the lists and dates they want, so the app itself, which other threads may be
     * reading, never changes. Add a new field here too.
     * @return the copy
     */
    public AppDefinition copyForXml() {
        AppDefinition copy = new AppDefinition();
        copyVersionedFieldsTo(copy);
        copy.published = published;
        copy.license = license;
        copy.description = description;
        copy.meta = meta;
        return copy;
    }

    public Collection<PackageDefinition> getPackageDefinitionList() {
        Collection<?>[] loaded = loadedLists;
        Collection<PackageDefinition> list = packageDefinitionList;
        if (isReadable(list, loaded, PACKAGES)) {
            return list;
        }
        synchronized (this) {
            return load(packageDefinitionList, PACKAGES);
        }
    }

    public void setPackageDefinitionList(Collection<PackageDefinition> packageDefinitionList) {
        this.packageDefinitionList = packageDefinitionList;
    }

    public Collection<DatalistDefinition> getDatalistDefinitionList() {
        Collection<?>[] loaded = loadedLists;
        Collection<DatalistDefinition> list = datalistDefinitionList;
        if (isReadable(list, loaded, DATALISTS)) {
            return list;
        }
        synchronized (this) {
            return load(datalistDefinitionList, DATALISTS);
        }
    }

    public void setDatalistDefinitionList(Collection<DatalistDefinition> datalistDefinitionList) {
        this.datalistDefinitionList = datalistDefinitionList;
    }

    public Collection<FormDefinition> getFormDefinitionList() {
        Collection<?>[] loaded = loadedLists;
        Collection<FormDefinition> list = formDefinitionList;
        if (isReadable(list, loaded, FORMS)) {
            return list;
        }
        synchronized (this) {
            return load(formDefinitionList, FORMS);
        }
    }

    public void setFormDefinitionList(Collection<FormDefinition> formDefinitionList) {
        this.formDefinitionList = formDefinitionList;
    }

    public Collection<EnvironmentVariable> getEnvironmentVariableList() {
        Collection<?>[] loaded = loadedLists;
        Collection<EnvironmentVariable> list = environmentVariableList;
        if (isReadable(list, loaded, ENVIRONMENT_VARIABLES)) {
            return list;
        }
        synchronized (this) {
            return load(environmentVariableList, ENVIRONMENT_VARIABLES);
        }
    }

    public void setEnvironmentVariableList(Collection<EnvironmentVariable> environmentVariableList) {
        this.environmentVariableList = environmentVariableList;
    }

    public Collection<Message> getMessageList() {
        Collection<?>[] loaded = loadedLists;
        Collection<Message> list = messageList;
        if (isReadable(list, loaded, MESSAGES)) {
            return list;
        }
        synchronized (this) {
            return load(messageList, MESSAGES);
        }
    }

    public void setMessageList(Collection<Message> messageList) {
        this.messageList = messageList;
    }
    
    public Collection<AppResource> getResourceList() {
        Collection<?>[] loaded = loadedLists;
        Collection<AppResource> list = resourceList;
        if (isReadable(list, loaded, RESOURCES)) {
            return list;
        }
        synchronized (this) {
            return load(resourceList, RESOURCES);
        }
    }

    public void setResourceList(Collection<AppResource> resourceList) {
        this.resourceList = resourceList;
    }

    public Collection<PluginDefaultProperties> getPluginDefaultPropertiesList() {
        Collection<?>[] loaded = loadedLists;
        Collection<PluginDefaultProperties> list = pluginDefaultPropertiesList;
        if (isReadable(list, loaded, PLUGIN_DEFAULT_PROPERTIES)) {
            return list;
        }
        synchronized (this) {
            return load(pluginDefaultPropertiesList, PLUGIN_DEFAULT_PROPERTIES);
        }
    }

    public void setPluginDefaultPropertiesList(Collection<PluginDefaultProperties> pluginDefaultPropertiesList) {
        this.pluginDefaultPropertiesList = pluginDefaultPropertiesList;
    }

    public Collection<UserviewDefinition> getUserviewDefinitionList() {
        Collection<?>[] loaded = loadedLists;
        Collection<UserviewDefinition> list = userviewDefinitionList;
        if (isReadable(list, loaded, USERVIEWS)) {
            return list;
        }
        synchronized (this) {
            return load(userviewDefinitionList, USERVIEWS);
        }
    }

    public void setUserviewDefinitionList(Collection<UserviewDefinition> userviewDefinitionList) {
        this.userviewDefinitionList = userviewDefinitionList;
    }
    
    public Collection<BuilderDefinition> getBuilderDefinitionList() {
        Collection<?>[] loaded = loadedLists;
        Collection<BuilderDefinition> list = builderDefinitionList;
        if (isReadable(list, loaded, BUILDERS)) {
            return list;
        }
        synchronized (this) {
            return load(builderDefinitionList, BUILDERS);
        }
    }

    public void setBuilderDefinitionList(Collection<BuilderDefinition> builderDefinitionList) {
        this.builderDefinitionList = builderDefinitionList;
    }

    public boolean isPublished() {
        if (published == null) {
            return false;
        }
        return published;
    }

    public void setPublished(Boolean published) {
        this.published = published;
    }

    public String getLicense() {
        return license;
    }

    public void setLicense(String license) {
        this.license = license;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getMeta() {
        return meta;
    }

    public void setMeta(String meta) {
        this.meta = meta;
    }

    @Override
    public String toString() {
        return "{" + "id=" + getId() + ", version=" + getVersion() + ", published=" + published + '}';
    }
}
