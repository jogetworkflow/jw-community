package org.joget.apps.app.service;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import jakarta.persistence.EntityNotFoundException;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UnsupportedEncodingException;
import java.io.Writer;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.collections.map.ListOrderedMap;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang.StringUtils;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.ResetCommand;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.hibernate.ObjectNotFoundException;
import org.hibernate.SessionFactory;
import org.hibernate.exception.SQLGrammarException;
import org.hibernate.proxy.HibernateProxy;
import org.joget.apps.app.dao.*;
import org.joget.apps.app.model.AbstractAppVersionedObject;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.AppImportExportAwarePlugin;
import org.joget.apps.app.model.AppResource;
import org.joget.apps.app.model.BuilderDefinition;
import org.joget.apps.app.model.CustomBuilder;
import org.joget.apps.app.model.CustomBuilderCallback;
import org.joget.apps.app.model.CustomBuilderCloneCallback;
import org.joget.apps.app.model.DatalistDefinition;
import org.joget.apps.app.model.EnvironmentVariable;
import org.joget.apps.app.model.FormDefinition;
import org.joget.apps.app.model.ImportAppException;
import org.joget.apps.app.model.Message;
import org.joget.apps.app.model.PackageActivityForm;
import org.joget.apps.app.model.PackageActivityPlugin;
import org.joget.apps.app.model.PackageDefinition;
import org.joget.apps.app.model.PackageParticipant;
import org.joget.apps.app.model.PluginDefaultProperties;
import org.joget.apps.app.model.ProcessFormModifier;
import org.joget.apps.app.model.StartProcessFormModifier;
import org.joget.apps.app.model.UserviewDefinition;
import org.joget.apps.datalist.service.DataListUtil;
import org.joget.apps.form.dao.FormDataDao;
import org.joget.apps.form.dao.FormDataDaoImpl;
import org.joget.apps.form.lib.LinkButton;
import org.joget.apps.form.lib.SaveAsDraftButton;
import org.joget.apps.form.lib.SubmitButton;
import org.joget.apps.form.lib.TextField;
import org.joget.apps.form.lib.WorkflowFormBinder;
import org.joget.apps.form.model.*;
import org.joget.apps.form.service.CustomFormDataTableUtil;
import org.joget.apps.form.service.FileUtil;
import org.joget.apps.form.service.FormService;
import org.joget.apps.form.service.FormUtil;
import org.joget.apps.userview.model.UserviewSetting;
import org.joget.apps.userview.service.UserviewService;
import org.joget.apps.userview.service.UserviewUtil;
import org.joget.apps.workflow.lib.AssignmentCompleteButton;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.FileManager;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.PluginThread;
import org.joget.commons.util.ResourceBundleUtil;
import org.joget.commons.util.SecurityUtil;
import org.joget.commons.util.ServerUtil;
import org.joget.commons.util.SetupManager;
import org.joget.commons.util.StringUtil;
import org.joget.commons.util.UuidGenerator;
import org.joget.directory.model.Group;
import org.joget.directory.model.User;
import org.joget.directory.dao.GroupDao;
import org.joget.directory.model.service.DirectoryUtil;
import org.joget.plugin.base.Plugin;
import org.joget.plugin.base.PluginManager;
import org.joget.plugin.property.model.PropertyEditable;
import org.joget.workflow.model.WorkflowActivity;
import org.joget.workflow.model.WorkflowAssignment;
import org.joget.workflow.model.WorkflowPackage;
import org.joget.workflow.model.WorkflowProcess;
import org.joget.workflow.model.WorkflowProcessLink;
import org.joget.workflow.model.WorkflowProcessResult;
import org.joget.workflow.model.WorkflowVariable;
import org.joget.workflow.model.dao.WorkflowProcessLinkDao;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.joget.workflow.model.dao.ProcessMigrationResult;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;
import org.joget.workflow.util.WorkflowUtil;
import org.json.JSONArray;
import org.json.JSONObject;
import org.simpleframework.xml.Serializer;
import org.simpleframework.xml.core.Persister;
import org.simpleframework.xml.transform.RegistryMatcher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/**
 * Implementation of AppService interface
 * 
 */
@Service("appService")
@Lazy
public class AppServiceImpl implements AppService {

    @Autowired
    FormService formService;
    @Autowired
    WorkflowManager workflowManager;
    @Autowired
    WorkflowUserManager workflowUserManager;
    @Autowired
    AppDefinitionDao appDefinitionDao;
    @Autowired
    DatalistDefinitionDao datalistDefinitionDao;
    @Autowired
    UserviewDefinitionDao userviewDefinitionDao;
    @Autowired
    BuilderDefinitionDao builderDefinitionDao;
    @Autowired
    MessageDao messageDao;
    @Autowired
    EnvironmentVariableDao environmentVariableDao;
    @Autowired
    AppResourceDao appResourceDao;
    @Autowired
    PluginDefaultPropertiesDao pluginDefaultPropertiesDao;
    @Autowired
    PackageDefinitionDao packageDefinitionDao;
    @Autowired
    PluginManager pluginManager;
    @Autowired
    FormDataDao formDataDao;
    @Autowired(required = false)
    PlatformTransactionManager transactionManager;
    @Autowired(required = false)
    @Qualifier("app")
    SessionFactory appSessionFactory;
    @Autowired
    FormColumnCache formColumnCache;
    @Autowired
    UserviewService userviewService;
    @Autowired
    WorkflowAssignmentDao workflowAssignmentDao;
    @Autowired
    WorkflowProcessLinkDao workflowProcessLinkDao;
    @Autowired
    GroupDao groupDao;
    //----- Workflow use cases ------
    
    final protected Map<String, String> processMigration = new ConcurrentHashMap<String, String>();
    // Cross-node file lock guarding a single app version's process update/migration; see
    // ProcessUpdateLockManager for the locking protocol itself.
    private final ProcessUpdateLockManager processUpdateLockManager;
    // Intent paths whose resume is waiting, for a lock held elsewhere or for the database, so the
    // recovery thread's retries log that once rather than every minute.
    private final Set<String> reportedDeferredResumes = ConcurrentHashMap.newKeySet();
    // The attempt count this JVM last wrote to each intent it failed to finish. The recovery thread
    // retries while anything is deferred, and only a deferred intent should be tried again: one
    // already counted waits for the next startup, unless a new save has since rewritten it.
    private final Map<String, Integer> countedResumeAttempts = new ConcurrentHashMap<String, Integer>();
    // Deploys that have looked at the process update lock and not yet registered their migration, counted
    // per lock key. While one is pending the lock is not released under it. Guarded by its own monitor.
    private final Map<String, Integer> pendingProcessDeploys = new HashMap<String, Integer>();
    // Lock keys whose release was skipped because a deploy was pending. That deploy makes the release
    // when it ends without a migration. Guarded by pendingProcessDeploys' monitor.
    private final Set<String> skippedProcessUpdateReleases = new HashSet<String>();

    //A shutdown closes the datasource under the migration thread, after which every remaining
    //instance fails identically. Stop the batch instead of grinding through the rest: what is
    //left stays on its current process version and is resumed on the next startup.
    private final static int PROCESS_MIGRATION_MAX_CONSECUTIVE_ERRORS = Math.max(1, Integer.getInteger("wflow.processMigrationMaxConsecutiveErrors", 10));
    private final static int PROCESS_MIGRATION_PROGRESS_INTERVAL = Math.max(1, Integer.getInteger("wflow.processMigrationProgressInterval", 500));
    private final static int PROCESS_MIGRATION_LOG_ID_SAMPLE = 20;

    //field names in the migration intent sidecar; see recordProcessMigrationIntent
    protected final static String PROCESS_MIGRATION_INTENT_APP_ID = "appId";
    protected final static String PROCESS_MIGRATION_INTENT_APP_VERSION = "appVersion";
    protected final static String PROCESS_MIGRATION_INTENT_PACKAGE_ID = "packageId";
    protected final static String PROCESS_MIGRATION_INTENT_FROM_VERSION = "fromVersion";
    //the version the migration was started towards. A resume migrates to the app's current package
    //version instead, since the package may have moved on since; this is only read when the app
    //has no valid version to go by. See linkAppToValidVersion.
    protected final static String PROCESS_MIGRATION_INTENT_TO_VERSION = "toVersion";
    protected final static String PROCESS_MIGRATION_INTENT_USERNAME = "username";
    //when the intent was written, which tells a leftover from a save this server may still be
    //running. See linkAppToValidVersion.
    protected final static String PROCESS_MIGRATION_INTENT_STARTED_AT = "startedAt";
    protected final static String PROCESS_MIGRATION_INTENT_NODE = "node";
    protected final static String PROCESS_MIGRATION_INTENT_ATTEMPT = "attempt";

    //A migration that fails for a reason a restart cannot fix would otherwise be retried on every
    //single startup, re-walking every instance each time. Give up after a few attempts and say so.
    private final static int PROCESS_MIGRATION_MAX_RESUME_ATTEMPTS = Math.max(1, Integer.getInteger("wflow.processMigrationMaxResumeAttempts", 3));

    public AppServiceImpl() {
        this(new ProcessUpdateLockManager());
    }

    AppServiceImpl(ProcessUpdateLockManager processUpdateLockManager) {
        this.processUpdateLockManager = processUpdateLockManager;
    }

    /**
     * Retrieves the workflow process definition for a specific app version.
     * @param appId
     * @param version
     * @param processDefId
     * @return
     */
    @Override
    public WorkflowProcess getWorkflowProcessForApp(String appId, String version, String processDefId) {
        AppDefinition appDef = getAppDefinition(appId, version);
        PackageDefinition packageDef = appDef.getCachedPackageDefinition();
        String processDefIdWithVersion = AppUtil.getProcessDefIdWithVersion(packageDef.getId(), packageDef.getVersion().toString(), processDefId);
        WorkflowProcess process = workflowManager.getProcess(processDefIdWithVersion);
        return process;
    }

//    /**
//     * Retrieves the app definition for a specific workflow process.
//     * @param activityId
//     * @return
//     */
//    public AppDefinition getAppDefinitionForWorkflowProcess(String processId) {
//        AppDefinition appDef = null;
//        String processDefId = workflowManager.getProcessDefIdByInstanceId(processId);
//        String packageId = WorkflowUtil.getProcessDefPackageId(processDefId);
//        Long packageVersion = new Long(WorkflowUtil.getProcessDefVersion(processDefId));
//        PackageDefinition packageDef = packageDefinitionDao.loadPackageDefinitionByProcess(packageId, packageVersion, processDefId);
//        appDef = packageDef.getAppDefinition();
//        return appDef;
//    }
//
    /**
     * Retrieves the app definition for a specific workflow activity assignment.
     * @param activityId
     * @return
     */
    @Override
    public AppDefinition getAppDefinitionForWorkflowActivity(String activityId) {
        AppDefinition appDef = null;

        WorkflowActivity activity = workflowManager.getActivityById(activityId);
        if (activity != null) {
            String processDefId = activity.getProcessDefId();
            WorkflowProcess process = workflowManager.getProcess(processDefId);
            if (process != null) {
                String packageId = process.getPackageId();
                Long packageVersion = Long.parseLong(process.getVersion());
                appDef = packageDefinitionDao.getAppDefinitionByPackage(packageId, packageVersion);
                
                if (appDef == null) {
                    appDef = getPublishedAppDefinition(packageId);
                }
            }
        }
        // set into thread
        AppUtil.setCurrentAppDefinition(appDef);
        return appDef;
    }
    
    /**
     * Retrieves the app definition for a specific workflow process.
     * @param processId
     * @return
     */
    @Override
    public AppDefinition getAppDefinitionForWorkflowProcess(String processId) {
        String processDefId = workflowManager.getProcessDefId(processId);
        return getAppDefinitionWithProcessDefId(processDefId);
    }
    
    /**
     * Retrieves the app definition for a specific workflow process definition id.
     * @param processDefId
     * @return
     */
    @Override
    public AppDefinition getAppDefinitionWithProcessDefId(String processDefId) {
        AppDefinition appDef = null;

        if (processDefId != null && !processDefId.isEmpty()) {
            processDefId = workflowManager.getConvertedLatestProcessDefId(processDefId);
            String[] params = processDefId.split("#");
            String packageId = params[0];
            Long packageVersion = Long.parseLong(params[1]);

            appDef = packageDefinitionDao.getAppDefinitionByPackage(packageId, packageVersion);
        }
        
        // set into thread
        AppUtil.setCurrentAppDefinition(appDef);
        return appDef;
    }
    
    /**
     * Retrieve a form for a specific activity instance
     * @param appId
     * @param version
     * @param activityId
     * @param formData
     * @param formUrl
     * @return
     */
    @Override
    public PackageActivityForm viewAssignmentForm(String appId, String version, String activityId, FormData formData, String formUrl) {
        return viewAssignmentForm(appId, version, activityId, formData, formUrl, null);
    }

    /**
     * Retrieve a form for a specific activity instance
     * @param appId
     * @param version
     * @param activityId
     * @param formData
     * @param formUrl
     * @param cancelUrl
     * @return
     */
    @Override
    public PackageActivityForm viewAssignmentForm(String appId, String version, String activityId, FormData formData, String formUrl, String cancelUrl) {
        AppDefinition appDef = getAppDefinition(appId, version);
        WorkflowAssignment assignment = workflowManager.getAssignment(activityId);
        return viewAssignmentForm(appDef, assignment, formData, formUrl, cancelUrl);
    }
    
    /**
     * Retrieve a form for a specific activity instance
     * @param appDef
     * @param assignment
     * @param formData
     * @param formUrl
     * @return
     */
    @Override
    public PackageActivityForm viewAssignmentForm(AppDefinition appDef, WorkflowAssignment assignment, FormData formData, String formUrl) {
        return viewAssignmentForm(appDef, assignment, formData, formUrl, null);
    }
    
    /**
     * Retrieve a form for a specific activity instance
     * @param appDef
     * @param assignment
     * @param formData
     * @param formUrl
     * @param cancelUrl
     * @return
     */
    @Override
    public PackageActivityForm viewAssignmentForm(AppDefinition appDef, WorkflowAssignment assignment, FormData formData, String formUrl, String cancelUrl) {
        String activityId = assignment.getActivityId();
        String processId = assignment.getProcessId();
        String processDefId = assignment.getProcessDefId();
        String activityDefId = assignment.getActivityDefId();
        
        Form form = null;
        PackageActivityForm activityForm = null;
        Collection<FormAction> formActions = new ArrayList<FormAction>();
        
        // get origin process id
        String originProcessId = getOriginProcessId(processId);

        // get mapped form
        if (formData == null) {
            formData = new FormData();
        }
        formData.setAssignment(assignment);
        formData.setActivityId(activityId);
        formData.setProcessId(processId);
        formData.setPrimaryKeyValue(originProcessId);
        
        if (appDef != null) {
            activityForm = retrieveMappedForm(appDef.getAppId(), appDef.getVersion().toString(), processDefId, activityDefId);

            // decorate form with actions
            if (activityForm != null && activityForm.getFormId() != null && !activityForm.getFormId().isEmpty() && !activityForm.getDisableSaveAsDraft()) {
                Element saveButton = (Element) pluginManager.getPlugin(SaveAsDraftButton.class.getName());
                saveButton.setProperty(FormUtil.PROPERTY_ID, "saveAsDraft");
                saveButton.setProperty("label", ResourceBundleUtil.getMessage("form.button.saveAsDraft"));
                formActions.add((FormAction) saveButton);
            }
        }
        
        //add complete button & cancel button
        Element completeButton = (Element) pluginManager.getPlugin(AssignmentCompleteButton.class.getName());
        completeButton.setProperty(FormUtil.PROPERTY_ID, AssignmentCompleteButton.DEFAULT_ID);
        completeButton.setProperty("label", ResourceBundleUtil.getMessage("form.button.complete"));
        formActions.add((FormAction) completeButton);
        if (cancelUrl != null && !cancelUrl.isEmpty()) {
            Element cancelButton = (Element) pluginManager.getPlugin(LinkButton.class.getName());
            cancelButton.setProperty(FormUtil.PROPERTY_ID, "cancel");
            cancelButton.setProperty("label", ResourceBundleUtil.getMessage("general.method.label.cancel"));
            cancelButton.setProperty("url", cancelUrl);
            cancelButton.setProperty("cssClass", cancelButton.getPropertyString("cssClass") + " btn-secondary");
            formActions.add((FormAction) cancelButton);
        }
        
        //retrieve form mapped to activity
        if (appDef != null && activityForm != null) {
            form = retrieveForm(appDef, activityForm, formData, assignment, formActions);
        }
        
        //create a default form if the activity form not exist
        if (form == null) {
            form = createDefaultForm(processId, formData);
            form.getActions().addAll(formActions);
        }

        // set action URL
        form.setProperty("url", formUrl);
        form = decorateFormActions(form);
        
        // set to definition
        if (activityForm == null) {
            activityForm = new PackageActivityForm();
        }
        activityForm.setForm(form);

        if (PackageActivityForm.ACTIVITY_FORM_TYPE_EXTERNAL.equals(activityForm.getType())) {
            // set external URL
            String externalUrl = AppUtil.processHashVariable(activityForm.getFormUrl(), assignment, null, null);
            if (externalUrl.indexOf("?") >= 0) {
                if (!externalUrl.endsWith("?") && !externalUrl.endsWith("&")) {
                    externalUrl += "&";
                }
            } else {
                externalUrl += "?";
            }
            activityForm.setFormUrl(externalUrl);
        }        
        
        return activityForm;
    }
    
    public void executeStartProcessFormModifier(Form form, FormData formData, AppDefinition appDef, String processDefId) {
        if (processDefId != null) {
            String processDefIdWithoutVersion = WorkflowUtil.getProcessDefIdWithoutVersion(processDefId);
            PackageDefinition packageDef = appDef.getCachedPackageDefinition();
            if (packageDef != null) {
                PackageActivityPlugin actPlugin = packageDef.getPackageActivityPlugin(processDefIdWithoutVersion, WorkflowUtil.ACTIVITY_DEF_ID_RUN_PROCESS);
                if (actPlugin != null) {
                    Plugin plugin = pluginManager.getPlugin(actPlugin.getPluginName());
                    if (plugin != null && plugin instanceof StartProcessFormModifier) {
                        Map propertiesMap = AppPluginUtil.getDefaultProperties(plugin, actPlugin.getPluginProperties(), appDef, null);
                        if (plugin instanceof PropertyEditable) {
                            ((PropertyEditable) plugin).setProperties(propertiesMap);
                        }
                        ((StartProcessFormModifier) plugin).modify(form, formData, processDefId);
                    }
                }
            }
        }
    }
    
    public void executeProcessFormModifier(Form form, FormData formData, WorkflowAssignment assignment, AppDefinition appDef) {
        if (assignment != null) {
            String processDefIdWithoutVersion = WorkflowUtil.getProcessDefIdWithoutVersion(assignment.getProcessDefId());
            PackageDefinition packageDef = appDef.getCachedPackageDefinition();
            if (packageDef != null) {
                PackageActivityPlugin actPlugin = packageDef.getPackageActivityPlugin(processDefIdWithoutVersion, assignment.getActivityDefId());
                if (actPlugin != null) {
                    Plugin plugin = pluginManager.getPlugin(actPlugin.getPluginName());
                    if (plugin != null && plugin instanceof ProcessFormModifier) {
                        Map propertiesMap = AppPluginUtil.getDefaultProperties(plugin, actPlugin.getPluginProperties(), appDef, assignment);
                        if (plugin instanceof PropertyEditable) {
                            ((PropertyEditable) plugin).setProperties(propertiesMap);
                        }
                        ((ProcessFormModifier) plugin).modify(form, formData, assignment);
                    }
                }
            }
        }
    }
    
    /**
     * Process a submitted form to complete an assignment
     * @param form
     * @param assignment
     * @param formData
     * @param workflowVariableMap
     * @return
     */
    @Override
    public FormData completeAssignmentForm(Form form, WorkflowAssignment assignment, FormData formData, Map<String, String> workflowVariableMap) {
        if (formData == null) {
            formData = new FormData();
        }

        // get assignment
        String activityId = assignment.getActivityId();
        String processId = assignment.getProcessId();
        String processDefId = assignment.getProcessDefId();
        String activityDefId = assignment.getActivityDefId();

        final String key = activityId.intern();
        synchronized (key) {
            // get and submit mapped form
            if (form != null) {
                String originId = form.getPrimaryKeyValue(formData);
                boolean hasExistingRecord = true;
                if (formData.getLoadBinderData(form) != null && !formData.getLoadBinderData(form).isEmpty()) {
                    String id = formData.getLoadBinderData(form).iterator().next().getId();
                    if (id == null || id.isEmpty()) {
                        hasExistingRecord = false;
                    }
                }

                formData = submitForm(form, formData, false);

                if (!hasExistingRecord && processId.equals(originId) && !originId.equalsIgnoreCase(form.getPrimaryKeyValue(formData))) {
                    workflowProcessLinkDao.addWorkflowProcessLink(form.getPrimaryKeyValue(formData), processId);
                }
            }

            Map<String, String> errors = formData.getFormErrors();
            if (!formData.getStay() && (errors == null || errors.isEmpty())) {
                if (!executeProcessFormModifierSubmission(form, formData, assignment, AppUtil.getCurrentAppDefinition())) {
                    // accept assignment if necessary
                    if (!assignment.isAccepted()) {
                        workflowManager.assignmentAccept(activityId);
                    }
                    
                    if (formData.getWorkflowVariables() != null && !formData.getWorkflowVariables().isEmpty()) {
                        if (workflowVariableMap == null) {
                            workflowVariableMap = new HashMap<String, String>();
                        }
                        workflowVariableMap.putAll(formData.getWorkflowVariables()); //to handle workflow variables submitted from form fields
                    }

                    // complete assignment
                    String result = workflowManager.assignmentCompleteWithStatus(activityId, workflowVariableMap);
                    formData.addFormResult(AssignmentCompleteButton.DEFAULT_ID, result);
                }
            }
        }
        return formData;
    }

    /**
     * Process a submitted form to complete an assignment
     * @param appId
     * @param version
     * @param activityId
     * @param formData
     * @param workflowVariableMap
     * @return
     */
    @Override
    public FormData completeAssignmentForm(String appId, String version, String activityId, FormData formData, Map<String, String> workflowVariableMap) {
        // get assignment
        WorkflowAssignment assignment = workflowManager.getAssignment(activityId);
        String processDefId = assignment.getProcessDefId();
        String activityDefId = assignment.getActivityDefId();
        
        // get and submit mapped form
        PackageActivityForm paf = retrieveMappedForm(appId, version, processDefId, activityDefId);
        
        AppDefinition appDef = getAppDefinition(appId, version);
        Form form = retrieveForm(appDef, paf, formData, assignment, null);
        
        return completeAssignmentForm(form, assignment, formData, workflowVariableMap);
    }
    
    public WorkflowProcessResult executeStartProcessFormModifierSubmission(Form form, FormData formData, WorkflowProcessResult result, AppDefinition appDef) {
        if (form != null && result != null && appDef != null) {
            String processDefIdWithoutVersion = result.getProcess().getIdWithoutVersion();
            PackageDefinition packageDef = appDef.getCachedPackageDefinition();
            if (packageDef != null) {
                PackageActivityPlugin actPlugin = packageDef.getPackageActivityPlugin(processDefIdWithoutVersion, WorkflowUtil.ACTIVITY_DEF_ID_RUN_PROCESS);
                if (actPlugin != null) {
                    Plugin plugin = pluginManager.getPlugin(actPlugin.getPluginName());
                    if (plugin != null && plugin instanceof StartProcessFormModifier) {
                        Map propertiesMap = AppPluginUtil.getDefaultProperties(plugin, actPlugin.getPluginProperties(), appDef, null);
                        if (plugin instanceof PropertyEditable) {
                            ((PropertyEditable) plugin).setProperties(propertiesMap);
                        }
                        return ((StartProcessFormModifier) plugin).customSubmissionHandling(form, formData, result);
                    }
                }
            }
        }
        return null;
    }
    
    public boolean executeProcessFormModifierSubmission(Form form, FormData formData, WorkflowAssignment assignment, AppDefinition appDef) {
        if (form != null && assignment != null && appDef != null) {
            String processDefIdWithoutVersion = WorkflowUtil.getProcessDefIdWithoutVersion(assignment.getProcessDefId());
            PackageDefinition packageDef = appDef.getCachedPackageDefinition();
            if (packageDef != null) {
                PackageActivityPlugin actPlugin = packageDef.getPackageActivityPlugin(processDefIdWithoutVersion, assignment.getActivityDefId());
                if (actPlugin != null) {
                    Plugin plugin = pluginManager.getPlugin(actPlugin.getPluginName());
                    if (plugin != null && plugin instanceof ProcessFormModifier) {
                        Map propertiesMap = AppPluginUtil.getDefaultProperties(plugin, actPlugin.getPluginProperties(), appDef, assignment);
                        if (plugin instanceof PropertyEditable) {
                            ((PropertyEditable) plugin).setProperties(propertiesMap);
                        }
                        return ((ProcessFormModifier) plugin).customSubmissionHandling(form, formData, assignment);
                    }
                }
            }
        }
        return false;
    }

    /**
     * Retrieve form mapped to start a process
     * @param appId
     * @param version
     * @param processDefId
     * @param formData
     * @param formUrl
     * @return
     */
    @Override
    public PackageActivityForm viewStartProcessForm(String appId, String version, String processDefId, FormData formData, String formUrl) {
        AppDefinition appDef = getAppDefinition(appId, version);
        PackageActivityForm startFormDef = retrieveMappedForm(appId, version, processDefId, WorkflowUtil.ACTIVITY_DEF_ID_RUN_PROCESS);
        if (startFormDef != null) {
            if (startFormDef.getFormId() != null && !startFormDef.getFormId().isEmpty()) {
                // get mapped form
                Form startForm = retrieveForm(appDef, startFormDef, formData, null, null);
                if (startForm != null) {
                    // set action URL
                    startForm.setProperty("url", formUrl);

                    // decorate form with actions
                    Element submitButton = (Element) pluginManager.getPlugin(AssignmentCompleteButton.class.getName());
                    submitButton.setProperty(FormUtil.PROPERTY_ID, AssignmentCompleteButton.DEFAULT_ID);
                    submitButton.setProperty("label",  ResourceBundleUtil.getMessage("form.button.submit"));
                    startForm.addAction((FormAction) submitButton);
                    
                    //Start Process Form Modifier should execute before decorateFormActions in order for the custom actions add to form
                    executeStartProcessFormModifier(startForm, formData, appDef, processDefId);
                    
                    startForm = decorateFormActions(startForm);
                    
                    // set to definition
                    startFormDef.setForm(startForm);
                }
            }
            if (PackageActivityForm.ACTIVITY_FORM_TYPE_EXTERNAL.equals(startFormDef.getType())) {
                // set external URL
                String externalUrl = AppUtil.processHashVariable(startFormDef.getFormUrl(), null, null, null);
                if (externalUrl.indexOf("?") >= 0) {
                    if (!externalUrl.endsWith("?") && !externalUrl.endsWith("&")) {
                        externalUrl += "&";
                    }
                } else {
                    externalUrl += "?";
                }
                startFormDef.setFormUrl(externalUrl);
            }        
        }
        return startFormDef;
    }
    
    /**
     * Start a process through a form submission
     * @param appId
     * @param version
     * @param processDefId
     * @param formData
     * @param workflowVariableMap
     * @param originProcessId
     * @param formUrl
     * @return
     */
    @Override
    @Transactional
    public WorkflowProcessResult submitFormToStartProcess(String appId, String version, String processDefId, FormData formData, Map<String, String> workflowVariableMap, String originProcessId, String formUrl) {
        if (formData == null) {
            formData = new FormData();
        }

        // get form
        PackageActivityForm startFormDef = viewStartProcessForm(appId, version, processDefId, formData, formUrl);
        return submitFormToStartProcess(appId, version, startFormDef, processDefId, formData, workflowVariableMap, originProcessId);
    }

