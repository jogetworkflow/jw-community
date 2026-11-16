package org.joget.apps.app.dao;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.UserviewDefinition;
import org.joget.apps.app.service.AppDevUtil;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.LogUtil;
import org.springframework.beans.factory.annotation.Autowired;

public class UserviewDefinitionDaoImpl extends AbstractAppVersionedObjectDao<UserviewDefinition> implements UserviewDefinitionDao {

    public static final String ENTITY_NAME = "UserviewDefinition";

    private AppDefCache cache;
    
    @Autowired
    AppDefinitionDao appDefinitionDao;

    public AppDefCache getCache() {
        return cache;
    }

    public void setCache(AppDefCache cache) {
        this.cache = cache;
    }
    
    private String getCacheKey(String id, String appId, Long version){
        return DynamicDataSourceManager.getCurrentProfile()+"_"+appId+"_"+version+"_VIEW_"+id;
    }
    
    @Override
    public String getEntityName() {
        return ENTITY_NAME;
    }

    public Collection<UserviewDefinition> getUserviewDefinitionList(String filterString, AppDefinition appDefinition, String sort, Boolean desc, Integer start, Integer rows) {
        String conditions = "";
        List params = new ArrayList();

        if (filterString == null) {
            filterString = "";
        }
        conditions = "and (id like ? or name like ? or description like ?)";
        params.add("%" + filterString + "%");
        params.add("%" + filterString + "%");
        params.add("%" + filterString + "%");

        return this.find(conditions, params.toArray(), appDefinition, sort, desc, start, rows);
    }

    public Long getUserviewDefinitionListCount(String filterString, AppDefinition appDefinition) {
        String conditions = "";
        List params = new ArrayList();

        if (filterString == null) {
            filterString = "";
        }
        conditions = "and (id like ? or name like ? or description like ?)";
        params.add("%" + filterString + "%");
        params.add("%" + filterString + "%");
        params.add("%" + filterString + "%");

        return this.count(conditions, params.toArray(), appDefinition);
    }

    @Override
    public UserviewDefinition loadById(String id, AppDefinition appDefinition) {
        String cacheKey = getCacheKey(id, appDefinition.getAppId(), appDefinition.getVersion());
        UserviewDefinition cachedDef = (UserviewDefinition) cache.getObject(cacheKey, appDefinition);

        if (cachedDef == null) {
            UserviewDefinition uvDef = super.loadById(id, appDefinition);
            if (uvDef != null) {
                boolean shared = prepareForSharedCache(uvDef);
                cache.put(cacheKey, uvDef, appDefinition, shared);
                if (!shared) {
                    cache.loadForSharing(app -> loadById(id, app), appDefinition.getAppId(), appDefinition.getVersion());
                }
            }
            return uvDef;
        } else {
            return cachedDef;
        }
    }

    @Override
    public boolean add(UserviewDefinition object) {
        // save in db
        Date date = new Date();
        object.setDateCreated(date);
        object.setDateModified(date);
        
        boolean result = super.add(object);
        appDefinitionDao.updateDateModified(object.getAppDefinition(), date);

        addToGit(object);

        return result;
    }

    @Override
    public boolean update(UserviewDefinition object) {
        object.setDateModified(new Date());
        boolean result = super.update(object);
        appDefinitionDao.updateDateModified(object.getAppDefinition(), object.getDateModified());

        if (!AppDevUtil.isGitDisabled()) {
            // save json
            String filename = "userviews/" + object.getId() + ".json";
            String json = AppDevUtil.formatJson(object.getJson());
            String commitMessage = "Update userview " + object.getId();
            AppDevUtil.fileSave(object.getAppDefinition(), filename, json, commitMessage);

            // save yaml
            filename = "userviews/" + object.getId() + ".yaml";
            JSONObject jsonObj = new JSONObject(json);
            Map<String, Object> map = jsonObj.toMap();
            String yaml = AppDevUtil.mapToYamlString(map);
            AppDevUtil.fileSave(object.getAppDefinition(), filename, yaml, "");

            // sync app plugins
            AppDevUtil.dirSyncAppPlugins(object.getAppDefinition());
        }
        
        // remove from cache and save in db
        cache.remove(getCacheKey(object.getId(), object.getAppId(), object.getAppVersion()), object.getAppDefinition());
        
        return result;
    }

    @Override
    public boolean delete(String id, AppDefinition appDef) {
        boolean result = false;
        try {
            UserviewDefinition obj = super.loadById(id, appDef);

            if (obj != null) {
                appDef = obj.getAppDefinition();

                // delete obj
                super.delete(getEntityName(), obj);
                appDefinitionDao.updateDateModified(appDef);
                result = true;
                
                cache.remove(getCacheKey(id, appDef.getId(), appDef.getVersion()), appDef);
                
                if (!AppDevUtil.isGitDisabled()) {
                    // delete json
                    String filename = "userviews/" + id + ".json";
                    String commitMessage = "Delete userview " + id;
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

    public static void addToGit(UserviewDefinition userviewDef) {
        if (!AppDevUtil.isGitDisabled()) {
            // save json
            String filename = "userviews/" + userviewDef.getId() + ".json";
            String json = AppDevUtil.formatJson(userviewDef.getJson());
            String commitMessage = "Add userview " + userviewDef.getId();
            AppDevUtil.fileSave(userviewDef.getAppDefinition(), filename, json, commitMessage);

            // save yaml
            filename = "userviews/" + userviewDef.getId() + ".yaml";
            JSONObject jsonObj = new JSONObject(json);
            Map<String, Object> map = jsonObj.toMap();
            String yaml = AppDevUtil.mapToYamlString(map);
            AppDevUtil.fileSave(userviewDef.getAppDefinition(), filename, yaml, "");

            // sync app plugins
            AppDevUtil.dirSyncAppPlugins(userviewDef.getAppDefinition());
        }
    }
}