package org.joget.apps.app.dao;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import net.sf.ehcache.Element;
import java.util.Map;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.BuilderDefinition;
import org.joget.apps.app.model.CustomBuilder;
import org.joget.apps.app.model.CustomBuilderCallback;
import org.joget.apps.app.service.AppDevUtil;
import org.joget.apps.app.service.CustomBuilderUtil;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.SecurityUtil;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;

public class BuilderDefinitionDaoImpl extends AbstractAppVersionedObjectDao<BuilderDefinition> implements BuilderDefinitionDao  {
    public static final String ENTITY_NAME = "BuilderDefinition";

    @Autowired
    AppDefinitionDao appDefinitionDao;
    
    private AppDefCache cache;

    public AppDefCache getCache() {
        return cache;
    }

    public void setCache(AppDefCache cache) {
        this.cache = cache;
    }
    
    private String getCacheKey(String id, String appId, Long version){
        return DynamicDataSourceManager.getCurrentProfile()+"_"+appId+"_"+version+"_BUILDER_"+id;
    }
    
    @Override
    public String getEntityName() {
        return ENTITY_NAME;
    }
    
    @Override
    public Collection<BuilderDefinition> getBuilderDefinitionList(String type, String filterString, AppDefinition appDefinition, String sort, Boolean desc, Integer start, Integer rows) {
        String conditions = "";
        List params = new ArrayList();
        
        if (type != null) {
            conditions += "and type = ? ";
            params.add(type);
        }

        if (filterString == null) {
            filterString = "";
        }
        conditions += "and (id like ? or name like ? or description like ?)";
        params.add("%" + filterString + "%");
        params.add("%" + filterString + "%");
        params.add("%" + filterString + "%");

        return this.find(conditions, params.toArray(), appDefinition, sort, desc, start, rows);
    }

    @Override
    public Long getBuilderDefinitionListCount(String type, String filterString, AppDefinition appDefinition) {
        String conditions = "";
        List params = new ArrayList();

        if (type != null) {
            conditions += "and type = ? ";
            params.add(type);
        }
        
        if (filterString == null) {
            filterString = "";
        }
        conditions += "and (id like ? or name like ? or description like ?)";
        params.add("%" + filterString + "%");
        params.add("%" + filterString + "%");
        params.add("%" + filterString + "%");

        return this.count(conditions, params.toArray(), appDefinition);
    }
    
    @Override
    public BuilderDefinition loadById(String id, AppDefinition appDefinition) {
        String cacheKey = getCacheKey(id, appDefinition.getAppId(), appDefinition.getVersion());
        
        Element cacheElement = cache.get(cacheKey, appDefinition);
        
        if (cacheElement == null) {
            BuilderDefinition def = super.loadById(id, appDefinition);           
            boolean shared = prepareForSharedCache(def) || def == null;
            cache.put(cacheKey, def, appDefinition, shared); //Store to cache even it is null. It is used by Userview to check for page components design
            if (!shared) {
                cache.loadForSharing(app -> loadById(id, app), appDefinition.getAppId(), appDefinition.getVersion());
            }
            return def;
        }else{
            return (BuilderDefinition) cacheElement.getObjectValue();
        }
    }

    @Override
    public boolean add(BuilderDefinition object) {
        // save in db
        Date date = new Date();
        object.setDateCreated(date);
        object.setDateModified(date);
        
        // remove from cache
        cache.remove(getCacheKey(object.getId(), object.getAppId(), object.getAppVersion()), object.getAppDefinition());
        
        boolean result = super.add(object);
        appDefinitionDao.updateDateModified(object.getAppDefinition(), date);
        
        CustomBuilder builder = CustomBuilderUtil.getBuilder(object.getType());
        if (builder instanceof CustomBuilderCallback) {
            ((CustomBuilderCallback) builder).addDefinition(object);
        }
        
        addToGit(object);

        return result;
    }

