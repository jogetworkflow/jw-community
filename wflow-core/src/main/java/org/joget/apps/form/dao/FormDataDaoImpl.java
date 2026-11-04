package org.joget.apps.form.dao;

import org.hibernate.type.TextType;
import org.joget.apps.form.model.Form;
import org.joget.apps.form.service.FormUtil;
import org.joget.apps.form.model.FormRow;
import org.joget.apps.form.model.FormRowSet;
import org.joget.commons.util.SetupManager;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import javax.xml.transform.TransformerException;
import net.sf.ehcache.Cache;
import org.apache.commons.collections.map.LRUMap;
import org.hibernate.SessionFactory;
import org.hibernate.HibernateException;
import org.hibernate.InvalidMappingException;
import org.hibernate.ObjectNotFoundException;
import org.hibernate.query.Query;
import org.hibernate.Session;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.Configuration;
import org.hibernate.cfg.Environment;
import org.hibernate.mapping.Component;
import org.hibernate.mapping.PersistentClass;
import org.hibernate.mapping.Property;
import org.hibernate.service.ServiceRegistry;
import org.hibernate.tool.hbm2ddl.SchemaExport;
import org.hibernate.tool.hbm2ddl.SchemaUpdate;
import org.hibernate.tool.schema.TargetType;
import org.joget.apps.app.dao.BuilderDefinitionDao;
import org.joget.apps.app.dao.FormDefinitionDao;
import org.joget.apps.app.model.BuilderDefinition;
import org.joget.apps.app.model.FormDefinition;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.form.model.AbstractSubForm;
import org.joget.apps.form.model.FormColumnCache;
import org.joget.apps.form.model.FormContainer;
import org.joget.apps.form.service.CustomFormDataTableUtil;
import org.joget.apps.form.service.FormService;
import org.joget.commons.util.DynamicDataSourceManager;
import static org.joget.commons.util.DynamicDataSourceManager.getProperties;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.PluginThread;
import org.joget.commons.util.StringUtil;
import org.json.JSONObject;
import org.springframework.orm.ObjectRetrievalFailureException;
import org.springframework.orm.hibernate5.support.HibernateDaoSupport;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 *
 */
public class FormDataDaoImpl extends HibernateDaoSupport implements FormDataDao {

    public static final String FORM_MAPPING_DIRECTORY = "app_forms";
    /**
     * Makes Hibernate read JDBC metadata for the tables it is actually migrating, instead of the
     * whole database catalog.
     *
     * <p>Every form schema change runs {@link #internalUpdateSchema}, and Hibernate's DEFAULT
     * strategy for that (<code>grouped</code>) loads the column metadata of EVERY table in the
     * schema before it can decide whether one form table needs a new column. On SQL Server that
     * single call is the <code>DECLARE @mssqljdbc_temp_sp_columns_result ...</code> statement in
     * #2253: measured at 46,678 rows and ~3.9 s per call against a 46,679-column database, to add
     * one column to a 12-column table. The cost is a function of the customer's whole schema and
     * has nothing to do with the form being changed, which is why it is ~1 s in a test environment
     * and ~17 s in production.
     *
     * <p><code>individually</code> looks up only the tables being migrated — one form table here —
     * so the cost stops scaling with the rest of the database.
     *
     * <p>Declared as a literal rather than Hibernate's own constant on purpose: it lives on
     * <code>AvailableSettings</code> in Hibernate 5.6 (DX8) but on <code>SchemaToolingSettings</code>
     * in 6.6 (DX9), and this class has to compile on both for the DX8 -> DX9 forward merge. The
     * property name itself is identical in both versions.
     *
     * @see <a href="https://gitlab.joget.org/joget/jw-community/-/issues/2253">#2253</a>
     */
    public static final String HBM2DDL_JDBC_METADATA_EXTRACTION_STRATEGY = "hibernate.hbm2ddl.jdbc_metadata_extraction_strategy";

    public static final String FORM_PREFIX_ENTITY = "FormRow_";
    public static final String FORM_PREFIX_TABLE_NAME = "app_fd_";
    public static final String FORM_PROPERTY_TABLE_NAME = "tableName";
    public static final String WORKFLOW_ASSIGNMENT = "WORKFLOW_ASSIGNMENT";
    public static final String FORM_PREFIX_COLUMN = "c_";
    public static final int ACTION_TYPE_LOAD = 0;
    public static final int ACTION_TYPE_STORE = 1;
    
    private FormDefinitionDao formDefinitionDao;
    private BuilderDefinitionDao builderDefinitionDao;
    private FormService formService;
    private FormColumnCache formColumnCache;
    private Cache formSessionFactoryCache;
    private Cache joinFormSessionFactoryCache;
    private Cache formPersistentClassCache;
    
    private static final Document formRowDocument;
    static {
        InputStream is = null;
        try {
            is = Form.class.getResourceAsStream("/org/joget/apps/form/model/FormRow.hbm.xml");
            formRowDocument = XMLUtil.loadDocument(is);
        } catch (Exception e) {
            throw new HibernateException("Unable to load FormRow.hbm.xml", e);
        } finally {
            if (is != null) {
                try {
                    is.close();
                } catch (IOException ex) {
                }
            }
        }
    }
       
    private static Set<String> cacheInProgress = new HashSet<String>();
    
    public FormDefinitionDao getFormDefinitionDao() {
        return formDefinitionDao;
    }

    public void setFormDefinitionDao(FormDefinitionDao formDefinitionDao) {
        this.formDefinitionDao = formDefinitionDao;
    }

    public BuilderDefinitionDao getBuilderDefinitionDao() {
        return builderDefinitionDao;
    }

    public void setBuilderDefinitionDao(BuilderDefinitionDao builderDefinitionDao) {
        this.builderDefinitionDao = builderDefinitionDao;
    }

    public FormService getFormService() {
        return formService;
    }

    public void setFormService(FormService formService) {
        this.formService = formService;
    }

    public FormColumnCache getFormColumnCache() {
        return formColumnCache;
    }

    public void setFormColumnCache(FormColumnCache formColumnCache) {
        this.formColumnCache = formColumnCache;
    }

    public Cache getFormSessionFactoryCache() {
        return formSessionFactoryCache;
    }

    public void setFormSessionFactoryCache(Cache formSessionFactoryCache) {
        this.formSessionFactoryCache = formSessionFactoryCache;
        org.joget.commons.util.ManagedCacheRegistry.registerReadSensitive(formSessionFactoryCache);
    }

    public Cache getJoinFormSessionFactoryCache() {
        return joinFormSessionFactoryCache;
    }

    public void setJoinFormSessionFactoryCache(Cache joinFormSessionFactoryCache) {
        this.joinFormSessionFactoryCache = joinFormSessionFactoryCache;
        org.joget.commons.util.ManagedCacheRegistry.registerReadSensitive(joinFormSessionFactoryCache);
    }

    public Cache getFormPersistentClassCache() {
        return formPersistentClassCache;
    }

    public void setFormPersistentClassCache(Cache formPersistentClassCache) {
        this.formPersistentClassCache = formPersistentClassCache;
        org.joget.commons.util.ManagedCacheRegistry.registerReadSensitive(formPersistentClassCache);
    }

    /**
     * Loads a data row for a form based on the primary key
     * @param form
     * @param primaryKey
     * @return null if the row does not exist
     */
    @Override
    public FormRow load(Form form, String primaryKey) {
        String entityName = getFormEntityName(form);
        String tableName = getFormTableName(form);
        return internalLoad(entityName, tableName, primaryKey);
    }
    
    /**
     * Loads a data row for a form based on the primary key
     * @param formDefId
     * @param tableName
     * @param primaryKey
     * @return null if the row does not exist
     */
    @Override
    public FormRow load(String formDefId, String tableName, String primaryKey) {
        String entityName = getFormEntityName(formDefId);
        tableName = getFormTableName(formDefId, tableName);
        return internalLoad(entityName, tableName, primaryKey);
    }

    /**
     * Loads a data row for a form based on the primary key. 
     * This method is transactional (since v5), but retains the method name for backward compatibility reasons.
     * @param form
     * @param primaryKey
     * @return 
     */
    @Override
    public FormRow loadWithoutTransaction(Form form, String primaryKey) {
        String entityName = getFormEntityName(form);
        String tableName = getFormTableName(form);
        return internalLoad(entityName, tableName, primaryKey);
    }
    
    /**
     * Loads a data row for a form based on the primary key. 
     * This method is transactional (since v5), but retains the method name for backward compatibility reasons.
     * @param formDefId
     * @param tableName
     * @param primaryKey
     * @return 
     */
    @Override
    public FormRow loadWithoutTransaction(String formDefId, String tableName, String primaryKey) {
        String entityName = getFormEntityName(formDefId);
        tableName = getFormTableName(formDefId, tableName);
        return internalLoad(entityName, tableName, primaryKey);
    }

    /**
     * Loads a data row for an entity and table based on the primary key
     * @param entityName
     * @param tableName
     * @param primaryKey
     * @return null if the row does not exist
     */
    protected FormRow internalLoad(String entityName, String tableName, String primaryKey) {
        // get hibernate session
        Session session = getHibernateSession(entityName, tableName, null, ACTION_TYPE_LOAD);
        
        // load by primary key
        FormRow row = null;
        try {
            row = (FormRow) session.load(tableName, primaryKey);
        } catch (ObjectRetrievalFailureException e) {
            // not found, ignore
        } catch (ObjectNotFoundException e) {
            // not found, ignore
        } finally {
            closeSession(session);
        }
        return row;
    }

    /**
     * Loads a data row for a table based on the primary key
     * @param tableName
     * @param columnName is not used
     * @param primaryKey
     * @return null if the row does not exist
     */
    @Override
    public FormRow loadByTableNameAndColumnName(String tableName, String columnName, String primaryKey) {
        if (!tableName.startsWith(FORM_PREFIX_TABLE_NAME)) {
            tableName = FormDataDaoImpl.FORM_PREFIX_TABLE_NAME + tableName;
        }
        
        return internalLoad(tableName, tableName, primaryKey);
    }