    /**
     * Start a process through a form submission
     * @param appId
     * @param version
     * @param startFormDef
     * @param processDefId
     * @param formData
     * @param workflowVariableMap
     * @param originProcessId
     * @return
     */
    @Override
    @Transactional
    public WorkflowProcessResult submitFormToStartProcess(String appId, String version, PackageActivityForm startFormDef, String processDefId, FormData formData, Map<String, String> workflowVariableMap, String originProcessId) {
        WorkflowProcessResult result = null;
        if (formData == null) {
            formData = new FormData();
        }

        AppDefinition appDef = getAppDefinition(appId, version);
        PackageDefinition packageDef = appDef.getCachedPackageDefinition();
        String processDefIdWithVersion = AppUtil.getProcessDefIdWithVersion(packageDef.getId(), packageDef.getVersion().toString(), processDefId);

        // get form
        if (startFormDef != null && startFormDef.getForm() != null) {
            Form startForm = startFormDef.getForm();

            FormData formResult = formService.executeFormActions(startForm, formData);
            if (formResult.getFormResult(AssignmentCompleteButton.DEFAULT_ID) != null) {
                // validate form
                formData = FormUtil.executeElementFormatDataForValidation(startForm, formData);
                formResult = formService.validateFormData(startForm, formData);

                Map<String, String> errors = formResult.getFormErrors();
                if (!formResult.getStay() && (errors == null || errors.isEmpty())) {
                    if (originProcessId == null && formResult.getRequestParameter(FormUtil.FORM_META_ORIGINAL_ID) != null && !formResult.getRequestParameter(FormUtil.FORM_META_ORIGINAL_ID).isEmpty()) {
                        originProcessId = formResult.getRequestParameter(FormUtil.FORM_META_ORIGINAL_ID);
                    } else if (startForm.getPrimaryKeyValue(formResult) != null) {
                        originProcessId = startForm.getPrimaryKeyValue(formResult);
                    }

                    // start process
                    result = workflowManager.processStart(processDefIdWithVersion, null, workflowVariableMap, null, originProcessId, true);
                    String processId = result.getProcess().getInstanceId();
                    String originId = result.getParentProcessId();

                    // set primary key
                    formResult.setPrimaryKeyValue(originId);
                    formResult.setProcessId(processId);
                    
                    //create an mock workflow assignment for run process form
                    WorkflowAssignment ass = new WorkflowAssignment();
                    ass.setProcessId(result.getProcess().getInstanceId());
                    ass.setProcessDefId(result.getProcess().getId());
                    ass.setProcessVersion(packageDef.getVersion().toString());
                    formResult.setAssignment(ass);

                    // submit form
                    formResult = submitForm(startForm, formResult, true);
                    errors = formResult.getFormErrors();
                    if (!formResult.getStay() && (errors == null || errors.isEmpty())) {
                        //if origin id is not equal to record id after submission, add linkage
                        if (!originId.equals(startForm.getPrimaryKeyValue(formData))) {
                            WorkflowProcessLink link = workflowProcessLinkDao.getWorkflowProcessLink(processId);
                            if (link != null) {
                                workflowProcessLinkDao.delete(link); // the uuid is no need since an id is generated by Id generator.
                            }
                            workflowProcessLinkDao.addWorkflowProcessLink(startForm.getPrimaryKeyValue(formData), processId);
                        }
                        
                        result = executeStartProcessFormModifierSubmission(startForm, formData, result, appDef);
                        if (result == null) {
                            if (workflowVariableMap == null) {
                                workflowVariableMap = new HashMap<String, String>();
                            }
                            workflowVariableMap.putAll(formResult.getWorkflowVariables()); //to handle workflow variables submitted from form fields
                                
                            result = workflowManager.processStartWithInstanceId(processDefIdWithVersion, processId, workflowVariableMap);
                        }
                        
                        // set next activity if configured
                        boolean autoContinue = (startFormDef != null) && startFormDef.isAutoContinue();
                        if (!autoContinue) {
                            // clear next activities
                            result.setActivities(new ArrayList<WorkflowActivity>());
                        }
                    } else {
                        workflowManager.removeProcessInstance(processId);
                        result = null;
                    }
                }
            }
        }
        return result;
    }

    /**
     * Retrieves ID of the form data row that is created or updated upon form submission.
     * @param formResult
     * @return
     */
    protected String retrieveFormRowId(FormData formResult) {
        String formRowId = null;
        Collection<FormStoreBinder> binders = formResult.getStoreBinders();
        for (FormStoreBinder binder : binders) {
            if (binder instanceof FormStoreBinder) {
                FormRowSet rowSet = formResult.getStoreBinderData(binder);
                if (!rowSet.isEmpty()) {
                    FormRow row = rowSet.get(0);
                    formRowId = row.getProperty("FORM_ID"); // TODO: use constant for form ID field
                }
                break;
            }
        }
        return formRowId;
    }

    /**
     * Returns the form definition ID for the form mapped to the specified activity definition ID.
     * @param appId
     * @param version
     * @param activityDefId
     * @param processDefId
     * @return
     */
    public PackageActivityForm retrieveMappedForm(String appId, String version, String processDefId, String activityDefId) {
        PackageActivityForm paf = null;
        String processDefIdWithoutVersion = WorkflowUtil.getProcessDefIdWithoutVersion(processDefId);
        AppDefinition appDef = getAppDefinition(appId, version);
        PackageDefinition packageDef = appDef.getCachedPackageDefinition();
        if (packageDef != null) {
             paf = packageDef.getPackageActivityForm(processDefIdWithoutVersion, activityDefId);
        }
        if (paf != null) {
            try {
                paf = (PackageActivityForm)paf.clone();
            } catch (CloneNotSupportedException ex) {
                LogUtil.error(AppServiceImpl.class.getName(), ex, "Error cloning PackageActivityForm for " + activityDefId);
            }
        }
        return paf;
    }

    protected FormDefinition retrieveFormDefinition(AppDefinition appDef, PackageActivityForm activityForm) {
        FormDefinition formDef = null;
        if (activityForm != null) {
            String formId = activityForm.getFormId();
            if (formId != null && !formId.isEmpty()) {
                formDef = formDefinitionDao.loadById(formId, appDef);
            }
        }
        return formDef;
    }

    protected Form retrieveForm(AppDefinition appDef, PackageActivityForm activityForm, FormData formData, WorkflowAssignment wfAssignment, Collection<FormAction> formActions) {
        Form form = null;
        if (appDef != null && activityForm != null) {
            String formId = activityForm.getFormId();
            if (formId != null && !formId.isEmpty()) {
                // retrieve form HTML
                form = loadFormByFormDefId(appDef.getId(), appDef.getVersion().toString(), formId, formData, wfAssignment);
            }
        }
        if (form != null) {
            if (formActions != null) {
                form.getActions().addAll(formActions);
            }
            executeProcessFormModifier(form, formData, wfAssignment, appDef);
        }
        return form;
    }

    /**
     * Create a default empty form containing buttons for submission and fields for workflow variables
     * @return 
     */
    protected Form createDefaultForm(String processId, FormData formData) {
        // create default empty form
        Form form = new Form();
        form.setProperty(FormUtil.PROPERTY_ID, "assignmentForm");
        form.setLoadBinder(new WorkflowFormBinder());
        form.setStoreBinder(new WorkflowFormBinder());

        // add textfields for workflow variables
        Collection<Element> children = new ArrayList<Element>();
        Collection<WorkflowVariable> variableList = workflowManager.getProcessVariableList(processId);
        for (WorkflowVariable variable : variableList) {
            String varId = variable.getId();
            String varName = variable.getName();
            TextField tf = new TextField();
            tf.setProperty(FormUtil.PROPERTY_ID, varId);
            tf.setProperty(FormUtil.PROPERTY_LABEL, varName);
            tf.setProperty(AppUtil.PROPERTY_WORKFLOW_VARIABLE, varId);
            children.add(tf);
        }
        form.setChildren(children);

        // load form
        String json = formService.generateElementJson(form);
        form = formService.loadFormFromJson(json, formData);

        // set workflow variable parameter names
        Collection<Element> formFields = form.getChildren(formData);
        for (Element element : formFields) {
            if (element instanceof TextField) {
                element.setCustomParameterName(AppUtil.PREFIX_WORKFLOW_VARIABLE + element.getProperty(FormUtil.PROPERTY_ID));
            }
        }

        return form;
    }

    /**
     * Returns the origin process ID or recordId for a process instance.
     * The return value can be the process ID of the top-most process 
     * which is started that possibly triggers other sub-processes, or it is a record id
     * used to start the top-most process.
     * @param processId
     * @return
     */
    @Override
    public String getOriginProcessId(String processId) {
        WorkflowProcessLink link = workflowManager.getWorkflowProcessLink(processId);
        String originId = (link != null) ? link.getOriginProcessId() : processId;
        return originId;
    }

    /**
     * Check to see whether an activity is configured to automatically continue on to the next activity.
     * @param packageId
     * @param packageVersion
     * @param processDefId
     * @param activityDefId
     * @return
     */
    @Override
    public boolean isActivityAutoContinue(String packageId, String packageVersion, String processDefId, String activityDefId) {
        boolean autoContinue = false;
        Long version = null;
        try {
            version = Long.parseLong(packageVersion);
        } catch (Exception e) {
            // invalid number, ignore
        }
        if (version != null) {
            processDefId = WorkflowUtil.getProcessDefIdWithoutVersion(processDefId);
            PackageDefinition packageDef = packageDefinitionDao.loadPackageDefinition(packageId, version);
            if (packageDef != null) {
                PackageActivityForm paf = packageDef.getPackageActivityForm(processDefId, activityDefId);
                if (paf != null) {
                    autoContinue = paf.isAutoContinue();
                }
            }
        }
        return autoContinue;
    }

    /**
     * Retrieve a data form
     * @param appId
     * @param version
     * @param formDefId
     * @param saveButtonLabel
     * @param submitButtonLabel
     * @param cancelButtonLabel
     * @param formData
     * @param formUrl
     * @param cancelUrl
     * @return
     */
    @Override
    public Form viewDataForm(String appId, String version, String formDefId, String saveButtonLabel, String submitButtonLabel, String cancelButtonLabel, FormData formData, String formUrl, String cancelUrl) {
        return viewDataForm(appId, version, formDefId, saveButtonLabel, submitButtonLabel, cancelButtonLabel, null, formData, formUrl, cancelUrl);
    }
    
    /**
     * Retrieve a data form
     * @param appId
     * @param version
     * @param formDefId
     * @param saveButtonLabel
     * @param submitButtonLabel
     * @param cancelButtonLabel
     * @param cancelButtonTarget
     * @param formData
     * @param formUrl
     * @param cancelUrl
     * @return 
     */
    @Override
    public Form viewDataForm(String appId, String version, String formDefId, String saveButtonLabel, String submitButtonLabel, String cancelButtonLabel, String cancelButtonTarget, FormData formData, String formUrl, String cancelUrl) {
        return viewDataForm(appId, version, formDefId, saveButtonLabel, submitButtonLabel, cancelButtonLabel, cancelButtonTarget, formData, formUrl, cancelUrl, null);
    }
    
    /**
     * Retrieve a data form
     * @param appId
     * @param version
     * @param formDefId
     * @param saveButtonLabel
     * @param submitButtonLabel
     * @param cancelButtonLabel
     * @param cancelButtonTarget
     * @param formData
     * @param formUrl
     * @param cancelUrl
     * @param modifier
     * @return 
     */
    @Override
    public Form viewDataForm(String appId, String version, String formDefId, String saveButtonLabel, String submitButtonLabel, String cancelButtonLabel, String cancelButtonTarget, FormData formData, String formUrl, String cancelUrl, ProcessFormModifier modifier) {
        AppDefinition appDef = getAppDefinition(appId, version);

        if (formData == null) {
            formData = new FormData();
        }

        // get form
        Form form = loadFormByFormDefId(appDef.getId(), appDef.getVersion().toString(), formDefId, formData, null);
        return viewDataForm(form, saveButtonLabel, submitButtonLabel, cancelButtonLabel, cancelButtonTarget, formData, formUrl, cancelUrl, modifier);
    }
    
    /**
     * Retrieve a data form
     * @param form
     * @param saveButtonLabel
     * @param submitButtonLabel
     * @param cancelButtonLabel
     * @param cancelButtonTarget
     * @param formData
     * @param formUrl
     * @param cancelUrl
     * @return 
     */
    @Override
    public Form viewDataForm(Form form, String saveButtonLabel, String submitButtonLabel, String cancelButtonLabel, String cancelButtonTarget, FormData formData, String formUrl, String cancelUrl) {
        return viewDataForm(form, saveButtonLabel, submitButtonLabel, cancelButtonLabel, cancelButtonTarget, formData, formUrl, cancelUrl, null);
    }
    
    /**
     * Retrieve a data form
     * @param form
     * @param saveButtonLabel
     * @param submitButtonLabel
     * @param cancelButtonLabel
     * @param cancelButtonTarget
     * @param formData
     * @param formUrl
     * @param cancelUrl
     * @param modifier
     * @return 
     */
    @Override
    public Form viewDataForm(Form form, String saveButtonLabel, String submitButtonLabel, String cancelButtonLabel, String cancelButtonTarget, FormData formData, String formUrl, String cancelUrl, ProcessFormModifier modifier) {
        if (formData == null) {
            formData = new FormData();
        }
        
        if (form == null) { //form is possible null
            return null;
        }

        // set action URL
        form.setProperty("url", formUrl);

        // decorate form with actions
        if (saveButtonLabel != null) {
            if (saveButtonLabel.isEmpty()) {
                saveButtonLabel = ResourceBundleUtil.getMessage("form.button.saveAsDraft");
            }
            Element saveButton = (Element) pluginManager.getPlugin(SaveAsDraftButton.class.getName());
            saveButton.setProperty(FormUtil.PROPERTY_ID, "saveAsDraft");
            saveButton.setProperty("label", saveButtonLabel);
            form.addAction((FormAction) saveButton);
        }
        if (submitButtonLabel != null) {
            if (submitButtonLabel.isEmpty()) {
                submitButtonLabel = ResourceBundleUtil.getMessage("general.method.label.submit");
            }
            Element submitButton = (Element) pluginManager.getPlugin(SubmitButton.class.getName());
            submitButton.setProperty(FormUtil.PROPERTY_ID, "submit");
            submitButton.setProperty("label", submitButtonLabel);
            form.addAction((FormAction) submitButton);
        }
        if (cancelButtonLabel != null) {
            if (cancelButtonLabel.isEmpty()) {
                cancelButtonLabel = ResourceBundleUtil.getMessage("general.method.label.cancel");
            }
            Element cancelButton = (Element) pluginManager.getPlugin(LinkButton.class.getName());
            cancelButton.setProperty(FormUtil.PROPERTY_ID, "cancel");
            cancelButton.setProperty("label", cancelButtonLabel);
            cancelButton.setProperty("url", cancelUrl);
            cancelButton.setProperty("cssClass", cancelButton.getPropertyString("cssClass") + " btn-secondary");
            if (cancelButtonTarget != null) {
                cancelButton.setProperty("target", cancelButtonTarget);
            }
            form.addAction((FormAction) cancelButton);
        }
        if (modifier != null) {
            modifier.modify(form, formData, null);
        }
        
        form = decorateFormActions(form);

        return form;
    }

    /**
     * Returns a Collection of form data for a process based on criteria
     * 
     * @Deprecated API used in v2. Not implemented since v3.
     * 
     * @param formDefId
     * @param processId
     * @param query
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @return
     */
    @Override
    public Collection<Form> listProcessFormData(String formDefId, String processId, String query, String sort, Boolean desc, int start, int rows) {
        throw new UnsupportedOperationException("Not yet implemented");
    }

    /**
     * Returns the total number of form data rows for a process based on criteria
     * 
     * @Deprecated API used in v2. Not implemented since v3.
     * 
     * @param formDefId
     * @param query
     * @return
     */
    @Override
    public int countProcessFormData(String formDefId, String query) {
        throw new UnsupportedOperationException("Not yet implemented");
    }

    //----- Console app management use cases ------
    /**
     * Finds the app definition based on the appId and version, cached where possible
     * @param appId
     * @param version If null, empty or equals to AppDefinition.VERSION_LATEST, the latest version is returned.
     * @return null if the specific app definition is not found
     */
    @Override
    public AppDefinition getAppDefinition(String appId, String version) {
        // get app from thread
        boolean isAppDefReset = AppUtil.isAppDefinitionReset();
        AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        Long versionLong = AppUtil.convertVersionToLong(version);
        if (isAppDefReset || //required reset appDef in thread 
                appDef == null || //there is no appDef in thread
                !appDef.getId().equals(appId) || //different appDef in thread
                (versionLong != null && versionLong == -1l && !appDef.isPublished()) || //required published version but appDef in thread is not
                (versionLong != null && versionLong != -1l && !appDef.getVersion().equals(versionLong))) { //required version not match 
            // no matching app in thread, load from DAO
            appDef = loadAppDefinition(appId, version);
        }
        return appDef;
    }

    /**
     * Loads the app definition based on the appId and version
     * @param appId
     * @param version If null, empty or equals to AppDefinition.VERSION_LATEST, the latest version is returned.
     * @return null if the specific app definition is not found
     */
    @Override
    public AppDefinition loadAppDefinition(String appId, String version) {
        // get app from thread
        AppDefinition appDef = null;
        Long versionLong = AppUtil.convertVersionToLong(version);
        
        //get published version
        if (versionLong != null && versionLong == -1l) {   
            appDef = appDefinitionDao.getPublishedAppDefinition(appId);
            if (appDef != null) {
                versionLong = appDef.getVersion();
            } else {
                versionLong = null; //set null to get latest
            }
        } 
        
        if (appDef == null) {
            if (versionLong == null) {
                // load latest
                appDef = appDefinitionDao.loadById(appId);
            } else {
                // load specific version
                try {
                    appDef = appDefinitionDao.loadVersion(appId, versionLong);
                } catch (NumberFormatException e) {
                    // TODO: handle exception
                } catch (NullPointerException e) {
                    // TODO: handle exception
                }
            }
        }
        if (!AppDevUtil.isGitDisabled() && appDef != null) {
            try {
                HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
                boolean gitSyncAppDone = request != null && "true".equals(request.getAttribute(AppDevUtil.ATTRIBUTE_GIT_SYNC_APP + appId));
                if (request != null && !gitSyncAppDone) {
                    AppDefinition newAppDef = null;
                    if (appDef != null) {
                        newAppDef = AppDevUtil.dirSyncApp(appDef);
                    } else {
                        newAppDef = AppDevUtil.dirSyncApp(appId, versionLong);
                    }
                    if (newAppDef != null) {
                        appDef = newAppDef;
                    }
                    if (request != null) {
                        request.setAttribute(AppDevUtil.ATTRIBUTE_GIT_SYNC_APP + appId, "true");
                    }
                }
            } catch (IOException | GitAPIException | URISyntaxException e) {
                if (appDef != null) {
                    LogUtil.error(getClass().getName(), e, "Error sync app " + appDef);
                }
            }
        }

        // set into thread
        AppUtil.setCurrentAppDefinition(appDef);
        return appDef;
    }
    
    /**
     * Create a new app definition
     * @param appDefinition
     * @return A Collection of errors (if any).
     */
    @Override
    @Transactional
    public Collection<String> createAppDefinition(AppDefinition appDefinition) {
        return createAppDefinition(appDefinition, null);
    }
    
    /**
     * Create a new app definition and duplicate the other app
     * @param appDefinition
     * @param copyAppDefinition
     * @return A Collection of errors (if any).
     */
    @Override
    @Transactional
    public Collection<String> createAppDefinition(AppDefinition appDefinition, AppDefinition copy) {
        return createAppDefinition(appDefinition, copy, null);
    }
    
    /**
     * Create a new app definition and duplicate the other app
     * @param appDefinition
     * @param copyAppDefinition
     * @return A Collection of errors (if any).
     */
    @Override
    @Transactional
    public Collection<String> createAppDefinition(AppDefinition appDefinition, AppDefinition copy, String tablePrefix) {
        Collection<String> errors = new ArrayList<String>();

        // Validate table prefix if provided
        if (tablePrefix != null && !tablePrefix.isEmpty() && !tablePrefix.matches("^[a-zA-Z0-9_]+$")) {
            errors.add("console.app.error.label.tablePrefixInvalid");
            return errors;
        }

        // check for duplicate
        String appId = appDefinition.getId();
        AppDefinition appDef = appDefinitionDao.loadById(appId);
        if (appDef != null) {
            errors.add("console.app.error.label.idExists");
        } else {
            if (copy != null) { 
                byte[] appDefinitionXml = null;
                byte[] xpdl = null;
                ByteArrayOutputStream baos = null;

                try {
                    // XML escape user input
                    String escapedAppId = StringUtil.escapeString(appDefinition.getAppId(), StringUtil.TYPE_XML);
                    String escapedAppName = StringUtil.escapeString(appDefinition.getName(), StringUtil.TYPE_XML);

                    baos = new ByteArrayOutputStream();
                    
                    RegistryMatcher m = new RegistryMatcher();
                    m.bind(Date.class, new CustomDateFormatTransformer());
                    
                    Serializer serializer = new Persister(m);
                    serializer.write(copy, baos);

                    appDefinitionXml = baos.toByteArray();
                    baos.close();

                    Map<String, String> replacement = new LinkedHashMap<String, String>();
                    
                    //replace id and name
                    replacement.put("<id>"+copy.getAppId()+"</id>", "<id>"+escapedAppId+"</id>");
                    replacement.put("<name>"+copy.getName()+"</name>", "<name>"+escapedAppName+"</name>");
                    appDefinitionXml = StringUtil.searchAndReplaceFirstByteContent(appDefinitionXml, replacement);
                    
                    replacement = new LinkedHashMap<String, String>();
                    replacement.put("<appId>"+copy.getAppId()+"</appId>", "<appId>"+escapedAppId+"</appId>");
                    replacement.put("/app/"+copy.getAppId()+"/", "/app/"+escapedAppId+"/");
                    replacement.put("/userview/"+copy.getAppId()+"/", "/userview/"+escapedAppId+"/");
                    replacement.put("app_fd_" + copy.getAppId() + "_pd", "app_fd_" + escapedAppId + "_pd"); //for process enhancement process data table
                    
                    String prefix = findCommonTablePrefix(copy);
                        
                    Map<String, String> templateReplace = new LinkedHashMap<String, String>();
                    JSONObject templateConfig = AppUtil.getAppTemplateConfig(copy);
                    if (templateConfig != null) {
                        retrieveTemplateReplaceMap(replacement, templateReplace, prefix, tablePrefix, templateConfig);
                    }
                    
                    //replace table prefix
                    if (tablePrefix != null && !tablePrefix.isEmpty()) {
                        
                        replacement.put("app_fd_" + prefix, "app_fd_" + tablePrefix);
                        replacement.put("<tableName>" + prefix, "<tableName>" + tablePrefix);
                        replacement.put("&quot;tableName&quot;:&quot;" + prefix, "&quot;tableName&quot;:&quot;" + tablePrefix);
                        replacement.put("&quot;processTable&quot;:&quot;", "&quot;processTable&quot;:&quot;" + tablePrefix);
                    }
                    
                    appDefinitionXml = StringUtil.searchAndReplaceByteContent(appDefinitionXml, replacement);
                    
                    PackageDefinition packageDef = copy.getPackageDefinition();
                    if (packageDef != null) {
                        xpdl = workflowManager.getPackageContent(packageDef.getId(), packageDef.getVersion().toString());
                        Map<String, String> replace = new HashMap<String, String>();
                        replace.put("Id=\""+copy.getAppId()+"\"", "Id=\""+escapedAppId+"\"");
                        replace.put("id=\""+copy.getAppId()+"\"", "id=\""+escapedAppId+"\"");
                        replace.put("Name=\""+copy.getName()+"\"", "Name=\""+escapedAppName+"\"");
                        replace.put("name=\""+copy.getName()+"\"", "name=\""+escapedAppName+"\"");

                        xpdl = StringUtil.searchAndReplaceFirstByteContent(xpdl, replace);
                        
                        if (!templateReplace.isEmpty()) {
                            xpdl = StringUtil.searchAndReplaceByteContent(xpdl, templateReplace, 3, null); //should not replace package id & name
                        }
                    }
                    
                    // convert modified XML definitions into AppDefinition object
                    appDef = serializer.read(AppDefinition.class, new ByteArrayInputStream(appDefinitionXml), false);

                    // perform pre-import CustomBuilder processing
                    Collection<BuilderDefinition> builderDefinitions = appDef.getBuilderDefinitionList();
                    Map<CustomBuilder, List<BuilderDefinition>> builderDefinitionMap = builderDefinitions.stream()
                            .filter(o -> CustomBuilderUtil.getBuilder(o.getType()) != null)
                            .collect(Collectors.groupingBy(o -> CustomBuilderUtil.getBuilder(o.getType())));
                    for (Entry<CustomBuilder, List<BuilderDefinition>> entry : builderDefinitionMap.entrySet()) {
                        CustomBuilder key = entry.getKey();
                        if (key instanceof CustomBuilderCloneCallback) {
                            List<BuilderDefinition> value = entry.getValue();
                            ((CustomBuilderCloneCallback) key).onClone(Collections.unmodifiableList(value), appDef);
                        }
                    }

                    // import app
                    AppDefinition newAppDef = importAppDefinition(appDef, 1L, xpdl);
                    
                    AppResourceUtil.copyAppResources(copy.getAppId(), copy.getVersion().toString(), newAppDef.getAppId(), newAppDef.getVersion().toString());
                    if (templateConfig != null) {
                        updateTemplateFile(newAppDef, templateConfig);
                    }
                } catch (ImportAppException ex) {
                    // the import rolled back the copy, report it instead of creating an empty app
                    LogUtil.error(getClass().getName(), ex, "");
                    if (isCurrentTransactionRollbackOnly()) {
                        // a failed DAO call of a builder callback marked this transaction, so it
                        // cannot commit: an error list would end in UnexpectedRollbackException
                        throw ex;
                    }
                    errors.add("console.app.error.label.create");
                } catch (Exception ex) {
                    LogUtil.error(getClass().getName(), ex, "");
                    appDefinitionDao.saveOrUpdate(appDefinition);
                } finally {
                    if (baos != null) {
                        try {
                            baos.close();
                        } catch (Exception e) {
                            LogUtil.error(getClass().getName(), e, "");
                        }
                    }
                }
                
            } else {
                // create app
                try {
                    AppUtil.setCurrentAppDefinition(appDefinition);
                    appDefinitionDao.saveOrUpdate(appDefinition);
                } finally {
                    AppUtil.resetAppDefinition();
                }
            }
        }

        return errors;
    }

    /**
     * Create a new app definition from template
     * @param appDefinition
     * @param templateId
     * @return A Collection of errors (if any).
     */
    @Override
    @Transactional
    public Collection<String> createAppDefinitionFromTemplate(AppDefinition appDefinition, String templateId, String tablePrefix) {
            Collection<String> errors = new ArrayList<String>();

            // check for duplicate
        String appId = appDefinition.getId();
        AppDefinition appDef = appDefinitionDao.loadById(appId);
        if (appDef != null) {
            errors.add("console.app.error.label.idExists");
        } else {
                //download template from marketplace
            byte[] zip = MarketplaceUtil.downloadTemplate(templateId);

            if (zip != null) {
                errors = internalCreateAppDefinitionFromZip(appDefinition, zip, tablePrefix);
            } else {
                errors.add("console.app.error.label.templeteNotAvailable");
            }
        }
        return errors;
    }

    /**
     * Create a new app definition from template
     * @param appDefinition
     * @param zip
     * @return A Collection of errors (if any).
     */
    @Override
    @Transactional
    public Collection<String> createAppDefinitionFromZip(AppDefinition appDefinition, byte[] zip, String tablePrefix) {
        Collection<String> errors = new ArrayList<String>();
        
        // check for duplicate
        String appId = appDefinition.getId();
        AppDefinition appDef = appDefinitionDao.loadById(appId);
        if (appDef != null) {
            errors.add("console.app.error.label.idExists");
        } else {
            errors = internalCreateAppDefinitionFromZip(appDefinition, zip, tablePrefix);
        }
        return errors;
    }
    
