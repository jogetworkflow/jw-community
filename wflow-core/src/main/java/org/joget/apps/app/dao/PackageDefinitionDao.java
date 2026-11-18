package org.joget.apps.app.dao;

import java.util.Collection;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.PackageActivityForm;
import org.joget.apps.app.model.PackageActivityPlugin;
import org.joget.apps.app.model.PackageDefinition;
import org.joget.apps.app.model.PackageParticipant;

/**
 * DAO to load/store PackageDefinition objects
 */
public interface PackageDefinitionDao extends VersionedObjectDao<PackageDefinition> {

    /**
     * Loads the package definition for a specific app version
     * @param appId
     * @param appVersion
     * @return
     */
    PackageDefinition loadAppPackageDefinition(String appId, Long appVersion);

    /**
     * Loads the package definition based on a process definition ID
     * @param packageId
     * @param packageVersion
     * @return
     */
    PackageDefinition loadPackageDefinition(String packageId, Long packageVersion);

    /**
     * Loads the package definition based on a process definition ID
     * @param packageVersion
     * @param processDefId
     * @return
     */
    PackageDefinition loadPackageDefinitionByProcess(String packageId, Long packageVersion, String processDefId);

    /**
     * Create package definition for an app
     * @param appDef
     * @param packageVersion
     * @return
     */
    PackageDefinition createPackageDefinition(AppDefinition appDef, Long packageVersion);

    /**
     * Create the package definition a mapping needs when its app has none: on the newest deployed
     * process version that the app version's own interrupted saves recorded, or on the app's version
     * when nothing is deployed for the app's package. Never on a version another app version's
     * package definition is on.
     * @param appDef
     * @return
     * @throws IllegalStateException when something is deployed and no interrupted save of this app
     *      version recorded a deployed version: its process design has to be saved again first
     */
    PackageDefinition createPackageDefinitionForMapping(AppDefinition appDef);

    /**
     * Update the package version for a package definition
     * @param packageDef
     * @param packageVersion
     * @return
     */
    PackageDefinition updatePackageDefinitionVersion(PackageDefinition packageDef, Long packageVersion);

    /**
     * Link an app to a process version, moving its package definition or creating one when it has
     * none. For a caller with no session of its own, such as a background thread: the app is read
     * and written in one transaction, so nothing read earlier has to be attached to that session.
     * @param appId
     * @param appVersion
     * @param packageVersion
     * @return
     */
    PackageDefinition linkPackageVersion(String appId, Long appVersion, Long packageVersion);

    /**
     * Add a form/URL mapping to an activity
     * @param appId
     * @param appVersion
     * @param activityForm
     */
    void addAppActivityForm(String appId, Long appVersion, PackageActivityForm activityForm);

    /**
     * Add a form/URL mapping to the given in-memory package definition without persisting it.
     * Lets callers (e.g. app import) batch many mappings and persist the package definition
     * once via a single cascading {@link #saveOrUpdate}, instead of one save per mapping.
     * @param packageDef the package definition to modify; created if {@code null}
     * @param appId
     * @param appVersion
     * @param activityForm
     */
    void addAppActivityForm(PackageDefinition packageDef, String appId, Long appVersion, PackageActivityForm activityForm);

    /**
     * Remove a form/URL mapping from an activity
     * @param appId
     * @param appVersion
     * @param processDefId
     * @param activityDefId
     */
    void removeAppActivityForm(String appId, Long appVersion, String processDefId, String activityDefId);

    /**
     * Add a plugin mapping to an activity
     * @param appId
     * @param appVersion
     * @param activityPlugin
     */
    void addAppActivityPlugin(String appId, Long appVersion, PackageActivityPlugin activityPlugin);

    /**
     * Add a plugin mapping to the given in-memory package definition without persisting it.
     * Lets callers (e.g. app import) batch many mappings and persist the package definition
     * once via a single cascading {@link #saveOrUpdate}, instead of one save per mapping.
     * @param packageDef the package definition to modify; created if {@code null}
     * @param appId
     * @param appVersion
     * @param activityPlugin
     */
    void addAppActivityPlugin(PackageDefinition packageDef, String appId, Long appVersion, PackageActivityPlugin activityPlugin);

    /**
     * Remove a plugin mapping from an activity
     * @param appId
     * @param appVersion
     * @param processDefId
     * @param activityDefId
     */
    void removeAppActivityPlugin(String appId, Long appVersion, String processDefId, String activityDefId);

    /**
     * Add a participant mapping
     * @param appId
     * @param appVersion
     * @param participant
     */
    void addAppParticipant(String appId, Long appVersion, PackageParticipant participant);

    /**
     * Add a participant mapping to the given in-memory package definition without persisting it.
     * Lets callers (e.g. app import) batch many mappings and persist the package definition
     * once via a single cascading {@link #saveOrUpdate}, instead of one save per mapping.
     * @param packageDef the package definition to modify; created if {@code null}
     * @param appId
     * @param appVersion
     * @param participant
     */
    void addAppParticipant(PackageDefinition packageDef, String appId, Long appVersion, PackageParticipant participant);

    /**
     * Remove a participant mapping
     * @param appId
     * @param appVersion
     * @param processDefId
     * @param participantId
     */
    void removeAppParticipant(String appId, Long appVersion, String processDefId, String participantId);
    
    /**
     * Get all package versions in used
     * @param packageId
     * @return
     */
    Collection<Long> getPackageVersions(String packageId);
    
    /**
     * Get AppDefinition by package id and version
     * @param packageId
     * @param packageVersion
     * @return
     */
    AppDefinition getAppDefinitionByPackage(String packageId, Long packageVersion);

    /**
     * Merge an existing package definition
     * @param packageDef 
     */
    public void merge(PackageDefinition packageDef);    

}