    /**
     * Query to find a list of matching form rows.
     * @param formDefId
     * @param tableName
     * @param condition
     * @param params
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @return 
     */
    @Override
    public FormRowSet find(String formDefId, String tableName, final String condition, final Object[] params, final String sort, final Boolean desc, final Integer start, final Integer rows) {
        final String entityName = getFormEntityName(formDefId);
        final String newTableName = getFormTableName(formDefId, tableName);

        return internalFind(entityName, newTableName, condition, params, sort, desc, start, rows);
    }
    
    /**
     * Query to find a list of matching form rows.
     * @param form
     * @param condition
     * @param params
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @return
     */
    @Override
    public FormRowSet find(Form form, final String condition, final Object[] params, final String sort, final Boolean desc, final Integer start, final Integer rows) {
        final String entityName = getFormEntityName(form);
        final String tableName = getFormTableName(form);

        return internalFind(entityName, tableName, condition, params, sort, desc, start, rows);
    }
    
    /**
     * Query to find a list of matching form rows.
     * @param entityName
     * @param tableName
     * @param condition
     * @param params
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @return
     */
    protected FormRowSet internalFind(final String entityName, final String tableName, final String condition, final Object[] params, final String sort, final Boolean desc, final Integer start, final Integer rows) {
        // get hibernate template
        Session session = getHibernateSession(tableName, tableName, null, ACTION_TYPE_LOAD);

        try {
            String query = "SELECT e FROM " + tableName + " e ";
            if (condition != null) {
                String newCondition = StringUtil.replaceOrdinalParameters(condition, params);
                query += newCondition;
            }

            if ((sort != null && !sort.trim().isEmpty()) && !query.toLowerCase().contains("order by")) {
                // Security (R4): validate caller-supplied sort to a bare property ref; else omit ORDER BY.
                String sortProperty = (sort != null && sort.matches("[a-zA-Z0-9_]+")) ? sort : null; // Security (R4): form field id (digit-leading allowed) mapped to a customProperties column
                if (sortProperty != null) {
                    if (!FormUtil.PROPERTY_ID.equals(sortProperty) && !FormUtil.PROPERTY_DATE_CREATED.equals(sortProperty) && !FormUtil.PROPERTY_DATE_MODIFIED.equals(sortProperty)
                             && !FormUtil.PROPERTY_CREATED_BY.equals(sortProperty)  && !FormUtil.PROPERTY_CREATED_BY_NAME.equals(sortProperty)
                             && !FormUtil.PROPERTY_MODIFIED_BY.equals(sortProperty)  && !FormUtil.PROPERTY_MODIFIED_BY_NAME.equals(sortProperty)) {
                        sortProperty = FormUtil.PROPERTY_CUSTOM_PROPERTIES + "." + sortProperty;
                    }
                    query += " ORDER BY e." + sortProperty;

                    if (desc) {
                        query += " DESC";
                    }
                }
            }
            Query q = session.createQuery(processQuery(query));

            int s = (start == null) ? 0 : start;
            q.setFirstResult(s);

            if (rows != null && rows > 0) {
                q.setMaxResults(rows);
            }

            if (params != null) {
                int i = 1;
                for (Object param : params) {
                    q.setParameter(i, param, TextType.INSTANCE);
                    i++;
                }
            }

            Collection result = q.list();

            FormRowSet rowSet = new FormRowSet();
            rowSet.addAll(result);
            return rowSet;
        } finally {
            closeSession(session);
        }
    }

    /**
     * Query total row count for a form.
     * @param formDefId
     * @param tableName
     * @param condition
     * @param params
     * @return 
     */
    @Override
    public Long count(String formDefId, String tableName, final String condition, final Object[] params) {

        final String entityName = getFormEntityName(formDefId);
        final String newTableName = getFormTableName(formDefId, tableName);

        return internalCount(entityName, newTableName, condition, params);
    }
    
    /**
     * Query total row count for a form.
     * @param form
     * @param condition
     * @param params
     * @return
     */
    @Override
    public Long count(Form form, final String condition, final Object[] params) {

        final String entityName = getFormEntityName(form);
        final String tableName = getFormTableName(form);

        return internalCount(entityName, tableName, condition, params);
    }
    
    /**
     * Query total row count for a form.
     * @param entityName
     * @param tableName
     * @param condition
     * @param params
     * @return
     */
    protected Long internalCount(final String entityName, final String tableName, final String condition, final Object[] params) {
        // get hibernate template
        Session session = getHibernateSession(tableName, tableName, null, ACTION_TYPE_LOAD);
        try {
            String newCondition = StringUtil.replaceOrdinalParameters(condition, params);
            Query q = session.createQuery(processQuery("SELECT COUNT(*) FROM " + tableName + " e " + newCondition));

            if (params != null) {
                int i = 1;
                for (Object param : params) {
                    q.setParameter(i, param, TextType.INSTANCE);
                    i++;
                }
            }

            return ((Long) q.iterate().next());
        } finally {
            closeSession(session);
        }
    }

    /**
     * Query to find find primary key based on a field name and it's value.
     * @param form
     * @param fieldName
     * @param value
     * @return
     */
    @Override
    public String findPrimaryKey(Form form, final String fieldName, final String value) {
        final String entityName = getFormEntityName(form);
        final String tableName = getFormTableName(form);

        return internalFindPrimaryKey(entityName, tableName, fieldName, value);
    }
    
    /**
     * Query to find find primary key based on a field name and it's value.
     * @param formDefId
     * @param tableName
     * @param fieldName
     * @param value
     * @return
     */
    @Override
    public String findPrimaryKey(String formDefId, String tableName, final String fieldName, final String value) {
        final String entityName = getFormEntityName(formDefId);
        final String newTableName = getFormTableName(formDefId, tableName);

        return internalFindPrimaryKey(entityName, newTableName, fieldName, value);
    }
    
    /**
     * Query to find find primary key based on a field name and it's value.
     * @param entityName
     * @param tableName
     * @param fieldName
     * @param value
     * @return
     */
    protected String internalFindPrimaryKey(final String entityName, final String tableName, final String fieldName, final String value) {
        // get hibernate template
        Session session = getHibernateSession(tableName, tableName, null, ACTION_TYPE_LOAD);
        try {
            String query = "SELECT e.id FROM " + tableName + " e WHERE " + FormUtil.PROPERTY_CUSTOM_PROPERTIES + "." + fieldName + " = ?1 order by e.dateCreated";

            Query q = session.createQuery(processQuery(query));

            q.setFirstResult(0);
            q.setMaxResults(1);
            q.setParameter(1, value);

            if (q.list().size() > 0) {
                return ((String) q.iterate().next());
            }
            return null;
        } finally {
            closeSession(session);
        }
    }

    /**
     * Saves (creates or updates) form data
     * @param form
     * @param rowSet
     */
    @Override
    public void saveOrUpdate(Form form, FormRowSet rowSet) {
        String entityName = getFormEntityName(form);
        String tableName = getFormTableName(form);
        internalSaveOrUpdate(entityName, tableName, rowSet);
    }
    
    /**
     * Saves (creates or updates) form data
     * @param formDefId
     * @param tableName
     * @param rowSet
     */
    @Override
    public void saveOrUpdate(String formDefId, String tableName, FormRowSet rowSet) {
        String entityName = getFormEntityName(formDefId);
        String newTableName = getFormTableName(formDefId, tableName);
        internalSaveOrUpdate(entityName, newTableName, rowSet);
    }

    /**
     * Saves (creates or updates) form data
     * @param entityName
     * @param tableName
     * @param rowSet 
     */
    protected void internalSaveOrUpdate(String entityName, String tableName, FormRowSet rowSet) {
        // resolve conflicting case-alias values before the STORE-side mapping is built from them
        reconcileCaseAliasConflicts(rowSet, tableName);
        // the batch mapping keeps one casing per field id, so every row must use that casing
        normalizeCaseAliasKeys(rowSet);

        // get hibernate template
        Session session = getHibernateSession(entityName, tableName, rowSet, ACTION_TYPE_STORE);

        try {
            // save the form data
            for (FormRow row : rowSet) {
                session.saveOrUpdate(entityName, row);
            }
            session.flush();
        } finally {
            closeSession(session);
        }
    }

    /**
     * Call Hibernate to update DB schema
     * @param form
     * @param rowSet
     */
    @Override
    public void updateSchema(Form form, FormRowSet rowSet) {
        String entityName = getFormEntityName(form);
        String tableName = getFormTableName(form);
        Session session = getHibernateSession(entityName, tableName, rowSet, ACTION_TYPE_STORE);
        
        closeSession(session);
    }

    /**
     * Call Hibernate to update DB schema
     * @param formDefId
     * @param tableName
     * @param rowSet
     */
    @Override
    public void updateSchema(String formDefId, String tableName, FormRowSet rowSet) {
        String entityName = getFormEntityName(formDefId);
        String newTableName = getFormTableName(formDefId, tableName);
        Session session = getHibernateSession(entityName, newTableName, rowSet, ACTION_TYPE_STORE);
        
        closeSession(session);
    }

    /**
     * Delete form data by primary keys
     * @param form
     * @param primaryKeyValues 
     */
    @Override
    public void delete(Form form, String[] primaryKeyValues) {
        String entityName = getFormEntityName(form);
        String tableName = getFormTableName(form);

        internalDelete(entityName, tableName, primaryKeyValues);
    }
    
    /**
     * Delete form data by primary keys
     * @param formDefId
     * @param tableName
     * @param primaryKeyValues 
     */
    @Override
    public void delete(String formDefId, String tableName, String[] primaryKeyValues) {
        String entityName = getFormEntityName(formDefId);
        String newTableName = getFormTableName(formDefId, tableName);

        internalDelete(entityName, newTableName, primaryKeyValues);
    }
    
    /**
     * Delete form data by primary keys
     * @param formDefId
     * @param tableName
     * @param rows
     */
    @Override
    public void delete(String formDefId, String tableName, FormRowSet rows) {
        String entityName = getFormEntityName(formDefId);
        String newTableName = getFormTableName(formDefId, tableName);

        // get hibernate template
        Session session = getHibernateSession(entityName, newTableName, null, ACTION_TYPE_STORE);
        try {
            // save the form data
            for (FormRow row : rows) {
                session.delete(entityName, row);
            }
            session.flush();
        } finally {
            closeSession(session);
        }
    }
    