    /**
     * Create a new app definition from template
     * @param appDefinition
     * @param zip
     * @return A Collection of errors (if any).
     */
    protected Collection<String> internalCreateAppDefinitionFromZip(AppDefinition appDefinition, byte[] zip, String tablePrefix) {
        Collection<String> errors = new ArrayList<String>();

        if (zip != null) { 
            try {
                byte[] appData = getAppDataXmlFromZip(zip);
                byte[] xpdl = getXpdlFromZip(zip);
                
                //find template
                byte[] templateConfig = getTemplateConfigFromZip(zip);

                //for backward compatible
                Map<String, String> replacement = new LinkedHashMap<String, String>();
                replacement.put("<!--disableSaveAsDraft>", "<disableSaveAsDraft>");
                replacement.put("</disableSaveAsDraft-->", "</disableSaveAsDraft>");
                replacement.put("<!--description>", "<description>");
                replacement.put("</description-->", "</description>");
                replacement.put("<!--meta>", "<meta>");
                replacement.put("</meta-->", "</meta>");
                replacement.put("<!--resourceList>", "<resourceList>");
                replacement.put("</resourceList-->", "</resourceList>");
                replacement.put("<!--builderDefinitionList>", "<builderDefinitionList>");
                replacement.put("</builderDefinitionList-->", "</builderDefinitionList>");

                appData = StringUtil.searchAndReplaceByteContent(appData, replacement);

                RegistryMatcher m = new RegistryMatcher();
                m.bind(Date.class, new CustomDateFormatTransformer());

                Serializer serializer = new Persister(m);
                AppDefinition zipApp = serializer.read(AppDefinition.class, new ByteArrayInputStream(appData), false);

                //replace id and name
                replacement = new LinkedHashMap<String, String>();
                replacement.put("<id>"+zipApp.getAppId()+"</id>", "<id>"+appDefinition.getAppId()+"</id>");
                replacement.put("<appId>"+zipApp.getAppId()+"</appId>", "<appId>"+appDefinition.getAppId()+"</appId>");
                replacement.put("<name>"+StringUtil.escapeString(zipApp.getName(), StringUtil.TYPE_XML+";"+StringUtil.TYPE_XML)+"</name>", "<name>"+StringUtil.escapeString(appDefinition.getName(), StringUtil.TYPE_XML+";"+StringUtil.TYPE_XML)+"</name>");
                if (xpdl != null && xpdl.length > 0) {
                    appData = StringUtil.searchAndReplaceByteContent(appData, replacement, 0, 14); //need to change for packageDefinition too
                } else {
                    appData = StringUtil.searchAndReplaceFirstByteContent(appData, replacement);
                }

                replacement = new LinkedHashMap<String, String>();
                replacement.put("<appId>"+zipApp.getAppId()+"</appId>", "<appId>"+appDefinition.getAppId()+"</appId>");
                replacement.put("/app/"+zipApp.getAppId()+"/", "/app/"+appDefinition.getAppId()+"/");
                replacement.put("/userview/"+zipApp.getAppId()+"/", "/userview/"+appDefinition.getAppId()+"/");
                replacement.put("app_fd_" + zipApp.getAppId() + "_pd", "app_fd_" + appDefinition.getAppId() + "_pd"); //for process enhancement process data table

                String prefix = findCommonTablePrefix(zipApp);
                
                Map<String, String> templateReplace = new LinkedHashMap<String, String>();
                if (templateConfig != null) {
                    retrieveTemplateReplaceMap(replacement, templateReplace, prefix, tablePrefix, new JSONObject(new String(templateConfig, "UTF-8")));
                }

                //replace table prefix
                if (tablePrefix != null && !tablePrefix.isEmpty()) {
                    replacement.put("app_fd_" + prefix, "app_fd_" + tablePrefix);
                    replacement.put("<tableName>" + prefix, "<tableName>" + tablePrefix);
                    replacement.put("&quot;tableName&quot;:&quot;" + prefix, "&quot;tableName&quot;:&quot;" + tablePrefix);
                    replacement.put("&quot;processTable&quot;:&quot;", "&quot;processTable&quot;:&quot;" + tablePrefix);
                }

                if (xpdl != null && xpdl.length > 0) {
                    appData = StringUtil.searchAndReplaceByteContent(appData, replacement, 14, null); // start after name tag of packageDefinition
                } else {
                    appData = StringUtil.searchAndReplaceByteContent(appData, replacement, 5, null); // start after name tag of appDefinition
                }

                Map<String, String> replace = new HashMap<String, String>();
                replace.put("Id=\""+zipApp.getAppId()+"\"", "Id=\""+appDefinition.getAppId()+"\"");
                replace.put("id=\""+zipApp.getAppId()+"\"", "id=\""+appDefinition.getAppId()+"\"");
                replace.put("Name=\""+StringUtil.escapeString(zipApp.getName(), StringUtil.TYPE_XML+";"+StringUtil.TYPE_XML)+"\"", "Name=\""+StringUtil.escapeString(appDefinition.getName(), StringUtil.TYPE_XML+";"+StringUtil.TYPE_XML)+"\"");
                replace.put("name=\""+StringUtil.escapeString(zipApp.getName(), StringUtil.TYPE_XML+";"+StringUtil.TYPE_XML)+"\"", "name=\""+StringUtil.escapeString(appDefinition.getName(), StringUtil.TYPE_XML+";"+StringUtil.TYPE_XML)+"\"");
                xpdl = StringUtil.searchAndReplaceFirstByteContent(xpdl, replace);

                if (!templateReplace.isEmpty()) {
                    xpdl = StringUtil.searchAndReplaceByteContent(xpdl, templateReplace, 3, null); //should not replace package id & name
                }

                AppDefinition tempAppDef = serializer.read(AppDefinition.class, new ByteArrayInputStream(appData), false);
                // Set the creator's details
                String currentUser = WorkflowUtil.getCurrentUsername();
                tempAppDef.setCreatedBy(currentUser);
                AppDefinition newAppDef = importAppDefinition(tempAppDef, 1L, xpdl);

                AppResourceUtil.importFromZip(newAppDef.getAppId(), newAppDef.getVersion().toString(), zip);
                importPlugins(zip);
                importFormData(zip);
                importUserGroups(zip);

                //handle AppImportExportAwarePlugin
                handleAppImportExportAwarePluginsDuringImport(newAppDef, zip);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
                errors.add("console.app.error.label.create");
            }
        } else {
            errors.add("console.app.error.label.create");
        }
        return errors;
    }
    