    @Override
    public boolean update(BuilderDefinition object) {
        // save in db
        object.setDateModified(new Date());
        boolean result = super.update(object);
        appDefinitionDao.updateDateModified(object.getAppDefinition(), object.getDateModified());

        CustomBuilder builder = CustomBuilderUtil.getBuilder(object.getType());
        if (builder instanceof CustomBuilderCallback) {
            ((CustomBuilderCallback) builder).updateDefinition(object);
        }
        
        if (!AppDevUtil.isGitDisabled()) {
            // save json
            String type = SecurityUtil.validateStringInput(object.getType());
            String id = SecurityUtil.validateStringInput(object.getId());
            String filename = "builder/" + type + "/" + id + ".json";
            String json = AppDevUtil.formatJson(object.getJson());
            String commitMessage = "Update " + type + " " + id;
            AppDevUtil.fileSave(object.getAppDefinition(), filename, json, commitMessage);

            // save yaml
            filename = "builder/" + type + "/" + id + ".yaml";
            JSONObject jsonObj = new JSONObject(json);
            Map<String, Object> map = jsonObj.toMap();
            String yaml  = AppDevUtil.mapToYamlString(map);
            AppDevUtil.fileSave(object.getAppDefinition(), filename, yaml, "");

            // sync app plugins
            AppDevUtil.dirSyncAppPlugins(object.getAppDefinition());
        }
        
        // remove from cache
        cache.remove(getCacheKey(object.getId(), object.getAppId(), object.getAppVersion()), object.getAppDefinition());
        return result;
    }
    
    @Override
    public boolean delete(String id, AppDefinition appDef) {
        BuilderDefinition obj = super.loadById(id, appDef);
        return delete(obj);
    }

    /**
     * Delete the object directly without another load. This is needed to delete an object from a collection using find. Else, it will 
     * causing session EntityExistsException when delete by id.
     * 
     * @param obj
     * @return 
     */
    @Override
    public boolean delete(BuilderDefinition obj) {
        boolean result = false;
        try {
            if (obj != null) {
                String id = obj.getId();
                AppDefinition appDef = obj.getAppDefinition();

                // delete obj
                Collection<BuilderDefinition> builderDefs = appDef.getBuilderDefinitionList();
                for (BuilderDefinition b : builderDefs) {
                    // same object in memory, don't to do anything
                    if (obj == b) {
                        break;
                    }
                    // get updated definition object because appDefinitionDao.updateDateModified() calls session.refresh()
                    // which will instantiate new objects for all definitions in appDef.
                    if (id.equals(b.getId())) {
                        obj = b;
                        break;
                    }
                }
                builderDefs.remove(obj);
                super.delete(getEntityName(), obj);
                appDefinitionDao.updateDateModified(appDef);
                result = true;
                
                CustomBuilder builder = CustomBuilderUtil.getBuilder(obj.getType());
                if (builder instanceof CustomBuilderCallback) {
                    ((CustomBuilderCallback) builder).deleteDefinition(obj);
                }
                
                cache.remove(getCacheKey(id, appDef.getId(), appDef.getVersion()), appDef);
                
                if (!AppDevUtil.isGitDisabled()) {
                    // remove json
                    String filename = "builder/" + obj.getType() + "/" + id + ".json";
                    String commitMessage = "Delete " + obj.getType() + " " + id;
                    AppDevUtil.fileDelete(appDef, filename, commitMessage);

                    // sync app plugins
                    AppDevUtil.dirSyncAppPlugins(appDef);
                }
            }
        } catch (Exception e) {
            LogUtil.error(getClass().getName(), e, "");
        }
        return result;
    }

    /**
     * Saves the builder definition JSON and its YAML copy to the git working copy and syncs app
     * plugins. Used by {@link #add} and by the app import flow, which persists definitions via a
     * single cascading save instead of calling {@link #add} per definition. Note: this does not
     * invoke the {@link CustomBuilderCallback}; callers that bypass {@link #add} must invoke the
     * callback before calling this method, as {@link #add} does, because the callback may change
     * the id or json that is written.
     * @param builderDef
     */
    public static void addToGit(BuilderDefinition builderDef) {
        if (!AppDevUtil.isGitDisabled()) {
            // save json
            String filename = "builder/" + builderDef.getType() + "/" + builderDef.getId() + ".json";
            String json = AppDevUtil.formatJson(builderDef.getJson());
            String commitMessage = "Add " + builderDef.getType() + " " + builderDef.getId();
            AppDevUtil.fileSave(builderDef.getAppDefinition(), filename, json, commitMessage);

            // save yaml
            filename = "builder/" + builderDef.getType() + "/" + builderDef.getId() + ".yaml";
            JSONObject jsonObj = new JSONObject(json);
            Map<String, Object> map = jsonObj.toMap();
            String yaml  = AppDevUtil.mapToYamlString(map);
            AppDevUtil.fileSave(builderDef.getAppDefinition(), filename, yaml, "");

            // sync app plugins
            AppDevUtil.dirSyncAppPlugins(builderDef.getAppDefinition());
        }
    }
}