    /**
     * Delete form data by primary keys
     * @param entityName
     * @param tableName
     * @param primaryKeyValues 
     */
    protected void internalDelete(String entityName, String tableName, String[] primaryKeyValues) {
        // get hibernate template
        Session session = getHibernateSession(entityName, tableName, null, ACTION_TYPE_STORE);

        try {
            // save the form data
            for (String key : primaryKeyValues) {
                Object obj = session.load(entityName, key);
                session.delete(entityName, obj);
            }
            session.flush();
        } finally {
            closeSession(session);
        }
    }

    /**
     * Gets the generated hibernate entity name for the form
     * @param form
     * @return
     */
    @Override
    public String getFormEntityName(Form form) {
        String formDefId = form.getPropertyString(FormUtil.PROPERTY_ID);
        String entityName = FormDataDaoImpl.FORM_PREFIX_ENTITY + formDefId;
        return entityName;
    }
    
    /**
     * Gets the generated hibernate entity name for the form
     * @param formDefId
     * @return 
     */
    @Override
    public String getFormEntityName(String formDefId) {
        String entityName = FormDataDaoImpl.FORM_PREFIX_ENTITY + formDefId;
        return entityName;
    }

    /**
     * Gets the defined table name for the form
     * @param form
     * @return 
     */
    @Override
    public String getFormTableName(Form form) {
        // determine table name
        String tableName = form.getPropertyString("tableName");
        if (tableName == null || tableName.trim().length() == 0) {
            // no table name specified, temp use ID
            String formDefId = form.getPropertyString(FormUtil.PROPERTY_ID);
            tableName = formDefId;
        }
        tableName = FormDataDaoImpl.FORM_PREFIX_TABLE_NAME + tableName;
        return tableName;
    }
    
    /**
     * Gets the defined table name for the form
     * @param formDefId
     * @param tableName
     * @return 
     */
    @Override
    public String getFormTableName(String formDefId, String tableName) {
        // determine table name
        if (tableName == null || tableName.trim().length() == 0) {
            // no table name specified, temp use ID
            tableName = formDefId;
        }
        tableName = FormDataDaoImpl.FORM_PREFIX_TABLE_NAME + tableName;
        return tableName;
    }

    /**
     * Clears in-memory cache of generated hibernate templates
     */
    public void clearCache() {
        joinFormSessionFactoryCache.removeAll();
        formSessionFactoryCache.removeAll();
        formPersistentClassCache.removeAll();
        formColumnCache.clear();
    }
    
    public void clearFormCache(Form form) {
        String entityName = getFormEntityName(form);
        String tableName = getFormTableName(form);
        formSessionFactoryCache.remove(getSessionFactoryCacheKey(entityName, tableName, null));
        formPersistentClassCache.remove(getPersistentClassCacheKey(entityName));
        
        // strip table prefix for form column cache
        if (tableName.startsWith(FORM_PREFIX_TABLE_NAME)) {
            tableName = tableName.substring(FORM_PREFIX_TABLE_NAME.length());
        }
        
        //clear cache for loading
        clearFormTableCache(tableName);
    }
    
    @Override
    public void clearFormTableCache(String tableName) {
        formColumnCache.remove(tableName);
        
        tableName = FormDataDaoImpl.FORM_PREFIX_TABLE_NAME + tableName;
        formSessionFactoryCache.remove(getSessionFactoryCacheKey(tableName, tableName, null));
        formPersistentClassCache.remove(getPersistentClassCacheKey(tableName));
        clearJoinCache(tableName);
        
        //remove mapping file to recreate
        String path = getFormMappingPath();
        String filename = tableName + ".hbm.xml";
        File mappingFile = new File(path, filename);
        if (mappingFile.exists()) {
            mappingFile.delete();
        }
    }
    
    protected void clearJoinCache(String entity) {
        if (!entity.startsWith(FORM_PREFIX_TABLE_NAME)) {
            entity = FORM_PREFIX_TABLE_NAME + entity;
        }
        for (Object key : joinFormSessionFactoryCache.getKeys()) {
            if (key.toString().contains("[" + entity + "]")) {
                joinFormSessionFactoryCache.remove(key);
            }
        }
    }
    
    protected String getSessionFactoryCacheKey(String entityName, String tableName, FormRowSet rowSet) {
        String profile = DynamicDataSourceManager.getCurrentProfile();
        String cacheKey = profile + ";" + entityName + ";" + tableName + ";";
        if (rowSet != null) {
            for (FormRow row : rowSet) {
                cacheKey += ";" + row.keySet();
                break;
            }
        }
        return cacheKey;
    }
    
    protected String getJoinSessionFactoryCacheKey(String[] entities) {
        String profile = DynamicDataSourceManager.getCurrentProfile();
        String cacheKey = profile;
        if (entities != null && entities.length > 0) {
            for (String e : entities) {
                cacheKey += ";[" + e + "]";
            }
        }
        return cacheKey;
    }

    protected String getPersistentClassCacheKey(String entityName) {
        String profile = DynamicDataSourceManager.getCurrentProfile();
        String cacheKey = profile + ";PC:" + entityName + ";";
        return cacheKey;
    }
    
    /**
     * Gets the hibernate session for the entity
     * @param entityName
     * @param tableName
     * @param rowSet
     * @param actionType
     * @return
     */
    protected Session getHibernateSession(String entityName, String tableName, FormRowSet rowSet,  int actionType) throws HibernateException {
        Session session;
        if (actionType == ACTION_TYPE_LOAD) {
            // for load, use the db table as entity name
            entityName = tableName;
            
            // find session factory and open session
            SessionFactory sf = findSessionFactory(entityName, tableName, null, actionType);
            session = sf.withOptions().autoJoinTransactions(true).openSession();
        } else {
            // find session factory and open session
            SessionFactory sf = findSessionFactory(entityName, tableName, rowSet, actionType);
            session = sf.withOptions().autoJoinTransactions(true).openSession();
        }
        return session;
    }  
    
    protected Session getJoinHibernateSession(String entityName, String[] joinsTables) {
        Session session;
        
        int size = 1;
        
        if (joinsTables != null) {
            size += joinsTables.length;
        }
        
        String[] entities = new String[size];
        if (!entityName.startsWith(FORM_PREFIX_TABLE_NAME)) {
            entityName = FORM_PREFIX_TABLE_NAME + entityName;
        }
        entities[0] = entityName;
        
        if (joinsTables != null) {
            int i = 1;
            for (String e : joinsTables) {
                if (!e.startsWith(FORM_PREFIX_TABLE_NAME) && !WORKFLOW_ASSIGNMENT.equals(e)) {
                    e = FORM_PREFIX_TABLE_NAME + e;
                }
                entities[i] = e;
                i++;
            }
        }
        
        // find session factory and open session
        SessionFactory sf = findJoinSessionFactory(entities);
        session = sf.withOptions().autoJoinTransactions(true).openSession();
        
        return session;
    }

    protected SessionFactory findSessionFactory(String entityName, String tableName, FormRowSet rowSet, int actionType) throws HibernateException {
        SessionFactory sf = null;        
        PersistentClass pc = null;
        
        // lookup cache
        String cacheKey = getSessionFactoryCacheKey(entityName, tableName, rowSet);
        net.sf.ehcache.Element cacheElement = formSessionFactoryCache.get(cacheKey);
        if (cacheElement != null) {
            sf = (SessionFactory)cacheElement.getObjectValue();
            if (LogUtil.isDebugEnabled(FormDataDaoImpl.class.getName())) {
                LogUtil.debug(FormDataDaoImpl.class.getName(), "  --- Form " + entityName + " session factory found in cache");
            }
        }
            
        if (actionType == ACTION_TYPE_LOAD) {
            boolean mappingFileExist = true;
            // find existing persistent class for comparison
            if (sf != null) {
                net.sf.ehcache.Element pcElement = formPersistentClassCache.get(getPersistentClassCacheKey(entityName));
                if (pcElement != null) {
                    pc = (PersistentClass)pcElement.getObjectValue();
                    if (LogUtil.isDebugEnabled(FormDataDaoImpl.class.getName())) {
                        LogUtil.debug(FormDataDaoImpl.class.getName(), "  --- Form " + entityName + " PersistentClass found in cache");
                    }
                }
            }

            Metadata metadata = null;
            if (pc == null) {
                try {
                    // locate entity hbm mapping file
                    String path = getFormMappingPath();
                    String filename = entityName + ".hbm.xml";
                    File mappingFile = new File(path, filename);
                    if (mappingFile.exists()) {
                        // load existing mapping
                        MetadataSources metadataSources = createMetadataSources();
                        metadataSources.addFile(mappingFile);
                        metadata = metadataSources.buildMetadata();
                        
                        pc = metadata.getEntityBinding(entityName);
                        if (LogUtil.isDebugEnabled(FormDataDaoImpl.class.getName())) {
                            LogUtil.debug(FormDataDaoImpl.class.getName(), "  --- Form " + entityName + " loaded from mapping file " + mappingFile.getName());
                        }
                        // save into cache
                        formPersistentClassCache.put(new net.sf.ehcache.Element(getPersistentClassCacheKey(entityName), pc));
                    } else {
                        mappingFileExist = false;
                    }
                } catch(InvalidMappingException ime) {
                    // could not read XML file
                    mappingFileExist = false;
                }
            }
            if (pc != null) {
                // mapping exists, check for changes
                boolean changes = false;

                // check for table change
                if (!tableName.equals(pc.getTable().getName())) {
                    changes = true;
                }

                if (!changes) {
                    // get form fields
                    Collection<String> formFields = null;
                    if (mappingFileExist) {
                        formFields = syncFormDefinitionColumnNamesCache(tableName);
                    } else {
                        formFields = getFormDefinitionColumnNames(tableName);
                    }

                    //formFields is null when cache is refreshing
                    if (formFields != null && !formFields.isEmpty()) {
                        Property custom = pc.getProperty(FormUtil.PROPERTY_CUSTOM_PROPERTIES);
                        Component customComponent = (Component) custom.getValue();

                        // compare existing mappings with new properties
                        int size = customComponent.getPropertySpan();
                        if (size == formFields.size()) {
                            // similar size, so compare individual fields
                            boolean found;
                            Iterator i = customComponent.getPropertyIterator();
                            while (i.hasNext()) {
                                Property property = (Property) i.next();
                                String propertyName = property.getName();
                                if (propertyName.startsWith("t__")) {
                                    propertyName = propertyName.substring(3);
                                }
                                found = formFields.contains(propertyName);
                                if (!found) {
                                    // property not found, fields changed
                                    changes = true;
                                    break;
                                }
                            }
                            
                            try {
                                Property createdBy = pc.getProperty(FormUtil.PROPERTY_CREATED_BY);
                                if (createdBy == null) {
                                    changes = true;
                                }
                            } catch (Exception ex) {
                                changes = true;
                            }
                        } else {
                            // dissimilar size, fields changed
                            changes = true;
                        }
                    }
                }

                if (changes) {
                    if (LogUtil.isDebugEnabled(FormDataDaoImpl.class.getName())) {
                        LogUtil.debug(FormDataDaoImpl.class.getName(), "  --- Form " + entityName + " changes detected");
                    }

                    // properties changed, close session factory
                    if (sf != null) {
                        sf.close();
                        if (LogUtil.isDebugEnabled(FormDataDaoImpl.class.getName())) {
                            LogUtil.debug(FormDataDaoImpl.class.getName(), "  --- Form " + entityName + " existing session factory closed");
                        }
                    }

                    // clear session factory to be recreated
                    sf = null;
                    
                    //remove persistentClassCache
                    formPersistentClassCache.remove(getPersistentClassCacheKey(entityName));
                    clearJoinCache(entityName);
                } else if (metadata != null && sf == null) {
                    //no change, use existing mapping file if session factory not exist
                    LogUtil.debug(FormDataDaoImpl.class.getName(), "  --- Form " + entityName + " get session factory");
                    sf = getSessionFactory(entityName, cacheKey, actionType, metadata, false);
                }
            }
        }
        
        if (sf == null || sf.isClosed()) {
            if (LogUtil.isDebugEnabled(FormDataDaoImpl.class.getName())) {
                LogUtil.debug(FormDataDaoImpl.class.getName(), "  --- Form " + entityName + " create session factory");
            }
            sf = createSessionFactory(entityName, tableName, rowSet, actionType);
        }
        return sf;
    }
    