    protected void retrieveTemplateReplaceMap(Map<String, String> replacement, Map<String, String> templateReplace, String prefix, String tablePrefix, JSONObject templateConfig) {
        if (templateConfig != null && !templateConfig.keySet().isEmpty()) {
            HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
            if (request != null) {
                if (prefix == null) {
                    prefix = "";
                }
                if (tablePrefix == null) {
                    tablePrefix = "";
                }
                
                try {
                    Iterator<String> keys = templateConfig.keys();
                    while(keys.hasNext()) {
                        String key = keys.next();
                        if (templateConfig.get(key) instanceof JSONArray) {
                            JSONArray jsonArray = templateConfig.getJSONArray(key);
                            List<String> list = new ArrayList<String>();
                            for (int i=0; i<jsonArray.length(); i++) {
                                list.add( jsonArray.get(i).toString() );
                            }
                            //sort by length
                            Collections.sort(list, new Comparator<String>() {
                                public int compare(String o1,
                                                   String o2) {
                                    return o2.length() - o1.length();
                                }
                            });

                            for (String s : list) {
                                String value = request.getParameter("rp_" + key+"_"+s.replaceAll("[^a-zA-Z0-9_]", "_"));
                                if (value != null && !value.isEmpty()) {
                                    value = StringUtil.stripAllHtmlTag(value);
                                    if (!value.isEmpty()) {
                                        if (key.equals("tables") || key.equals("ids")) {
                                            //should not allow space or symbol
                                            value = value.replaceAll("\\s", "_");
                                            value = value.replaceAll("[^a-zA-Z0-9_]", "");
                                        }
                                        
                                        if (key.equals("tables")) {
                                            replacement.put("app_fd_" + prefix + s, "app_fd_" + tablePrefix + value);
                                            replacement.put("<tableName>" + prefix+ s, "<tableName>" + tablePrefix + value);
                                            replacement.put("&quot;tableName&quot;:&quot;" + prefix+ s, "&quot;tableName&quot;:&quot;" + tablePrefix + value);
                                        } else {
                                            //to prevent accidentally replace xml tag
                                            templateReplace.put(">" + s, ">" + value);
                                            templateReplace.put(s+"<", value + "<");
                                            templateReplace.put("&quot;" + s, "&quot;" + value);
                                            templateReplace.put(s+"&quot;", value + "&quot;");
                                            templateReplace.put("\"" + s, "\"" + value);
                                            templateReplace.put(s+"\"", value + "\"");
                                            templateReplace.put(" " + s + " ", " " + value + " ");
                                            
                                            if (!key.equals("labels")) {
                                                templateReplace.put("_" + s, "_" + value);
                                                templateReplace.put(s + "_", value + "_");
                                                templateReplace.put("=" + s, "=" + value); // for participant mapping start & end node
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (Exception ex) {
                    LogUtil.error(AppServiceImpl.class.getName(), ex, "");
                }

                replacement.putAll(templateReplace);
            }
        }
    }
    
    /**
     * Update the template.json of new cloned app
     * @param appDef
     * @param templateConfig 
     */
    protected void updateTemplateFile(AppDefinition appDef, JSONObject templateConfig){
        if (templateConfig != null && !templateConfig.keySet().isEmpty()) {
            HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
            if (request != null) {
                JSONObject newTemplateConfig = new JSONObject();
                try {
                    Iterator<String> keys = templateConfig.keys();
                    while(keys.hasNext()) {
                        String key = keys.next();
                        if (templateConfig.get(key) instanceof JSONArray) {
                            JSONArray jsonArray = templateConfig.getJSONArray(key);
                            
                            JSONArray newJsonArray = new JSONArray();
                            newTemplateConfig.put(key, newJsonArray);
                            
                            for (int i=0; i<jsonArray.length(); i++) {
                                String replace = jsonArray.get(i).toString();
                                String value = request.getParameter("rp_" + key+"_"+replace.replaceAll("[^a-zA-Z0-9_]", "_"));
                                
                                if (value != null && !value.isEmpty()) {
                                    value = StringUtil.stripAllHtmlTag(value);
                                    
                                    if (key.equals("tables") || key.equals("ids")) {
                                        //should not allow space or symbol
                                        value = value.replaceAll("\\s", "_");
                                        value = value.replaceAll("[^a-zA-Z0-9_]", "");
                                    }
                                }
                                if (value == null || value.isEmpty()) {
                                    value = replace;
                                }
                                newJsonArray.put(value);
                            }
                        }
                    }
                    
                    FileUtils.writeStringToFile(AppResourceUtil.getFile(appDef.getAppId(), appDef.getVersion().toString(), "template.json"), newTemplateConfig.toString(4), "UTF-8");
                } catch (Exception ex) {
                    LogUtil.error(AppServiceImpl.class.getName(), ex, "");
                }
            }
        }
    }
    
    /**
     * Create a new version of an app from an existing latest version
     * @param appId
     * @return
     */
    @Override
    @Transactional
    public AppDefinition createNewAppDefinitionVersion(String appId) {
        return createNewAppDefinitionVersion(appId, null);
    }

    /**
     * Create a new version of an app from an existing version
     * @param appId
     * @param version
     * @return
     */
    @Override
    @Transactional
    public AppDefinition createNewAppDefinitionVersion(String appId, Long version) {
        if (version == null) {
            version = appDefinitionDao.getLatestVersion(appId);
        }
        AppDefinition appDef = appDefinitionDao.loadVersion(appId, version);
        appId = appDef.getAppId();

        RegistryMatcher m = new RegistryMatcher();
        m.bind(Date.class, new CustomDateFormatTransformer());
                    
        Serializer serializer = new Persister(m);
        AppDefinition newAppDef = null;

        try {
            byte[] appData = getAppDefinitionXml(appId, version);
            
            //for backward compatible
            Map<String, String> replacement = new HashMap<String, String>();
            replacement.put("<!--disableSaveAsDraft>", "<disableSaveAsDraft>");
            replacement.put("</disableSaveAsDraft-->", "</disableSaveAsDraft>");
            replacement.put("<!--description>", "<description>");
            replacement.put("</description-->", "</description>");
            replacement.put("<!--meta>", "<meta>");
            replacement.put("</meta-->", "</meta>");
            replacement.put("<!--resourceList>", "<resourceList>");
            replacement.put("</resourceList-->", "</resourceList>");
            replacement.put("<!--resourceList/-->", "<resourceList/>");
            replacement.put("<!--builderDefinitionList>", "<builderDefinitionList>");
            replacement.put("</builderDefinitionList-->", "</builderDefinitionList>");
            appData = StringUtil.searchAndReplaceByteContent(appData, replacement);
            
            newAppDef = serializer.read(AppDefinition.class, new ByteArrayInputStream(appData));

            PackageDefinition packageDef = appDef.getPackageDefinition();
            byte[] xpdl = null;

            if (packageDef != null) {
                xpdl = workflowManager.getPackageContent(packageDef.getId(), packageDef.getVersion().toString());
            }

            Long newAppVersion = appDefinitionDao.getLatestVersion(appId) + 1;
            newAppDef = importAppDefinition(newAppDef, newAppVersion, xpdl);
            
            AppResourceUtil.copyAppResources(appId, version.toString(), appId, newAppDef.getVersion().toString());

            return newAppDef;
        } catch (ImportAppException e) {
            // the import rolled the new version back; its message names what failed
            LogUtil.error(AppServiceImpl.class.getName(), e, appId);
            throw e;
        } catch (Exception e) {
            LogUtil.error(AppServiceImpl.class.getName(), e, appId);
            return null;
        }
    }

    /**
     * Delete a specific app version
     * @param appId
     * @param version
     */
    @Override
    @Transactional
    public void deleteAppDefinitionVersion(String appId, Long version) {
        AppDefinition appDef = appDefinitionDao.loadVersion(appId, version);
        if (appDef != null) {
            appDefinitionDao.delete(appDef);

            AppResourceUtil.deleteAppResources(appDef.getAppId(), appDef.getVersion().toString());
        }
    }

    /**
     * Delete all versions of an app
     * @param appId
     */
    @Override
    @Transactional
    public void deleteAllAppDefinitionVersions(String appId) {
        // delete app
        appDefinitionDao.deleteAllVersions(appId);

        // TODO: delete processes

        AppResourceUtil.deleteAppResourcesForAllVersion(appId);
    }

    //----- Console workflow management use cases ------
    /**
     * Deploy an XPDL package for an app.
     * @param appId
     * @param version
     * @param packageXpdl
     * @param createNewApp
     * @return
     * @throws Exception
     */
    @Override
    @Transactional
    public PackageDefinition deployWorkflowPackage(String appId, String version, byte[] packageXpdl, boolean createNewApp) throws Exception {
        return deployWorkflowPackage(appId, version, packageXpdl, createNewApp, false);
    }
    
    //----- Console workflow management use cases ------
    /**
     * Deploy an XPDL package for an app.
     * @param appId
     * @param version
     * @param packageXpdl
     * @param createNewApp
     * @param isGitSync
     * @return
     * @throws Exception
     */
    @Override
    @Transactional
    public PackageDefinition deployWorkflowPackage(String appId, String version, byte[] packageXpdl, boolean createNewApp, boolean isGitSync) throws Exception {

        PackageDefinition packageDef = null;
        AppDefinition appDef = null;
        String packageId = workflowManager.getPackageIdFromDefinition(packageXpdl);
        
        // get app version
        if (appId != null && !appId.isEmpty()) {
            appDef = loadAppDefinition(appId, version);

            // verify packageId
            if (appDef != null && !packageId.equalsIgnoreCase(appDef.getAppId())) {
                throw new UnsupportedOperationException("Package ID does not match App ID");
            }
        } else {
            appDef = loadAppDefinition(packageId, null);
        }

        if (appDef != null || createNewApp) {
            Long originalVersion = null;
            
            //to fix package id letter case issue
            if (appDef != null && !packageId.equals(appDef.getAppId())) {
                packageXpdl = StringUtil.searchAndReplaceFirstByteContent(packageXpdl, packageId, appDef.getAppId());
                packageId = appDef.getAppId();
            }

            // deploy package
            String versionStr = workflowManager.getCurrentPackageVersion(packageId);
            String packageIdToUpload = (versionStr != null && !versionStr.isEmpty()) ? packageId : null;
            workflowManager.processUpload(packageIdToUpload, packageXpdl);

            // load package
            versionStr = workflowManager.getCurrentPackageVersion(packageId);
            WorkflowPackage workflowPackage = workflowManager.getPackage(packageId, versionStr);

            // create app from package if not specified
            if (appDef == null) {
                appDef = new AppDefinition();
                appDef.setAppId(packageId);
                appDef.setName(workflowPackage.getPackageName());
                appDef.setVersion(Long.valueOf(1));
                createAppDefinition(appDef);
            }

            // get package definition
            try {
                packageDef = appDef.getPackageDefinition();
            } catch (ObjectNotFoundException e) {
                // The app definition can still reference a package row evicted by the version switch.
                LogUtil.warn(getClass().getName(), "Stale package definition cache detected for app " + appDef.getAppId() + " v" + appDef.getVersion() + ": " + e.getMessage());
                packageDefinitionDao.clearPackageDefinitionCaches(appDef, true);
                AppUtil.resetAppDefinition();
                appDef = loadAppDefinition(appDef.getAppId(), appDef.getVersion().toString());
                packageDef = (appDef != null) ? appDef.getPackageDefinition() : null;
            }
            Long packageVersion = Long.parseLong(versionStr);
            boolean lockedForMigration = false;
            boolean migrationRegistered = false;
            String pendingDeployKey = null;
            //the app version the lock and the pending mark are taken for, whatever appDef is set to below
            AppDefinition lockAppDef = appDef;
            try {
                if (packageDef == null) {
                    packageDef = packageDefinitionDao.createPackageDefinition(appDef, packageVersion);
                } else {
                    originalVersion = packageDef.getVersion();
                    if (!Objects.equals(packageVersion, originalVersion)) {
                        //held until the migration below ends, as a Process Builder save holds it, so
                        //that a cluster node starting meanwhile leaves that migration alone instead
                        //of resuming it as well. When it is held already, by a Process Builder save
                        //or another node, the version is deployed anyway, so the migration still runs.
                        //Pending from before the lock is looked at, so that a holder in this server that
                        //finishes from here on leaves the lock for this deploy's migration.
                        pendingDeployKey = beginPendingProcessDeploy(lockAppDef);
                        lockedForMigration = lockProcessUpdate(lockAppDef);
                        //recorded before the version changes as well as when the migration starts: the
                        //change commits on its own, so a server killed any time after it would leave
                        //the app on the new version and its instances on the old one, with nothing
                        //recorded. If it dies before the change, startup finds the app still on this
                        //version and discards the record.
                        recordProcessMigrationIntent(appDef, packageId, originalVersion, packageVersion, captureMigrationUsername());
                    }
                    packageDef = packageDefinitionDao.updatePackageDefinitionVersion(packageDef, packageVersion);
                }
                if (packageDef != null && packageDef.getAppDefinition() != null) {
                    appDef = packageDef.getAppDefinition();
                    AppUtil.setCurrentAppDefinition(appDef);
                }

                // save to xpdl file for git commit
                if (!AppDevUtil.isGitDisabled() && !isGitSync && appDef != null) {
                    String xpdl = AppDevUtil.getPackageXpdl(packageDef);
                    String filename = "package.xpdl";
                    String commitMessage = "Update xpdl " + appDef.getId();
                    AppDevUtil.fileSave(appDef, filename, xpdl, commitMessage);
                }

                if (originalVersion != null && !Objects.equals(packageVersion, originalVersion)) {
                    updateRunningProcesses(packageId, originalVersion, packageVersion);
                    migrationRegistered = true;
                }
            } catch (Exception e) {
                if (pendingDeployKey != null) {
                    //settled once this save's transaction is over, by the version the app is really on
                    settleFailedPackageDeploy(lockAppDef, packageId, originalVersion, packageVersion, pendingDeployKey, lockedForMigration);
                    //the settle ends the pending mark
                    pendingDeployKey = null;
                }
                throw e;
            } finally {
                if (pendingDeployKey != null) {
                    //registered, so its migration releases; or an Error got past the catch, and a lock this took goes back
                    endPendingProcessDeploy(lockAppDef, pendingDeployKey, lockedForMigration && !migrationRegistered);
                }
            }
        }
        return packageDef;
    }
    
    //----- Console form management use cases ------
    @Resource
    FormDefinitionDao formDefinitionDao;

    /**
     * Create a new form definition
     * @param appDefinition
     * @param formDefinition
     * @return A Collection of errors (if any).
     */
    @Override
    @Transactional
    public Collection<String> createFormDefinition(AppDefinition appDefinition, FormDefinition formDefinition) {
        Collection<String> errors = new ArrayList<String>();

        // check for duplicate
        String formId = formDefinition.getId();
        FormDefinition formDef = formDefinitionDao.loadById(formId, appDefinition);
        if (formDef != null) {
            errors.add("console.form.error.label.idExists");
        } else if (!FormUtil.isValidTableName(formDefinition.getTableName())) {
            errors.add("console.form.error.label.tableNameInvalid");
        } else {
            // set app to form
            formDefinition.setAppDefinition(appDefinition);

            // create app
            formDefinitionDao.add(formDefinition);
        }

        return errors;
    }

    //---- form data use cases
    /**
     * Loads a Form based on a specific form definition ID
     * @param appId
     * @param version
     * @param formDefId
     * @param primaryKeyValue
     * @return
     */
    protected Form loadFormByFormDefId(String appId, String version, String formDefId, FormData formData, WorkflowAssignment wfAssignment) {
        Form form = null;
        try {
            AppUtil.setCurrentAssignment(wfAssignment);
            
            AppDefinition appDef = getAppDefinition(appId, version);
            FormDefinition formDef = formDefinitionDao.loadById(formDefId, appDef);

            if (formDef == null) {
                LogUtil.warn(getClass().getName(), "form '" + formDefId + "' not found");
            } else if (formDef.getJson() != null) {
                String formJson = formDef.getJson();
                form = formService.loadFormFromJson(formJson, formData);
            }
        } catch (Exception e) {
            LogUtil.error(getClass().getName(), e, e.getMessage());
        } finally {
            AppUtil.setCurrentAssignment(null);
        }
        return form;
    }

    /**
     * Decorates a Form by adding a horizontal row of FormAction buttons in a "section-actions" section.
     * @param form
     * @return
     */
    protected Form decorateFormActions(Form form) {
        if (form != null && form.getActions() != null) {
            // create new section for buttons
            Section section = new Section();
            section.setProperty(FormUtil.PROPERTY_ID, "section-actions");
            Collection<Element> sectionChildren = new ArrayList<Element>();
            section.setChildren(sectionChildren);
            Collection<Element> formChildren = form.getChildren();
            if (formChildren == null) {
                formChildren = new ArrayList<Element>();
            }
            formChildren.add(section);
        
            // add new horizontal column to section
            Column column = new Column();
            column.setProperty("horizontal", "true");
            Collection<Element> columnChildren = new ArrayList<Element>();
            column.setChildren(columnChildren);
            sectionChildren.add(column);
        
            // add actions to column
            for (FormAction formAction : form.getActions()) {
                if (formAction != null && formAction instanceof Element) {
                    columnChildren.add((Element) formAction);
                }
            }
        }
        return form;
    }

    /**
     * Use case for form submission by ID
     * @param appId
     * @param version
     * @param formDefId
     * @param formData
     * @param ignoreValidation
     * @return
     */
    @Override
    @Transactional
    public FormData submitForm(String appId, String version, String formDefId, FormData formData, boolean ignoreValidation) {
        Form form = loadFormByFormDefId(appId, version, formDefId, formData, null);
        if (form != null) {
            return formService.submitForm(form, formData, ignoreValidation);
        } else {
            return formData;
        }
    }
    
    /**
     * Use case for form submission by Form object
     * @param form
     * @param formData
     * @param ignoreValidation
     * @return
     */
    @Override
    @Transactional
    public FormData submitForm(Form form, FormData formData, boolean ignoreValidation) {
        if (form != null) {
            try {
                formData = formService.submitForm(form, formData, ignoreValidation);

                // clear hash variable plugins from the request after submitting form
                AppDefinition appDef = AppUtil.getCurrentAppDefinition();
                AppUtil.removeHashVariablePluginsFromRequest(appDef);

                if (formData.getRequestParameter("_json") == null && formData.getRequestParameter("_nonce") == null) { //don't execute for embed form
                    FormUtil.executePostFormSubmissionProccessor(form, formData);
                }
            } catch (Exception ex) {
                String formId = FormUtil.getElementParameterName(form);
                formData.addFormError(formId, "Error storing data: " + ex.getMessage());
                LogUtil.error(FormService.class.getName(), ex, "Error executing store binder");
            }
            return formData;
        } else {
            return formData;
        }
    }

    /**
     * Load specific data row (record) by primary key value for a specific form
     * @param appId
     * @param version
     * @param formDefId
     * @param primaryKeyValue
     * @return null if the form is not available, empty FormRowSet if the form is available but record is not found.
     */
    @Override
    public FormRowSet loadFormData(String appId, String version, String formDefId, String primaryKeyValue) {
        FormRowSet results = null;
        Form form = viewDataForm(appId, version, formDefId, null, null, null, null, null, null);
        if (form != null) {
            results = loadFormData(form, primaryKeyValue);
        }
        return results;
    }

    /**
     * Load specific data row (record) by primary key value for a specific form
     * @param form
     * @param primaryKeyValue
     * @return null if the form is not available, empty FormRowSet if the form is available but record is not found.
     */
    @Override
    public FormRowSet loadFormData(Form form, String primaryKeyValue) {
        if (form != null) {
            String formDefId = form.getPropertyString(FormUtil.PROPERTY_ID);
            String tableName = form.getPropertyString(FormUtil.PROPERTY_TABLE_NAME);
            return internalLoadFormData(formDefId, tableName, primaryKeyValue, true);
        }
        return null;
    }

    /**
     * Method to load specific data row (record) by primary key value for a specific form.
     * This method is transactional (since v5), but retains the method name for backward compatibility reasons.
     * @param form
     * @param primaryKeyValue
     * @return null if the form is not available, empty FormRowSet if the form is available but record is not found.
     */
    @Override
    public FormRowSet loadFormDataWithoutTransaction(Form form, String primaryKeyValue) {
        if (form != null) {
            String formDefId = form.getPropertyString(FormUtil.PROPERTY_ID);
            String tableName = form.getPropertyString(FormUtil.PROPERTY_TABLE_NAME);
            return internalLoadFormData(formDefId, tableName, primaryKeyValue, false);
        }
        return null;
    }

    /**
     * Method to load specific data row (record) by primary key value for a specific form.
     * This method is transactional (since v5), but retains the method name for backward compatibility reasons.
     * @param formDefid
     * @param tableName
     * @param primaryKeyValue
     * @return null if the form is not available, empty FormRowSet if the form is available but record is not found.
     */
    @Override
    public FormRowSet loadFormDataWithoutTransaction(String formDefid, String tableName, String primaryKeyValue) {
        return internalLoadFormData(formDefid, tableName, primaryKeyValue, false);
    }

    /**
     * Load specific data row (record) by primary key value for a specific form
     * @param formDefId
     * @param tableName
     * @param primaryKeyValue
     * @param transactional Determines whether the DAO method to call i.e. transactional or non-transactional. No longer used in v5.
     * @return null if the form is not available, empty FormRowSet if the form is available but record is not found.
     */
    protected FormRowSet internalLoadFormData(String formDefId, String tableName, String primaryKeyValue, boolean transactional) {
        FormRowSet results = null;
        if (formDefId != null && tableName != null) {
            results = new FormRowSet();
            results.setMultiRow(false);
            if (primaryKeyValue != null && primaryKeyValue.trim().length() > 0) {
                FormRow row = (transactional) ? formDataDao.load(formDefId, tableName, primaryKeyValue) : formDataDao.loadWithoutTransaction(formDefId, tableName, primaryKeyValue);
                if (row != null) {
                    results.add(row);
                }
                LogUtil.debug(getClass().getName(), "  -- Loaded form data row [" + primaryKeyValue + "] for form [" + formDefId + "] from table [" + tableName + "]");
            }
        }
        return results;
    }

    /**
     * Store specific data row (record). 
     * @param appId
     * @param version
     * @param formDefId
     * @param rows
     * @param primaryKeyValue
     * @return 
     */
    @Override
    public FormRowSet storeFormData(String appId, String version, String formDefId, FormRowSet rows, String primaryKeyValue) {
        FormRowSet results = null;
        Form form = viewDataForm(appId, version, formDefId, null, null, null, null, null, null);
        if (form != null) {
            results = storeFormData(form, rows, primaryKeyValue);
        }
        return results;
    }

    /**
     * Store specific data row (record) for a form. 
     * @param form
     * @param rows
     * @param primaryKeyValue For single-row data. If null, a UUID will be generated. For multi-row data, this value is not used.
     * @return
     */
    @Override
    public FormRowSet storeFormData(Form form, FormRowSet rows, String primaryKeyValue) {
        if (form != null) {
            String formDefId = form.getPropertyString(FormUtil.PROPERTY_ID);
            String tableName = form.getPropertyString(FormUtil.PROPERTY_TABLE_NAME);
            return storeFormData(formDefId, tableName, rows, primaryKeyValue);
        }
        return null;
    }

    /**
     * Store specific data row (record) for a form. 
     * @param formDefId
     * @param tableName
     * @param rows
     * @param primaryKeyValue For single-row data. If null, a UUID will be generated. For multi-row data, this value is not used.
     * @return
     */
    @Override
    public FormRowSet storeFormData(String formDefId, String tableName, FormRowSet rows, String primaryKeyValue) {
        FormRowSet results = null;
        if (formDefId != null && !formDefId.isEmpty() && tableName != null && !tableName.isEmpty() && rows != null && !rows.isEmpty()) {

            // determine rows to store
            results = new FormRowSet();
            if (!rows.isMultiRow()) {
                results.add(rows.get(0));
            } else {
                primaryKeyValue = null;
                results.addAll(rows);
            }
            
            Date currentDate = new Date();

            // iterate through rows
            for (int i = 0; i < results.size(); i++) {
                FormRow row = results.get(i);
                String rowPrimaryKeyValue = row.getId();

                // Remove empty key-value pairs
                Iterator<Object> keyIterator = row.keySet().iterator();
                while (keyIterator.hasNext()) {
                    String key = (String) keyIterator.next();
                    if (key == null || key.isEmpty()) {
                        keyIterator.remove();
                    }
                }

                // set id
                if (rowPrimaryKeyValue == null || rowPrimaryKeyValue.trim().length() == 0) {
                    rowPrimaryKeyValue = primaryKeyValue;
                }
                if (rowPrimaryKeyValue == null || rowPrimaryKeyValue.trim().length() == 0) {
                    // no primary key value specified, generate new primary key value
                    rowPrimaryKeyValue = UuidGenerator.getInstance().getUuid();
                }
                row.setId(rowPrimaryKeyValue);
                if (!rows.isMultiRow() && (primaryKeyValue == null || primaryKeyValue.trim().isEmpty())) {
                    primaryKeyValue = rowPrimaryKeyValue;
                }

                // set meta data
                row.setDateModified(currentDate);
                row.setModifiedBy(workflowUserManager.getCurrentUsername());
                User user = workflowUserManager.getCurrentUser();
                String name = null;
                if (user != null) {
                    name = DirectoryUtil.getUserFullName(user);
                }
                row.setModifiedByName(name);
                Date dateCreated = null;
                String createdBy = null;
                String createdByName = null;
                FormRowSet loadedRow = loadFormDataWithoutTransaction(formDefId, tableName, rowPrimaryKeyValue);
                if (loadedRow != null && loadedRow.iterator().hasNext()) {
                    FormRow loadedrow = loadedRow.iterator().next();
                    dateCreated = loadedrow.getDateCreated();
                    createdBy = loadedrow.getCreatedBy();
                    createdByName = loadedrow.getCreatedByName();
                }
                if (dateCreated == null) {
                    dateCreated = currentDate;
                    createdBy = workflowUserManager.getCurrentUsername();
                    createdByName = name;
                    
                    if (rows.isMultiRow()) {
                        currentDate = new Date(currentDate.getTime() + 1000);
                    }
                } else {
                    if (rows.isMultiRow()) {
                        if (dateCreated.after(currentDate)) {
                            currentDate = new Date(dateCreated.getTime() + 1000);
                        }
                    }
                }
                row.setDateCreated(dateCreated);
                row.setCreatedBy(createdBy);
                row.setCreatedByName(createdByName);
            }

            // update DB schema
            formDataDao.updateSchema(formDefId, tableName, rows);
            
            FileUtil.checkAndUpdateFileName(results, tableName, primaryKeyValue);
            
            // save data
            formDataDao.saveOrUpdate(formDefId, tableName, results);
            LogUtil.debug(getClass().getName(), "  -- Saved form data row [" + primaryKeyValue + "] for form [" + formDefId + "] from table [" + tableName + "]");
            
            FileUtil.storeFileFromFormRowSet(results, tableName, primaryKeyValue);
        }
        return results;
    }

    /**
     * Get version of published app
     * @param appId
     * @return
     */
    @Override
    public Long getPublishedVersion(String appId) {
        try {
            return appDefinitionDao.getPublishedVersion(appId);
        } catch (Exception e) {
        }
        return null;
    }
    
    /**
     * Get published app
     * @param appId
     * @return
     */
    public AppDefinition getPublishedAppDefinition(String appId) {
        try {
            //check for current appDef to reduce db call
            AppDefinition currentAppDef = AppUtil.getCurrentAppDefinition();
            if (currentAppDef != null 
                    && currentAppDef.getAppId().equals(appId)
                    && currentAppDef.isPublished()) {
                return currentAppDef;
            }
            
            AppDefinition appDef = appDefinitionDao.getPublishedAppDefinition(appId);
            
            if (!AppDevUtil.isGitDisabled()) {
                try {
                    HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
                    boolean gitSyncAppDone = request != null && "true".equals(request.getAttribute(AppDevUtil.ATTRIBUTE_GIT_SYNC_APP + appId));
                    if (request != null && !gitSyncAppDone) {
                        AppDefinition newAppDef = AppDevUtil.dirSyncApp(appDef);
                        if (newAppDef != null) {
                            appDef = newAppDef;
                        }
                        if (request != null) {
                            request.setAttribute(AppDevUtil.ATTRIBUTE_GIT_SYNC_APP + appId, "true");
                        }
                    }
                } catch (IOException | GitAPIException | URISyntaxException e) {
                    if (appDef != null) {
                        LogUtil.error(getClass().getName(), e, "Error sync app " + appDef);
                    }
                }
            }

            AppUtil.setCurrentAppDefinition(appDef);
            return appDef;
        } catch (Exception e) {
        }
        return null;
    }
    
    /**
     * Publish a specific app version
     * @param appId
     * @param version set null to publish the latest version
     * @return the published AppDefinition, null if not found
     */
    @Override
    public AppDefinition publishApp(String appId, String version) {
        // unset previous published version
        Long previousVersion = getPublishedVersion(appId);
        if (previousVersion != null) {
            if (previousVersion == 0) {
                return null;
            }
            AppDefinition prevAppDef = appDefinitionDao.loadVersion(appId, previousVersion);
            AppUtil.setCurrentAppDefinition(prevAppDef);
            prevAppDef.setPublished(Boolean.FALSE);
            appDefinitionDao.saveOrUpdate(prevAppDef);
        }
        // set published version
        AppDefinition appDef = null;
        Long versionLong = AppUtil.convertVersionToLong(version);
        if (versionLong == null) {
            // load latest
            appDef = appDefinitionDao.loadById(appId);
        } else {
            // load specific version
            appDef = appDefinitionDao.loadVersion(appId, versionLong);
        }
        if (appDef != null) {
            AppUtil.setCurrentAppDefinition(appDef);
            appDef.setPublished(Boolean.TRUE);
            appDefinitionDao.saveOrUpdate(appDef);
        }
        return appDef;
    }
    
    /**
     * Publish an app
     * @param appId
     * @return the unpublished AppDefinition, null if not found
     */
    @Override
    public AppDefinition unpublishApp(String appId) {
        AppDefinition prevAppDef = getPublishedAppDefinition(appId);
        // unset previous published version
        if (prevAppDef != null) {
            AppUtil.setCurrentAppDefinition(prevAppDef);
            prevAppDef.setPublished(Boolean.FALSE);
            appDefinitionDao.saveOrUpdate(prevAppDef);
        }
        return prevAppDef;
    }

    /**
     * Get App definition XML
     * @param appId
     * @param version
     * @return
     */
    public byte[] getAppDefinitionXml(String appId, Long version) {
        return getAppDefinitionXml(appId, version, true);
    }
    
    /**
     * Get App definition XML
     * @param appId
     * @param version
     * @param backwardCompatible
     * @return
     */
    public byte[] getAppDefinitionXml(String appId, Long version, boolean backwardCompatible) {
        AppDefinition appDef = getAppDefinition(appId, Long.toString(version));
        return getAppDefinitionXml(appDef, backwardCompatible);
    }
    /**
     * Get App definition XML
     * @param appId
     * @param version
     * @param backwardCompatible
     * @return
     */
    public byte[] getAppDefinitionXml(AppDefinition appDef, boolean backwardCompatible) {
        byte[] appDefinitionXml = null;

        ByteArrayOutputStream baos = null;
        
        try {
            baos = new ByteArrayOutputStream();

            if (appDef instanceof HibernateProxy) {
                appDef = (AppDefinition)((HibernateProxy)appDef).getHibernateLazyInitializer().getImplementation();
            }
            if (appDef != null && appDef.getPackageDefinition() != null && appDef.getPackageDefinition() instanceof HibernateProxy) {
                PackageDefinition packageDef = (PackageDefinition)((HibernateProxy)appDef.getPackageDefinition()).getHibernateLazyInitializer().getImplementation();
                appDef.getPackageDefinitionList().clear();
                appDef.getPackageDefinitionList().add(packageDef);
            }
            
            RegistryMatcher m = new RegistryMatcher();
            m.bind(Date.class, new CustomDateFormatTransformer());

            Serializer serializer = new Persister(m);
            serializer.write(appDef, baos);

            appDefinitionXml = baos.toByteArray();
            baos.close();
            
            String value = new String(appDefinitionXml, "UTF-8");
            value = value.replaceAll("org\\.hibernate\\.collection\\.PersistentBag", "java.util.ArrayList");
            value = value.replaceAll("org\\.hibernate\\.collection\\.PersistentMap", "java.util.HashMap");
            
            if (backwardCompatible) {
                //for backward compatible
                value = commentTag(value, "disableSaveAsDraft");
                value = commentTag(value, "meta");
                if (value.indexOf("<formDefinitionList>") > 0) {
                    int start = value.indexOf("<formDefinitionList>");
                    int end = value.indexOf("</formDefinitionList>");
                    value = value.substring(0, start - 1) + commentTag(value.substring(start, end-1), "description") + value.substring(end);
                }
                int afterMessagePos = 14;
                if (value.indexOf("<messageList/>") > 0) {
                    afterMessagePos += value.indexOf("<messageList/>");
                }else{
                    afterMessagePos += value.indexOf("</messageList>");
                }
                value = value.substring(0, afterMessagePos) + commentTag(value.substring(afterMessagePos+1), "description");

                value = value.replace("<resourceList>", "<!--resourceList>");
                value = value.replace("</resourceList>", "</resourceList-->");
                value = value.replace("<resourceList/>", "<!--resourceList/-->");
                value = value.replace("<builderDefinitionList>", "<!--builderDefinitionList>");
                value = value.replace("</builderDefinitionList>", "</builderDefinitionList-->");
                value = value.replace("<builderDefinitionList/>", "<!--builderDefinitionList/-->");
            }
            
            return value.getBytes("UTF-8");
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            if (baos != null) {
                try {
                    baos.close();
                } catch (Exception e) {
                    LogUtil.error(getClass().getName(), e, "");
                }
            }
        }
        return null;
    }
    
    private String commentTag(String content, String tag) {
        Pattern pattern = Pattern.compile("<"+tag+">([^<])*</"+tag+">");
        Matcher matcher = pattern.matcher(content);
        Set<String> foundList = new HashSet<String>();
        while (matcher.find()) {
            foundList.add(matcher.group());
        }
        
        for (String f : foundList) {
            String newf = f;
            newf = newf.replaceAll("-", "&#45;");
            newf = newf.replaceAll("<"+tag+">", "<!--"+tag+">");
            newf = newf.replaceAll("</"+tag+">", "</"+tag+"-->");
            
            content = content.replaceAll(StringUtil.escapeRegex(f), StringUtil.escapeRegex(newf));
        }
        
        return content;
    }

    /**
     * Export an app version in ZIP format into an OutputStream
     * @param appId
     * @param version If null, the latest app version will be used.
     * @param output The OutputStream the ZIP content will be streamed into
     * @return Returns the OutputStream object parameter passed in. If null, a ByteArrayOutputStream will be created and returned. 
     * @throws IOException 
     */
    @Override
    public OutputStream exportApp(String appId, String version, OutputStream output) throws IOException {
        ZipOutputStream zip = null;
        if (output == null) {
            output = new ByteArrayOutputStream();
        }
        try {
            AppDefinition appDef = loadAppDefinition(appId, version);
            if (appDef != null && output != null) {
                zip = new ZipOutputStream(output);

                // write zip entry for app XML
                byte[] data = getAppDefinitionXml(appId, appDef.getVersion());
                zip.putNextEntry(new ZipEntry("appDefinition.xml"));
                zip.write(data);
                zip.closeEntry();

                // write zip entry for app XML
                PackageDefinition packageDef = appDef.getPackageDefinition();
                if (packageDef != null) {
                    byte[] xpdl = workflowManager.getPackageContent(packageDef.getId(), packageDef.getVersion().toString());
                    zip.putNextEntry(new ZipEntry("package.xpdl"));
                    zip.write(xpdl);
                    zip.closeEntry();
                }
                
                AppResourceUtil.addResourcesToZip(appId, version, zip);
                
                HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
                if (request != null && request.getParameterValues("exportplugins") != null && !SetupManager.isSecureMode()) {
                    AppDevUtil.addPluginsToZip(appDef, zip);
                }
                if (request != null && request.getParameterValues("tablenames") != null
                        && AppDevUtil.isExportFormDataAllowedForCurrentUser(appDef)) {
                    exportFormData(appId, version, zip, request.getParameterValues("tablenames"));
                }
                if (request != null && request.getParameterValues("usergroups") != null) {
                    exportUserGroups(appId, version, zip, request.getParameterValues("usergroups"));
                }
                
                //handle AppImportExportAwarePlugin
                handleAppImportExportAwarePluginsDuringExport(appDef, zip);
                
                // finish the zip
                zip.finish();
            }
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            if (zip != null) {
                zip.flush();
            }
        }
        return output;
    }
    
    /**
     * Export form data of an app to ZioOutputStream
     * @param appId
     * @param version
     * @param zip
     * @param formTables
     * @throws java.io.UnsupportedEncodingException
     * @throws java.io.IOException
     */
    @Override
    public void exportFormData(String appId, String version, ZipOutputStream zip, String[] formTables) throws UnsupportedEncodingException, IOException {
        if (formTables != null && formTables.length > 0) {
            // form tables are shared across apps, so only export the tables of this app's forms; any
            // other table is skipped, so this app's export permission cannot reach another app's data
            AppDefinition appDef = getAppDefinition(appId, version);
            Collection<String> appTables = (appDef != null) ? formDefinitionDao.getTableNameList(appDef) : null;
            for (String formTable : formTables) {
                if (appTables == null || !appTables.contains(formTable)) {
                    LogUtil.warn(getClass().getName(), "Skipped exporting form data of table " + formTable.replaceAll("[^0-9a-zA-Z_\\-#:]", "") + " that is not used by app " + appId + " version " + version);
                    continue;
                }
                formTable = SecurityUtil.validateStringInput(formTable);
                FormRowSet rows = formDataDao.find(formTable, formTable, null, null, null, null, null, null);
                if (!rows.isEmpty()) {
                    String json = FormUtil.formRowSetToJson(rows, true);
                    byte[] byteData = json.getBytes("UTF-8");
                    zip.putNextEntry(new ZipEntry("data/"+formTable+".json"));
                    zip.write(byteData);
                    zip.closeEntry();
                    
                    //file uploads
                    for (FormRow row : rows) {
                        File targetDir;
                        try {
                            targetDir = new File(FileUtil.getUploadPath(formTable, row.getId()));
                        } catch (SecurityException e) {
                            // a legacy record id that cannot map to a safe upload directory must not
                            // abort the whole export; skip only that row's uploads
                            LogUtil.warn(getClass().getName(), "Skipped exporting uploaded files of table " + StringUtil.escapeString(formTable, StringUtil.TYPE_JAVA, null)
                                    + " for record id " + StringUtil.escapeString(row.getId(), StringUtil.TYPE_JAVA, null) + ": unsafe upload path");
                            continue;
                        }
                        if (targetDir.exists()) {
                            File[] files = targetDir.listFiles();
                            for (File file : files)
                            {
                                if (file.canRead())
                                {
                                    FileInputStream fis = null;
                                    try {
                                        zip.putNextEntry(new ZipEntry("app_formuploads/" + formTable + "/" + row.getId() + "/" + file.getName()));
                                        fis = new FileInputStream(file);
                                        byte[] buffer = new byte[4092];
                                        int byteCount = 0;
                                        while ((byteCount = fis.read(buffer)) != -1)
                                        {
                                            zip.write(buffer, 0, byteCount);
                                        }
                                        zip.closeEntry();
                                    } finally {
                                        if (fis != null) {
                                            fis.close();
                                        }
                                    }  
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    
    /**
     * Export user groups used by an app to ZioOutputStream
     * @param appId
     * @param version
     * @param zip
     * @param groupIds
     * @throws java.io.UnsupportedEncodingException
     * @throws java.io.IOException
     */
    public void exportUserGroups(String appId, String version, ZipOutputStream zip, String[] groupIds) throws UnsupportedEncodingException, IOException {
        if (groupIds != null && groupIds.length > 0) {
            Collection<Group> groups = new ArrayList<Group>();
            for (String g : groupIds) {
                g = SecurityUtil.validateStringInput(g);
                Group group = groupDao.getGroup(g);
                if (group != null) {
                    Group ng = new Group();
                    ng.setId(group.getId());
                    ng.setName(group.getName());
                    ng.setDescription(group.getDescription());
                    groups.add(ng);
                }
            }
            
            if (!groups.isEmpty()) {
                Gson g = new Gson();
                byte[] byteData = g.toJson(groups).getBytes("UTF-8");
                zip.putNextEntry(new ZipEntry("user_groups.json"));
                zip.write(byteData);
                zip.closeEntry();
            }
        }
    }
    
    /**
     * Import app from zip file
     * @param zip
     * @return
     */
    @Override
    @Transactional
    public AppDefinition importApp(byte[] zip) throws ImportAppException {
        try {
            byte[] appData = getAppDataXmlFromZip(zip);
            byte[] xpdl = getXpdlFromZip(zip);

            //for backward compatible
            Map<String, String> replacement = new HashMap<String, String>();
            replacement.put("<!--disableSaveAsDraft>", "<disableSaveAsDraft>");
            replacement.put("</disableSaveAsDraft-->", "</disableSaveAsDraft>");
            replacement.put("<!--description>", "<description>");
            replacement.put("</description-->", "</description>");
            replacement.put("<!--meta>", "<meta>");
            replacement.put("</meta-->", "</meta>");
            replacement.put("<!--resourceList>", "<resourceList>");
            replacement.put("</resourceList-->", "</resourceList>");
            replacement.put("<!--builderDefinitionList>", "<builderDefinitionList>");
            replacement.put("</builderDefinitionList-->", "</builderDefinitionList>");
            appData = StringUtil.searchAndReplaceByteContent(appData, replacement);

            RegistryMatcher m = new RegistryMatcher();
            m.bind(Date.class, new CustomDateFormatTransformer());

            Serializer serializer = new Persister(m);
            AppDefinition appDef = serializer.read(AppDefinition.class, new ByteArrayInputStream(appData), false);
            
            long appVersion = appDefinitionDao.getLatestVersion(appDef.getAppId());

            //Store appDef
            long newAppVersion = appVersion + 1;
            AppDefinition newAppDef = importAppDefinition(appDef, newAppVersion, xpdl);
            
            AppResourceUtil.importFromZip(newAppDef.getAppId(), newAppDef.getVersion().toString(), zip);

            HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
            if (request != null && request.getParameterValues("doNotImportPlugins") == null) {
                importPlugins(zip);
            }
            if (request != null && request.getParameterValues("doNotImportFormDatas") == null) {
                importFormData(zip);
            }
            if (request != null && request.getParameterValues("doNotImportUserGroups") == null) {
                importUserGroups(zip);
            }
            
            //handle AppImportExportAwarePlugin
            handleAppImportExportAwarePluginsDuringImport(newAppDef, zip);
            
            if (request != null && request.getParameterValues("autoInstallUpdatePlugins") != null) {
                MarketplaceUtil.autoInstallUpdatePlugins(newAppDef);
            }
            
            return newAppDef;
        } catch (ImportAppException e) {
            throw e;
        } catch (Exception e) {
            LogUtil.error(getClass().getName(), e, "");
        }
        return null;
    }
    
    /**
     * Checking the zip file is containing the git src
     * @param zip
     * @return 
     */
    @Override
    public boolean isGitSrcZip(byte[] zip) {
        //search for appConfig.xml file in zip
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry entry = null;

            while ((entry = in.getNextEntry()) != null) {
                if (entry.getName().contains("appConfig.xml")) {
                    return true;
                }
            }
        } catch (Exception e) {
            LogUtil.error(AppServiceImpl.class.getName(), e, "");
        }
        
        return false;
    }
    
    /**
     * Import App Definition from git src in zip file
     * @param zip
     * @return
     */
    @Override
    @Transactional
    public AppDefinition importAppDefFromGitSrc(byte[] zip) throws ImportAppException {
        File temp = new File(FileManager.getBaseDirectory() + UuidGenerator.getInstance().getUuid());
        try {
            //unzip all files to temp dir
            byte[] buffer = new byte[1024];
            File appDefFile = null;

            // Create output directory if it doesn't exist
            if (!temp.exists()) {
                temp.mkdirs();
            }

            try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zip))) {
                ZipEntry zipEntry = zis.getNextEntry();
                while (zipEntry != null) {
                    String fileName = zipEntry.getName();
                    File newFile = new File(temp.getAbsolutePath() + File.separator + fileName);
                    if (!fileName.contains(File.separator + ".") && FileUtil.isInsideDirectory(temp, newFile)) {
                        if (zipEntry.isDirectory()) {
                            newFile.mkdirs();
                        } else {
                            // Create all non-existent parent directories for the file
                            new File(newFile.getParent()).mkdirs();

                            // Write the file content
                            try (FileOutputStream fos = new FileOutputStream(newFile)) {
                                int len;
                                while ((len = zis.read(buffer)) > 0) {
                                    fos.write(buffer, 0, len);
                                }
                            }
                            
                            if (zipEntry.getName().contains("appDefinition.xml")) {
                                appDefFile = newFile;
                            }
                        }
                    }
                    zipEntry = zis.getNextEntry();
                }
            }
            
            if (appDefFile != null) {
                AppDefinition appDef = null;
                
                //get appId and appVersion
                try (FileInputStream fis = new FileInputStream(appDefFile)) {
                    RegistryMatcher m = new RegistryMatcher();
                    m.bind(Date.class, new CustomDateFormatTransformer());
                    Serializer serializer = new Persister(m);
                    appDef = serializer.read(AppDefinition.class, fis, false);
                }
                if (appDef != null) {
                    long appVersion = appDefinitionDao.getLatestVersion(appDef.getAppId());
                    long newAppVersion = appVersion + 1;
                    
                    AppDefinition newAppDef = new AppDefinition();
                    newAppDef.setAppId(appDef.getAppId());
                    newAppDef.setVersion(newAppVersion);
                    newAppDef.setLicense(appDef.getLicense());
                    
                    AppDevUtil.setImportApp(true);
                    
                    //create new app def in db
                    appDefinitionDao.saveOrUpdate(newAppDef);
                    
                    //copy git src
                    File destDir = new File(AppDevUtil.getAppDevBaseDirectory(), AppDevUtil.getAppGitDirectory(newAppDef));
                    FileUtils.deleteQuietly(destDir); //delete it if already exist
                    destDir.mkdirs();
                    FileUtils.copyDirectory(appDefFile.getParentFile(), destDir);
                    
                    //copy resources
                    AppDevUtil.copyDirectory(newAppDef);
                    
                    //sync it and return the app def
                    AppDefinition tempAppDef = appDefinitionDao.syncAppDefinition(newAppDef.getAppId(), newAppDef.getVersion());
                    
                    //handle install/update marketplace plugins
                    HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
                    if (request != null && request.getParameterValues("autoInstallUpdatePlugins") == null) {
                        MarketplaceUtil.autoInstallUpdatePlugins(newAppDef);
                    }
                    
                    return tempAppDef;
                }
            }
        } catch (ImportAppException e) {
            throw e;
        } catch (Exception e) {
            LogUtil.error(getClass().getName(), e, "");
        } finally {
            FileUtils.deleteQuietly(temp); //remove the temp folder
            AppDevUtil.setImportApp(null);
        }
        return null;
    }
    
    /**
     * Retrieve all user groups used in the app
     * 
     * @param appDef
     * @return 
     */
    @Override
    public Collection<Group> getAppUserGroups(AppDefinition appDef){
        Collection<Group> groups = new ArrayList<Group>();
        
        Collection<Group> allGroups = groupDao.findGroups("", null, null, null, null, null);
        if (allGroups != null && !allGroups.isEmpty()) {
            String concatAppDef = AppDevUtil.getConcatAppDef(appDef);
            // look for plugins used in any definition file
            for (Group g: allGroups) {
                if (concatAppDef.contains("\"" + g.getId() + "\"") || 
                        concatAppDef.contains(";" + g.getId() + ";") ||
                        concatAppDef.contains("\"" + g.getId() + ";") ||
                        concatAppDef.contains(";" + g.getId() + "\"") || 
                        concatAppDef.contains("~~~" + g.getId() + "~~~") || 
                        concatAppDef.contains("~~~" + g.getId() + ";") ||
                        concatAppDef.contains(";" + g.getId() + "~~~")) {
                    groups.add(g);
                }
            }
        }
        
        return groups;
    }

    /**
     * Find a form data record id based a field name and value
     * @param appId
     * @param appVersion
     * @param formDefId
     * @param foreignKeyName
     * @param foreignKeyValue
     * @return 
     */
    @Override
    public String getPrimaryKeyWithForeignKey(String appId, String appVersion, String formDefId, String foreignKeyName, String foreignKeyValue) {
        Form form = loadFormByFormDefId(appId, appVersion, formDefId, null, null);

        return formDataDao.findPrimaryKey(form, foreignKeyName, foreignKeyValue);
    }

    /**
     * Update running processes for a package from a version to another.
     * The update is run in a background thread once the package save transaction has completed.
     *
     * The migration marker is registered before commit so the Process Builder save lock
     * remains held while the save transaction is pending. The actual Shark migration and
     * unused XPDL cleanup must wait for it to complete, otherwise a rollback or stale
     * app_package read can cause cleanup to unload the newly deployed package version.
     *
     * @param packageId
     * @param fromVersion
     * @param toVersion 
     */
    protected void updateRunningProcesses(final String packageId, final Long fromVersion, final Long toVersion) {
        final String profile = DynamicDataSourceManager.getCurrentProfile();
        final AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        final User currentUser = workflowUserManager.getCurrentUser();
        final String migrationKey = getProcessMigrationKey(profile, appDef, fromVersion.toString());

        processMigration.put(migrationKey, toVersion.toString());
        //a deploy that found the lock held goes on without it. If its holder has let go since, take it
        //now rather than migrate unlocked. False while this server still holds it, which is the usual case
        lockProcessUpdate(appDef);

        try {
            if (TransactionSynchronizationManager.isSynchronizationActive() && TransactionSynchronizationManager.isActualTransactionActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public int getOrder() {
                        // PackageDefinitionDaoImpl orders all final package cache evictions before
                        // this callback, including mapping evictions registered later in the save.
                        return Ordered.LOWEST_PRECEDENCE;
                    }

                    @Override
                    public void afterCompletion(int status) {
                        if (status == TransactionSynchronization.STATUS_COMMITTED) {
                            LogUtil.info(getClass().getName(), "Deploy package " + packageId + "::" + toVersion + " transaction committed and package caches evicted. Starting ProcessMigrationThread ...");
                            // afterCompletion, rather than afterCommit, keeps the save lock in place
                            // until all higher-priority package cache eviction callbacks finish.
                            startProcessMigrationThread(profile, appDef, currentUser, packageId, fromVersion, toVersion, migrationKey);
                        } else {
                            handleUncommittedPackageSave(profile, appDef, currentUser, packageId, fromVersion, toVersion, migrationKey);
                        }
                    }
                });
            } else {
                startProcessMigrationThread(profile, appDef, currentUser, packageId, fromVersion, toVersion, migrationKey);
            }
        } catch (Exception e) {
            processMigration.remove(migrationKey);
            tryReleaseProcessUpdate(appDef);
            LogUtil.error(getClass().getName(), e, "Error starting process migration thread");
        }
    }

    /**
     * Settle a deploy that failed after it recorded its migration and before it registered it, like a
     * save that did not commit: once its transaction is over, by the version the app is really on. On
     * the new version the migration starts; still on the old one the record is cleared; on neither the
     * record stays for startup recovery. The lock is released only if the deploy took it, if the
     * settle took it for a migration that then did not start, or if a release was skipped on its
     * account while it was pending.
     *
     * @param appDef
     * @param packageId
     * @param fromVersion
     * @param toVersion
     * @param pendingDeployKey the deploy's pending mark, which the settle ends
     * @param lockedForMigration whether the deploy took the process update lock itself
     */
    private void settleFailedPackageDeploy(AppDefinition appDef, String packageId, Long fromVersion, Long toVersion, String pendingDeployKey, boolean lockedForMigration) {
        SettleFailedDeploy settlement = new SettleFailedDeploy(appDef, packageId, fromVersion, toVersion, pendingDeployKey, lockedForMigration);
        try {
            if (TransactionSynchronizationManager.isSynchronizationActive() && TransactionSynchronizationManager.isActualTransactionActive()) {
                TransactionSynchronizationManager.registerSynchronization(settlement);
                return;
            }
        } catch (Exception e) {
            //settled now instead
            LogUtil.debug(getClass().getName(), "Unable to wait for the transaction of the failed deploy of " + packageId + "; settling it now: " + e.getMessage());
        }
        settlement.settle();
    }

    /**
     * Settles a failed deploy once its transaction has completed, whatever the outcome: a deploy
     * that throws normally rolls back, while the version change commits on its own.
     * <p>
     * A named class rather than an anonymous one on purpose: an anonymous class declared here would
     * renumber the anonymous classes declared after it, among them the migration Runnable of
     * startProcessMigrationThread.
     * </p>
     */
    private class SettleFailedDeploy implements TransactionSynchronization {

        private final String profile;
        private final AppDefinition appDef;
        private final User currentUser;
        private final String packageId;
        private final Long fromVersion;
        private final Long toVersion;
        private final String pendingDeployKey;
        private final boolean lockedForMigration;

        SettleFailedDeploy(AppDefinition appDef, String packageId, Long fromVersion, Long toVersion, String pendingDeployKey, boolean lockedForMigration) {
            this.profile = DynamicDataSourceManager.getCurrentProfile();
            this.appDef = appDef;
            User user = null;
            try {
                user = workflowUserManager.getCurrentUser();
            } catch (Exception e) {
                //possibly what failed the deploy. A migration started from here then runs with no
                //user, as a resumed one with no username does.
                LogUtil.debug(AppServiceImpl.this.getClass().getName(), "Unable to get the current user for the migration of " + packageId + ": " + e.getMessage());
            }
            this.currentUser = user;
            this.packageId = packageId;
            this.fromVersion = fromVersion;
            this.toVersion = toVersion;
            this.pendingDeployKey = pendingDeployKey;
            this.lockedForMigration = lockedForMigration;
        }

        @Override
        public int getOrder() {
            return Ordered.LOWEST_PRECEDENCE;
        }

        @Override
        public void afterCompletion(int status) {
            settle();
        }

        void settle() {
            String migrationKey = getProcessMigrationKey(profile, appDef, fromVersion.toString());
            try {
                //never handleUncommittedPackageSave, which releases the lock when no migration starts:
                //this deploy may not have taken it, and its holder may still be working
                settleUncommittedPackageSave(profile, appDef, currentUser, packageId, fromVersion, toVersion, migrationKey);
            } finally {
                endPendingProcessDeploy(appDef, pendingDeployKey, lockedForMigration);
            }
        }
    }

    /**
     * Settle a package save whose transaction did not commit.
     * <p>
     * That does not mean nothing changed. The package tables' writes each commit on their own, so
     * the version change normally survives the rollback, for example when a mapping saved after it
     * is refused by the database. The app then runs on the new version while its instances wait on
     * the old one, so what decides the outcome is the version the app is really on.
     * </p>
     *
     * @param profile the tenant/profile that owns the app
     * @param appDef the current app definition
     * @param currentUser the user who triggered the package save
     * @param packageId the package being updated
     * @param fromVersion the package version currently used by running processes
     * @param toVersion the package version the save was moving to
     * @param migrationKey the processMigration key to clear when no migration starts
     */
    protected void handleUncommittedPackageSave(String profile, AppDefinition appDef, User currentUser, String packageId, Long fromVersion, Long toVersion, String migrationKey) {
        if (!settleUncommittedPackageSave(profile, appDef, currentUser, packageId, fromVersion, toVersion, migrationKey)) {
            tryReleaseProcessUpdate(appDef);
        }
    }

    /**
     * {@link #handleUncommittedPackageSave} short of releasing the lock when no migration starts,
     * which is up to the caller: a failed deploy releases it only if it took it.
     *
     * @return true when the caller has no release to make: the migration was started, and releases the
     *      lock when it ends, or it could not be started and the lock taken here for it is released.
     *      False when the caller has to
     */
    private boolean settleUncommittedPackageSave(String profile, AppDefinition appDef, User currentUser, String packageId, Long fromVersion, Long toVersion, String migrationKey) {
        boolean lockedHere = false;
        try {
            Long currentVersion = loadCurrentPackageVersion(appDef);
            if (toVersion.equals(currentVersion)) {
                LogUtil.warn(getClass().getName(), "The save of " + packageId + " did not complete, but the app is now on process version " + toVersion + ". Updating its running processes from " + fromVersion + " to match.");
                //registered and locked as updateRunningProcesses does it, for a caller that had not got that far
                processMigration.put(migrationKey, toVersion.toString());
                lockedHere = lockProcessUpdate(appDef);
                startProcessMigrationThread(profile, appDef, currentUser, packageId, fromVersion, toVersion, migrationKey);
                return true;
            }
            if (fromVersion.equals(currentVersion)) {
                clearProcessMigrationIntent(appDef, fromVersion.toString());
            }
            //on any other version, or none, the record stays for startup recovery to settle
        } catch (Exception e) {
            LogUtil.warn(getClass().getName(), "Unable to settle the save of " + packageId + " after it did not complete. Its running processes are checked again when this server next starts: " + e.getMessage());
        }
        processMigration.remove(migrationKey);
        if (lockedHere) {
            //taken above for a migration that did not start, so the caller did not hold it, and a failed
            //deploy that did not take it would not release it. Released here, once: the caller does not
            tryReleaseProcessUpdate(appDef);
            return true;
        }
        return false;
    }

    /**
     * Read the package version an app is on with a query on its package row, not from the app's
     * cached definition, whose package list a failed save can leave on a version that never reached
     * the database. A scalar query, so the value comes from the row, not from a copy of the app or of
     * the row that this thread or session already holds.
     *
     * @param appDef
     * @return the version, or null when the app has no package row
     */
    protected Long loadCurrentPackageVersion(AppDefinition appDef) {
        Object[] packageMetadata = packageDefinitionDao.getPackageMetadata(appDef.getAppId(), appDef.getVersion());
        return (packageMetadata != null) ? (Long) packageMetadata[0] : null;
    }

    /**
     * Starts the asynchronous process migration for a committed package version.
     *
     * The target package version is passed as a protected cleanup version because the
     * just-deployed version can have no active assignments when migration aborts old
     * instances with incompatible activity definitions. It is still the current app package
     * version and must not be removed by removeUnusedXpdl.
     *
     * @param profile the tenant/profile that owns the app
     * @param appDef the current app definition
     * @param currentUser the user who triggered the package save
     * @param packageId the workflow package id
     * @param fromVersion the package version currently used by running processes
     * @param toVersion the committed package version to migrate to
     * @param migrationKey the processMigration key to clear when the thread finishes
     */
    protected void startProcessMigrationThread(final String profile, final AppDefinition appDef, final User currentUser, final String packageId, final Long fromVersion, final Long toVersion, final String migrationKey) {
        try {
            //recorded here rather than in updateRunningProcesses, so a rolled back package save never
            //leaves an intent behind, and before the thread starts so that a kill at any point from
            //here on still leaves something for startup recovery to pick the migration up from.
            //Inside the try so a failure here also releases the save lock.
            recordProcessMigrationIntent(appDef, packageId, fromVersion, toVersion, captureMigrationUsername());

            Thread backgroundThread = new PluginThread(new Runnable() {

                public void run() {
                    try {
                        AppUtil.setCurrentAppDefinition(appDef);
                        workflowUserManager.setCurrentThreadUser(currentUser);

                        // Refresh the lock in case a slow queue delayed this thread's start,
                        // so it is not mistaken for one abandoned by a crashed node.
                        touchProcessUpdateLock(appDef);

                        LogUtil.info(getClass().getName(), "Updating running processes for " + packageId + " from " + fromVersion + " to " + toVersion.toString());

                        Collection<String> runningProcessList = workflowAssignmentDao.getMigrateProcessInstances(packageId + "#" + fromVersion);

                        if (migrateProcessInstance(runningProcessList, profile, packageId, fromVersion.toString(), toVersion.toString())) {
                            LogUtil.info(getClass().getName(), "Completed updating running processes for " + packageId + " from " + fromVersion + " to " + toVersion.toString());
                            clearProcessMigrationIntent(appDef, fromVersion.toString());
                            removeUnusedXpdl(profile, packageId, Collections.singleton(toVersion.toString()));
                        } else {
                            //the intent is deliberately left in place: startup recovery reads it to
                            //finish the instances this run did not reach.
                            LogUtil.warn(getClass().getName(), "Did not finish updating running processes for " + packageId + " from " + fromVersion + " to " + toVersion.toString() + ". It resumes when this server next starts.");
                        }
                    } finally {
                        processMigration.remove(migrationKey);
                        tryReleaseProcessUpdate(appDef);
                    }
                }
            });
            backgroundThread.setName("JogetProcessMigration-" + packageId + "-" + fromVersion + "-" + toVersion);
            backgroundThread.setDaemon(false);
            startMigrationThread(backgroundThread);
        } catch (Throwable t) {
            processMigration.remove(migrationKey);
            tryReleaseProcessUpdate(appDef);
            LogUtil.error(getClass().getName(), t, "Error starting process migration thread");
            if (t instanceof Error) {
                throw (Error) t;
            }
        }
    }

    /**
     * Starts the process migration thread. Separated so tests can simulate a failed start.
     * @param thread the migration thread
     */
    protected void startMigrationThread(Thread thread) {
        thread.start();
    }
    
    /**
     * Migrate a batch of running process instances to a new process version.
     *
     * @param runningProcesses
     * @param profile
     * @param packageId
     * @param fromVersion
     * @param toVersion
     * @return true when every instance was attempted and none was left behind by an error. False
     *      means instances are still on their old version -- the batch stopped early because the
     *      server is shutting down or the same error kept repeating, or individual instances
     *      errored -- and another pass is needed.
     */
    protected boolean migrateProcessInstance(Collection<String> runningProcesses, String profile, String packageId, String fromVersion, String toVersion) {
        return migrateProcessInstance(runningProcesses, profile, packageId, fromVersion, toVersion, true);
    }

    /**
     * @param runningProcesses
     * @param profile
     * @param packageId
     * @param fromVersion
     * @param toVersion
     * @param retryErrors whether the instances that errored are tried once more at the end of the
     *      batch: an error can leave an instance part way moved, and the next migration of its
     *      version may be a long time coming
     * @return as {@link #migrateProcessInstance(Collection, String, String, String, String)}
     */
    private boolean migrateProcessInstance(Collection<String> runningProcesses, String profile, String packageId, String fromVersion, String toVersion, boolean retryErrors) {
        if (runningProcesses.isEmpty() || toVersion == null || (fromVersion != null && fromVersion.equals(toVersion))) {
            return true;
        }
        
        //Checked before anything touches the engine, not only between instances: once shutdown has
        //begun, every query below would run against a closing datasource -- including the review
        //pass this method recurses into after a batch already stopped for shutdown.
        if (isServerShuttingDown()) {
            return false;
        }

        AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        String newVersion = toVersion;

        //Asked once, before anything is touched, because it is a question about the package and not
        //about any one instance: if the target version is not deployed then every instance would
        //come back MISSING_PROCESS_DEFINITION and every one of them would be aborted. That can
        //happen when a recorded migration is resumed against a version that is no longer in the
        //engine. Migrating nothing is always better than aborting everything.
        if (!isTargetVersionDeployed(packageId, newVersion)) {
            return false;
        }

        Collection<String> processInstanceNeedReview = new ArrayList<String>();
        Collection<String> processInstanceErrored = new ArrayList<String>();
        String lastMigratedProcessInstance = null;

        int total = runningProcesses.size();
        int migrated = 0;
        int aborted = 0;
        int closed = 0;
        int skipped = 0;
        int errors = 0;
        int invalid = 0;
        int processed = 0;
        int consecutiveErrors = 0;
        boolean stoppedEarly = false;
        boolean exceptionLogged = false;

        //Heartbeat on elapsed time rather than on a count of instances: a batch smaller than the
        //progress interval would otherwise never touch the lock at all, and a slow one could sit
        //longer than the expiry between touches -- either way another node reclaims the lock as
        //abandoned and starts a second migration over the same rows. Derived from the expiry so
        //the two cannot drift apart.
        long heartbeatIntervalMs = getMigrationHeartbeatIntervalMs();
        long lastHeartbeat = System.currentTimeMillis();
        touchProcessUpdateLock(appDef);

        LogUtil.info(getClass().getName(), "Migrating " + total + " process instance(s) to new process version " + newVersion + ". " + describeProcessInstances(runningProcesses));
        if (LogUtil.isDebugEnabled(getClass().getName())) {
            LogUtil.debug(getClass().getName(), "Migrating Process Instance ID " + runningProcesses.toString() + " to new process version " + newVersion + ".");
        }

        for (String processId : runningProcesses) {
            if (processId == null || processId.isEmpty()) {
                //counted separately so it is not reported as an instance still awaiting migration
                invalid++;
                continue;
            }

            if (isServerShuttingDown()) {
                //the datasource is about to close; stop cleanly rather than fail every remaining
                //instance. What is left stays on its current version and is resumed on startup.
                stoppedEarly = true;
                LogUtil.warn(getClass().getName(), "Server is shutting down while updating running processes for " + packageId + ". Stopped after " + processed + " of " + total + " process instance(s).");
                break;
            }

            processed++;

            try {
                ProcessMigrationResult result = workflowAssignmentDao.migrateProcessInstanceWithResult(processId, newVersion);

                if (ProcessMigrationResult.MIGRATED.equals(result)) {
                    consecutiveErrors = 0;
                    migrated++;
                    lastMigratedProcessInstance = processId;
                } else if (result.isAbortable()) {
                    consecutiveErrors = 0;
                    if (workflowManager.processAbort(processId)) {
                        aborted++;
                        LogUtil.info(getClass().getName(), "Aborted Process Instance ID " + processId + " due to " + describeAbortReason(result) + " in new process version " + newVersion + ".");
                    } else {
                        //the instance stays where it is. Deliberately not counted as an error:
                        //an abort that keeps failing would otherwise make this migration never
                        //report completion and be retried on every single startup.
                        skipped++;
                        LogUtil.warn(getClass().getName(), "Failed to abort Process Instance ID " + processId + " which has " + describeAbortReason(result) + " in new process version " + newVersion + ".");
                    }
                } else if (ProcessMigrationResult.NOT_RUNNING.equals(result)) {
                    //closed on its own while the migration was running, so there is nothing to
                    //migrate and nothing to abort. Its completion bookkeeping is done by whatever
                    //closed it; repeating it here would fire processCompleted a second time.
                    consecutiveErrors = 0;
                    closed++;
                } else {
                    //an error, not a missing activity. Aborting here would destroy a healthy
                    //instance over a transient failure such as a shutdown closing the session.
                    skipped++;
                    errors++;
                    consecutiveErrors++;
                    processInstanceErrored.add(processId);
                }
            } catch (Exception e) {
                skipped++;
                errors++;
                consecutiveErrors++;
                processInstanceErrored.add(processId);
                //This can be an UnexpectedRollbackException raised after the DAO has returned, when
                //something it called marked the shared transaction rollback-only. The instance's rows are
                //written one statement at a time and are not undone by it, so the instance may in fact have
                //moved: the retry at the end of the batch asks again. What the engine did in that
                //transaction (new variables, re-created deadlines) may be lost, and is not redone.
                //Logged in full once per batch: what fails for one instance usually fails for them all,
                //and a stack trace for each would bury everything else.
                if (!exceptionLogged) {
                    exceptionLogged = true;
                    LogUtil.error(getClass().getName(), e, "Error updating Process Instance ID " + processId);
                } else {
                    LogUtil.debug(getClass().getName(), "Error updating Process Instance ID " + processId + ": " + e.getMessage());
                }
            }

            if (consecutiveErrors >= getMaxConsecutiveMigrationErrors()) {
                //something is broken for every instance, not just this one. Grinding through the
                //rest only produces noise and delays shutdown.
                stoppedEarly = true;
                LogUtil.warn(getClass().getName(), "Stopped updating running processes for " + packageId + " after " + consecutiveErrors + " consecutive errors, at " + processed + " of " + total + " process instance(s).");
                break;
            }

            long now = System.currentTimeMillis();
            if (now - lastHeartbeat >= heartbeatIntervalMs) {
                lastHeartbeat = now;
                touchProcessUpdateLock(appDef);
            }

            if (processed % PROCESS_MIGRATION_PROGRESS_INTERVAL == 0) {
                LogUtil.info(getClass().getName(), "Updating running processes for " + packageId + ": handled " + processed + " of " + total + " process instance(s).");
            }

            String newVersionKey = getProcessMigrationKey(profile, appDef, newVersion);
            if (processMigration.containsKey(newVersionKey)) {
                String tempVersion = processMigration.get(newVersionKey);

                if (!isTargetVersionDeployed(packageId, tempVersion)) {
                    //same reasoning as the check before the loop, for the re-targeted version
                    stoppedEarly = true;
                    break;
                }

                if (fromVersion != null) {
                    processMigration.put(getProcessMigrationKey(profile, appDef, fromVersion), tempVersion);
                }
                LogUtil.info(getClass().getName(), "New update found when updating running processes for " + packageId + " from " + fromVersion + " to " + newVersion + ". Continue update remaining running processes to " + tempVersion);
                newVersion = tempVersion;
                if (lastMigratedProcessInstance != null) {
                    processInstanceNeedReview.add(lastMigratedProcessInstance);
                }
            }
        }

        int notAttempted = total - processed - invalid;
        LogUtil.info(getClass().getName(), "Updated running processes for " + packageId + " to process version " + newVersion + ": " + migrated + " migrated, " + aborted + " aborted, " + closed + " already closed, " + skipped + " skipped (" + errors + " with errors), " + notAttempted + " not attempted.");

        if (skipped > 0 || stoppedEarly) {
            LogUtil.warn(getClass().getName(), (skipped + notAttempted) + " of " + total + " process instance(s) did not migrate for " + packageId + ". They stay on their current process version and are retried by a later migration.");
        }

        boolean errorsRetried = false;
        if (retryErrors && !stoppedEarly && !processInstanceErrored.isEmpty() && !isServerShuttingDown()) {
            //once, now: a deadlock or a lock timeout has usually passed, and an instance stopped between
            //two of its writes would otherwise stay like that until this server next starts
            LogUtil.info(getClass().getName(), "Retrying the " + processInstanceErrored.size() + " process instance(s) of " + packageId + " that failed to migrate to process version " + newVersion + ".");
            errorsRetried = migrateProcessInstance(processInstanceErrored, profile, packageId, null, newVersion, false);
        }

        boolean reviewCompleted = migrateProcessInstance(processInstanceNeedReview, profile, packageId, null, newVersion, retryErrors);

        //"finished" means every instance was attempted AND none was left behind by an error. An
        //instance skipped because of an error is still on its old version, and reporting
        //completion would clear the migration intent, leaving nothing to retry it.
        return !stoppedEarly && (errors == 0 || errorsRetried) && reviewCompleted;
    }

    /**
     * Whether a package version's process definitions are deployed in the workflow engine.
     * <p>
     * Asks the same table the per-instance migration decision reads, so a migration guarded by
     * this never reaches an instance only to find its target definition missing. A failure
     * propagates rather than reading as "not deployed": WorkflowManager.getProcessList swallows
     * errors into an empty list, which would make a transient engine failure indistinguishable from
     * a missing version.
     * </p>
     *
     * @param packageId
     * @param version
     * @return true when at least one process definition of that package version exists
     */
    protected boolean isPackageVersionDeployed(String packageId, String version) {
        if (version == null || version.isEmpty()) {
            return false;
        }
        return workflowAssignmentDao.isProcessVersionDeployed(packageId, version);
    }

    /**
     * The deployment check as the migration loop needs it: false, with the reason logged, both when
     * the version is not deployed and when that could not be determined. Either way nothing is
     * migrated and nothing is aborted; the migration is retried later.
     *
     * @param packageId
     * @param version
     * @return true only when the version is known to be deployed
     */
    private boolean isTargetVersionDeployed(String packageId, String version) {
        try {
            if (isPackageVersionDeployed(packageId, version)) {
                return true;
            }
            LogUtil.warn(getClass().getName(), "Not updating running processes for " + packageId + ": process version " + version + " is not deployed. No process instance is aborted.");
        } catch (Exception e) {
            LogUtil.error(getClass().getName(), e, "Not updating running processes for " + packageId + ": unable to verify that process version " + version + " is deployed. No process instance is aborted, and the migration is retried later.");
        }
        return false;
    }

    /**
     * The identity a recorded migration should resume under.
     * <p>
     * Not {@code getCurrentUsername()}: that returns the ROLE_SYSTEM / ROLE_ANONYMOUS sentinels
     * rather than a real username, and replaying one of those through
     * {@code setCurrentThreadUser(String)} on resume would resolve it as a directory user that does
     * not exist. {@code captureUsernameForPluginThreadPropagation()} is the mechanism the platform
     * already uses for carrying an identity onto a background thread, and returns null for the
     * system user.
     * </p>
     *
     * @return the username to resume under, or null to resume with no specific user
     */
    protected String captureMigrationUsername() {
        String username = workflowUserManager.captureUsernameForPluginThreadPropagation();
        if (username == null || username.isEmpty() || WorkflowUserManager.ROLE_ANONYMOUS.equals(username)
                || WorkflowUserManager.ROLE_SYSTEM.equals(username)) {
            return null;
        }
        return username;
    }

    /**
     * How many consecutive errors end the batch.
     * <p>
     * A seam over the configured value so a test can drive the breaker without depending on the
     * compile-time default, in the same way {@link #isServerShuttingDown()} is a seam over the
     * shutdown flag.
     * </p>
     *
     * @return the consecutive error threshold
     */
    protected int getMaxConsecutiveMigrationErrors() {
        return PROCESS_MIGRATION_MAX_CONSECUTIVE_ERRORS;
    }

    /**
     * How often a running migration refreshes its process update lock.
     * <p>
     * A quarter of the lock's expiry, derived from it so the two cannot drift apart: a migration
     * that went longer than the expiry between touches would have its lock reclaimed as abandoned
     * by another node, which would then start a second migration over the same rows. A seam, like
     * {@link #getMaxConsecutiveMigrationErrors()}, so a test can drive it.
     * </p>
     *
     * @return the heartbeat interval in milliseconds
     */
    protected long getMigrationHeartbeatIntervalMs() {
        return Math.max(1000L, ProcessUpdateLockManager.getProcessUpdateLockExpiryMs() / 4);
    }

    /**
     * Describe why an instance is being aborted, for the migration log.
     *
     * @param result an abortable migration outcome
     * @return a human readable reason
     */
    protected String describeAbortReason(ProcessMigrationResult result) {
        if (ProcessMigrationResult.MISSING_PROCESS_DEFINITION.equals(result)) {
            return "no matching process definition";
        }
        return "having missing running activities";
    }

    /**
     * Render a bounded sample of process instance ids for logging.
     * <p>
     * The full collection runs to tens of thousands of ids on the deployments where migration
     * time matters, which turns a single log line into megabytes. The complete list is still
     * available at debug level.
     * </p>
     *
     * @param processIds
     * @return a bracketed sample, truncated with an ellipsis when there are more
     */
    protected String describeProcessInstances(Collection<String> processIds) {
        StringBuilder sb = new StringBuilder("[");
        int i = 0;
        for (String processId : processIds) {
            if (i >= PROCESS_MIGRATION_LOG_ID_SAMPLE) {
                sb.append(", ...");
                break;
            }
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(processId);
            i++;
        }
        return sb.append("]").toString();
    }

    @Override
    public void clearAbandonedProcessUpdateLocks() {
        try {
            processUpdateLockManager.clearAbandonedProcessUpdateLocks();
        } catch (Exception e) {
            //never let recovery break startup
            LogUtil.error(getClass().getName(), e, "Error clearing abandoned process update locks");
        }
    }

    /**
     * Resume every process instance migration recorded for the profile set on the calling thread
     * that a previous run of this server started and did not finish.
     * <p>
     * Nothing per-instance is replayed. An instance's process row is the last thing its migration
     * writes, and getMigrateProcessInstances selects by it, so re-asking which instances are still
     * on the old package version returns exactly the ones left to do, including one interrupted
     * part way through. Resuming a migration that actually completed is a no-op that costs one
     * query.
     * </p>
     * <p>
     * Only the calling thread's profile is visited. Startup recovery (ProcessMigrationRecovery)
     * switches to each profile itself, so a caller can only ever resume its own profile's
     * migrations.
     * </p>
     *
     * @return true when at least one migration could not be resumed yet and should be tried again
     *      shortly: its process update lock is held elsewhere or it is being migrated here already,
     *      it could not be checked, or its app has just been linked to, or moved on to, another
     *      process version
     */
    @Override
    public boolean resumeInterruptedProcessMigrations() {
        boolean deferred = false;
        try {
            for (Path intentPath : processUpdateLockManager.listProcessMigrationIntents()) {
                if (isServerShuttingDown()) {
                    return false;
                }
                try {
                    if (resumeProcessMigration(intentPath)) {
                        deferred = true;
                    }
                } catch (Exception e) {
                    LogUtil.error(getClass().getName(), e, "Error resuming the process migration described by " + intentPath);
                }
            }
        } catch (Exception e) {
            //never let recovery break startup
            LogUtil.error(getClass().getName(), e, "Error resuming interrupted process migrations");
        }
        return deferred;
    }

    /**
     * Resume the single interrupted migration described by one intent sidecar.
     * <p>
     * The instances are migrated to the app's current package version, not to the version the
     * intent records. The package may have moved on since the migration was interrupted, and
     * its later migrations only pick up instances on the version the app was on at the time, so
     * resuming towards the recorded version could leave these instances on a version the app
     * has already left, or find that version already removed.
     * </p>
     * <p>
     * An intent recorded since this server started is left alone. The save that recorded it
     * settles it, by completing its migration or by leaving it for the next startup, and resuming
     * it here as well could run a second migration of the same instances beside that save's own.
     * </p>
     *
     * @param intentPath the sidecar recording what the interrupted migration was doing
     * @return true when the migration could not be resumed yet and should be tried again shortly;
     *      false for every other outcome, including a failed attempt, which is recorded and retried
     *      on the next startup
     */
    protected boolean resumeProcessMigration(Path intentPath) {
        JSONObject intent = parseProcessMigrationIntent(intentPath);

        //optString rather than getString: getString throws on a value that is not a JSON string,
        //which would escape this method on every startup without ever being set aside or counted
        String appId = (intent != null) ? intent.optString(PROCESS_MIGRATION_INTENT_APP_ID, "") : "";
        String appVersion = (intent != null) ? intent.optString(PROCESS_MIGRATION_INTENT_APP_VERSION, "") : "";
        String packageId = (intent != null) ? intent.optString(PROCESS_MIGRATION_INTENT_PACKAGE_ID, "") : "";
        String fromVersion = (intent != null) ? intent.optString(PROCESS_MIGRATION_INTENT_FROM_VERSION, "") : "";

        if (appId.isEmpty() || appVersion.isEmpty() || packageId.isEmpty() || fromVersion.isEmpty()) {
            //a damaged file. Nothing can be resumed from it; set it aside rather than delete it,
            //so it can be inspected, and so it is not re-read on every start
            String setAside = setProcessMigrationIntentAside(intentPath);
            LogUtil.error(getClass().getName(), null, "Unable to read the process migration intent at " + intentPath + ". It is " + setAside + ".");
            return false;
        }

        if (!isRecordedBeforeThisServerStarted(intent)) {
            LogUtil.debug(getClass().getName(), "Leaving the process migration intent " + intentPath + " to the save of this server run that recorded it.");
            return false;
        }

        String username = intent.optString(PROCESS_MIGRATION_INTENT_USERNAME, null);
        int attempt = intent.optInt(PROCESS_MIGRATION_INTENT_ATTEMPT, 0);

        Integer countedAttempt = countedResumeAttempts.get(intentPath.toString());
        if (countedAttempt != null && countedAttempt == attempt) {
            //already tried by this run. Not deferred: another attempt waits for the next startup,
            //and the recovery thread's retries are for what could not be tried at all.
            return false;
        }

        if (attempt >= PROCESS_MIGRATION_MAX_RESUME_ATTEMPTS) {
            //whatever is wrong is not something another restart will fix, and re-walking every
            //instance on each startup costs more than it can possibly achieve.
            //Set aside with its count cleared: renaming it back, as the message below says, then starts
            //it again with all its attempts instead of giving up at once
            intent.put(PROCESS_MIGRATION_INTENT_ATTEMPT, 0);
            processUpdateLockManager.writeProcessMigrationIntentAt(intentPath, intent.toString());
            String setAside = setProcessMigrationIntentAside(intentPath);
            LogUtil.error(getClass().getName(), null, "Giving up on the interrupted process migration for " + packageId + " from version " + fromVersion + " after " + attempt + " attempts. Its process instances stay on version " + fromVersion + ", and its intent is " + setAside + ".");
            return false;
        }

        //Checks only, before anything is touched, so a failure here is not an attempt: most
        //likely the database is not reachable yet, and it is retried shortly.
        AppDefinition appDef;
        String targetVersion;
        boolean targetDeployed;
        try {
            appDef = readAppDefinitionAsItIsNow(appId, appVersion);
            targetVersion = currentPackageVersion(appDef);
            targetDeployed = targetVersion != null && !targetVersion.equals(fromVersion) && isPackageVersionDeployed(packageId, targetVersion);
        } catch (Exception e) {
            logResumeCheckFailure(intentPath, e, packageId, fromVersion);
            return true;
        }

        if (appDef == null) {
            LogUtil.warn(getClass().getName(), "App " + appId + " version " + appVersion + " no longer exists; discarding its process migration intent.");
            processUpdateLockManager.deleteProcessMigrationIntent(intentPath);
            return false;
        }
        if (fromVersion.equals(targetVersion)) {
            return discardIntentOfUnchangedPackage(intentPath, appDef, packageId, fromVersion);
        }
        Long from = parseProcessVersion(fromVersion);
        if (from == null) {
            //a version Shark cannot have assigned, so this is damaged data a restart will not fix
            String setAside = setProcessMigrationIntentAside(intentPath);
            LogUtil.error(getClass().getName(), null, "The process migration intent for " + packageId + " records \"" + fromVersion + "\" as the version to migrate from, which is not a process version. It is " + setAside + ".");
            return false;
        }
        if (targetVersion != null && Long.parseLong(targetVersion) < from) {
            return settleMigrationToOlderVersion(intentPath, appDef, packageId, fromVersion, targetVersion);
        }
        if (targetVersion == null || !targetDeployed) {
            return linkAppToValidVersion(intentPath, intent, appDef, packageId, from);
        }

        if (!lockProcessUpdate(appDef)) {
            //another node owns it, or a migration for this app is already running here. Logged
            //once; the recovery thread keeps retrying until the lock is free.
            logResumeWaitingForLock(intentPath, appId);
            return true;
        }

        //read again under the lock, as the discard and the link do: a deploy that found the lock
        //held moves the app on regardless, and resuming towards the version read before the lock
        //would leave the instances on one the app has already left
        String lockedTargetVersion;
        try {
            lockedTargetVersion = currentPackageVersion(readAppDefinitionAsItIsNow(appId, appVersion));
        } catch (Exception e) {
            tryReleaseProcessUpdate(appDef);
            logResumeCheckFailure(intentPath, e, packageId, fromVersion);
            return true;
        }
        if (!targetVersion.equals(lockedTargetVersion)) {
            //the next pass resumes towards where it is now
            tryReleaseProcessUpdate(appDef);
            return true;
        }
        reportedDeferredResumes.remove(intentPath.toString());

        try {
            Boolean completed = resumeLockedProcessMigration(appDef, packageId, fromVersion, targetVersion, username);
            if (completed == null) {
                //this server is already migrating from that version, through a deploy that does not
                //take the lock; it picks these instances up itself
                return true;
            }
            if (completed) {
                LogUtil.info(getClass().getName(), "Completed the resumed process migration for " + packageId + " from " + fromVersion + " to " + targetVersion + ".");
                processUpdateLockManager.deleteProcessMigrationIntent(intentPath);
                return false;
            }
            if (isServerShuttingDown()) {
                //stopped to let the server shut down, which another restart does fix: not an attempt
                LogUtil.info(getClass().getName(), "The resumed process migration for " + packageId + " stopped for the server shutdown. It continues when the server next starts.");
                return false;
            }
            LogUtil.warn(getClass().getName(), "The resumed process migration for " + packageId + " did not finish. It stays recorded and is attempted again on the next startup (attempt " + (attempt + 1) + " of " + PROCESS_MIGRATION_MAX_RESUME_ATTEMPTS + ").");
        } catch (Exception e) {
            if (isServerShuttingDown()) {
                LogUtil.info(getClass().getName(), "The resumed process migration for " + packageId + " stopped for the server shutdown. It continues when the server next starts.");
                return false;
            }
            LogUtil.error(getClass().getName(), e, "Error resuming the process migration for " + packageId + " from " + fromVersion + " to " + targetVersion + ". It is attempted again on the next startup (attempt " + (attempt + 1) + " of " + PROCESS_MIGRATION_MAX_RESUME_ATTEMPTS + ").");
        }

        //reached for any outcome short of completion other than a shutdown: count it, so a
        //migration that can never succeed -- whether it keeps stopping or keeps throwing -- does
        //not retry forever. By path, not by appDef: see writeProcessMigrationIntentAt.
        intent.put(PROCESS_MIGRATION_INTENT_ATTEMPT, attempt + 1);
        processUpdateLockManager.writeProcessMigrationIntentAt(intentPath, intent.toString());
        countedResumeAttempts.put(intentPath.toString(), attempt + 1);
        return false;
    }

    /**
     * Discard an intent whose app is still on the version the migration would move off.
     * <p>
     * Equal is only final under the process update lock. An intent is recorded before the version
     * changes, so seeing it without the lock can mean the save that wrote it is still running and
     * the change is moments away. A deploy that finds the lock already held is not held off by
     * this, but it records the intent again when its migration starts, so a discard here only
     * matters if the server also dies in that same moment.
     * </p>
     *
     * @param intentPath
     * @param appDef
     * @param packageId
     * @param fromVersion the version the intent would migrate off
     * @return true when this could not be settled yet and should be tried again shortly
     */
    private boolean discardIntentOfUnchangedPackage(Path intentPath, AppDefinition appDef, String packageId, String fromVersion) {
        if (!lockProcessUpdate(appDef)) {
            logResumeWaitingForLock(intentPath, appDef.getAppId());
            return true;
        }
        try {
            if (!fromVersion.equals(currentPackageVersion(readAppDefinitionAsItIsNow(appDef.getAppId(), appDef.getVersion().toString())))) {
                //the version changed while the lock was being taken; the next pass resumes it
                return true;
            }
            LogUtil.info(getClass().getName(), "Nothing to resume for " + packageId + " from version " + fromVersion + ": app " + appDef.getAppId() + " version " + appDef.getVersion() + " is on that version. Discarding its process migration intent.");
            reportedDeferredResumes.remove(intentPath.toString());
            processUpdateLockManager.deleteProcessMigrationIntent(intentPath);
            return false;
        } catch (Exception e) {
            LogUtil.debug(getClass().getName(), "Unable to check the process migration intent " + intentPath + ". It is tried again shortly: " + e.getMessage());
            return true;
        } finally {
            tryReleaseProcessUpdate(appDef);
        }
    }

    /**
     * Settle an intent whose app is on an older version than the one its instances would move off.
     * <p>
     * A save only ever moves an app to a newer version, so this comes from data such as a restored
     * database or a hand-edited row. The instances are never moved back: any at an activity the
     * older version does not have would be aborted.
     * </p>
     *
     * @param intentPath
     * @param appDef
     * @param packageId
     * @param fromVersion the version the intent would migrate off
     * @param currentVersion the app's current, older, package version
     * @return true when this could not be settled yet and should be tried again shortly
     */
    private boolean settleMigrationToOlderVersion(Path intentPath, AppDefinition appDef, String packageId, String fromVersion, String currentVersion) {
        Collection<String> remaining;
        try {
            remaining = workflowAssignmentDao.getMigrateProcessInstances(packageId + "#" + fromVersion);
        } catch (Exception e) {
            logResumeCheckFailure(intentPath, e, packageId, fromVersion);
            return true;
        }
        reportedDeferredResumes.remove(intentPath.toString());
        if (remaining == null || remaining.isEmpty()) {
            LogUtil.info(getClass().getName(), "Nothing to resume for " + packageId + " from version " + fromVersion + ": no process instances are on that version. Discarding its process migration intent.");
            processUpdateLockManager.deleteProcessMigrationIntent(intentPath);
            return false;
        }
        String setAside = setProcessMigrationIntentAside(intentPath);
        LogUtil.error(getClass().getName(), null, "App " + appDef.getAppId() + " version " + appDef.getVersion() + " is on process version " + currentVersion + ", which is older than version " + fromVersion + " of its running processes. They are not moved back and stay on version " + fromVersion + ", and the process migration intent is " + setAside + ".");
        return false;
    }

    /**
     * Link an app to a process version it can run, when it has no package row or its row points to
     * a version that is not deployed.
     * <p>
     * A server killed inside a version change leaves no row, since the change is a delete then an
     * insert that each commit on their own. The deploy commits before either, so the version the
     * save was moving to is normally still there, and the app goes to it. With more than one save
     * of the app recorded, that is the newest of the versions they were moving to, whichever
     * intent is looked at first: the others then resume towards it, rather than one of them
     * taking the app back from the latest design. Otherwise it goes back to the version its
     * instances are on. It never goes to the package's newest version: every version of an app
     * shares one package, so that may be another app version's design.
     * </p>
     * <p>
     * Anything the delete took with it, such as the mappings, cannot be restored from here.
     * </p>
     *
     * @param intentPath
     * @param intent
     * @param appDef
     * @param packageId
     * @param fromVersion the version the intent would migrate off
     * @return true when this should be looked at again shortly, which is also how the migration is
     *      resumed once the app is linked; false when the intent was set aside
     */
    private boolean linkAppToValidVersion(Path intentPath, JSONObject intent, AppDefinition appDef, String packageId, Long fromVersion) {
        String appId = appDef.getAppId();
        String appVersion = appDef.getVersion().toString();

        if (!lockProcessUpdate(appDef)) {
            logResumeWaitingForLock(intentPath, appId);
            return true;
        }
        try {
            AppDefinition current = readAppDefinitionAsItIsNow(appId, appVersion);
            String currentVersion = currentPackageVersion(current);
            if (current == null || (currentVersion != null && isPackageVersionDeployed(packageId, currentVersion))) {
                //it changed while the lock was being taken; the next pass settles it
                return true;
            }

            Long validVersion = findValidProcessVersion(packageId, fromVersion, recordedTargetVersions(intentPath, intent));
            if (validVersion == null) {
                String setAside = setProcessMigrationIntentAside(intentPath);
                LogUtil.error(getClass().getName(), null, "App " + appId + " version " + appVersion + " has no valid process version, and neither has its process migration from version " + fromVersion + " to go to. The migration is not resumed, and its intent is " + setAside + ".");
                return false;
            }

            boolean hadNoPackage = current.getPackageDefinition() == null;
            packageDefinitionDao.linkPackageVersion(appId, current.getVersion(), validVersion);
            reportedDeferredResumes.remove(intentPath.toString());
            if (hadNoPackage) {
                LogUtil.warn(getClass().getName(), "App " + appId + " version " + appVersion + " lost its process package when a save was interrupted, and is now linked to process version " + validVersion + ". Its form, plugin and participant mappings were lost with it and have to be set up again.");
            } else {
                LogUtil.warn(getClass().getName(), "App " + appId + " version " + appVersion + " was on process version " + currentVersion + ", which is not deployed, and is now linked to process version " + validVersion + ".");
            }
            return true;
        } catch (Exception e) {
            logResumeCheckFailure(intentPath, e, packageId, fromVersion.toString());
            return true;
        } finally {
            tryReleaseProcessUpdate(appDef);
        }
    }

    /**
     * @param packageId
     * @param fromVersion the version the instances are on
     * @param toVersions the versions the app's interrupted saves were moving to
     * @return the version an app should be linked to after an interrupted save: the newest of those
     *      that is a move forward and deployed, else the version the instances are on, or null when
     *      none is deployed
     */
    private Long findValidProcessVersion(String packageId, Long fromVersion, Collection<Long> toVersions) {
        List<Long> newestFirst = new ArrayList<Long>(toVersions);
        Collections.sort(newestFirst, Collections.reverseOrder());
        for (Long toVersion : newestFirst) {
            if (toVersion > fromVersion && isPackageVersionDeployed(packageId, toVersion.toString())) {
                return toVersion;
            }
        }
        return isPackageVersionDeployed(packageId, fromVersion.toString()) ? fromVersion : null;
    }

    /**
     * @param intentPath the intent being settled
     * @param intent its content
     * @return the versions the app's recorded saves were moving to, from this intent and from the
     *      app's other intents that recovery acts on
     */
    private Collection<Long> recordedTargetVersions(Path intentPath, JSONObject intent) {
        List<JSONObject> intents = new ArrayList<JSONObject>();
        intents.add(intent);
        for (Path otherPath : processUpdateLockManager.listProcessMigrationIntents()) {
            JSONObject other = otherPath.equals(intentPath) ? null : parseProcessMigrationIntent(otherPath);
            if (other != null && isRecordedBeforeThisServerStarted(other) && isOfTheSameApp(intent, other)) {
                intents.add(other);
            }
        }

        Collection<Long> toVersions = new ArrayList<Long>();
        for (JSONObject each : intents) {
            Long toVersion = parseProcessVersion(each.optString(PROCESS_MIGRATION_INTENT_TO_VERSION, ""));
            if (toVersion != null) {
                toVersions.add(toVersion);
            }
        }
        return toVersions;
    }

    @Override
    public Long findRecordedProcessVersion(AppDefinition appDef) {
        if (appDef == null || appDef.getAppId() == null || appDef.getVersion() == null) {
            return null;
        }
        String appId = appDef.getAppId();
        String appVersion = appDef.getVersion().toString();

        //every record of this app version, whichever server run wrote it: this is asked by a save, not by recovery
        Set<Long> versions = new TreeSet<Long>(Collections.reverseOrder());
        for (Path intentPath : processUpdateLockManager.listProcessMigrationIntents()) {
            JSONObject intent = parseProcessMigrationIntent(intentPath);
            if (intent == null
                    || !appId.equals(intent.optString(PROCESS_MIGRATION_INTENT_APP_ID, ""))
                    || !appVersion.equals(intent.optString(PROCESS_MIGRATION_INTENT_APP_VERSION, ""))
                    || !appId.equals(intent.optString(PROCESS_MIGRATION_INTENT_PACKAGE_ID, ""))) {
                continue;
            }
            for (String field : new String[] {PROCESS_MIGRATION_INTENT_TO_VERSION, PROCESS_MIGRATION_INTENT_FROM_VERSION}) {
                Long version = parseProcessVersion(intent.optString(field, ""));
                if (version != null) {
                    versions.add(version);
                }
            }
        }
        for (Long version : versions) {
            if (isPackageVersionDeployed(appId, version.toString())) {
                return version;
            }
        }
        return null;
    }

    /**
     * @param intent
     * @param other
     * @return true when both intents are of the same app version and package
     */
    private boolean isOfTheSameApp(JSONObject intent, JSONObject other) {
        for (String field : new String[] {PROCESS_MIGRATION_INTENT_APP_ID, PROCESS_MIGRATION_INTENT_APP_VERSION, PROCESS_MIGRATION_INTENT_PACKAGE_ID}) {
            if (!intent.optString(field, "").equals(other.optString(field, ""))) {
                return false;
            }
        }
        return true;
    }

    /**
     * @param intentPath
     * @return the intent, or null when it cannot be read or is not a JSON object
     */
    private JSONObject parseProcessMigrationIntent(Path intentPath) {
        String raw = processUpdateLockManager.readProcessMigrationIntent(intentPath);
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        try {
            return new JSONObject(raw);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * @param intent
     * @return true when the intent was recorded before this server started, so no save of this run
     *      can still be settling it
     */
    private boolean isRecordedBeforeThisServerStarted(JSONObject intent) {
        return processUpdateLockManager.isBeforeThisJvmStarted(intent.optLong(PROCESS_MIGRATION_INTENT_STARTED_AT, 0L));
    }

    /**
     * @param version
     * @return the process version as a number, or null when it is not one
     */
    private Long parseProcessVersion(String version) {
        try {
            return Long.valueOf(version);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Log that an interrupted migration could not be checked, once per intent; the recovery thread
     * retries every minute.
     *
     * @param intentPath
     * @param e
     * @param packageId
     * @param fromVersion
     */
    private void logResumeCheckFailure(Path intentPath, Exception e, String packageId, String fromVersion) {
        String message = "Unable to check the interrupted process migration for " + packageId + " from version " + fromVersion + ". It is tried again shortly.";
        if (reportedDeferredResumes.add(intentPath.toString())) {
            LogUtil.error(getClass().getName(), e, message);
        } else {
            LogUtil.debug(getClass().getName(), message);
        }
    }

    /**
     * Reads an app as it is now, for deciding what to do with an interrupted migration.
     * <p>
     * {@link #getAppDefinition(String, String)} answers from the app held on this thread when it
     * matches, and {@link #loadAppDefinition(String, String)} puts what it reads there, so the
     * recovery thread would otherwise see the app of its first pass on every retry, and never a
     * package deployed since. The app already on this thread is left in place.
     * </p>
     *
     * @param appId
     * @param appVersion
     * @return the app, or null when it is not found
     */
    private AppDefinition readAppDefinitionAsItIsNow(String appId, String appVersion) {
        AppDefinition threadAppDef = AppUtil.getCurrentAppDefinition();
        boolean threadAppDefReset = AppUtil.isAppDefinitionReset();
        try {
            return loadAppDefinition(appId, appVersion);
        } finally {
            restoreThreadAppDefinition(threadAppDef, threadAppDefReset);
        }
    }

    /**
     * Puts back the app a thread had, along with a pending reset of it, which setting an app
     * clears: without it, a thread due to reload its app would keep the old one.
     *
     * @param appDef
     * @param reset whether the app was due to be reloaded
     */
    private void restoreThreadAppDefinition(AppDefinition appDef, boolean reset) {
        AppUtil.setCurrentAppDefinition(appDef);
        if (reset) {
            AppUtil.resetAppDefinition();
        }
    }

    /**
     * @param appDef
     * @return the app's package version, or null when it has no app or no package
     */
    private String currentPackageVersion(AppDefinition appDef) {
        return (appDef != null && appDef.getPackageDefinition() != null && appDef.getPackageDefinition().getVersion() != null) ? appDef.getPackageDefinition().getVersion().toString() : null;
    }

    /**
     * Log that a resume is waiting for its process update lock, once per intent; the recovery
     * thread retries every minute.
     *
     * @param intentPath
     * @param appId
     */
    private void logResumeWaitingForLock(Path intentPath, String appId) {
        String message = "Not resuming the process migration for " + appId + " yet: its process update lock is held elsewhere. It is tried again shortly.";
        if (reportedDeferredResumes.add(intentPath.toString())) {
            LogUtil.info(getClass().getName(), message);
        } else {
            LogUtil.debug(getClass().getName(), message);
        }
    }

    /**
     * Set an intent recovery has given up on aside for an operator.
     *
     * @param intentPath
     * @return how the intent was disposed of, for the log
     */
    private String setProcessMigrationIntentAside(Path intentPath) {
        Path failedPath = processUpdateLockManager.markProcessMigrationIntentFailed(intentPath);
        if (failedPath == null) {
            return "removed";
        }
        return "set aside as " + failedPath + " (rename it back to " + intentPath.getFileName() + " to retry it on the next startup)";
    }

    /**
     * Run a resumed migration while holding its process update lock, releasing the lock after.
     * <p>
     * Registered in {@link #processMigration} for its duration, like a migration started by a
     * save: that keeps removeUnusedXpdl away from the versions it is migrating between, lets a
     * deploy made meanwhile re-target it, and is what tryReleaseProcessUpdate waits for. The entry
     * is removed before the lock is released, including when a re-target has changed it, and on
     * completion before the unused versions are removed, so that the version just moved off can go.
     * </p>
     *
     * @param appDef
     * @param packageId
     * @param fromVersion
     * @param toVersion the app's current package version
     * @param username the identity to run under, or null
     * @return true when the migration ran to completion, false when it did not, or null when it
     *      did not start because this server is already migrating from that version
     */
    private Boolean resumeLockedProcessMigration(AppDefinition appDef, String packageId, String fromVersion, String toVersion, String username) {
        String profile = DynamicDataSourceManager.getCurrentProfile();
        String migrationKey = profile + "::" + appDef.getAppId() + "_" + appDef.getVersion() + "::" + fromVersion;

        if (processMigration.putIfAbsent(migrationKey, toVersion) != null) {
            tryReleaseProcessUpdate(appDef);
            return null;
        }

        //put back afterwards: AppService's resume is public, and its caller may be a request
        String callerUsername = workflowUserManager.getCurrentThreadUser();
        AppDefinition callerAppDef = AppUtil.getCurrentAppDefinition();
        boolean callerAppDefReset = AppUtil.isAppDefinitionReset();

        try {
            AppUtil.setCurrentAppDefinition(appDef);
            if (username != null && !username.isEmpty()) {
                workflowUserManager.setCurrentThreadUser(username);
            }

            LogUtil.info(getClass().getName(), "Resuming interrupted process migration for " + packageId + " from " + fromVersion + " to " + toVersion + ".");

            //only the instances still on the old version come back, so this picks up exactly
            //where the interrupted run stopped
            Collection<String> remaining = workflowAssignmentDao.getMigrateProcessInstances(packageId + "#" + fromVersion);

            if (migrateProcessInstance(remaining, profile, packageId, fromVersion, toVersion)) {
                //finished with, and left in place it would keep the version just moved off
                processMigration.remove(migrationKey);
                try {
                    removeUnusedXpdl(profile, packageId, Collections.singleton(toVersion));
                } catch (Exception e) {
                    //cleanup only. The migration itself completed, so this must not count as an
                    //unfinished attempt and get the intent re-recorded
                    LogUtil.error(getClass().getName(), e, "Unable to remove unused process versions of " + packageId + " after resuming its process migration");
                }
                return true;
            }
            return false;
        } finally {
            processMigration.remove(migrationKey);
            if (callerUsername != null) {
                workflowUserManager.setCurrentThreadUser(callerUsername);
            } else {
                workflowUserManager.clearCurrentThreadUser();
            }
            restoreThreadAppDefinition(callerAppDef, callerAppDefReset);
            tryReleaseProcessUpdate(appDef);
        }
    }

    /**
     * Record what this migration is about to do, so that a server stopped part way through it can
     * resume from the same starting point instead of leaving the remaining instances behind.
     * <p>
     * Only the intent is stored, never per-instance progress: each instance migrates in its own
     * committed transaction, and re-running getMigrateProcessInstances for the old version returns
     * exactly the instances that have not moved yet. So a resume costs one file write per
     * migration rather than a database write per instance.
     * </p>
     *
     * @param appDef
     * @param packageId
     * @param fromVersion
     * @param toVersion
     * @param username the user whose identity the migration runs under
     */
    protected void recordProcessMigrationIntent(AppDefinition appDef, String packageId, Long fromVersion, Long toVersion, String username) {
        String fromVersionString = fromVersion.toString();
        try {
            JSONObject intent = new JSONObject();
            intent.put(PROCESS_MIGRATION_INTENT_APP_ID, appDef.getAppId());
            intent.put(PROCESS_MIGRATION_INTENT_APP_VERSION, appDef.getVersion().toString());
            intent.put(PROCESS_MIGRATION_INTENT_PACKAGE_ID, packageId);
            intent.put(PROCESS_MIGRATION_INTENT_FROM_VERSION, fromVersionString);
            intent.put(PROCESS_MIGRATION_INTENT_TO_VERSION, toVersion.toString());
            intent.put(PROCESS_MIGRATION_INTENT_USERNAME, username);
            intent.put(PROCESS_MIGRATION_INTENT_STARTED_AT, System.currentTimeMillis());
            intent.put(PROCESS_MIGRATION_INTENT_NODE, processUpdateLockManager.getNodeId());

            processUpdateLockManager.writeProcessMigrationIntent(appDef, fromVersionString, intent.toString());
        } catch (Exception e) {
            //best effort; the migration still runs, it just will not resume on its own
            LogUtil.warn(getClass().getName(), "Unable to record the process migration intent for " + packageId + ": " + e.getMessage());
        }
    }

    /**
     * Mark a migration as finished so startup recovery does not pick it up again.
     *
     * @param appDef
     * @param fromVersion the package version the instances were migrating off
     */
    protected void clearProcessMigrationIntent(AppDefinition appDef, String fromVersion) {
        processUpdateLockManager.deleteProcessMigrationIntent(appDef, fromVersion);
    }

    /**
     * Whether the server has begun shutting down.
     * <p>
     * Wraps the static flag so the migration loop has a seam tests can override.
     * {@link ServerUtil#markShuttingDown()} is deliberately one-way -- a container that has
     * started shutting down does not come back -- so a test must not set it.
     * </p>
     *
     * @return true once shutdown has started
     */
    protected boolean isServerShuttingDown() {
        return ServerUtil.isShuttingDown();
    }

    protected void removeUnusedXpdl(String profile, String packageId) {
        removeUnusedXpdl(profile, packageId, Collections.<String>emptySet());
    }

    /**
     * Removes old Shark XPDL package versions that are no longer referenced by any app
     * package, assignment, or active migration.
     *
     * @param profile the tenant/profile that owns the package
     * @param packageId the workflow package id
     * @param protectedVersions versions that must be retained even when they appear unused
     */
    protected void removeUnusedXpdl(String profile, String packageId, Collection<String> protectedVersions) {
        Collection<WorkflowProcess> existingProcesses = workflowManager.getProcessList(packageId);
        Set<String> versions = new HashSet<String>();
        for (WorkflowProcess p : existingProcesses) {
            versions.add(p.getVersion());
        }
        if (protectedVersions != null) {
            versions.removeAll(protectedVersions);
        }

        // Remove versions of the latest package used by each app version.
        Collection<Long> allPackageVersion = packageDefinitionDao.getPackageVersions(packageId);
        for (Long l : allPackageVersion) {
            versions.remove(l.toString());
        }

        // Remove package versions still used by existing assignments.
        Set<String> usedVersion = workflowAssignmentDao.getUsedVersion(packageId);
        for (String id : usedVersion) {
            String[] part = id.split("#");
            versions.remove(part[1]);
        }

        //nor a version a recorded migration is moving to, by any app version and on any node: the
        //save that deployed it may not have moved its app package to it yet
        versions.removeAll(recordedProcessMigrationTargets(packageId));

        for (String v : versions) {
            if (!isPackageVersionInProcessMigration(profile, packageId, v) && !isAheadOfPackageVersions(v, allPackageVersion)) {
                try {
                    LogUtil.debug(getClass().getName(), "Trying to remove package " + packageId + " version " + v);
                    workflowManager.processDeleteAndUnloadVersion(packageId, v);
                } catch (Exception e) {
                    LogUtil.debug(getClass().getName(), "Fail to remove package " + packageId + " version " + v);
                }
            }
        }
    }

    /**
     * @param packageId
     * @return the versions the package's recorded migrations, in the current profile, are moving to,
     *      whichever app version or server run recorded them
     */
    private Collection<String> recordedProcessMigrationTargets(String packageId) {
        Set<String> targets = new HashSet<String>();
        for (Path intentPath : processUpdateLockManager.listProcessMigrationIntents()) {
            JSONObject intent = parseProcessMigrationIntent(intentPath);
            if (intent != null && packageId.equals(intent.optString(PROCESS_MIGRATION_INTENT_PACKAGE_ID, ""))) {
                String toVersion = intent.optString(PROCESS_MIGRATION_INTENT_TO_VERSION, "");
                if (!toVersion.isEmpty()) {
                    targets.add(toVersion);
                }
            }
        }
        return targets;
    }

    /**
     * Checks whether a Shark package version is newer than every app package of its package, or
     * the package has no app package at all.
     *
     * Shark numbers versions upwards and holds a new one before its app package moves to it, and
     * that move deletes the app package row before inserting the new one. Until the row is back,
     * nothing else marks the version as wanted, so removing it would leave the app on a version
     * that no longer exists. A version left here by a deploy that never finished goes in the
     * cleanup after the next deploy, which takes the app package past it.
     *
     * @param version the Shark package version to check
     * @param packageVersions the versions the app packages of this package are on
     * @return true when the version has to be left in place
     */
    protected boolean isAheadOfPackageVersions(String version, Collection<Long> packageVersions) {
        long sharkVersion;
        try {
            sharkVersion = Long.parseLong(version);
        } catch (NumberFormatException e) {
            return true;
        }
        for (Long packageVersion : packageVersions) {
            if (packageVersion >= sharkVersion) {
                return false;
            }
        }
        return true;
    }

    /**
     * Builds the processMigration key used to track an app version migration.
     *
     * @param profile the tenant/profile that owns the migration
     * @param appDef the app definition being migrated
     * @param version the source or chained source package version
     * @return a stable processMigration key
     */
    protected String getProcessMigrationKey(String profile, AppDefinition appDef, String version) {
        return profile + "::" + appDef.getAppId() + "_" + appDef.getVersion() + "::" + version;
    }

    /**
     * Checks whether a Shark package version is involved in an active migration.
     *
     * processMigration keys include app id and app version, while cleanup only knows the
     * package id and Shark package version. This method bridges those formats and treats
     * both the source version in the key and the target version in the value as protected.
     *
     * @param profile the tenant/profile that owns the package
     * @param packageId the workflow package id
     * @param version the Shark package version to check
     * @return true when the version is a source or target of an active migration
     */
    protected boolean isPackageVersionInProcessMigration(String profile, String packageId, String version) {
        if (processMigration.containsKey(profile + "::" + packageId + "::" + version)) {
            return true;
        }

        String appKeyPrefix = profile + "::" + packageId + "_";
        String sourceVersionSuffix = "::" + version;
        for (Entry<String, String> entry : processMigration.entrySet()) {
            String key = entry.getKey();
            if (key.startsWith(appKeyPrefix) && (key.endsWith(sourceVersionSuffix) || version.equals(entry.getValue()))) {
                return true;
            }
        }
        return false;
    }

    private String generateMissingEnvVarId(EnvironmentVariable envVar, AppDefinition appDef) {
        if (envVar.getId() == null || envVar.getId().trim().isEmpty()) {
            String newId = "__gen_missing_id_" + UuidGenerator.getInstance().getUuid();
            LogUtil.warn(getClass().getName(), "Generated new ID: " + newId + " for empty env var in app " + appDef.getId());
            envVar.setId(newId);

            String originalRemarks = envVar.getRemarks();
            String appendedRemarks = (originalRemarks == null || originalRemarks.trim().isEmpty())
                ? "Note: This variable was missing an ID during import, so a new ID was automatically generated."
                : "Original remarks: " + originalRemarks + "\n | Note: This variable was missing an ID during import, so a new ID was automatically generated.";

            envVar.setRemarks(appendedRemarks);
            return newId; // Return the generated ID instead of adding to instance list
        }
        return null; // No ID was generated
    }

    /**
     * Import an app definition object and XPDL content into the system.
     * Builder definitions are persisted by the cascading save, then
     * CustomBuilderCallback.addDefinition runs on the persisted instances before their git files
     * are written (same order as BuilderDefinitionDaoImpl.add). A callback failure aborts the
     * import and rolls back the imported app version.
     * @param appDef
     * @param appVersion
     * @param xpdl
     * @return 
     */
    @Override
    @Transactional
    public AppDefinition importAppDefinition(AppDefinition appDef, Long appVersion, byte[] xpdl) throws ImportAppException {
        Boolean overrideEnvVariable = false;
        Boolean overridePluginDefault = false;
        Boolean doNotImportParticipant = false;
        Boolean doNotImportTool = false;
        
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null && request.getParameterValues("overrideEnvVariable") != null) {
            overrideEnvVariable = true;
        }
        if (request != null && request.getParameterValues("overridePluginDefault") != null) {
            overridePluginDefault = true;
        }
        if (request != null && request.getParameterValues("doNotImportParticipant") != null) {
            doNotImportParticipant = true;
        }
        if (request != null && request.getParameterValues("doNotImportTool") != null) {
            doNotImportTool = true;
        }
        
        //fix app id letter case issue during import
        AppDefinition orgAppDef = getPublishedAppDefinition(appDef.getAppId());
        if (orgAppDef == null) {
            orgAppDef = loadAppDefinition(appDef.getAppId(), null);
        }
        String appId = appDef.getAppId();
        if (orgAppDef != null) {
            appId = orgAppDef.getAppId();
        }
        
        //to create form table schema
        Set<String> tablesNames = new HashSet<>();
        
        AppDevUtil.setImportApp(true);
        try {
            LogUtil.info(getClass().getName(), "Importing app " + appDef.getId() + " ...");
            AppDefinition newAppDef = new AppDefinition();
            newAppDef.setAppId(appId);
            newAppDef.setVersion(appVersion);
            newAppDef.setId(appId);
            newAppDef.setName(appDef.getName());
            newAppDef.setPublished(Boolean.FALSE);
            newAppDef.setDateCreated(new Date());
            newAppDef.setDateModified(new Date());
            newAppDef.setLicense(appDef.getLicense());
            newAppDef.setDescription(appDef.getDescription());
            newAppDef.setMeta(appDef.getMeta());
            
            // set the creator to the one who imported the app
            String currentUser = WorkflowUtil.getCurrentUsername();
            if (currentUser != null || !currentUser.isEmpty()) {
                newAppDef.setCreatedBy(currentUser); // Set the creator's details
            }
            
            appDefinitionDao.saveOrUpdate(newAppDef);

            // ----- Form Definitions -----
            if (appDef.getFormDefinitionList() != null) {
                Collection<FormDefinition> formDefinitions = appDef.getFormDefinitionList();
                for (FormDefinition o : formDefinitions) {
                    o.setAppDefinition(newAppDef);
                    FormUtil.validateDefinitionIdWithJsonForImport(o);
                    String tableName = o.getTableName();
                    // try saving file in git
                    FormDefinitionDaoImpl.addToGit(o);
                    // clear cache
                    formColumnCache.remove(tableName);
                    formDataDao.clearFormTableCache(tableName);
                    
                    tablesNames.add(tableName);
                }
                // instead of calling individual DAOs to modify the DB now, we add to the new AppDefinition first
                newAppDef.setFormDefinitionList(formDefinitions);

                LogUtil.info(getClass().getName(), "Imported form definitions : " + appDef.getFormDefinitionList().size());        
            }

            // ----- Datalist Definitions -----
            if (appDef.getDatalistDefinitionList() != null) {
                Collection<DatalistDefinition> datalistDefinitions = appDef.getDatalistDefinitionList();
                for (DatalistDefinition o : datalistDefinitions) {
                    DataListUtil.validateDefinitionIdWithJson(o);
                    o.setAppDefinition(newAppDef);
                    LogUtil.debug(getClass().getName(), "Added list " + o.getId());
                    // try saving file in git
                    DatalistDefinitionDaoImpl.addToGit(o);
                }
                newAppDef.setDatalistDefinitionList(datalistDefinitions);
                LogUtil.info(getClass().getName(), "Imported datalist definitions : " + appDef.getDatalistDefinitionList().size());
            }

            // ----- Userview Definitions -----
            if (appDef.getUserviewDefinitionList() != null) {
                Collection<UserviewDefinition> userviewDefinitions = appDef.getUserviewDefinitionList();
                for (UserviewDefinition o : userviewDefinitions) {
                    UserviewUtil.validateDefinitionIdWithJson(o);
                    String name = "";
                    if (o.getName() != null) {
                        name = StringUtil.stripAllHtmlTag(o.getName());
                        if (name.length() > 255) {
                            name = name.substring(0, 255);
                        }
                        name = StringUtil.unescapeString(name, StringUtil.TYPE_HTML, null);
                    }
                    o.setName(name);
                    o.setAppDefinition(newAppDef);

                    //remove tempDisablePermissionChecking setting
                    if (o.getJson().contains("\"tempDisablePermissionChecking\"")) {
                        o.setJson(o.getJson().replace("\"tempDisablePermissionChecking\"", "\"__\""));
                    }
                    // try saving file in git
                    UserviewDefinitionDaoImpl.addToGit(o);
                    LogUtil.debug(getClass().getName(), "Added userview " + o.getId());
                }
                newAppDef.setUserviewDefinitionList(userviewDefinitions);
                LogUtil.info(getClass().getName(), "Imported userview definitions : " + appDef.getUserviewDefinitionList().size());
            }

            // ----- Addon Builder Definitions -----
            if (appDef.getBuilderDefinitionList() != null) {
                Collection<BuilderDefinition> builderDefinitions = appDef.getBuilderDefinitionList();
                for (BuilderDefinition o : builderDefinitions) {
                    CustomBuilderUtil.validateDefinitionIdWithJson(o);
                    o.setAppDefinition(newAppDef);
                    Date date = new Date();
                    o.setDateCreated(date);
                    o.setDateModified(date);

                    if (CustomFormDataTableUtil.TYPE.equals(o.getType()) && o.getId() != null
                            && o.getId().startsWith(FormDataDaoImpl.FORM_PREFIX_TABLE_NAME)) {
                        String tableName = o.getId().substring(FormDataDaoImpl.FORM_PREFIX_TABLE_NAME.length());
                        // clear the cached table mapping, like for the form tables above, so that the
                        // table is recreated if it was dropped since it was last loaded
                        formDataDao.clearFormTableCache(tableName);
                    }

                    // callback, git file and custom table init run after the cascading save - see below
                    LogUtil.debug(getClass().getName(), "Added " + o.getType() + " " + o.getId());
                }
                newAppDef.setBuilderDefinitionList(builderDefinitions);
                LogUtil.info(getClass().getName(), "Imported addon builder definitions : " + appDef.getBuilderDefinitionList().size());
            }

            // ----- Environment variables -----
            List<String> generatedEnvVarIds = new ArrayList<>(); // Track generated IDs
            Map<String, EnvironmentVariable> envVariables = new HashMap<>();
            
            if (orgAppDef != null && orgAppDef.getEnvironmentVariableList() != null) {
                for (EnvironmentVariable o : orgAppDef.getEnvironmentVariableList()) {
                    EnvironmentVariable temp = new EnvironmentVariable();
                    temp.setAppDefinition(newAppDef);
                    temp.setId(o.getId());
                    temp.setValue(o.getValue());
                    temp.setRemarks(o.getRemarks());
                    envVariables.put(temp.getId(), temp);
                }
            }

            if (appDef.getEnvironmentVariableList() != null) {
                for (EnvironmentVariable o : appDef.getEnvironmentVariableList()) {
                    if (o.getValue() == null) {
                        o.setValue("");
                    }
                    
                    // Check if ID was generated and track it
                    String generatedId = generateMissingEnvVarId(o, newAppDef);
                    if (generatedId != null) {
                        generatedEnvVarIds.add(generatedId);
                    }
                    
                    o.setAppDefinition(newAppDef);
                    // add new env variable if override enabled or if it does not already exist in the map
                    if (overrideEnvVariable || !envVariables.containsKey(o.getId())) {
                        envVariables.put(o.getId(), o);
                    }
                }
            }
            newAppDef.setEnvironmentVariableList(envVariables.values());
            
            // Log if any IDs were generated
            if (!generatedEnvVarIds.isEmpty()) {
                LogUtil.warn(getClass().getName(), "Generated " + generatedEnvVarIds.size() + " environment variable IDs during import for app " + appDef.getAppId() + ": " + String.join(", ", generatedEnvVarIds));
            }

            if (overrideEnvVariable) {
                LogUtil.info(getClass().getName(), "Imported environments variables : " + appDef.getEnvironmentVariableList().size());
            }

            // ----- Messages -----
            Collection<Message> messages = appDef.getMessageList();
            if (messages != null) {
                Map<String, Message> newMessages = new HashMap();
                for (Message o : messages) {
                    String k = o.getMessageKey() + AbstractAppVersionedObject.ID_SEPARATOR + o.getLocale();
                    if (!newMessages.containsKey(k)) {
                        Message n = new Message();
                        n.setId(o.getId());
                        n.setName(o.getName());
                        n.setJson(o.getJson());
                        n.setDescription(o.getDescription());
                        n.setLocale(o.getLocale());
                        n.setMessage(o.getMessage());
                        n.setMessageKey(o.getMessageKey());
                        n.setAppDefinition(newAppDef);
                        newMessages.put(k, n);
                    }
                }
                newAppDef.setMessageList(newMessages.values());
                LogUtil.info(getClass().getName(), "Imported messages : " + appDef.getMessageList().size());
            }

            // ----- Plugin Default Properties -----
            Collection<PluginDefaultProperties> pluginDefaultProperties = appDef.getPluginDefaultPropertiesList();
            if (pluginDefaultProperties != null) {
                Collection<PluginDefaultProperties> newProps = new ArrayList<>(pluginDefaultProperties.size());
                for (PluginDefaultProperties o : pluginDefaultProperties) {
                    PluginDefaultProperties n = new PluginDefaultProperties();
                    n.setId(o.getId());
                    n.setJson(o.getJson());
                    n.setDescription(o.getDescription());
                    n.setPluginName(o.getPluginName());
                    n.setPluginDescription(o.getPluginDescription());
                    n.setPluginProperties(o.getPluginProperties());
                    
                    if (!overridePluginDefault && orgAppDef != null && orgAppDef.getPluginDefaultPropertiesList() != null) {
                        PluginDefaultProperties temp = pluginDefaultPropertiesDao.loadById(o.getId(), orgAppDef);
                        if (temp != null) {
                            n.setPluginProperties(temp.getPluginProperties());
                        }
                    }

                    n.setAppDefinition(newAppDef);
                    newProps.add(n);
                }
                newAppDef.setPluginDefaultPropertiesList(newProps);
                LogUtil.info(getClass().getName(), "Imported default plugin properties : " + appDef.getPluginDefaultPropertiesList().size());
            }

            // ----- App Resources -----
            Collection<AppResource> resources = appDef.getResourceList();
            if (resources != null) {
                Collection<AppResource> newResources = new ArrayList<>(resources.size());
                for (AppResource o : resources) {
                    AppResource n = new AppResource();
                    n.setId(o.getId());
                    n.setName(o.getName());
                    n.setJson(o.getJson());
                    n.setDescription(o.getDescription());
                    n.setFilesize(o.getFilesize());
                    n.setPermissionClass(o.getPermissionClass());
                    n.setPermissionProperties(o.getPermissionProperties());
                    n.setAppDefinition(newAppDef);
                    newResources.add(n);
                }
                newAppDef.setResourceList(newResources);
                LogUtil.info(getClass().getName(), "Imported app resources : " + appDef.getResourceList().size());
            }

            // ----- Package Definition related -----
            try {
                if (xpdl != null) {
                    PackageDefinition orgPackageDef = null;
                    if ((doNotImportParticipant || doNotImportTool) && orgAppDef != null) {
                        orgPackageDef = orgAppDef.getPackageDefinition();
                    }
                    PackageDefinition oldPackageDef = appDef.getPackageDefinition();

                    //deploy package
                    PackageDefinition packageDef = deployWorkflowPackage(newAppDef.getAppId(), newAppDef.getVersion().toString(), xpdl, false);
                    LogUtil.info(getClass().getName(), "Imported xpdl");

                    if (packageDef != null) {
                        if (oldPackageDef != null) {

                            // ----- Form Mapping -----
                            if (oldPackageDef.getPackageActivityFormMap() != null) {
                                for (Entry e : oldPackageDef.getPackageActivityFormMap().entrySet()) {
                                    PackageActivityForm form = (PackageActivityForm) e.getValue();
                                    form.setPackageDefinition(packageDef);
                                    // using new method to allow passing PackageDefinition for modification
                                    packageDefinitionDao.addAppActivityForm(packageDef, newAppDef.getAppId(), appVersion, form);
                                }
                                LogUtil.info(getClass().getName(), "Imported process form mappings : " + oldPackageDef.getPackageActivityFormMap().size());
                            }

                            // ----- Plugin Mapping -----
                            if (oldPackageDef.getPackageActivityPluginMap() != null) {
                                for (Entry e : oldPackageDef.getPackageActivityPluginMap().entrySet()) {
                                    PackageActivityPlugin plugin = (PackageActivityPlugin) e.getValue();
                                    if (orgPackageDef != null && doNotImportTool) {
                                        PackageActivityPlugin tempPlugin = orgPackageDef.getPackageActivityPlugin(plugin.getProcessDefId(), plugin.getActivityDefId());
                                        if (tempPlugin != null) {
                                            plugin.setPluginName(tempPlugin.getPluginName());
                                            plugin.setPluginProperties(tempPlugin.getPluginProperties());
                                        }
                                    }
                                    plugin.setPackageDefinition(packageDef);
                                    packageDefinitionDao.addAppActivityPlugin(packageDef, newAppDef.getAppId(), appVersion, plugin);
                                }
                                LogUtil.info(getClass().getName(), "Imported process tool mappings : " + oldPackageDef.getPackageActivityPluginMap().size());
                            }

                            // ----- Participant Mapping -----
                            if (oldPackageDef.getPackageParticipantMap() != null) {
                                for (Entry e : oldPackageDef.getPackageParticipantMap().entrySet()) {
                                    PackageParticipant participant = (PackageParticipant) e.getValue();
                                    if (orgPackageDef != null && doNotImportParticipant) {
                                        PackageParticipant tempParticipant = orgPackageDef.getPackageParticipant(participant.getProcessDefId(), participant.getParticipantId());
                                        if (tempParticipant != null) {
                                            participant.setType(tempParticipant.getType());
                                            participant.setValue(tempParticipant.getValue());
                                            participant.setPluginProperties(tempParticipant.getPluginProperties());
                                        }
                                    }
                                    participant.setPackageDefinition(packageDef);
                                    packageDefinitionDao.addAppParticipant(packageDef, newAppDef.getAppId(), appVersion, participant);
                                }
                                LogUtil.info(getClass().getName(), "Imported process participant mappings : " + oldPackageDef.getPackageParticipantMap().size());
                            }
                            // update date modified and created
                            Date date = new Date();
                            if (packageDef.getDateCreated() == null) {
                                packageDef.setDateCreated(date);
                            }
                            packageDef.setDateModified(date);
                            // instead of calling individual DAOs to modify the DB now, we add to the new AppDefinition first
                            Collection<PackageDefinition> packageDefinitions = new ArrayList<>(1);
                            packageDefinitions.add(packageDef);
                            newAppDef.setPackageDefinitionList(packageDefinitions);
                        }
                    }
                }
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "Error deploying package for " + appDef.getAppId());
            }

            // finally, we perform a cascading save of the AppDefinition only after all processing above is done
            // using new API, we obtain the new persisted object from Hibernate
            newAppDef = appDefinitionDao.saveOrUpdateAndReturn(newAppDef);
            LogUtil.debug(getClass().getName(), "Finished importing app " + newAppDef.getId() + " version " + newAppDef.getVersion());
            
            //try create table schema; each load runs outside the import transaction, see initFormDataTable
            String currentTable = "";
            try {
                for (String name : tablesNames) {
                    currentTable = name;
                    // initialize db table by making a dummy load
                    initFormDataTable(currentTable);
                    LogUtil.debug(getClass().getName(), "Initialized form table " + currentTable);
                }
            } catch (EntityNotFoundException e) {
                // ignore
            } catch (Exception e) {
                //error creating form data table, rollback
                StringBuilder rollbackErrors = new StringBuilder();
                Exception deleteAppDefException = rollbackImportedApp(newAppDef, rollbackErrors);
                String errorMessage = rollbackErrors.toString();
                if (deleteAppDefException != null) {
                    throw new ImportAppException(ResourceBundleUtil.getMessage("console.app.import.error.createTable", new Object[]{currentTable, errorMessage}), deleteAppDefException);
                }
                if (currentTable.length() > 20) {
                    errorMessage = ": " + ResourceBundleUtil.getMessage("form.form.invalidId");
                } else if (e instanceof SQLGrammarException) {
                    errorMessage = "- possible cause: column name too long";
                }
                throw new ImportAppException(ResourceBundleUtil.getMessage("console.app.import.error.createTable", new Object[]{currentTable, errorMessage}), e);
            }

            runBuilderDefinitionCallbacks(newAppDef);

            if (!AppDevUtil.isGitDisabled()) {
                Properties gitProperties = AppDevUtil.getAppDevProperties(newAppDef);
                String filename = "appConfig.xml";
                boolean commitConfig = !Boolean.parseBoolean(gitProperties.getProperty(AppDevUtil.PROPERTY_GIT_CONFIG_EXCLUDE_COMMIT));
                if (commitConfig) {
                    String xml = AppDevUtil.getAppConfigXml(newAppDef);
                    String commitMessage =  "Update app config " + newAppDef.getId();
                    AppDevUtil.fileSave(newAppDef, filename, xml, commitMessage);
                } else {
                    AppDevUtil.fileDelete(newAppDef, filename, null);
                }

                filename = "appDefinition.xml";
                String xml = AppDevUtil.getAppDefinitionXml(newAppDef);
                String commitMessage = "Update app definition " + newAppDef.getId();
                AppDevUtil.fileSave(newAppDef, filename, xml, commitMessage);

                AppDevUtil.dirSyncAppPlugins(newAppDef);
                AppDevUtil.dirSyncAppResources(newAppDef);
            }
            return newAppDef;
        } finally {
            AppDevUtil.setImportApp(null);
        }
    }

    /**
     * Runs the custom builder callbacks and writes the git files of the builder definitions of an
     * imported app version, in the order BuilderDefinitionDaoImpl.add() uses for these steps,
     * which the cascading save in importAppDefinition bypasses: persist,
     * CustomBuilderCallback.addDefinition, addToGit. The other steps of add() are not repeated:
     * the dates are stamped in the pre-save loop, and its app date-modified update and cache
     * eviction are not needed for a newly imported version. A callback may change the definition,
     * e.g. regenerate a colliding id, so its git file is written after it. Custom form data tables
     * (formdata_table) are created by FormDataDaoImpl from the definition json on the dummy load,
     * not by a callback; that load is best-effort, runs outside the import transaction (see
     * initFormDataTable) and is skipped with a warning for an id that is not "app_fd_" followed
     * by the table name, which FormDataDaoImpl could never read.
     * @param newAppDef the imported app version, after the cascading save
     * @throws ImportAppException when a callback or a git write fails; the imported app version
     * is rolled back first. A callback also fails when a database statement it ran failed without
     * an exception reaching it (see checkCallbackDatabaseWork). addToGit does not throw for
     * ordinary file errors, which AppDevUtil logs; it fails e.g. when the git working copy cannot
     * be set up.
     */
    void runBuilderDefinitionCallbacks(AppDefinition newAppDef) throws ImportAppException {
        Collection<BuilderDefinition> builderDefinitions = newAppDef.getBuilderDefinitionList();
        if (builderDefinitions == null || builderDefinitions.isEmpty()) {
            return;
        }
        // a rollback-only mark set before the callbacks is not blamed on them
        boolean rollbackOnlyBefore = isCurrentTransactionRollbackOnly();
        // The elements are the persisted instances. The list is copied because a callback may
        // remove and re-add its definition in newAppDef's list (the API Builder does when it
        // regenerates an id), and because AppDefinitionDaoImpl.updateDateModified may refresh
        // newAppDef and replace its collections.
        for (BuilderDefinition o : new ArrayList<>(builderDefinitions)) {
            try {
                CustomBuilder builder = CustomBuilderUtil.getBuilder(o.getType());
                if (builder instanceof CustomBuilderCallback) {
                    ((CustomBuilderCallback) builder).addDefinition(o);
                    checkCallbackDatabaseWork(rollbackOnlyBefore);
                }
                BuilderDefinitionDaoImpl.addToGit(o);
            } catch (Exception | LinkageError e) {
                // LinkageError: e.g. a builder plugin that is not compatible with this platform
                LogUtil.error(getClass().getName(), e, "Error importing the " + o.getType() + " builder definition " + o.getId() + " while importing " + newAppDef.getAppId());

                // rollback the imported app, the same way as a form data table failure
                StringBuilder rollbackErrors = new StringBuilder();
                Exception deleteAppDefException = rollbackImportedApp(newAppDef, rollbackErrors);
                if (deleteAppDefException != null) {
                    e.addSuppressed(deleteAppDefException);
                }
                // the type and id come from the imported app and the message is shown as html
                String errors = rollbackErrors.toString();
                throw new ImportAppException(ResourceBundleUtil.getMessage("console.app.import.error.builderCallback", new Object[]{
                    StringUtil.escapeString(o.getType(), StringUtil.TYPE_HTML, null),
                    StringUtil.escapeString(o.getId(), StringUtil.TYPE_HTML, null),
                    errors.isEmpty() ? "" : " (" + errors + ")"}), e);
            }

            if (CustomFormDataTableUtil.TYPE.equals(o.getType())) {
                try {
                    // FormDataDaoImpl reads custom form data table definitions by the id
                    // "app_fd_" + table name only; any other id would create a stray table
                    String id = o.getId();
                    if (id != null && id.startsWith(FormDataDaoImpl.FORM_PREFIX_TABLE_NAME) && id.length() > FormDataDaoImpl.FORM_PREFIX_TABLE_NAME.length()) {
                        String name = id.substring(FormDataDaoImpl.FORM_PREFIX_TABLE_NAME.length());
                        // initialize db table by making a dummy load
                        initFormDataTable(name);
                        LogUtil.debug(getClass().getName(), "Initialized builder data table " + name);
                    } else {
                        LogUtil.warn(getClass().getName(), "Skipped initializing the custom form data table of builder definition " + id + " while importing " + newAppDef.getAppId() + ": the id must be " + FormDataDaoImpl.FORM_PREFIX_TABLE_NAME + " followed by the table name");
                    }
                } catch (EntityNotFoundException e) {
                    // table exists but the dummy record is absent - not a failure
                } catch (Exception e) {
                    LogUtil.error(getClass().getName(), e, "Error initializing custom form data table " + o.getId() + " while importing " + newAppDef.getAppId());
                }
            }
        }
    }

    /**
     * Fails a builder callback whose database work failed although no exception reached
     * runBuilderDefinitionCallbacks. A DAO call that failed inside a transactional DAO proxy
     * marks the import transaction rollback-only even when the exception is caught, by the
     * callback or by the DAO (BuilderDefinitionDao.add returns false), and the import would
     * otherwise fail at its commit with its rows kept. A statement that failed outside such a
     * proxy, e.g. on the session itself, stays queued in the import's Hibernate session and fails
     * again at its next flush, which is done here so that the failure is reported for this
     * callback while the import can still be rolled back.
     * @param rollbackOnlyBefore whether the transaction was already rollback-only before the
     * callbacks ran
     */
    void checkCallbackDatabaseWork(boolean rollbackOnlyBefore) {
        if (!rollbackOnlyBefore && isCurrentTransactionRollbackOnly()) {
            throw new IllegalStateException("A database operation of the builder callback failed and marked the import transaction rollback-only");
        }
        if (appSessionFactory != null) {
            appSessionFactory.getCurrentSession().flush();
        }
    }

    /**
     * @return whether the current transaction is marked rollback-only, e.g. by a failed call of a
     * transactional DAO; false without a transaction manager or an active transaction, as in the
     * unit tests. The transaction manager is asked rather than TransactionAspectSupport, whose
     * currentTransactionStatus() throws NoTransactionException inside a @Transactional method
     * that the AspectJ weaver wraps with Spring's AnnotationTransactionAspect when that aspect
     * has no transaction manager.
     */
    boolean isCurrentTransactionRollbackOnly() {
        if (transactionManager == null || !TransactionSynchronizationManager.isActualTransactionActive()) {
            return false;
        }
        // joins the current transaction; completing this participating status does not commit,
        // flush or end anything
        TransactionStatus status = transactionManager.getTransaction(new DefaultTransactionDefinition(TransactionDefinition.PROPAGATION_SUPPORTS));
        boolean rollbackOnly = status.isRollbackOnly();
        if (rollbackOnly) {
            transactionManager.rollback(status);
        } else {
            transactionManager.commit(status);
        }
        return rollbackOnly;
    }

    /**
     * Rolls back an app version whose import failed after the cascading save by deleting it.
     * The git writes of the import are queued in the request's GitCommitHelper and only applied
     * when GitRequestFilter commits after the request. Deleting the app version queues
     * AppDevUtil.dirDelete, which is applied after the queued saves and removes the forms, lists,
     * userviews, plugins, builder and resources folders and the .json, .xml, .xpdl and .jar files
     * of the working copy, so the partial import is not committed. The git reset beforehand only
     * reverts files already written to the working copy, not the queued writes, and clearing the
     * commit message only prevents a commit when the delete fails, because a successful delete
     * queues its own message; both are kept as a safeguard for that case.
     * @param newAppDef the imported app version
     * @param errors receives the description of the rollback steps that failed, separated by "; "
     * @return the exception thrown when deleting the app version, or null when it was deleted
     */
    private Exception rollbackImportedApp(AppDefinition newAppDef, StringBuilder errors) {
        try {
            // safeguard only: the delete below queues the deletion of the whole working copy
            if (!AppDevUtil.isGitDisabled()) {
                GitCommitHelper gch = AppDevUtil.getGitCommitHelper(newAppDef);
                if (gch != null) {
                    gch.setCommitMessage(null);
                    Git git = gch.getGit();
                    // the repository of a new app has no commit to reset to yet
                    if (git != null && git.getRepository().resolve("HEAD") != null) {
                        git.reset().setMode(ResetCommand.ResetType.HARD).setRef("HEAD").call();
                    }
                }
            }
        } catch (Exception gitResetException) {
            errors.append("Failed to rollback, unable to reset Git");
        }

        // always attempt to delete the imported appDef. Once a failed DAO call has marked the
        // transaction rollback-only (e.g. a callback's exception that passed through a
        // transactional DAO proxy), later DAO calls use another Hibernate session than the one
        // newAppDef is bound to, and deleting newAppDef directly fails with "collection
        // associated with two open sessions"; so a fresh instance from the current session is
        // re-fetched first. Without that mark the current session is the import's own, and a
        // statement that failed in it (e.g. one a callback ran on the session) is still queued
        // and would fail again at the re-fetch or the delete; clearing the session drops it and
        // the definitions of the failed import, which are deleted from the database below.
        try {
            if (appSessionFactory != null) {
                appSessionFactory.getCurrentSession().clear();
            }
            AppDefinition toDelete = newAppDef;
            Collection<AppDefinition> appDefinitions = appDefinitionDao.findByVersion(newAppDef.getId(), newAppDef.getAppId(), newAppDef.getVersion(), newAppDef.getName(), null, null, null, null);
            if (appDefinitions != null && !appDefinitions.isEmpty()) {
                toDelete = appDefinitions.iterator().next();
            }
            appDefinitionDao.delete(toDelete);
        } catch (Exception deleteAppDefException) {
            if (errors.length() > 0) {
                errors.append("; ");
            }
            errors.append("Failed to rollback, unable to delete AppDefinition");
            return deleteAppDefException;
        }
        return null;
    }

    /**
     * Initializes a form data table by making a dummy load, outside the import transaction.
     * formDataDao is a transactional proxy: a load that fails inside the import transaction marks
     * it rollback-only even when the caller catches the failure, and the import then fails at
     * commit with UnexpectedRollbackException, after its rows and git writes were made (a generic
     * error page on Import App, HTTP 500 on Clone App and New Version). With
     * PROPAGATION_NOT_SUPPORTED the import transaction is suspended and the template runs the
     * load without one; the form DAO proxy's own advice (load* = REQUIRED) then begins a
     * transaction for the load, and a failure only rolls back that one; the caller decides what
     * the failure means. The load reads the definitions the import has just written: this relies
     * on the DAO flushes autocommitting, since no resource is enlisted in the JTA transaction.
     * Without a transaction manager, as in the unit tests, the load runs directly.
     * @param tableName the form data table name without the app_fd_ prefix
     */
    void initFormDataTable(String tableName) {
        String dummyKey = "xyz123";
        if (transactionManager == null) {
            formDataDao.loadWithoutTransaction(tableName, tableName, dummyKey);
            return;
        }
        TransactionTemplate outsideImportTransaction = new TransactionTemplate(transactionManager);
        outsideImportTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
        outsideImportTransaction.execute(status -> formDataDao.loadWithoutTransaction(tableName, tableName, dummyKey));
    }

    /**
     * Import plugins (JAR) from within a zip content.
     * @param zip
     * @throws Exception 
     */
    @Override
    public void importPlugins(byte[] zip) throws Exception {
        ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip));
        int size = 0;

        try {
            ByteArrayOutputStream out = null;

            ZipEntry entry = null;
            while ((entry = in.getNextEntry()) != null) {
                if (entry.getName().endsWith(".jar") && !entry.getName().contains("/")) {
                    out = new ByteArrayOutputStream();

                    try {
                        int length;
                        byte[] temp = new byte[1024];
                        while ((length = in.read(temp, 0, 1024)) != -1) {
                            out.write(temp, 0, length);
                        }

                        pluginManager.upload(entry.getName(), new ByteArrayInputStream(out.toByteArray()));
                        size++;
                    } catch (Exception e) {
                        //fail to import migrated plugin should not stop the import of from data and user group
                    } finally {
                        out.flush();
                        out.close();
                    }
                }
            }
        } finally {
            in.close();
        }
        LogUtil.info(AppServiceImpl.class.getName(), "Imported plugins : " + size);
    }
    
    /**
     * Import form data from within a zip content.
     * @param zip
     * @throws Exception 
     */
    @Override
    public void importFormData(byte[] zip) throws Exception {
        ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip));
        ZipEntry entry = null;

        while ((entry = in.getNextEntry()) != null) {
            if (!entry.isDirectory()) {
                if (entry.getName().startsWith("data/")) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    int length;
                    byte[] temp = new byte[1024];
                    while ((length = in.read(temp, 0, 1024)) != -1) {
                        out.write(temp, 0, length);
                    }
                
                    String json = new String(out.toByteArray(), "UTF-8");
                    FormRowSet rows = FormUtil.jsonToFormRowSet(json, false);

                    String tablename = entry.getName().substring(5, entry.getName().indexOf(".json"));
                    formDataDao.saveOrUpdate(tablename+"_import", tablename, rows);
                    
                    out.flush();
                    out.close();
                    
                    LogUtil.info(AppServiceImpl.class.getName(), "Imported form datas - " + tablename +" : " + rows.size());
                } else if (entry.getName().startsWith("app_formuploads/")) {
                    FileOutputStream out = null;
                    String filename = entry.getName();
                    try {
                        filename = SecurityUtil.normalizedFileName(filename);
                        File file = new File(SetupManager.getBaseDirectory(), URLDecoder.decode(filename, "UTF-8"));
                        if (!FileUtil.isInsideDirectory(new File(SetupManager.getBaseDirectory(), "app_formuploads"), file)) {
                            LogUtil.warn(AppServiceImpl.class.getName(), "Skipped import entry outside app_formuploads: " + entry.getName());
                            continue;
                        }
                        
                        if (file.exists()) {
                            file.delete();
                        } else {
                            File parentFolder = file.getParentFile();
                            if (!parentFolder.exists()) {
                                parentFolder.mkdirs();
                            }
                        }

                        out = new FileOutputStream(file);
                        int length;
                        byte[] temp = new byte[1024];
                        while ((length = in.read(temp, 0, 1024)) != -1) {
                            out.write(temp, 0, length);
                        }
                    } catch (Exception ex) {
                    } finally {
                        if (out != null) {
                            try {
                                out.flush();
                                out.close();
                            } catch (IOException iex) {}
                        }
                    }
                }
            }
        }
        in.close();
    }
    
    /**
     * Import user groups from within a zip content.
     * @param zip
     * @throws Exception 
     */
    @Override
    public void importUserGroups(byte[] zip) throws Exception {
        ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip));
        ZipEntry entry = null;

        try {
            while ((entry = in.getNextEntry()) != null) {
                if (!entry.isDirectory()) {
                    if (entry.getName().startsWith("user_groups.json")) {
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        
                        try {
                            int length;
                            byte[] temp = new byte[1024];
                            while ((length = in.read(temp, 0, 1024)) != -1) {
                                out.write(temp, 0, length);
                            }

                            String json = new String(out.toByteArray(), "UTF-8");
                            Gson g = new Gson();
                            Collection<Group> groups = g.fromJson(json, new TypeToken<Collection<Group>>() {}.getType());
                            
                            Set<String> added = new HashSet<String>();
                            for (Group group : groups) {
                                if (groupDao.getGroup(group.getId()) == null) {
                                    groupDao.addGroup(group);
                                    added.add(group.getId());
                                }
                            }

                            if (!added.isEmpty()) {
                                LogUtil.info(AppServiceImpl.class.getName(), "Imported user groups - " + StringUtils.join(added, ", "));
                            }
                        } finally {
                            out.flush();
                            out.close();
                        }
                        break;
                    }
                }
            }
        } finally {
            in.close();
        }
    }

    /**
     * Reads app XML from zip content.
     * @param zip
     * @return 
     * @throws java.lang.Exception 
     */
    @Override
    public byte[] getAppDataXmlFromZip(byte[] zip) throws Exception {
        int archiveSize = zip != null ? zip.length : 0;
        ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip));
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        ZipEntry entry = null;

        while ((entry = in.getNextEntry()) != null) {
            if (entry.getName().contains("appDefinition.xml")) {
                int length;
                byte[] temp = new byte[1024];
                while ((length = in.read(temp, 0, 1024)) != -1) {
                    out.write(temp, 0, length);
                }

                byte[] appData = out.toByteArray();

                if (appData.length == 0) {
                    throw new IOException(
                            "Failed to read app data: appDefinition.xml is empty. "
                            + "The archive may be corrupted. Archive size: "
                            + archiveSize + " bytes.");
                }

                return appData;
            }
            out.flush();
            out.close();
        }
        in.close();

        throw new IOException(
            "Failed to read app data: appDefinition.xml was not found. "
            + "The file may not be a valid Joget app export or the archive may be corrupted. "
            + "Archive size: " + archiveSize + " bytes.");
    }

    /**
     * Reads XPDL from zip content.
     * @param zip
     * @return
     * @throws Exception 
     */
    @Override
    public byte[] getXpdlFromZip(byte[] zip) throws Exception {
        ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip));
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        ZipEntry entry = null;

        while ((entry = in.getNextEntry()) != null) {
            if (entry.getName().endsWith(".xpdl")) {
                int length;
                byte[] temp = new byte[1024];
                while ((length = in.read(temp, 0, 1024)) != -1) {
                    out.write(temp, 0, length);
                }

                return out.toByteArray();
            }
            out.flush();
            out.close();
        }
        in.close();

        return null;
    }
    
    public byte[] getTemplateConfigFromZip(byte[] zip) throws Exception {
        ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip));
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        ZipEntry entry = null;