    protected SessionFactory findJoinSessionFactory(String[] entities) throws HibernateException {
        SessionFactory sf = null;        
        
        if (entities.length == 1) {
            sf = findSessionFactory(entities[0], entities[0], null, ACTION_TYPE_LOAD);
        } else {
            //check and refreash each mapping file for each entity
            for (String e : entities) {
                if (!WORKFLOW_ASSIGNMENT.equals(e)) {
                    findSessionFactory(e, e, null, ACTION_TYPE_LOAD);
                }
            }

            // lookup cache
            String cacheKey = getJoinSessionFactoryCacheKey(entities);
            net.sf.ehcache.Element cacheElement = joinFormSessionFactoryCache.get(cacheKey);
            if (cacheElement != null) {
                sf = (SessionFactory)cacheElement.getObjectValue();
                LogUtil.debug(FormDataDaoImpl.class.getName(), "  --- Form [" + entities + "] join session factory found in cache");
            }

            if (sf == null || sf.isClosed()) {
                LogUtil.debug(FormDataDaoImpl.class.getName(), "  --- Form [" + entities + "] create join session factory");
                sf = createJoinSessionFactory(entities);
            }
        }
        return sf;
    }
    
    protected MetadataSources createMetadataSources() {
        // create configuration
        Configuration configuration = new Configuration();
        configuration.setProperty("show_sql", "false");
        configuration.setProperty("cglib.use_reflection_optimizer", "true");
        configuration.setProperty(HBM2DDL_JDBC_METADATA_EXTRACTION_STRATEGY, "individually");

        // set datasource
        DataSource dataSource = (DataSource)AppUtil.getApplicationContext().getBean("setupDataSource");
        configuration.getProperties().put(Environment.DATASOURCE, dataSource);
        configuration.getProperties().put(Environment.ALLOW_UPDATE_OUTSIDE_TRANSACTION, true);
        Properties properties = getProperties();
        
        // set schema from datasource properties
        String workflowSchema = (String) properties.get("workflowSchema");
        if (workflowSchema != null && !workflowSchema.isEmpty()) {
            configuration.setProperty(Environment.DEFAULT_SCHEMA, (String) properties.get("workflowSchema"));
        }
        
        final ServiceRegistry sr = new StandardServiceRegistryBuilder().applySettings(configuration.getProperties()).build();
        MetadataSources metadataSources = new MetadataSources(sr);
        return metadataSources;
    }

    private static final Set<String> TEMPLATE_INDEXED_ROWS = Set.of("dateCreated", "createdBy");

    /**
     * The maximum length of an index name. This is derived from the smallest length across
     * MySQL/MariaDB, PostgreSQL, Microsoft SQL, and Oracle.
     */
    private static final int MAX_INDEX_NAME_LENGTH = 63;

    /**
     * Generates an index name for the specified table and column, ensuring the name adheres
     * to the maximum allowed index name length.
     * <p>
     * If the index name is longer than {@link #MAX_INDEX_NAME_LENGTH}, a 12-character string
     * based on UUIDv3 will replace the last 12 characters of the index name.
     *
     * @param tableName the name of the table for which the index is being created
     * @param columnName the name of the column for which the index is being created
     * @return a valid index name that is within the maximum allowed length
     */
    private static String getIndexName(String tableName, String columnName) {
        String candidate = "idx_" + tableName + "_" + columnName;
        if (candidate.length() <= MAX_INDEX_NAME_LENGTH) {
               return candidate;
           }
        String hash = UUID.nameUUIDFromBytes(candidate.getBytes(StandardCharsets.UTF_8))
                       .toString().replace("-", "").substring(0, 12);
        int prefixLength = MAX_INDEX_NAME_LENGTH - hash.length() - 1;
        return candidate.substring(0, prefixLength) + "_" + hash;
    }

    /** Result of {@link #resolveCanonicalColumnCasing}: column suffix per field id, plus which are read-only aliases. */
    private static final class CasingResolution {
        final Map<String, String> columnSuffix;
        final Set<String> readOnlyAliases;

        CasingResolution(Map<String, String> columnSuffix, Set<String> readOnlyAliases) {
            this.columnSuffix = columnSuffix;
            this.readOnlyAliases = readOnlyAliases;
        }
    }

    /**
     * Redirects every field id onto the casing already physically established for its column,
     * even a lone field id with no in-mapping collision; a same-mapping collision between two
     * live field ids keeps only one writable, marking the rest read-only aliases.
     */
    private CasingResolution resolveCanonicalColumnCasing(Collection<String> fields, String tableName) {
        Map<String, String> columnSuffix = new HashMap<String, String>();
        Set<String> readOnlyAliases = new HashSet<String>();
        if (fields.isEmpty()) {
            return new CasingResolution(columnSuffix, readOnlyAliases);
        }

        Map<String, List<String>> groups = groupByLowerCase(fields);
        Map<String, String> physical = getPhysicalColumnCasing(tableName, groups.keySet());

        for (Map.Entry<String, List<String>> e : groups.entrySet()) {
            List<String> members = e.getValue();
            String physicalSuffix = physical.get(e.getKey());

            if (members.size() == 1) {
                // no collision - still redirect onto the physically-established casing
                String only = members.get(0);
                columnSuffix.put(only, physicalSuffix != null ? physicalSuffix : only);
                continue;
            }

            // must be a live field id - a stale column from a renamed/removed field must not
            // be adopted, or none of the live field ids would remain writable
            String canonicalSuffix = (physicalSuffix != null && members.contains(physicalSuffix))
                    ? physicalSuffix : Collections.min(members);
            for (String member : members) {
                columnSuffix.put(member, canonicalSuffix);
                if (!member.equals(canonicalSuffix)) {
                    readOnlyAliases.add(member);
                }
            }
        }
        return new CasingResolution(columnSuffix, readOnlyAliases);
    }

    /**
     * Buckets values by their lowercased form, preserving original casing.
     * @param values values to group
     * @return map of lowercased value to the original-case values sharing that lowercase form
     */
    private static Map<String, List<String>> groupByLowerCase(Collection<String> values) {
        Map<String, List<String>> groups = new HashMap<String, List<String>>();
        for (String v : values) {
            String lower = v.toLowerCase();
            List<String> group = groups.get(lower);
            if (group == null) {
                group = new ArrayList<String>();
                groups.put(lower, group);
            }
            group.add(v);
        }
        return groups;
    }

    /**
     * Best-effort, never-throws lookup of as-stored column casing, keyed by lowercased field id.
     * @param tableName physical table name to introspect
     * @param lowerSuffixesOfInterest lowercased field ids to report casing for
     * @return lowercased field id to as-stored column-name suffix, for whatever could be found
     */
    private Map<String, String> getPhysicalColumnCasing(String tableName, Set<String> lowerSuffixesOfInterest) {
        Map<String, String> result = new HashMap<String, String>();
        if (tableName == null || tableName.isEmpty()) {
            return result;
        }
        try {
            DataSource dataSource = (DataSource) AppUtil.getApplicationContext().getBean("setupDataSource");
            String workflowSchema = (String) getProperties().get("workflowSchema");
            String qualifiedTableName = (workflowSchema != null && !workflowSchema.isEmpty())
                    ? workflowSchema + "." + tableName : tableName;
            try (Connection con = dataSource.getConnection();
                 Statement st = con.createStatement();
                 ResultSet rs = st.executeQuery("SELECT * FROM " + qualifiedTableName + " WHERE 1=0")) {
                ResultSetMetaData md = rs.getMetaData();
                for (int i = 1; i <= md.getColumnCount(); i++) {
                    String label = md.getColumnLabel(i);
                    if (label != null && label.length() > FORM_PREFIX_COLUMN.length()
                            && label.substring(0, FORM_PREFIX_COLUMN.length()).equalsIgnoreCase(FORM_PREFIX_COLUMN)) {
                        String suffix = label.substring(FORM_PREFIX_COLUMN.length());
                        String lower = suffix.toLowerCase();
                        if (lowerSuffixesOfInterest.contains(lower)) {
                            result.put(lower, suffix);
                        }
                    }
                }
            }
        } catch (Exception e) {
            if (isTableNotFoundException(e)) {
                LogUtil.debug(FormDataDaoImpl.class.getName(), "Table \"" + tableName + "\" does not exist yet; no physical column casing to introspect.");
            } else {
                LogUtil.warn(FormDataDaoImpl.class.getName(), "Unable to introspect physical columns for table \"" + tableName + "\", falling back to alphabetical casing resolution: " + e.getMessage());
            }
        }
        return result;
    }