        while ((entry = in.getNextEntry()) != null) {
            if (entry.getName().endsWith("resources/template.json")) {
                int length;
                byte[] temp = new byte[1024];
                while ((length = in.read(temp, 0, 1024)) != -1) {
                    out.write(temp, 0, length);
                }

                return out.toByteArray();
            }
            out.flush();
            out.close();
        }
        in.close();

        return null;
    }
    
    /**
     * Get table name of a form
     * @param appId
     * @param appVersion
     * @param formDefId
     * @return 
     */
    public String getFormTableName(String appId, String appVersion, String formDefId) {
        AppDefinition appDef = getAppDefinition(appId, appVersion);
        return getFormTableName(appDef, formDefId);
    }
    
    /**
     * Get table name of a form
     * @param appDef
     * @param formDefId
     * @return 
     */
    public String getFormTableName(AppDefinition appDef, String formDefId) {
        FormDefinition formDef = formDefinitionDao.loadById(formDefId, appDef);
        if (formDef != null) {
            return formDef.getTableName();
        }
        return null;
    }

    /**
     * Retrieve list of published apps available to the current user
     * @param appId Optional filter by appId
     * @return 
     */
    public Collection<AppDefinition> getPublishedApps(String appId) {
        Collection<AppDefinition> resultAppDefinitionList = getPublishedApps(appId, false, false);
        return resultAppDefinitionList;
    }

    public Collection<AppDefinition> getPublishedApps(String appId, boolean mobileView, boolean mobileCache) {
        Collection<AppDefinition> resultAppDefinitionList = getApps(appId, false, false, false);
        return resultAppDefinitionList;
    }

    /**
     * Retreive list of unpublished apps
     * @param appId Optional filter by appId
     * @param mobileView
     * @param mobileCache
     */
    public Collection<AppDefinition> getUnpublishedApps(String appId) {
        Collection<AppDefinition> resultAppDefinitionList = getApps(appId, false, false, true);
        return resultAppDefinitionList;
    }

    /**
     * Retrieve list of published apps available to the current user. Overloaded
     * to additionally filter by mobile view support.
     * @param appId Optional filter by appId
     * @param mobileView
     * @param mobileCache
     * @param getUnpublishedApp true, if wants to get unpublished app, else fale
     * @return
     */
    public Collection<AppDefinition> getApps(String appId, boolean mobileView, boolean mobileCache, boolean getUnpublishedApps) {
        AppDefinition orgAppDef = AppUtil.getCurrentAppDefinition();
        Collection<AppDefinition> resultAppDefinitionList = new ArrayList<AppDefinition>();
        try {
            Collection<AppDefinition> appDefinitionList;
            if (appId == null || appId.trim().isEmpty()) {
                // get list of published apps.
                if (!getUnpublishedApps) {
                    appDefinitionList = appDefinitionDao.findPublishedApps("name", Boolean.FALSE, null, null);
                } else {
                    appDefinitionList = appDefinitionDao.findUnpublishedApps("name", Boolean.FALSE, null, null);
                }
            } else {
                // get specific app
                appDefinitionList = new ArrayList<AppDefinition>();
                AppDefinition appDef = getPublishedAppDefinition(appId);
                if (appDef != null) {
                    appDefinitionList.add(appDef);
                }
            }

            // filter based on availability and permission of userviews to run.
            for (Iterator<AppDefinition> i = appDefinitionList.iterator(); i.hasNext();) {
                AppDefinition appDef = i.next();
                AppUtil.setCurrentAppDefinition(appDef);
                try {
                    Collection<UserviewDefinition> uvDefList = appDef.getUserviewDefinitionList();
                    Collection<UserviewDefinition> newUvDefList = new ArrayList<UserviewDefinition>();

                    for (UserviewDefinition uvDef : uvDefList) {
                        UserviewSetting userviewSetting = userviewService.getUserviewSetting(appDef, uvDef.getJson());
                        if (userviewSetting != null && userviewSetting.isIsAuthorize()
                                && (!mobileView || !userviewSetting.getTheme().isMobileViewDisabled())
                                && (!mobileCache || "true".equals(userviewSetting.getProperty("mobileCacheEnabled")))) {
                            if (!userviewSetting.getPropertyString("userview_thumbnail").isEmpty()) {
                                uvDef.setThumbnail(userviewSetting.getPropertyString("userview_thumbnail"));
                            }
                            if (!userviewSetting.getPropertyString("userview_category").isEmpty()) {
                                uvDef.setCategory(userviewSetting.getPropertyString("userview_category"));
                            }
                            uvDef.setName(AppUtil.processHashVariable(uvDef.getName(), null, null, null, appDef));
                            uvDef.setDescription(AppUtil.processHashVariable(uvDef.getDescription(), null, null, null, appDef));
                            newUvDefList.add(uvDef);
                        }
                    }

                    if (!newUvDefList.isEmpty()) {
                        AppDefinition tempAppDef = new AppDefinition();
                        tempAppDef.setAppId(appDef.getId());
                        tempAppDef.setVersion(appDef.getVersion());
                        tempAppDef.setName(appDef.getName());
                        tempAppDef.setUserviewDefinitionList(newUvDefList);
                        tempAppDef.setCreatedBy(appDef.getCreatedBy());
                        resultAppDefinitionList.add(tempAppDef);
                    }
                } catch(Exception e) {
                    LogUtil.error(AppServiceImpl.class.getName(), e, "Error generating userviews for  " + appDef.getId());
                }
            }
        } finally {
            AppUtil.setCurrentAppDefinition(orgAppDef);
        }
        return resultAppDefinitionList;
    }
    
    /**
     * Retrieve list of published processes available to the current user
     * @param appId Optional filter by appId
     * @return 
     */
    public Map<AppDefinition, Collection<WorkflowProcess>> getPublishedProcesses(String appId) {
        Map<AppDefinition, Collection<WorkflowProcess>> appProcessMap = new ListOrderedMap();

        // get list of published apps.
        Collection<AppDefinition> appDefinitionList = null;
        if (appId == null || appId.trim().isEmpty()) {
            // get list of published apps.
            appDefinitionList = appDefinitionDao.findPublishedApps("name", Boolean.FALSE, null, null);
        } else {
            // get specific app
            appDefinitionList = new ArrayList<AppDefinition>();
            AppDefinition appDef = getPublishedAppDefinition(appId);
            if (appDef != null) {
                appDefinitionList.add(appDef);
            }
        }

        // filter based on availability of processes to run.
        for (Iterator<AppDefinition> i = appDefinitionList.iterator(); i.hasNext();) {
            AppDefinition appDef = i.next();
            Collection<PackageDefinition> packageDefList = appDef.getPackageDefinitionList();
            if (packageDefList != null && !packageDefList.isEmpty()) {
                PackageDefinition packageDef = packageDefList.iterator().next();
                Collection<WorkflowProcess> processList = workflowManager.getProcessList(packageDef.getId(), packageDef.getVersion().toString());
                
                Collection<WorkflowProcess> processListWithPermission = new ArrayList<WorkflowProcess>();
                
                for (WorkflowProcess process : processList) {
                    if (workflowManager.isUserInWhiteList(process.getId())) {
                        processListWithPermission.add(process);
                    }
                }
                
                if (!processListWithPermission.isEmpty()) {
                    appProcessMap.put(appDef, processListWithPermission);
                }
            } else {
                i.remove();
            }
        }
        
        return appProcessMap;
    }
    
    /**
     * Generate Message Bundle PO file to OutputStream
     * @param appId
     * @param version
     * @param locale
     * @param output
     * @throws IOException 
     */
    public void generatePO(String appId, String version, String locale, OutputStream output) throws IOException {
        Writer writer = new OutputStreamWriter(output, "UTF-8");
        
        try {
            writer.append("# This file was generated by Joget DX\r\n");
            writer.append("# http://www.joget.org\r\n");
            writer.append("msgid \"\"\r\n");
            writer.append("msgstr \"\"\r\n");
            writer.append("\"Content-Type: text/plain; charset=utf-8\\n\"\r\n");
            writer.append("\"Content-Transfer-Encoding: 8bit\\n\"\r\n");
            writer.append("\"Project-Id-Version: " + appId + "\\n\"\r\n");
            writer.append("\"POT-Creation-Date: \\n\"\r\n");
            writer.append("\"PO-Revision-Date: \\n\"\r\n");
            writer.append("\"Last-Translator: \\n\"\r\n");
            writer.append("\"Language-Team: \\n\"\r\n");
            writer.append("\"Language: " + locale + "\\n\"\r\n");
            writer.append("\"MIME-Version: 1.0\\n\"\r\n\r\n");
            
            Map<String, String> messages = getMessages(appId, version, locale);
            for (String key : messages.keySet()) {
                String value = messages.get(key);
                writer.append("msgid \"" + key + "\"\r\n");
                writer.append("msgstr \"" + value + "\"\r\n");
            }
        } catch(Exception e) {
            LogUtil.error(AppServiceImpl.class.getName(), e, "Error generating PO file for " + appId);
        } finally {
            writer.flush();
            writer.close();
        }
    }
    
    /**
     * Import Messages from a PO file
     * @param appId
     * @param version
     * @param locale
     * @param multipartFile
     * @throws IOException 
     */
    @Transactional
    public void importPO(String appId, String version, String locale, MultipartFile multipartFile) throws IOException {
        importPOAndReturnLocale(appId, version, locale, multipartFile);
    }
    
    /**
     * Import Messages from a PO file
     * @param appId
     * @param version
     * @param locale
     * @param multipartFile
     * @throws IOException 
     */
    @Transactional
    public String importPOAndReturnLocale(String appId, String version, String locale, MultipartFile multipartFile) throws IOException {
        InputStream inputStream = null;
        
        String line = null, key = null, translated = null;
        try {
            inputStream = multipartFile.getInputStream();
            BufferedReader bufferedReader = new BufferedReader(new InputStreamReader(inputStream, "UTF-8"));
            AppDefinition appDef = getAppDefinition(appId, version);
            while ((line = bufferedReader.readLine()) != null) {
                if (line.startsWith("\"Language: ") && line.endsWith("\\n\"")) {
                    locale = line.substring(11, line.length() - 3);
                } else if (line.startsWith("msgid \"") && !line.equals("msgid \"\"")) {
                    key = line.substring(7, line.length() - 1);
                    translated = null;
                } else if (line.startsWith("msgstr \"") && line.endsWith("\"") && line.length() > 8) {
                    translated = line.substring(8, line.length() - 1);
                } else if (line.startsWith("msgstr \"")) {
                    translated = line.substring(8, line.length());
                    while ((line = bufferedReader.readLine()) != null) {
                        if (line.endsWith("\"")) {
                            translated += "\n" + line.substring(0, line.length() - 1);
                            break;
                        } else {
                            translated += "\n" + line;
                        }
                    }
                }
                
                if (key != null && translated != null) {
                    Message message = messageDao.loadById(key + "_" + locale, appDef);
                    if (message == null && !translated.isEmpty()) {
                        message = new Message();
                        message.setLocale(locale);
                        message.setMessageKey(key);
                        message.setAppDefinition(appDef);
                        message.setMessage(translated);
                        messageDao.add(message);
                    } else if (message != null) {
                        if (!translated.isEmpty()) {
                            message.setMessage(translated);
                            messageDao.update(message);
                        } else {
                            messageDao.delete(key, appDef);
                        }
                    }
                    key = null;
                    translated = null;
                }
            }
        } catch(Exception e){
            LogUtil.error(AppServiceImpl.class.getName(), e, "Error importing PO file " + e.getMessage());
        } finally {
            if (inputStream != null) {
                inputStream.close();
            }
        }
        return locale;
    }
    
    /**
     * Retrieve all apps without check for permission
     * @return 
     */
    public Collection<AppDefinition> getUnprotectedAppList(){
        Collection<AppDefinition> appDefinitionList = appDefinitionDao.findLatestVersions(null, null, null, "name", false, null, null);
        return appDefinitionList;
    }
    
    protected Map<String, String> getMessages(String appId, String version, String locale) {
        Map<String, String> messages = new HashMap<String, String>();
        
        AppDefinition appDef = getAppDefinition(appId, version);
        if (appDef != null) {
            Collection<DatalistDefinition> dList = appDef.getDatalistDefinitionList();
            if (dList != null && !dList.isEmpty()) {
                for (DatalistDefinition def : dList) {
                    messages.putAll(getMessages(def.getJson()));
                }
            }
            
            Collection<FormDefinition> fList = appDef.getFormDefinitionList();
            if (fList != null && !fList.isEmpty()) {
                for (FormDefinition def : fList) {
                    messages.putAll(getMessages(def.getJson()));
                }
            }
            
            Collection<UserviewDefinition> uList = appDef.getUserviewDefinitionList();
            if (uList != null && !uList.isEmpty()) {
                for (UserviewDefinition def : uList) {
                    messages.putAll(getMessages(def.getJson()));
                }
            }
            
            Collection<BuilderDefinition> bList = appDef.getBuilderDefinitionList();
            if (bList != null && !bList.isEmpty()) {
                for (BuilderDefinition def : bList) {
                    messages.putAll(getMessages(def.getJson()));
                }
            }
            
            PackageDefinition packageDefinition = appDef.getPackageDefinition();
            if (packageDefinition != null) {
                Collection<WorkflowProcess> processList = workflowManager.getProcessList(appId, packageDefinition.getVersion().toString());
                if (processList != null && !processList.isEmpty()) {
                    for (WorkflowProcess wp : processList) {
                        //get activity list
                        Collection<WorkflowActivity> activityList = workflowManager.getProcessActivityDefinitionList(wp.getId());
                        if (activityList != null && !activityList.isEmpty()) {
                            for (WorkflowActivity activity : activityList) {
                                messages.putAll(getMessages(activity.getName()));
                            }
                        }
                    }
                }
            }
            
            Collection<Message> mList = messageDao.getMessageList(null, locale, appDef, null, null, null, null);
            if (mList != null && !mList.isEmpty()) {
                for (Message m : mList) {
                    messages.put(m.getMessageKey(), m.getMessage());
                }
            }
        }
        
        return messages;
    }
    
    protected Map<String, String> getMessages(String content) {
        Map<String, String> messages = new HashMap<String, String>();
        
        // check for hash # to avoid unnecessary processing
        if (!AppUtil.containsHashVariable(content)) {
            return messages;
        }
        
        //parse content
        if (content != null) {
            Pattern pattern = Pattern.compile("#i18n\\.([^#^\"]*)#");
            Matcher matcher = pattern.matcher(content);
            while (matcher.find()) {
                messages.put(matcher.group(1), "");
            }
        }
        
        return messages;
    }
    
    /**
     * Find the table prefix from env variable or compare all table name
     * @param appDef
     * @return 
     */
    protected String findCommonTablePrefix(AppDefinition appDef) {
        String prefix = "";
        //find table prefix in environment
        if (appDef.getEnvironmentVariableList() != null) {
            for (EnvironmentVariable env : appDef.getEnvironmentVariableList()) {
                if (env.getId().equals("table_prefix")) {
                    if (env.getValue() != null) {
                        prefix = env.getValue();
                    }
                    break;
                }
            }
        }
        
        if (!prefix.isEmpty()) {
            return prefix;
        }

        List<String> tableNameList = (List<String>) formDefinitionDao.getTableNameList(appDef);     
        if (tableNameList == null || tableNameList.isEmpty() || tableNameList.size() == 1) {
            return "";
        }
        
        prefix = tableNameList.get(0);

        for (int i = 1; i < tableNameList.size(); i++) {
            String other = tableNameList.get(i);
            int minLen = Math.min(prefix.length(), other.length());
            int j = 0;

            while (j < minLen && prefix.charAt(j) == other.charAt(j)) {
                j++;
            }

            prefix = prefix.substring(0, j);

            // Stop early when prefix is not the same
            if (prefix.isEmpty()) {
                break;
            }
        }
        return prefix;
    }
    
    /**
     * Lock and processing process update & process instance migration
     * @param appDef
     * @return
     */
    public boolean lockProcessUpdate(AppDefinition appDef) {
        return processUpdateLockManager.lockProcessUpdate(appDef);
    }

    /**
     * Release the lock after done process update and process instance migration
     * @param appDef
     */
    public void tryReleaseProcessUpdate(AppDefinition appDef) {
        //should not release when process migration is running
        String checker = processUpdateLockKey(appDef);
        synchronized (pendingProcessDeploys) {
            for (String key : processMigration.keySet()) {
                if (key.startsWith(checker)) {
                    return;
                }
            }
            //nor under a deploy that has not registered its migration yet; it makes this release if it never does
            if (pendingProcessDeploys.containsKey(checker)) {
                skippedProcessUpdateReleases.add(checker);
                return;
            }
            skippedProcessUpdateReleases.remove(checker);
        }

        processUpdateLockManager.tryReleaseProcessUpdate(appDef);
    }

    /**
     * @param appDef
     * @return the prefix of this app version's processMigration keys, which is also what its lock is known by here
     */
    private String processUpdateLockKey(AppDefinition appDef) {
        return getProcessMigrationKey(DynamicDataSourceManager.getCurrentProfile(), appDef, "");
    }

    /**
     * Mark a deploy as about to look at its app version's process update lock. Until it registers
     * its migration or ends, a holder of the lock in this server cannot release it: the deploy
     * may have found it held and gone on without it.
     *
     * @param appDef
     * @return the key to end the mark with
     */
    private String beginPendingProcessDeploy(AppDefinition appDef) {
        String key = processUpdateLockKey(appDef);
        synchronized (pendingProcessDeploys) {
            Integer count = pendingProcessDeploys.get(key);
            pendingProcessDeploys.put(key, (count == null) ? 1 : count + 1);
        }
        return key;
    }

    /**
     * End a deploy's pending mark, making any release skipped while it was pending once the last
     * pending deploy of the app version has ended.
     *
     * @param appDef
     * @param key the key beginPendingProcessDeploy returned
     * @param release whether the deploy took the lock itself and has no migration to release it
     */
    private void endPendingProcessDeploy(AppDefinition appDef, String key, boolean release) {
        boolean owed = false;
        synchronized (pendingProcessDeploys) {
            Integer count = pendingProcessDeploys.get(key);
            if (count == null || count <= 1) {
                pendingProcessDeploys.remove(key);
                owed = skippedProcessUpdateReleases.remove(key);
            } else {
                pendingProcessDeploys.put(key, count - 1);
            }
        }
        if (release || owed) {
            tryReleaseProcessUpdate(appDef);
        }
    }
    
    /**
     * Check there is process update & process instance migration.
     * @param appDef
     */
    public boolean hasProcessUpdate(AppDefinition appDef) {
        return processUpdateLockManager.hasProcessUpdate(appDef);
    }

    /**
     * Refreshes the process update lock's last-modified time so an in-progress migration is not
     * mistaken for one abandoned by a crashed node.
     * @param appDef the app definition whose process update lock should be refreshed
     */
    protected void touchProcessUpdateLock(AppDefinition appDef) {
        processUpdateLockManager.touchProcessUpdateLock(appDef);
    }
    
    /**
     * Handle AppImportExportAwarePlugins during app import 
     * 
     * @param newAppDef
     * @param zip 
     */
    @Override
    public void handleAppImportExportAwarePluginsDuringImport(AppDefinition newAppDef, byte[] zip) {
        Collection<Plugin> plugins = pluginManager.list(AppImportExportAwarePlugin.class);
        for (Plugin plugin : plugins) {
            if (plugin instanceof AppImportExportAwarePlugin) {
                ((AppImportExportAwarePlugin) plugin).importAppPostProcessing(newAppDef, zip);
            }
        }
    }
    
    /**
     * Handle AppImportExportAwarePlugins during app export 
     * 
     * @param newAppDef
     * @param zip 
     */
    @Override
    public void handleAppImportExportAwarePluginsDuringExport(AppDefinition exportAppDef, ZipOutputStream zip) {
        Collection<Plugin> plugins = pluginManager.list(AppImportExportAwarePlugin.class);
        for (Plugin plugin : plugins) {
            if (plugin instanceof AppImportExportAwarePlugin) {
                ((AppImportExportAwarePlugin) plugin).exportAppPostProcessing(exportAppDef, zip);
            }
        }
    }
}