    private static final Pattern STORABLE_FIELD_ID_PATTERN = Pattern.compile("^[0-9a-zA-Z_\\-]+$");

    /** @return true for a field id that could become a dynamic-component property */
    private static boolean isStorableFieldId(String columnName) {
        return columnName != null && !columnName.isEmpty() && !FormUtil.RESERVED_ROW_PROPERTIES.contains(columnName)
                && STORABLE_FIELD_ID_PATTERN.matcher(columnName).matches();
    }

    /**
     * Renames each row's case-alias keys to the casing {@link #getFormRowColumnNames} keeps for the
     * batch mapping, so a row carrying only the other casing is not saved as NULL. If a row holds
     * several casings the kept one wins; the others (already reconciled) are dropped.
     */
    private void normalizeCaseAliasKeys(FormRowSet rowSet) {
        if (rowSet == null || rowSet.isEmpty()) {
            return;
        }
        Collection<String> kept = getFormRowColumnNames(rowSet);
        Map<String, String> keptByLower = new HashMap<String, String>();
        for (String k : kept) {
            keptByLower.put(k.toLowerCase(), k);
        }
        for (FormRow row : rowSet) {
            if (row == null || row.isEmpty()) {
                continue;
            }
            for (Object k : new ArrayList<Object>(row.getCustomProperties().keySet())) {
                if (!(k instanceof String)) {
                    continue;
                }
                String key = (String) k;
                // custom properties include reserved keys (id, dateCreated...); leave them alone
                if (!isStorableFieldId(key)) {
                    continue;
                }
                String target = keptByLower.get(key.toLowerCase());
                if (target == null || target.equals(key)) {
                    continue;
                }
                Object value = row.getCustomProperties().remove(key);
                if (!row.getCustomProperties().containsKey(target)) {
                    row.getCustomProperties().put(target, value);
                }
            }
        }
    }

    private static final String SUPERSEDED_ATTRIBUTE = FormDataDaoImpl.class.getName() + ".supersededCaseAliasValues";

    /** Request-scoped set of values already discarded as stale, or {@code null} when there is no request. */
    @SuppressWarnings("unchecked")
    private static Set<String> getSupersededValues() {
        try {
            javax.servlet.http.HttpServletRequest request = org.joget.workflow.util.WorkflowUtil.getHttpServletRequest();
            if (request == null) {
                return null;
            }
            Set<String> set = (Set<String>) request.getAttribute(SUPERSEDED_ATTRIBUTE);
            if (set == null) {
                set = new HashSet<String>();
                request.setAttribute(SUPERSEDED_ATTRIBUTE, set);
            }
            return set;
        } catch (Exception e) {
            return null;
        }
    }

    private static String supersededKey(String tableName, String id, String lowerKey, Object value) {
        return tableName + "|" + id + "|" + lowerKey + "|" + value;
    }

    /**
     * Per row, discards whichever case-alias key still matches its currently-persisted value
     * when two such keys disagree - that one is the stale leftover, not the deliberate edit.
     * Only queries the DB when a row has an id and its colliding keys actually disagree.
     */
    private void reconcileCaseAliasConflicts(FormRowSet rowSet, String tableName) {
        if (rowSet == null || rowSet.isEmpty()) {
            return;
        }
        for (FormRow row : rowSet) {
            String id = row.getId();
            if (id == null || id.isEmpty()) {
                continue;
            }
            Collection<String> candidates = new ArrayList<String>();
            for (Object k : row.getCustomProperties().keySet()) {
                if (k instanceof String && isStorableFieldId((String) k)) {
                    candidates.add((String) k);
                }
            }
            for (List<String> members : groupByLowerCase(candidates).values()) {
                if (members.size() < 2) {
                    continue;
                }
                Object firstValue = row.getCustomProperties().get(members.get(0));
                boolean conflict = false;
                for (String member : members) {
                    if (!Objects.equals(firstValue, row.getCustomProperties().get(member))) {
                        conflict = true;
                        break;
                    }
                }
                if (conflict) {
                    String keep = resolveByCurrentPersistedValue(tableName, id, members, row);
                    if (keep != null) {
                        Set<String> superseded = getSupersededValues();
                        if (superseded != null) {
                            for (String member : members) {
                                if (!member.equals(keep)) {
                                    superseded.add(supersededKey(tableName, id, member.toLowerCase(), row.getProperty(member)));
                                }
                            }
                        }
                        FormUtil.discardCaseAliasesOf(row, keep);
                    }
                }
            }
        }
    }

    /**
     * Best-effort, never-throws: returns the member that DIFFERS from the persisted value (the
     * edit to keep), or {@code null} if that can't be determined (missing column/row, or more
     * than one member differs - too ambiguous to guess).
     */
    private String resolveByCurrentPersistedValue(String tableName, String id, List<String> members, FormRow row) {
        String lowerKey = members.get(0).toLowerCase();

        // a value discarded earlier in this request is stale even if the DB now holds the edit
        Set<String> superseded = getSupersededValues();
        if (superseded != null) {
            String fresh = null;
            int freshCount = 0;
            for (String member : members) {
                if (!superseded.contains(supersededKey(tableName, id, lowerKey, row.getProperty(member)))) {
                    fresh = member;
                    freshCount++;
                }
            }
            if (freshCount == 1 && freshCount < members.size()) {
                return fresh;
            }
        }

        Map<String, String> physical = getPhysicalColumnCasing(tableName, Collections.singleton(lowerKey));
        String physicalSuffix = physical.get(lowerKey);
        if (physicalSuffix == null) {
            return null;
        }
        try {
            DataSource dataSource = (DataSource) AppUtil.getApplicationContext().getBean("setupDataSource");
            String workflowSchema = (String) getProperties().get("workflowSchema");
            String qualifiedTableName = (workflowSchema != null && !workflowSchema.isEmpty())
                    ? workflowSchema + "." + tableName : tableName;
            String columnName = FORM_PREFIX_COLUMN + physicalSuffix;
            try (Connection con = dataSource.getConnection();
                 PreparedStatement ps = con.prepareStatement("SELECT " + columnName + " FROM " + qualifiedTableName + " WHERE id = ?")) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return null;
                    }
                    String persisted = rs.getString(1);
                    String keep = null;
                    for (String member : members) {
                        if (!Objects.equals(persisted, row.getProperty(member))) {
                            if (keep != null) {
                                // more than one member differs from what's currently persisted -
                                // too ambiguous to resolve automatically
                                return null;
                            }
                            keep = member;
                        }
                    }
                    return keep;
                }
            }
        } catch (Exception e) {
            if (isTableNotFoundException(e)) {
                LogUtil.debug(FormDataDaoImpl.class.getName(), "Table \"" + tableName + "\" does not exist yet; cannot resolve case-alias value conflict for row \"" + id + "\".");
            } else {
                LogUtil.warn(FormDataDaoImpl.class.getName(), "Unable to resolve case-alias value conflict for row \"" + id + "\" on table \"" + tableName + "\": " + e.getMessage());
            }
            return null;
        }
    }

    protected SessionFactory createSessionFactory(String entityName, String tableName, FormRowSet rowSet, int actionType) throws HibernateException {
        MetadataSources metadataSources = createMetadataSources();
        
        // get columns
        Collection<String> formFields;
        if (rowSet != null) {
            // column names from submitted fields
            formFields = getFormRowColumnNames(rowSet);
        } else {
            // column names from all forms mapped to this table
            formFields = getFormDefinitionColumnNames(tableName);
        }

        // load default FormRow hbm xml
        Document document;
        synchronized(this) {
            document = (Document) formRowDocument.cloneNode(true);
        }

        // update entity-name
        NodeList classTags = document.getElementsByTagName("class");
        Node classNode = classTags.item(0);
        NamedNodeMap attributeMap = classNode.getAttributes();
        Node entityNameNode = attributeMap.getNamedItem("entity-name");
        entityNameNode.setNodeValue(entityName);
        attributeMap.setNamedItem(entityNameNode);

        // update table name
        Node tableNameNode = attributeMap.getNamedItem("table");
        tableNameNode.setNodeValue(tableName);
        attributeMap.setNamedItem(tableNameNode);

        // remove existing dynamic components
        NodeList componentTags = document.getElementsByTagName("dynamic-component");
        Node node = componentTags.item(0);
        XMLUtil.removeChildren(node);

        // Add indexes for selected columns in FormRow.hbm.xml template
        NodeList templateNodes = document.getElementsByTagName("property");
        if (templateNodes != null) {
            for (int i = 0; i < templateNodes.getLength(); i++) {
                Element el = (Element) templateNodes.item(i);
                if (el.hasAttribute("name") && TEMPLATE_INDEXED_ROWS.contains(el.getAttribute("name"))) {
                    el.setAttribute("index", getIndexName(tableName, el.getAttribute("name")));
                }
            }
        }
        
        Collection<String> indexesList = formColumnCache.getIndexes(tableName);
        if (indexesList != null && !indexesList.isEmpty()) {
            NodeList nodeList = document.getElementsByTagName("property");
            if (nodeList != null && nodeList.getLength() > 0) {
                for (int j = 0; j < nodeList.getLength(); j++) {
                    Element el = (Element) nodeList.item(j);
                    if (el.hasAttribute("name") && indexesList.contains(el.getAttribute("name"))) {
                        el.setAttribute("index", getIndexName(tableName, el.getAttribute("name")));
                    }
                }
            }
        }

        // colliding-case field ids share one column instead of one being dropped
        CasingResolution casing = resolveCanonicalColumnCasing(formFields, tableName);
        Set<String> canonicalIndexesList = new HashSet<String>();
        if (indexesList != null) {
            for (String idx : indexesList) {
                canonicalIndexesList.add(casing.columnSuffix.getOrDefault(idx, idx));
            }
        }

        // add dynamic components
        for (String field : formFields) {
            Element element = document.createElement("property");
            String propName = field;
            String canonicalSuffix = casing.columnSuffix.getOrDefault(field, field);
            String columnName = FORM_PREFIX_COLUMN + canonicalSuffix;
            if (propName != null && !propName.isEmpty()) {
                String propType = "text";
                if (actionType == ACTION_TYPE_LOAD && Character.isDigit(propName.charAt(0))) {
                    propName = "t__" + propName;
                }
                element.setAttribute("name", propName);
                element.setAttribute("column", columnName);
                element.setAttribute("type", propType);
                element.setAttribute("not-null", String.valueOf(false));

                if (casing.readOnlyAliases.contains(field)) {
                    // readable alias; only the canonical field id may write to the column
                    element.setAttribute("insert", "false");
                    element.setAttribute("update", "false");
                } else if (canonicalIndexesList.contains(canonicalSuffix)) {
                    element.setAttribute("index", getIndexName(tableName, columnName));
                }

                node.appendChild(element);
            }
        }

        if (actionType == ACTION_TYPE_LOAD) {
            // locate entity hbm mapping file
            String path = getFormMappingPath();
            String filename = entityName + ".hbm.xml";        
            File mappingFile = new File(path, filename);
            try {
                // save new mapping file
                XMLUtil.saveDocument(document, mappingFile.getPath());
            } catch (TransformerException e) {
                throw new HibernateException("Unable to save " + mappingFile.getPath(), e);
            } catch (IOException e) {
                throw new HibernateException("Unable to save " + mappingFile.getPath(), e);
            }

            // add mapping to config
            metadataSources.addFile(mappingFile);
        } else {
            InputStream is = null;
            try {
                is = XMLUtil.documentToInputStream(document);
                metadataSources.addInputStream(is);
            } catch (TransformerException e) {
                throw new HibernateException("Unable to read document", e);
            } catch (IOException e) {
                throw new HibernateException("Unable to read document", e);
            } finally {
                try {
                    if (is != null) {
                        is.close();
                    }
                } catch (IOException ex) {
                    // ignore
                }
            }
        }
        
        String cacheKey = getSessionFactoryCacheKey(entityName, tableName, rowSet);
        Metadata metadata = metadataSources.buildMetadata();
        SessionFactory sf = getSessionFactory(entityName, cacheKey, actionType, metadata, true);
        
        return sf;
    }

    protected SessionFactory createJoinSessionFactory(String[] entities) throws HibernateException {
        // create metadatasources
        MetadataSources metadataSources = createMetadataSources();
        
        String path = getFormMappingPath();
        for (String e : entities) {
            if (WORKFLOW_ASSIGNMENT.equals(e)){ // include the assignment related hibernate mapping file 
                metadataSources.addResource("/org/joget/workflow/model/WorkflowProcessLink.hbm.xml");
                metadataSources.addResource("/org/joget/apps/form/model/FormDataAssignment.hbm.xml");
            } else {
                String filename = e + ".hbm.xml";
                File mappingFile = new File(path, filename);
                metadataSources.addFile(mappingFile);
            }
        }
        
        String cacheKey = getJoinSessionFactoryCacheKey(entities);
        Metadata metadata = metadataSources.buildMetadata();
        SessionFactory sf = getJoinSessionFactory(entities, cacheKey, metadata);
        
        return sf;
    }
    
    protected SessionFactory getSessionFactory(final String entityName, String cacheKey, int actionType, final Metadata metadata, boolean needUpdate) {
        SessionFactory sf = metadata.buildSessionFactory();
        sf.getStatistics().setStatisticsEnabled(true);
        LogUtil.debug(FormDataDaoImpl.class.getName(), "  --- Form " + entityName + " session factory created");

        if (needUpdate) {
            // update schema
            internalUpdateSchema(sf, metadata, entityName);
        }
        
        if (actionType == ACTION_TYPE_LOAD) {
            PersistentClass pc = metadata.getEntityBinding(entityName);
            // save into cache
            formPersistentClassCache.put(new net.sf.ehcache.Element(getPersistentClassCacheKey(entityName), pc));
        }
        
        // save into cache
        formSessionFactoryCache.remove(cacheKey);
        formSessionFactoryCache.put(new net.sf.ehcache.Element(cacheKey, sf));
        LogUtil.debug(FormDataDaoImpl.class.getName(), "  --- Form " + entityName + " saved in cache");
        
        return sf;
    }
    
    protected SessionFactory getJoinSessionFactory(final String[] entities, String cacheKey, final Metadata metadata) {
        SessionFactory sf = metadata.buildSessionFactory();
        sf.getStatistics().setStatisticsEnabled(true);
        LogUtil.debug(FormDataDaoImpl.class.getName(), "  --- Form [" + entities + "] join session factory created");

        // save into cache
        joinFormSessionFactoryCache.remove(cacheKey);
        joinFormSessionFactoryCache.put(new net.sf.ehcache.Element(cacheKey, sf));
        LogUtil.debug(FormDataDaoImpl.class.getName(), "  --- Form [" + entities + "] saved in cache");
        
        return sf;
    }
    
    /**
     * Trigger actual Hibernate schema update
     * @param sf
     * @param metadata
     * @param entityName
     * @throws HibernateException 
     */
    protected void internalUpdateSchema(final SessionFactory sf, final Metadata metadata, final String entityName) throws HibernateException {
        if (entityName.startsWith(FormDataDaoImpl.FORM_PREFIX_TABLE_NAME) //for load
                || entityName.startsWith(FORM_PREFIX_ENTITY)) { //for store
            boolean tableExist = false;

            //try to check the table is exist in database or not
            Session session = null;
            try {
                session = sf.withOptions().autoJoinTransactions(true).openSession();
                String query = "SELECT 1 FROM " + entityName + " e WHERE e.id = ?1";

                Query q = session.createQuery(processQuery(query));

                q.setFirstResult(0);
                q.setMaxResults(1);
                q.setParameter(1, "dummy_test_record_id");

                q.list();
                tableExist = true; //when no exception, the table is exist
            } catch (Exception e) {
                if (isTableNotFoundException(e)) {
                    LogUtil.debug(FormDataDaoImpl.class.getName(), "--- Form [" + entityName + "] schema not exist.");
                } else {
                    // unexpected error (e.g. connection failure): abort to avoid dropping an existing table
                    LogUtil.debug(FormDataDaoImpl.class.getName(), "Error checking schema for [" + entityName + "] due to " + e.getMessage());
                    throw (e instanceof HibernateException) ? (HibernateException) e : new HibernateException("Error checking schema for [" + entityName + "]", e);
                }
            } finally {
                closeSession(session);
            }

            if (!tableExist) {
                // table does not exist, create it. Use createOnly so Hibernate does NOT issue a DROP first.
                try {
                    new SchemaExport().createOnly(EnumSet.of(TargetType.DATABASE), metadata);
                    LogUtil.debug(FormDataDaoImpl.class.getName(), "  --- Form [" + entityName + "] schema created");
                } catch (Exception e) {
                    LogUtil.error(getClass().getName(), e, "Error creating schema");
                }
            } else {
                // table exists, update it
                try {
                    new SchemaUpdate().execute(EnumSet.of(TargetType.DATABASE), metadata);
                } catch (Exception e) {
                    LogUtil.error(getClass().getName(), e, "Error updating schema");
                }
                LogUtil.debug(FormDataDaoImpl.class.getName(), "  --- Form [" + entityName + "] schema updated");
            }
        }
    }

    /**
     * Returns true only when the throwable chain contains a SQLException whose
     * SQLState/error code unambiguously indicates "table or view does not exist".
     * Any other failure (connection drop, timeout, lock wait, etc.) returns false
     * so the caller will NOT proceed to (re)create the table.
     */
    protected static boolean isTableNotFoundException(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.sql.SQLException) {
                java.sql.SQLException sqle = (java.sql.SQLException) t;
                String state = sqle.getSQLState();
                int code = sqle.getErrorCode();
                if (state != null) {
                    // 42S02: MySQL / MariaDB
                    // 42P01: PostgreSQL
                    // S0002: SQL Server
                    if ("42S02".equals(state) || "42P01".equals(state)
                             || "S0002".equals(state)) {
                        return true;
                    }
                    // Oracle ORA-00942 "table or view does not exist"
                    if ("42000".equals(state) && code == 942) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
    
    /**
     * Returns the base directory used to store hibernate mapping files
     * @return
     */
    protected String getFormMappingPath() {
        // determine path to mapping directory
        String path = SetupManager.getBaseDirectory();
        if (!path.endsWith(File.separator)) {
            path += File.separator;
        }
        path += FormDataDaoImpl.FORM_MAPPING_DIRECTORY;
        new File(path).mkdirs();
        return path;
    }

    /**
     * Returns collection of all column names to be saved
     * @param rowSet
     * @return
     */
    @Override
    public Collection<String> getFormRowColumnNames(FormRowSet rowSet) {
        Collection<String> columnList = new ArrayList<String>();
        if (rowSet != null && !rowSet.isEmpty()) {
            Set columnsName = new HashSet();

            for (FormRow row : rowSet) {
                if (row != null && !row.isEmpty()) {
                    columnsName.addAll(row.keySet());
                }
            }
            Collection<String> candidates = new ArrayList<String>();
            for (Object column : columnsName) {
                String columnName = (String) column;
                if (isStorableFieldId(columnName) && !(columnName.startsWith(FORM_PREFIX_COLUMN) && columnsName.contains(columnName.substring(2)))) {
                    candidates.add(columnName);
                }
            }
            // a colliding casing within one save batch keeps the alphabetically-smallest,
            // deterministically rather than by HashSet iteration order
            for (List<String> group : groupByLowerCase(candidates).values()) {
                columnList.add(Collections.min(group));
            }

            //remove predefined column
            columnList.remove(FormUtil.PROPERTY_ID);
            columnList.remove(FormUtil.PROPERTY_DATE_CREATED);
            columnList.remove(FormUtil.PROPERTY_DATE_MODIFIED);
            columnList.remove(FormUtil.PROPERTY_CREATED_BY);
            columnList.remove(FormUtil.PROPERTY_CREATED_BY_NAME);
            columnList.remove(FormUtil.PROPERTY_MODIFIED_BY);
            columnList.remove(FormUtil.PROPERTY_MODIFIED_BY_NAME);
        }
        return columnList;
    }

    /**
     * Records a field id, warning on a case-insensitive collision (both ids are retained).
     * @param c the field id
     * @param source description of the form/custom-table c came from, for the collision warning
     * @param pattern valid column-name pattern; non-matching ids are recorded but not added
     * @param checkDuplicateMap lowercased field id to last-seen original-case field id
     * @param columnList the table's column set being built up
     */
    private void recordColumnId(String c, String source, Pattern pattern, Map<String, String> checkDuplicateMap, Collection<String> columnList) {
        if (c.isEmpty()) {
            return;
        }
        String exist = checkDuplicateMap.get(c.toLowerCase());
        if (exist != null && !exist.equals(c)) {
            LogUtil.warn(FormDataDaoImpl.class.getName(), "Detected field IDs differing only by letter case in " + source + ": \"" + exist + "\" and \"" + c + "\". Both will be retained and resolved to the same underlying column.");
        }
        checkDuplicateMap.put(c.toLowerCase(), c);

        if (pattern.matcher(c).matches()) {
            columnList.add(c);
        }
    }

    /**
     * Returns collection of all columns from forms mapped to a table
     * @param tableName
     * @return
     */
    @Override
    public Collection<String> getFormDefinitionColumnNames(String tableName) {
        Collection<String> columnList;
        Collection<String> indexesList;
        Map<String, String> checkDuplicateMap = new HashMap<String, String>();

        // strip table prefix
        if (tableName.startsWith(FORM_PREFIX_TABLE_NAME)) {
            tableName = tableName.substring(FORM_PREFIX_TABLE_NAME.length());
        }
        
        // get forms mapped to the table name
        columnList = formColumnCache.get(tableName);
        indexesList = formColumnCache.getIndexes(tableName);
        if (columnList == null) {
            Date requestTime = new Date();
            
            LogUtil.debug(FormDataDaoImpl.class.getName(), "======== Build Form Column Cache for table \""+ tableName +"\" START ========");
            columnList = new HashSet<String>();
            indexesList = new HashSet<String>();

            Collection<FormDefinition> formList = getFormDefinitionDao().loadFormDefinitionByTableName(tableName);
            Collection<BuilderDefinition> builderDefs = getBuilderDefinitionDao().find(" and type = ? and id = ?", new String[]{CustomFormDataTableUtil.TYPE, FormDataDaoImpl.FORM_PREFIX_TABLE_NAME + tableName}, null, null, null, null, null);
            
            Pattern pattern = Pattern.compile("^[0-9a-zA-Z_\\-]+$");
            
            if ((formList != null && !formList.isEmpty()) || (builderDefs != null && !builderDefs.isEmpty())) {
                if (formList != null && !formList.isEmpty()) {
                    for (FormDefinition formDef : formList) {
                        // get JSON
                        String json = formDef.getJson();
                        if (json != null) {
                            try {
                                Form form = (Form) getFormService().createElementFromJson(json, false);
                                Collection<String> tempColumnList = new HashSet<String>();
                                findAllElementIds(form, tempColumnList);

                                LogUtil.debug(FormDataDaoImpl.class.getName(), "Columns of Form \"" + formDef.getId() + "\" [" + formDef.getAppId() + " v" + formDef.getAppVersion() + "] - " + tempColumnList.toString());
                                String formContext = "Form \"" + formDef.getId() + "\" [" + formDef.getAppId() + " v" + formDef.getAppVersion() + "]";
                                for (String c : tempColumnList) {
                                    recordColumnId(c, formContext, pattern, checkDuplicateMap, columnList);
                                }
                            } catch (Exception e) {
                                LogUtil.debug(FormDataDaoImpl.class.getName(), "JSON definition of form["+formDef.getAppId()+":"+formDef.getAppVersion()+":"+formDef.getId()+"] is either protected or corrupted.");
                            }
                        }
                    }
                }
                if (builderDefs != null && !builderDefs.isEmpty()) {
                    for (BuilderDefinition def : builderDefs) {
                        try {
                            JSONObject defObj = new JSONObject(def.getJson());
                            if (defObj.has("columns")) {
                                JSONObject columnsObj = defObj.getJSONObject("columns");
                                Iterator keys = columnsObj.keys();
                                String customTableContext = "custom table \"" + tableName + "\" [" + def.getAppId() + " v" + def.getAppVersion() + "]";
                                while (keys.hasNext()) {
                                    String c = (String) keys.next();
                                    recordColumnId(c, customTableContext, pattern, checkDuplicateMap, columnList);
                                }
                            }
                            
                            if (defObj.has("indexes")) {
                                JSONObject indexesObj = defObj.getJSONObject("indexes");
                                Iterator ikeys = indexesObj.keys();
                                while (ikeys.hasNext()) {
                                    String c = (String) ikeys.next();
                                    indexesList.add(c);
                                }
                            }
                        } catch (Exception e) {
                            LogUtil.error(FormDataDaoImpl.class.getName(), e, "fail to retrieve columns for custom table \"" + tableName + "\" [" + def.getAppId() + " v" + def.getAppVersion() + "]");
                        }
                    }
                }

                //remove predefined column
                columnList.remove(FormUtil.PROPERTY_ID);
                columnList.remove(FormUtil.PROPERTY_DATE_CREATED);
                columnList.remove(FormUtil.PROPERTY_DATE_MODIFIED);
                columnList.remove(FormUtil.PROPERTY_CREATED_BY);
                columnList.remove(FormUtil.PROPERTY_CREATED_BY_NAME);
                columnList.remove(FormUtil.PROPERTY_MODIFIED_BY);
                columnList.remove(FormUtil.PROPERTY_MODIFIED_BY_NAME);

                LogUtil.debug(FormDataDaoImpl.class.getName(), "All Columns - " + columnList.toString());
                formColumnCache.put(tableName, columnList, requestTime);
                formColumnCache.putIndexes(tableName, indexesList, requestTime);
            }
            LogUtil.debug(FormDataDaoImpl.class.getName(), "======== Build Form Column Cache for table \""+ tableName +"\" END   ========");
        }
        return columnList;
    }
    
    public Collection<String> syncFormDefinitionColumnNamesCache(String tableName) {
        Collection<String> columnList;
        // strip table prefix
        if (tableName.startsWith(FORM_PREFIX_TABLE_NAME)) {
            tableName = tableName.substring(FORM_PREFIX_TABLE_NAME.length());
        }
        
        final String fTableName = tableName;
        final String profile = HostManager.getCurrentProfile();
        
        columnList = formColumnCache.get(tableName);
        if (columnList == null) {
            if (!cacheInProgress.contains(profile + ":" + fTableName)) {
                cacheInProgress.add(profile + ":" + fTableName);
                Thread startThread = new PluginThread(new Runnable() {
                    @Override
                    public void run() {
                        getFormDefinitionColumnNames(fTableName);
                        cacheInProgress.remove(profile + ":" + fTableName);
                    }
                });
                startThread.setDaemon(true);
                startThread.start();
            }
        }
        return columnList;
    }
    
    /**
     * Returns EntityName of form mapped to a table & column
     * @param tableName
     * @param columnName
     * @return
     */
    @Override
    public String getEntityName(String tableName, String columnName) {
        // strip table prefix
        if (tableName.startsWith(FORM_PREFIX_TABLE_NAME)) {
            tableName = tableName.substring(FORM_PREFIX_TABLE_NAME.length());
        }

        // get forms mapped to the table name
        Collection<FormDefinition> formList = getFormDefinitionDao().loadFormDefinitionByTableName(tableName);
        for (FormDefinition formDef : formList) {
            // get JSON
            String json = formDef.getJson();
            if (json != null) {
                Form form = (Form) getFormService().createElementFromJson(json);
                String formTableName = form.getPropertyString(FormUtil.PROPERTY_TABLE_NAME);
                if (tableName.equals(formTableName) && FormUtil.findElement(columnName, form, null) != null) {
                    return getFormEntityName(form);
                }
            }
        }
        return null;
    }

    /**
     * Recurse into child elements to find add all element property ID to columnList.
     * @param element
     * @param columnList
     */
    protected void findAllElementIds(org.joget.apps.form.model.Element element, Collection<String> columnList) {
        Collection<String> fieldNames = element.getDynamicFieldNames();
        if (fieldNames != null && !fieldNames.isEmpty()) {
            columnList.addAll(fieldNames);
        }
        if (!(element instanceof FormContainer) && element.getProperties() != null) {
            String id = element.getPropertyString(FormUtil.PROPERTY_ID);
            if (id != null && !id.isEmpty()) {
                columnList.add(id);
            }
        }
        if (!(element instanceof AbstractSubForm)) { // do not recurse into subforms
            Collection<org.joget.apps.form.model.Element> children = element.getChildren();
            if (children != null) {
                for (org.joget.apps.form.model.Element child : children) {
                    findAllElementIds(child, columnList);
                }
            }
        }
    }

    protected void closeSession(Session session) {
        if (session != null && session.isOpen()) {
            session.close();
        }
    }    

    public List<Map<String, Object>> findCustomQuery(Form form, final String[] fields, final String[] alias, final String[] joins, final String condition, final Object[] params, final String[] groupBys, final String havingCondition, final BigDecimal[] havingParams, final String sort, final Boolean desc, final Integer start, final Integer rows) {
        final String entityName = getFormEntityName(form);
        final String newTableName = getFormTableName(form);

        return internalFindCustom(entityName, newTableName, fields, alias, joins, condition, params, groupBys, havingCondition, havingParams, sort, desc, start, rows);
    }

    public List<Map<String, Object>> findCustomQuery(String formDefId, String tableName, final String[] fields, final String[] alias, final String[] joins, final String condition, final Object[] params, final String[] groupBys, final String havingCondition, final BigDecimal[] havingParams, final String sort, final Boolean desc, final Integer start, final Integer rows) {
        final String entityName = getFormEntityName(formDefId);
        final String newTableName = getFormTableName(formDefId, tableName);

        return internalFindCustom(entityName, newTableName, fields, alias, joins, condition, params, groupBys, havingCondition, havingParams, sort, desc, start, rows);
    }

    public Long countCustomQuery(Form form, final String[] joins, final String condition, final Object[] params, final String[] groupBys, final String havingCondition, final BigDecimal[] havingParams) {
        final String entityName = getFormEntityName(form);
        final String newTableName = getFormTableName(form);

        return internalCountCustom(entityName, newTableName, joins, condition, params, groupBys, havingCondition, havingParams);
    }

    public Long countCustomQuery(String formDefId, String tableName, final String[] joins, final String condition, final Object[] params, final String[] groupBys, final String havingCondition, final BigDecimal[] havingParams) {
        final String entityName = getFormEntityName(formDefId);
        final String newTableName = getFormTableName(formDefId, tableName);

        return internalCountCustom(entityName, newTableName, joins, condition, params, groupBys, havingCondition, havingParams);
    }
    
    /**
     * Query to find a list of matching form rows.
     * @param entityName
     * @param tableName
     * @param fields
     * @param alias
     * @param joinTableNames
     * @param condition
     * @param params
     * @param sort
     * @param havingCondition
     * @param groupBys
     * @param havingParams
     * @param desc
     * @param start
     * @param rows
     * @return
     */
    protected List<Map<String, Object>> internalFindCustom(final String entityName, final String tableName, final String[] fields, final String[] alias, final String[] joinTableNames, final String condition, final Object[] params, final String[] groupBys, final String havingCondition, final BigDecimal[] havingParams, final String sort, final Boolean desc, final Integer start, final Integer rows) {
        // get hibernate template
        Session session = getJoinHibernateSession(tableName, joinTableNames);

        try {
            
            String fieldsQuery = "e";
            if (fields != null && fields.length > 0) {
                fieldsQuery = "";
                for (String f : fields) {
                    if (!fieldsQuery.isEmpty()) {
                        fieldsQuery += ", ";
                    }
                    fieldsQuery += f;
                }
            }
            
            String conditionQuery = "";
            if (condition != null && !condition.isEmpty()) {
                String newCondition = StringUtil.replaceOrdinalParameters(condition, params);
                conditionQuery = " " + newCondition;
            }
            String havingConditionQuery = "";
            if (havingCondition != null && !havingCondition.isEmpty()) {
                havingConditionQuery = " HAVING " + havingCondition;
            }
            
            String joinQuery = "";
            if (joinTableNames != null && joinTableNames.length > 0) {
                for (String t : joinTableNames) {
                    if (!t.equals(WORKFLOW_ASSIGNMENT)) { //no need to join for WORKFLOW_ASSIGNMENT, it is just use to include the assignment related hibernate mapping file
                        joinQuery += ", ";
                        if (t.startsWith(FORM_PREFIX_TABLE_NAME)) {
                            t = t.substring(FORM_PREFIX_TABLE_NAME.length());
                        }
                        joinQuery += FORM_PREFIX_TABLE_NAME + t + " AS " + t;
                    }
                }
                joinQuery += " ";
            }
            
            String query = "SELECT " + fieldsQuery + " FROM " + tableName + " e " + joinQuery + conditionQuery;
            
            if (groupBys != null && groupBys.length > 0) {
                String groupByQuery = "";
                for (String f : groupBys) {
                    if (!groupByQuery.isEmpty()) {
                        groupByQuery += ", ";
                    }
                    groupByQuery += f;
                }
                query += " GROUP BY " + groupByQuery + havingConditionQuery;
            }

            if ((sort != null && !sort.trim().isEmpty()) && !query.toLowerCase().contains("order by")) {
                String sortQuery = sort;
                query += " ORDER BY " + sortQuery;

                if (desc) {
                    query += " DESC";
                }
            }
            Query q = session.createQuery(processQuery(query));

            int s = (start == null) ? 0 : start;
            q.setFirstResult(s);

            if (rows != null && rows > 0) {
                q.setMaxResults(rows);
            }

            int i = 1;
            if (params != null) {
                for (Object param : params) {
                    q.setParameter(i, param);
                    i++;
                }
            }
            if (groupBys != null && groupBys.length > 0 && havingParams != null) {
                for (BigDecimal param : havingParams) {
                    q.setBigDecimal(i, param);
                    i++;
                }
            }

            Collection result = q.list();

            List<Map<String, Object>> rowSet = new ArrayList<Map<String, Object>>();
            for (Object o : result) {
                Map<String, Object> r = new HashMap<String, Object>();
                if (o instanceof FormRow) { //if there is no join tables, it return as FormRow
                    r = (Map<String, Object>) ((FormRow) o).getCustomProperties();
                } else {
                    Object[] arr = (!o.getClass().isArray()) ? new Object[] { o } : (Object[]) o;
                    
                    for (int j = 0; j < alias.length; j++) {
                        Object tempValue = arr[j];
                        if (tempValue == null) {
                            tempValue = "";
                        } else if (!(tempValue instanceof Date)) {
                            tempValue = tempValue.toString();
                        }

                        if (alias[j].contains(".")) {
                            String prefix = alias[j].substring(0, alias[j].indexOf("."));
                            String name = alias[j].substring(alias[j].indexOf(".") + 1);

                            Map<String, Object> sub = (Map<String, Object>) r.get(prefix);
                            if (sub == null) {
                                sub = new HashMap<String, Object>();
                            }
                            sub.put(name, tempValue);
                            r.put(prefix, sub);
                        }
                        r.put(alias[j], tempValue);
                    }
                }
                rowSet.add(r);
            }
            return rowSet;
        } finally {
            closeSession(session);
        }
    }

    /**
     * Query total row count for a form.
     * @param entityName
     * @param tableName
     * @param joinTableNames
     * @param condition
     * @param params
     * @param havingCondition
     * @param havingParams
     * @param groupBys
     * @return
     */
    protected Long internalCountCustom(final String entityName, final String tableName, final String[] joinTableNames, final String condition, final Object[] params, final String[] groupBys, final String havingCondition, final BigDecimal[] havingParams) {
        // get hibernate template
        Session session = getJoinHibernateSession(tableName, joinTableNames);
        try {
            String selectField = "*"; 
            String groupByQuery = "";
            
            String conditionQuery = "";
            if (condition != null && !condition.isEmpty()) {
                String newCondition = StringUtil.replaceOrdinalParameters(condition, params);
                conditionQuery = " " + newCondition;
            }
            String havingConditionQuery = "";
            if (havingCondition != null && !havingCondition.isEmpty()) {
                havingConditionQuery = " HAVING " + havingCondition;
            }
            
            if (groupBys != null && groupBys.length > 0) {
                selectField = groupBys[0];
                for (String f : groupBys) {
                    if (!groupByQuery.isEmpty()) {
                        groupByQuery += ", ";
                    }
                    groupByQuery += f;
                }
                groupByQuery = " GROUP BY " + groupByQuery + havingConditionQuery;
            }
            
            String joinQuery = "";
            if (joinTableNames != null && joinTableNames.length > 0) {
                for (String t : joinTableNames) {
                    if (!t.equals(WORKFLOW_ASSIGNMENT)) { //no need to join for WORKFLOW_ASSIGNMENT, it is just use to include the assignment related hibernate mapping file
                        joinQuery += ", ";
                        if (t.startsWith(FORM_PREFIX_TABLE_NAME)) {
                            t = t.substring(FORM_PREFIX_TABLE_NAME.length());
                        }
                        joinQuery += FORM_PREFIX_TABLE_NAME + t + " AS " + t;
                    }
                }
                joinQuery += " ";
            }
            
            String query = "SELECT COUNT("+selectField+") FROM " + tableName + " e " + joinQuery + conditionQuery + groupByQuery;
            
            Query q = session.createQuery(processQuery(query));

            int i = 1;
            if (params != null) {
                for (Object param : params) {
                    q.setParameter(i, param);
                    i++;
                }
            }
            if (groupBys != null && groupBys.length > 0 && havingParams != null) {
                for (BigDecimal param : havingParams) {
                    q.setBigDecimal(i, param);
                    i++;
                }
            }

            if (groupBys != null && groupBys.length > 0) {
                return ((long) q.list().size());
            } else {
                return ((Long) q.iterate().next());
            }
        } finally {
            closeSession(session);
        }
    }
    
    // least recently used (LRU) cache to hold processed queries
    static Map<String, String> processedQueryCache = Collections.synchronizedMap(new LRUMap(200));
    
    protected String processQuery(String query) {
        try {
            // lookup from LRU cache
            String cacheKey = StringUtil.md5Base16Utf8(query); // hash to minimize memory usage
            String result = processedQueryCache.get(cacheKey);
            if (result != null) {
                return result;
            }
                
            Pattern pattern = Pattern.compile("(\\w+\\.customProperties\\.)([0-9]\\w*)");
            Matcher matcher = pattern.matcher(query);
            while (matcher.find()) {
                query = query.replaceAll(StringUtil.escapeRegex(matcher.group()), StringUtil.escapeRegex(matcher.group(1)) + "t__" + StringUtil.escapeRegex(matcher.group(2)));
            }
            // save into cache
            processedQueryCache.put(cacheKey, query);                       
        } catch (Exception e) {
            LogUtil.error(query, e, query);
        }
        return query;
    }
}
