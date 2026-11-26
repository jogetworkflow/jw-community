package org.joget.workflow.model.service;

import org.enhydra.shark.api.internal.repositorypersistence.RepositoryException;
import org.enhydra.shark.xpdl.elements.Activity;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.SetupManager;
import com.lutris.dods.builder.generator.query.DataObjectException;
import com.lutris.dods.builder.generator.query.NonUniqueQueryException;
import com.lutris.dods.builder.generator.query.QueryException;
import java.text.SimpleDateFormat;
import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;

import javax.naming.InitialContext;
import javax.naming.NamingException;
import javax.sql.DataSource;

import org.enhydra.dods.jts.LocalContextFactory;
import org.enhydra.shark.Shark;
import org.enhydra.shark.api.client.wfmc.wapi.WAPI;
import org.enhydra.shark.api.client.wfmc.wapi.WMAttribute;
import org.enhydra.shark.api.client.wfmc.wapi.WMAttributeIterator;
import org.enhydra.shark.api.client.wfmc.wapi.WMConnectInfo;
import org.enhydra.shark.api.client.wfmc.wapi.WMFilter;
import org.enhydra.shark.api.client.wfmc.wapi.WMSessionHandle;
import org.enhydra.shark.api.client.wfmodel.WfActivity;
import org.enhydra.shark.api.client.wfmodel.WfActivityIterator;
import org.enhydra.shark.api.client.wfmodel.WfAssignment;
import org.enhydra.shark.api.client.wfmodel.WfProcess;
import org.enhydra.shark.api.client.wfmodel.WfProcessIterator;
import org.enhydra.shark.api.client.wfmodel.WfProcessMgr;
import org.enhydra.shark.api.client.wfmodel.WfRequester;
import org.enhydra.shark.api.client.wfmodel.WfResource;
import org.enhydra.shark.api.client.wfservice.AdminMisc;
import org.enhydra.shark.api.client.wfservice.ExecutionAdministration;
import org.enhydra.shark.api.client.wfservice.PackageAdministration;
import org.enhydra.shark.api.client.wfservice.SharkConnection;
import org.enhydra.shark.api.client.wfservice.WMEntity;
import org.enhydra.shark.api.client.wfservice.WMEntityIterator;
import org.enhydra.shark.api.client.wfservice.WfProcessMgrIterator;
import org.enhydra.shark.api.client.wfservice.XPDLBrowser;
import org.enhydra.shark.api.common.ActivityFilterBuilder;
import org.enhydra.shark.api.common.ProcessFilterBuilder;
import org.enhydra.shark.api.common.SharkConstants;
import org.enhydra.shark.utilities.MiscUtilities;
import org.enhydra.shark.utilities.WMEntityUtilities;

import org.joget.workflow.shark.JSPClientUtilities;
import org.joget.workflow.util.WorkflowUtil;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import jakarta.transaction.TransactionManager;
import org.apache.commons.collections.SequencedHashMap;
import org.apache.commons.lang.StringEscapeUtils;
import org.enhydra.shark.CustomWfActivityImpl;

import org.enhydra.shark.CustomWfActivityWrapper;
import org.enhydra.shark.CustomWfProcessImpl;
import org.enhydra.shark.CustomWfResourceImpl;
import org.enhydra.shark.SharkUtil;
import org.enhydra.shark.SharkUtilities;
import org.enhydra.shark.api.client.wfmodel.WfAssignmentIterator;
import org.enhydra.shark.api.client.wfservice.PackageInvalid;
import org.enhydra.shark.api.common.AssignmentFilterBuilder;
import org.enhydra.shark.instancepersistence.data.ProcessStateDO;
import org.enhydra.shark.instancepersistence.data.ProcessStateQuery;
import org.enhydra.shark.xpdl.XMLUtil;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.PackageActivityForm;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.datalist.model.DataListInboxSetting;
import org.joget.apps.datalist.model.InboxFilterQueryObject;
import org.joget.eventstream.EventStreamManager;
import org.joget.commons.spring.model.Setting;
import org.joget.commons.util.ApplicationContextState;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.PagedList;
import org.joget.commons.util.PluginThread;
import org.joget.commons.util.SetupDao;
import org.joget.commons.util.UuidGenerator;
import org.joget.workflow.model.DesignInvalidException;
import org.joget.workflow.model.WorkflowActivity;
import org.joget.workflow.model.WorkflowAssignment;
import org.joget.workflow.model.WorkflowDeadline;
import org.joget.workflow.model.WorkflowPackage;
import org.joget.workflow.model.WorkflowParticipant;
import org.joget.workflow.model.WorkflowProcess;
import org.joget.workflow.model.WorkflowProcessLink;
import org.joget.workflow.model.WorkflowProcessResult;
import org.joget.workflow.model.WorkflowTool;
import org.joget.workflow.model.WorkflowVariable;
import org.joget.workflow.model.dao.WorkflowHelper;
import org.joget.workflow.model.dao.WorkflowProcessLinkDao;
import org.joget.workflow.shark.migrate.model.MigrateActivity;
import org.joget.workflow.shark.migrate.model.MigrateProcess;
import org.joget.workflow.shark.model.SharkActivityHistory;
import org.joget.workflow.shark.model.SharkProcessHistory;
import org.joget.workflow.shark.model.dao.SharkWorkflowAssignmentDao;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;
import org.joget.workflow.shark.SharkWorkflowManager;
import org.joget.workflow.util.DeadlineThreadManager;
import org.joget.workflow.util.WorkflowRecoveryUtil;
import org.json.JSONObject;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.jta.JtaTransactionManager;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionCallbackWithoutResult;
import org.springframework.transaction.support.TransactionTemplate;

public class WorkflowManagerImpl implements SharkWorkflowManager, SmartInitializingSingleton {

    public static String EVENT_STREAM_TOPIC_PROCESS_START = "joget-process-start";
    public static String EVENT_STREAM_TOPIC_ASSIGNMENT_COMPLETE = "joget-assignment-complete";
    public static String EVENT_STREAM_GROUP_WORKFLOW = "joget-group-workflow";
    
    static boolean initialized = false;
    private WorkflowUserManager userManager;
    private SetupManager setupManager;
    private DataSource dataSource;
    private JtaTransactionManager transactionManager;
    protected TransactionTemplate transactionTemplate;
    private WorkflowProcessLinkDao workflowProcessLinkDao;
    private WorkflowAssignmentDao workflowAssignmentDao;
    private Map processStateMap;
    private String previousProfile;
    private EventStreamManager eventStreamManager;
    private boolean eventStreamManagerInitialized = false;
    private volatile boolean singletonsInstantiated = false;
    
    private static ThreadLocal migrationAssignmentUserList = new ThreadLocal() {
        @Override
        protected synchronized Object initialValue() {
            return new HashMap<String, List<String>>();
        }
    };
    
    /*--- Spring bean getters and setters ---*/
    public WorkflowUserManager getWorkflowUserManager() {
        return userManager;
    }

    public void setWorkflowUserManager(WorkflowUserManager userManager) {
        this.userManager = userManager;
    }

    public SetupManager getSetupManager() {
        return setupManager;
    }

    public void setSetupManager(SetupManager setupManager) {
        this.setupManager = setupManager;
        DeadlineThreadManager.initThreads(this);
    }

    public WorkflowProcessLinkDao getWorkflowProcessLinkDao() {
        return workflowProcessLinkDao;
    }

    public void setWorkflowProcessLinkDao(WorkflowProcessLinkDao workflowProcessLinkDao) {
        this.workflowProcessLinkDao = workflowProcessLinkDao;
    }

    /*--- Constructors and initialization methods ---*/
    /**
     * #2475: event stream listeners start consuming on their own threads as soon as they are
     * registered, and every message runs workflow code that asks the application context for lazy
     * beans. They are therefore registered here, once startup has created every singleton, instead
     * of from the constructor. Not when Shark was not initialized (no datasource profile before
     * /setup): the context the setup wizard rebuilds registers them.
     */
    @Override
    public void afterSingletonsInstantiated() {
        singletonsInstantiated = true;
        if (!initialized) {
            return;
        }
        try {
            initEventStreamManager();
        } catch (Exception e) {
            LogUtil.error(getClass().getName(), e, "Error initializing event stream listeners");
        }
    }

    public WorkflowManagerImpl() {
        setPath("/");
    }

    public WorkflowManagerImpl(DataSource dataSource, JtaTransactionManager transactionManager) {
        this.dataSource = dataSource;
        this.transactionManager = transactionManager;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        setPath("/");
    }

    public WorkflowAssignmentDao getWorkflowAssignmentDao() {
        return workflowAssignmentDao;
    }

    public void setWorkflowAssignmentDao(WorkflowAssignmentDao workflowAssignmentDao) {
        this.workflowAssignmentDao = workflowAssignmentDao;
    }

    /**
     * Initializes Shark based on a path to the Shark.conf file.
     * @param path
     */
    private void setPath(String path) {

        if (!initialized && !HostManager.isVirtualHostEnabled() && DynamicDataSourceManager.getCurrentProfile() == null) {
            // no datasource profile configured yet (fresh install before /setup): Shark initialized
            // without a database stays broken, so leave initialized false and let the context the
            // setup wizard rebuilds initialize it
            LogUtil.info(getClass().getName(), "No datasource profile configured, Shark not initialized");
            return;
        }

        if (!initialized) {
            try {
                // Set up the Shark id-allocator reflective handles once,
                // here, on the clean context-refresh/startup stack (no bsh/OSGi frame), so per-id
                // allocations never call setAccessible again -- which MultiTenantSecurityManager would
                // refuse when a tenant BeanShell frame is on the stack. Guarded so a failure only logs
                // and leaves the holder's own lazy fallback to retry; it must not abort Shark init.
                try {
                    org.enhydra.shark.SharkIdAllocatorReflection.init();
                } catch (Throwable t) {
                    LogUtil.error(getClass().getName(), t, "Unable to eagerly initialise Shark id-allocator reflective handles; will retry lazily");
                }
                try {
                    sharkCurrentUsrIdField();
                } catch (Throwable t) {
                    LogUtil.error(getClass().getName(), t, "Unable to eagerly initialise the SharkUtilities.currentUsrId handle; will retry on first connect");
                }
                // The variable-batch aspect's reflective handles likewise, before anything below can
                // throw and skip it: they only need the Shark DO classes to be loadable, not Shark
                // itself to be initialised, and tenant-initiated set-variable/complete-activity ops
                // must not hit a setAccessible refusal under a BeanShell frame.
                try {
                    org.joget.workflow.shark.VariableDataBatchAspect.init();
                } catch (Throwable t) {
                    LogUtil.error(getClass().getName(), t, "Unable to eagerly initialise VariableDataBatchAspect handles; will retry lazily");
                }
                JSPClientUtilities.initProperties(path);
                InitialContext ic = null;
                try {
                    // try to use InitialContext provided by app server
                    ic = new InitialContext();
                    ic.rebind("wflowInitialContextTest", "InitialContext test");
                    ic.unbind("wflowInitialContextTest");
                } catch (NamingException e) {
                    // create custom InitialContext
                    LocalContextFactory.setup("sharkdb");
                }

                if (this.dataSource != null) {
                    // set Spring datasource, hardcoded to Shark's JNDI binding
                    ic = new InitialContext();
                    String jndiName = "jwdb";
                    try {
                        ic.rebind(jndiName, this.dataSource);
                    } catch(Exception ne) {
                        // workaround for Websphere as it does not allow non-serializable object binding, so bind to java:comp/
                        try {
                            jndiName = "java:comp/jwdb";
                            ic.rebind(jndiName, this.dataSource);
                        } catch(Exception nee) {
                            jndiName = "jwdb";
                        }
                    }
                    // set shark datasource name
                    JSPClientUtilities.setProperty("DatabaseManager.DB.sharkdb.Connection.DataSourceName", jndiName);
                    LogUtil.info(getClass().getName(), "Datasource bound to " + jndiName);
                }

                if (this.transactionManager != null) {
                    // set Spring tx manager, hardcoded to Shark's JNDI binding
                    TransactionManager tm = this.transactionManager.getTransactionManager();
                    if (tm != null && ic != null) {
                        ic.rebind("jwTransactionManager", tm);
//                        ic.rebind("jwTransactionManager", new JavaxTransactionManagerWrapper(tm));
                    }
                }

                // configure shark
                transactionTemplate.execute(new TransactionCallbackWithoutResult() {

                    protected void doInTransactionWithoutResult(TransactionStatus transactionStatus) {
                        try {
                            JSPClientUtilities.init();
                        } catch (Exception ex) {
                            LogUtil.error(getClass().getName(), ex, "Error initializing Shark");
                        }
                    }
                });

                // init event stream manager
                initEventStreamManager();


                initialized = true;
            } catch (Exception ex) {
                LogUtil.error(getClass().getName(), ex, "");
            }
        }
    }

    /*--- Process definition information methods ---*/
    /**
     * Checks to see whether or not package exists.
     * @param packageId
     * @return true if the package exists, false otherwise.
     */
    public Boolean isPackageIdExist(String packageId) {
        SharkConnection sc = null;
        try {
            sc = connect();

            WMSessionHandle sessionHandle = sc.getSessionHandle();
            PackageAdministration pa = getSharkPackageAdmin(sessionHandle);
            String[] openedPackageIds = pa.getOpenedPackageIds(sessionHandle);

            for (int i = 0; i < openedPackageIds.length; i++) {
                if (packageId.equals(openedPackageIds[i])) {
                    return Boolean.TRUE;
                }
            }

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }

        return Boolean.FALSE;
    }

    /**
     * Returns a list of packages currently in the system.
     * @return
     */
    public Collection<WorkflowPackage> getPackageList() {
        SharkConnection sc = null;
        Collection<WorkflowPackage> packageList = new ArrayList<WorkflowPackage>();
        try {
            sc = connect();

            WMSessionHandle sessionHandle = sc.getSessionHandle();
            PackageAdministration pa = getSharkPackageAdmin(sessionHandle);
            String[] openedPackageIds = pa.getOpenedPackageIds(sessionHandle);

            Map<String, WorkflowPackage> sortedPackages = new TreeMap<String, WorkflowPackage>();
            for (int i = 0; i < openedPackageIds.length; i++) {
                String packageVersion = pa.getCurrentPackageVersion(sessionHandle, openedPackageIds[i]);
                WMEntity entity = pa.getPackageEntity(sessionHandle, openedPackageIds[i], packageVersion);
                String packageName = entity.getName();

                WorkflowPackage wflowPackage = new WorkflowPackage();
                wflowPackage.setPackageId(openedPackageIds[i]);
                wflowPackage.setPackageName(packageName);
                sortedPackages.put(packageName, wflowPackage);
            }
            packageList = sortedPackages.values();
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }

        return packageList;
    }

    /**
     * Returns the XPDL content for a package version.
     * @param packageId
     * @param version
     * @return
     */
    public byte[] getPackageContent(String packageId, String version) {
        if (HostManager.isVirtualHostEnabled()) {
            getPackage(packageId, version); //fix for xpdl return null issue in multitenant
        }

        SharkConnection sc = null;
        byte[] data = null;

        try {

            sc = connect();

            WMSessionHandle sessionHandle = sc.getSessionHandle();
            PackageAdministration pa = getSharkPackageAdmin(sessionHandle);
            data = pa.getPackageContent(sessionHandle, packageId, version);


        } catch (Exception ex) {

            LogUtil.debug(getClass().getName(), ex.getLocalizedMessage());
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }

        return data;
    }

    /**
     * Retrieve a specific workflow package.
     * @param packageId
     * @param version
     * @return
     */
    public WorkflowPackage getPackage(String packageId, String version) {
        SharkConnection sc = null;
        WorkflowPackage workflowPackage = null;
        try {
            sc = connect();

            WMSessionHandle sessionHandle = sc.getSessionHandle();
            PackageAdministration pa = getSharkPackageAdmin(sessionHandle);
            WMEntity entity;
            try {
                entity = pa.getPackageEntity(sessionHandle, packageId, version);
            } catch (RepositoryException e) {
                // thrown when no package found. if no package found this method should return null
                return null;
            }
            workflowPackage = new WorkflowPackage();
            workflowPackage.setPackageId(packageId);
            workflowPackage.setPackageName(entity.getName());
            workflowPackage.setVersion(version);

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return workflowPackage;
    }

    /**
     * Returns the latest package version for the given package ID
     * @param packageId
     * @return null if the package is not available.
     */
    public String getCurrentPackageVersion(String packageId) {

        SharkConnection sc = null;
        String packageVersion = null;
        try {
            sc = connect();

            WMSessionHandle sessionHandle = sc.getSessionHandle();
            PackageAdministration pa = getSharkPackageAdmin(sessionHandle);
            packageVersion = pa.getCurrentPackageVersion(sessionHandle, packageId);

        } catch (Exception ex) {
            //comment out the log because of exception will always throw when new package deploy
            //LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return packageVersion;
    }

    /**
     * Returns a list of process definitions.
     * @param packageId Optional, to show only processes with the specified package ID
     * @return
     */
    public Collection<WorkflowProcess> getProcessList(String packageId) {
        return getProcessList(packageId, null);
    }

    /**
     * Returns a list of process definitions.
     * @param packageId Optional, to show only processes with the specified package ID
     * @param version Optional, to show only for the specified version
     * @return
     */
    public Collection<WorkflowProcess> getProcessList(String packageId, String version) {
        SharkConnection sc = null;
        Collection<WorkflowProcess> processList = new ArrayList<WorkflowProcess>();
        Map<String, WorkflowProcess> processMap = new TreeMap<String, WorkflowProcess>();
        try {
            sc = connect();

            WfProcessMgrIterator pmi = sc.get_iterator_processmgr();

            //filter by package Id
            if (packageId != null && packageId.trim().length() > 0) {
                String sql = " /*sql PackageId='" + packageId + "'";
                if (version != null && version.trim().length() > 0) {
                    sql += " AND ProcessDefinitionVersion='" + version + "'";
                }
                sql += " sql*/";
                pmi.set_query_expression(sql);
            }
            WfProcessMgr[] processMgrs = pmi.get_next_n_sequence(0);
            Shark shark = Shark.getInstance();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            AdminMisc admin = shark.getAdminMisc();
            PackageAdministration pa = getSharkPackageAdmin(sessionHandle);
            for (int i = 0; i < processMgrs.length; i++) {
                WfProcessMgr pm = processMgrs[i];
                WMEntity ent = admin.getProcessDefinitionInfoByUniqueProcessDefinitionName(sessionHandle, processMgrs[i].name());

                WorkflowProcess wp = new WorkflowProcess();

                //find package name
                String packageVersion = (version != null && !version.isEmpty()) ? version : pa.getCurrentPackageVersion(sessionHandle, ent.getPkgId());
                WMEntity entity = pa.getPackageEntity(sessionHandle, ent.getPkgId(), packageVersion);
                String packageName = entity.getName();

                wp.setId(pm.name());
                wp.setPackageId(MiscUtilities.getProcessMgrPkgId(pm.name()));
                wp.setPackageName(packageName);
                wp.setName(ent.getName());
                wp.setVersion(pm.version());
                wp.setDescription(pm.description());
                wp.setCategory(pm.category());

                String currentVersion = pa.getCurrentPackageVersion(sessionHandle, wp.getPackageId());
                wp.setLatest(currentVersion == null || (currentVersion.equals(wp.getVersion())));

                processList.add(wp);
            }
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }

        return processList;
    }

    /**
     * Returns a list of process definitions
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @param packageId
     * @param all
     * @param checkWhiteList
     * @return
     */
    public PagedList<WorkflowProcess> getProcessList(String sort, Boolean desc, Integer start, Integer rows, String packageId, Boolean all, Boolean checkWhiteList) {
        List<WorkflowProcess> processList = (List<WorkflowProcess>) getProcessList(packageId);

        // filter by packageId and versions
        boolean filterByPackage = packageId != null && packageId.trim().length() > 0;
        boolean latestVersion = all == null || !all;

        if (filterByPackage || latestVersion || (checkWhiteList != null && checkWhiteList)) {
            for (Iterator<WorkflowProcess> i = processList.iterator(); i.hasNext();) {
                WorkflowProcess proc = i.next();
                if (latestVersion && !proc.isLatest()) {
                    i.remove();
                } else if (filterByPackage && !packageId.equals(proc.getPackageId())) {
                    i.remove();
                } else {
                    if (checkWhiteList != null && checkWhiteList) {
                        if (!isUserInWhiteList(proc.getId())) {
                            i.remove();
                        }
                    }
                }
            }
        }

        // set total
        Integer total = processList.size();

        // perform sorting and paging
        PagedList<WorkflowProcess> pagedList = new PagedList<WorkflowProcess>(true, processList, sort, desc, start, rows, total);

        return pagedList;
    }

    /**
     * Returns a process definition ID based on a process instance ID.
     * @param instanceId
     * @return
     */
    public String getProcessDefIdByInstanceId(String instanceId) {

        SharkConnection sc = null;
        String processDefId = null;

        try {

            sc = connect();

            WfProcess wfProcess = sc.getProcess(instanceId);
            processDefId = (wfProcess != null ? wfProcess.manager().name() : null);

            if (wfProcess != null) {
                WfRequester requester = wfProcess.requester();
                if (requester != null) {
                    boolean isSubflow = (requester instanceof WfActivity);
                    if (isSubflow) {
                        WfActivity act = (WfActivity) requester;
                        if (getWorkflowProcessLink(wfProcess.key()) == null) {
                            internalAddWorkflowProcessLink(act.container().key(), wfProcess.key());
                        }
                    }
                }
            }

        } catch (Exception ex) {

            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }

        return processDefId;
    }

    /**
     * Returns a process definition by its definition ID.
     * @param processDefId
     * @return
     */
    public WorkflowProcess getProcess(String processDefId) {

        SharkConnection sc = null;
        WorkflowProcess wp = null;


        try {

            sc = connect();

            Shark shark = Shark.getInstance();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            AdminMisc admin = shark.getAdminMisc();
            PackageAdministration pa = getSharkPackageAdmin(sessionHandle);

            WfProcessMgr pm = sc.getProcessMgr(processDefId);
            WMEntity ent = admin.getProcessDefinitionInfoByUniqueProcessDefinitionName(sessionHandle, processDefId);

            if (pm != null && ent != null) {
                wp = new WorkflowProcess();
                wp.setId(pm.name());
                wp.setPackageId(MiscUtilities.getProcessMgrPkgId(pm.name()));

                //find package name
                String packageVersion = pa.getCurrentPackageVersion(sessionHandle, ent.getPkgId());
                WMEntity entity = pa.getPackageEntity(sessionHandle, ent.getPkgId(), packageVersion);
                String packageName = entity.getName();

                wp.setPackageName(packageName);
                wp.setName(ent.getName());
                wp.setVersion(pm.version());
                wp.setDescription(pm.description());
                wp.setCategory(pm.category());

                String currentVersion = pa.getCurrentPackageVersion(sessionHandle, wp.getPackageId());
                wp.setLatest(currentVersion == null || (currentVersion.equals(wp.getVersion())));
            }



        } catch (Exception ex) {

            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }

        return wp;
    }

    /**
     * Returns the activity definitions for a process definition ID.
     * @param processDefId
     * @return
     */
    public Collection<WorkflowActivity> getProcessActivityDefinitionList(String processDefId) {
        Collection<WorkflowActivity> activityList = new ArrayList<WorkflowActivity>();
        try {
            loadProcessActivityDefinitionList(processDefId, activityList);
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        }
        return activityList;
    }

    @Override
    public Collection<WorkflowActivity> internalGetProcessActivityDefinitionList(String processDefId) throws Exception {
        Collection<WorkflowActivity> activityList = new ArrayList<WorkflowActivity>();
        loadProcessActivityDefinitionList(processDefId, activityList);
        return activityList;
    }

    /**
     * Reads the activity definitions of a process definition into the given list.
     * @param processDefId
     * @param activityList receives the activity definitions; on failure it holds those read so far
     * @throws Exception when the definition cannot be read
     */
    protected void loadProcessActivityDefinitionList(String processDefId, Collection<WorkflowActivity> activityList) throws Exception {
        SharkConnection sc = null;

        try {

            sc = connect();

            Shark shark = Shark.getInstance();
            AdminMisc admin = shark.getAdminMisc();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            getSharkPackageAdmin(sessionHandle); // invoke this to clear xpdl cache

            WMEntity ent = admin.getProcessDefinitionInfoByUniqueProcessDefinitionName(sessionHandle, processDefId);
            XPDLBrowser xpdlBrowser = shark.getXPDLBrowser();
            WMEntity[] activities = WMEntityUtilities.getAllActivities(sessionHandle, xpdlBrowser, ent);
            for (int i = 0; i < activities.length; i++) {
                WMEntity entity = activities[i];
                WorkflowActivity wa = new WorkflowActivity();
                wa.setId(entity.getId());
                wa.setActivityDefId(entity.getId());
                wa.setName(entity.getName());
                wa.setType(WorkflowActivity.TYPE_NORMAL);
                wa.setProcessVersion(entity.getPkgVer());
                //check activity type

                //check for tool
                WMEntityIterator activityEntityIterator = xpdlBrowser.listEntities(sessionHandle, entity, null, true);
                while (activityEntityIterator.hasNext()) {
                    WMEntity actEnt = (WMEntity) activityEntityIterator.next();
                    if (actEnt.getType().equalsIgnoreCase("tool")) {
                        wa.setType(WorkflowActivity.TYPE_TOOL);
                        break;
                    } else if (actEnt.getType().equalsIgnoreCase("route")) {
                        wa.setType(WorkflowActivity.TYPE_ROUTE);
                        break;
                    } else if (actEnt.getType().equalsIgnoreCase("subflow")) {
                        wa.setType(WorkflowActivity.TYPE_SUBFLOW);
                        wa.setPerformer(actEnt.getId());
                        break;
                    }
                }

                activityList.add(wa);
            }

        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }

    /**
     * Returns the activity definitions for a process definition ID and actvity definition ID.
     * @param processDefId
     * @param activityDefId
     * @return
     */
    public WorkflowActivity getProcessActivityDefinition(String processDefId, String activityDefId) {
        Collection<WorkflowActivity> activityList = getProcessActivityDefinitionList(processDefId);

        for (Iterator<WorkflowActivity> i = activityList.iterator(); i.hasNext();) {
            WorkflowActivity wa = (WorkflowActivity) i.next();
            if (wa.getId().equals(activityDefId)) {
                return wa;
            }
        }
        return null;
    }

    /**
     * Returns the participant definitions for a process definition ID.
     * @param processDefId
     * @return
     */
    public Collection<WorkflowParticipant> getProcessParticipantDefinitionList(String processDefId) {
        Collection<WorkflowParticipant> participantList = new ArrayList<WorkflowParticipant>();
        try {
            Map<String, WorkflowParticipant> participantMap = getParticipantMap(processDefId);
            participantList = new ArrayList(participantMap.values());
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        }
        return participantList;
    }

    /**
     * Returns the participant definitions for a process definition ID in a map.
     * @param processDefId
     * @return
     */
    public Map<String, WorkflowParticipant> getParticipantMap(String processDefId) {
        Map<String, WorkflowParticipant> participantMap = new SequencedHashMap();

        SharkConnection sc = null;

        try {
            sc = connect();

            Shark shark = Shark.getInstance();
            XPDLBrowser xpdlBrowser = shark.getXPDLBrowser();
            AdminMisc admin = shark.getAdminMisc();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            PackageAdministration pa = getSharkPackageAdmin(sessionHandle);

            // get package participants
            WMEntity ent = admin.getProcessDefinitionInfoByUniqueProcessDefinitionName(sessionHandle, processDefId);
            WMEntity packageEntity = pa.getPackageEntity(sessionHandle, ent.getPkgId(), ent.getPkgVer());
            WMEntity[] pParticipants = WMEntityUtilities.getAllParticipants(sessionHandle, xpdlBrowser, packageEntity);
            Map<String, WorkflowParticipant> tempParticipantMap = new SequencedHashMap();
            for (int i = 0; i < pParticipants.length; i++) {
                WMEntity entity = pParticipants[i];
                WMEntity entityType = WMEntityUtilities.getSubEntity(sessionHandle, xpdlBrowser, entity, "ParticipantType");
                String entityTypeValue = WMEntityUtilities.getAttributeValue(sessionHandle, xpdlBrowser, entityType, "Type");
                if ("ROLE".equals(entityTypeValue)) {
                    WorkflowParticipant participant = new WorkflowParticipant();
                    participant.setId(entity.getId());
                    participant.setName(entity.getName());
                    participant.setPackageLevel(false);
                    tempParticipantMap.put(participant.getId(), participant);
                }
            }

            String participantIdsInProcess = WMEntityUtilities.findEAAndGetValue(sessionHandle, xpdlBrowser, ent, "JaWE_GRAPH_WORKFLOW_PARTICIPANT_ORDER");
            String ids[] = participantIdsInProcess.split(";");
            if (ids.length > 0) {
                for (String id : ids) {
                    if (tempParticipantMap.get(id) != null) {
                        participantMap.put(id, tempParticipantMap.get(id));
                    }
                }
            }

        } catch (Exception ex) {

            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return participantMap;
    }

    /**
     * Returns the variable definitions for a process definition ID.
     * @param processId
     * @return
     */
    public Collection<WorkflowVariable> getProcessVariableDefinitionList(String processDefId) {
        Collection<WorkflowVariable> variableList = new ArrayList<WorkflowVariable>();

        SharkConnection sc = null;

        try {

            sc = connect();

            Shark shark = Shark.getInstance();
            AdminMisc admin = shark.getAdminMisc();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            PackageAdministration pa = getSharkPackageAdmin(sessionHandle);
            WMEntity processEntity = admin.getProcessDefinitionInfoByUniqueProcessDefinitionName(sessionHandle, processDefId);
            WMEntity packageEntity = pa.getPackageEntity(sessionHandle, processEntity.getPkgId(), processEntity.getPkgVer());
            XPDLBrowser xpdlBrowser = shark.getXPDLBrowser();

            // get package variables
            WMFilter vfilter = new WMFilter("Type", WMFilter.EQ, "DataField");
            vfilter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
            WMEntityIterator ei = xpdlBrowser.listEntities(sessionHandle, packageEntity, vfilter, true);
            WMEntity[] variables = ei.getArray();
            for (int i = 0; i < variables.length; i++) {
                WMEntity entity = variables[i];
                WorkflowVariable wv = new WorkflowVariable();
                wv.setId(entity.getId());
                wv.setName(entity.getName());
                wv.setPackageLevel(true);
                variableList.add(wv);
            }

            // get process variables
            WMEntityIterator ei2 = xpdlBrowser.listEntities(sessionHandle, processEntity, vfilter, true);
            WMEntity[] variables2 = ei2.getArray();
            for (int i = 0; i < variables2.length; i++) {
                WMEntity entity = variables2[i];
                WorkflowVariable wv = new WorkflowVariable();
                wv.setId(entity.getId());
                wv.setName(entity.getName());
                wv.setPackageLevel(false);
                variableList.add(wv);
            }

        } catch (Exception ex) {

            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return variableList;
    }

    /**
     * Returns the application definitions for a process definition ID.
     * @param processDefId
     * @return
     */
    public Collection<WorkflowTool> getProcessToolDefinitionList(String processDefId) {
        Collection<WorkflowTool> toolList = new ArrayList<WorkflowTool>();

        SharkConnection sc = null;

        try {

            sc = connect();

            Shark shark = Shark.getInstance();
            AdminMisc admin = shark.getAdminMisc();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            WMEntity processEntity = admin.getProcessDefinitionInfoByUniqueProcessDefinitionName(sessionHandle, processDefId);
            XPDLBrowser xpdlBrowser = shark.getXPDLBrowser();
            WMEntity[] applications = WMEntityUtilities.getAllApplications(sessionHandle, xpdlBrowser, processEntity);
            for (int i = 0; i < applications.length; i++) {
                WMEntity entity = applications[i];
                WorkflowTool wa = new WorkflowTool();
                wa.setId(entity.getId());
                wa.setName(entity.getName());
                toolList.add(wa);
            }



        } catch (Exception ex) {

            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return toolList;
    }


    /*--- Process definition update methods ---*/
    /**
     * Upload a package XPDL without updating mapping information.
     * @param packageId
     * @param processDefinitionData
     * @return
     * @throws Exception
     */
    public String processUploadWithoutUpdateMapping(String packageId, byte[] processDefinitionData) throws Exception {
        // Shark's deploy parser (Xerces DOMParser, DOCTYPE allowed, only an EntityResolver set) resolves
        // DTD entities -- file reads are gated by the SecurityManager on an untrusted stack, but network
        // entity resolution (checkConnect) is not. Reject a DOCTYPE before the untrusted definition reaches
        // that parser, the same way getPackageIdFromDefinition does.
        rejectDoctypeDefinition(processDefinitionData);
        SharkConnection sc = null;
        String instanceId = null;

        try {
            sc = connect();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            PackageAdministration pa = getSharkPackageAdmin(sessionHandle);
            WMEntity entity = null;

            //update package
            if (packageId != null && packageId.trim().length() > 0) {
                entity = pa.updatePackage(sessionHandle, packageId, processDefinitionData);
            } else {
                entity = pa.uploadPackage(sessionHandle, processDefinitionData);
            }

            pa.synchronizeXPDLCache(sessionHandle);

            if (entity != null) {
                instanceId = entity.getId();
            }

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
            throw new RuntimeException(ex);
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return instanceId;
    }

    /**
     * Upload a package XPDL together with forms, participant and activity mapping information.
     * @param packageId
     * @param processDefinitionData
     * @return
     * @throws Exception
     */
    public String processUpload(String packageId, byte[] processDefinitionData) throws Exception {
        // See processUploadWithoutUpdateMapping: reject a DOCTYPE before the definition reaches Shark's
        // entity-resolving deploy parser.
        rejectDoctypeDefinition(processDefinitionData);

        SharkConnection sc = null;
        String instanceId = null;

        try {

            sc = connect();

            WMSessionHandle sessionHandle = sc.getSessionHandle();
            PackageAdministration pa = getSharkPackageAdmin(sessionHandle);

            WMEntity entity = null;
            //update package
            if (packageId != null && packageId.trim().length() > 0) {

                // update package
                entity = pa.updatePackage(sessionHandle, packageId, processDefinitionData);

            } else {
                entity = pa.uploadPackage(sessionHandle, processDefinitionData);
            }
            pa.synchronizeXPDLCache(sessionHandle);

            if (entity != null) {
                instanceId = entity.getId();
            }
            
            WorkflowUtil.writeRequestCache("xpdlCurrentVersion_" + packageId, null);
        } catch (PackageInvalid ex) {
            String errors = ex.getXPDLValidationErrors();
            if (errors != null) {
                errors = errors.replaceAll("<html>|</html>", "");
                errors = errors.replaceAll("<br>", "\r\n");
            }
            LogUtil.error(getClass().getName(), ex, errors);
            throw new DesignInvalidException(errors, ex);
        } catch (Exception ex) {

            LogUtil.error(getClass().getName(), ex, "");
            throw new RuntimeException(ex);
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return instanceId;
    }

    /**
     * Reads package ID from XPDL definition
     * @param processDefinitionData
     * @return
     */
    public String getPackageIdFromDefinition(byte[] processDefinitionData) {
        try {
            String xpdl = new String(processDefinitionData, "UTF-8");
            // Shark's XMLUtil.getIdFromFile parses with a plain, entity-resolving Xerces parser. A
            // legitimate XPDL package carries no DOCTYPE, so reject one here (in the prolog) to close
            // XXE/SSRF/entity-expansion before the untrusted definition reaches that parser.
            if (hasDoctypeInProlog(xpdl)) {
                return "";
            }
            String packageId = XMLUtil.getIdFromFile(xpdl);
            return packageId;
        } catch (Exception e) {
            return "";
        }
    }

    // Rejects a process definition whose prolog carries a DOCTYPE before it reaches Shark's
    // entity-resolving deploy parser. Shared by every untrusted upload entry point.
    private static void rejectDoctypeDefinition(byte[] processDefinitionData) throws Exception {
        if (processDefinitionData == null) {
            return;
        }
        if (hasDoctypeInProlog(new String(processDefinitionData, "UTF-8"))) {
            throw new UnsupportedOperationException("Process definition must not contain a DOCTYPE declaration");
        }
    }

    // True if a <!DOCTYPE declaration appears in the document prolog (where a parser would act on it).
    // Walks the prolog length-independently -- skipping an XML declaration, processing instructions and
    // comments of ANY size -- and stops at the first element start tag. A fixed-size (e.g. 8 KB) window
    // is bypassable: XML permits arbitrarily long comments/PIs before the doctypedecl, so a >window
    // comment pushes <!DOCTYPE past the window yet still into the prolog the parser acts on. Scanning
    // only up to the root element (rather than the whole string) also avoids a false positive from the
    // literal "<!DOCTYPE" appearing inside element content/CDATA of a legitimate definition.
    private static boolean hasDoctypeInProlog(String xml) {
        if (xml == null) {
            return false;
        }
        int i = 0;
        int n = xml.length();
        // optional BOM
        if (n > 0 && xml.charAt(0) == '﻿') {
            i = 1;
        }
        while (i < n) {
            char c = xml.charAt(i);
            // U+0085 (NEL) and U+2028 (LS) are XML 1.1 line-end chars an XML 1.1 parser normalises to LF
            // before parsing; Character.isWhitespace treats them as non-whitespace, so skip them here too,
            // or a DOCTYPE placed after one would be missed yet still reach an XML 1.1-capable parser.
            if (Character.isWhitespace(c) || c == '\u0085' || c == '\u2028') {
                i++;
                continue;
            }
            if (c != '<') {
                // malformed prolog; let the parser decide -- no doctype seen before here
                return false;
            }
            if (xml.startsWith("<!--", i)) {
                int end = xml.indexOf("-->", i + 4);
                if (end < 0) {
                    return false; // unterminated comment; parser will reject
                }
                i = end + 3;
                continue;
            }
            if (xml.startsWith("<?", i)) {
                int end = xml.indexOf("?>", i + 2);
                if (end < 0) {
                    return false;
                }
                i = end + 2;
                continue;
            }
            if (regionMatchesIgnoreCase(xml, i, "<!DOCTYPE")) {
                return true;
            }
            // Any other token that starts an element (or an unexpected construct) ends the prolog.
            return false;
        }
        return false;
    }

    private static boolean regionMatchesIgnoreCase(String s, int offset, String token) {
        return s.regionMatches(true, offset, token, 0, token.length());
    }
    
    /**
     * Deletes a specific package version together with its process instances.
     * @param packageId
     * @param version
     */
    public void processDeleteAndUnloadVersion(String packageId, String version) {

        SharkConnection sc = null;

        try {

            sc = connect();

            // delete process instances
            LogUtil.debug(getClass().getName(), "Terminating and Deleting running processes for " + packageId + " version " + version);
            Shark shark = Shark.getInstance();
            ExecutionAdministration ea = shark.getExecutionAdministration();
            WAPI wapi = shark.getWAPIConnection();
            WfProcessIterator wpi = sc.get_iterator_process();
            ProcessFilterBuilder fb = shark.getProcessFilterBuilder();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            WMFilter filter1 = fb.addPackageIdEquals(sessionHandle, packageId);
            WMFilter filter2 = fb.addVersionEquals(sessionHandle, version);
            WMFilter filter = fb.and(sessionHandle, filter1, filter2);
            wpi.set_query_expression(fb.toIteratorExpression(sessionHandle, filter));
            WfProcess[] procs = wpi.get_next_n_sequence(0);
            for (int i = 0; i < procs.length; i++) {
                String instanceId = procs[i].key();
                try {
                    if (procs[i].state().startsWith(SharkConstants.STATEPREFIX_OPEN)) {
                        wapi.terminateProcessInstance(sessionHandle, instanceId);
                        LogUtil.debug(getClass().getName(), " -- Terminated open process " + instanceId);
                    }
                    ea.deleteProcesses(sessionHandle, new String[]{instanceId});
                    LogUtil.debug(getClass().getName(), " -- Deleted process " + instanceId);
                } catch (Exception e) {
                    LogUtil.debug(getClass().getName(), " -- Could not delete process " + instanceId + ": " + e.toString());
                }
            }

            // unload
            PackageAdministration pa = getSharkPackageAdmin(sessionHandle);
            pa.closePackage(sessionHandle, packageId, version);



        } catch (Exception ex) {
            if (!ex.getMessage().contains("does not exist")) { //ignore package not exist
                LogUtil.error(getClass().getName(), ex, "");
            }
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }

    /**
     * Deletes all versions for a package together with its associated process instances.
     * @param packageId
     */
    public void processDeleteAndUnload(String packageId) {

        SharkConnection sc = null;

        try {

            sc = connect();

            // delete process instances
            LogUtil.info(getClass().getName(), "Deleting all running processes for " + packageId);
            Shark shark = Shark.getInstance();
            ExecutionAdministration ea = shark.getExecutionAdministration();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            PackageAdministration pa = getSharkPackageAdmin(sessionHandle);
            WAPI wapi = shark.getWAPIConnection();
            WfProcessIterator wpi = sc.get_iterator_process();
            ProcessFilterBuilder fb = shark.getProcessFilterBuilder();
            WMFilter filter = fb.addPackageIdEquals(sessionHandle, packageId);
            wpi.set_query_expression(fb.toIteratorExpression(sessionHandle, filter));
            WfProcess[] procs = wpi.get_next_n_sequence(0);
            for (int i = 0; i < procs.length; i++) {
                String instanceId = procs[i].key();
                if (procs[i].state().startsWith(SharkConstants.STATEPREFIX_OPEN)) {
                    wapi.terminateProcessInstance(sessionHandle, instanceId);
                    LogUtil.info(getClass().getName(), " -- Terminated open process " + instanceId);
                }
                ea.deleteProcesses(sessionHandle, new String[]{instanceId});
                LogUtil.info(getClass().getName(), " -- Deleted process " + instanceId);
            }

            // unload
            pa.closeAllPackagesForId(sessionHandle, packageId);



        } catch (Exception ex) {
            if (!ex.getMessage().contains("does not exist")) { //ignore package not exist
                LogUtil.error(getClass().getName(), ex, "");
            }
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }
    
    /*--- Process and activity monitoring information methods ---*/
    /**
     * Returns a list of running processes, filtered by optional parameter values.
     * @param packageId
     * @param processId
     * @param processName
     * @param version
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @return
     */
    @Override
    public Collection<WorkflowProcess> getRunningProcessList(String packageId, String processId, String processName, String version, String sort, Boolean desc, Integer start, Integer rows) {
        return getRunningProcessList(packageId, processId, processName, version, null, null, sort, desc, start, rows);
    }

    /**
     * Returns a list of running processes, filtered by optional parameter values.
     * @param packageId
     * @param processId
     * @param processName
     * @param version
     * @param recordId
     * @param requester
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @return
     */
    public Collection<WorkflowProcess> getRunningProcessList(String packageId, String processId, String processName, String version, String recordId, String requester, String sort, Boolean desc, Integer start, Integer rows) {
        return workflowAssignmentDao.getProcesses(packageId, null, processId, processName, version, recordId, requester, "open", sort, desc, start, rows);
    }

    /**
     * Returns the number of running processes, filtered by optional parameter values.
     * @param packageId
     * @param processId
     * @param processName
     * @param version
     * @return
     */
    public int getRunningProcessSize(String packageId, String processId, String processName, String version) {
        return getRunningProcessSize(packageId, processId, processName, version, null, null);
    }
    
    /**
     * Returns the number of running processes, filtered by optional parameter values.
     * @param packageId
     * @param processId
     * @param processName
     * @param version
     * @param recordId
     * @param requester
     * @return
     */
    public int getRunningProcessSize(String packageId, String processId, String processName, String version, String recordId, String requester) {
        return ((Long) workflowAssignmentDao.getProcessesSize(packageId, null, processId, processName, version, recordId, requester, "open")).intValue();
    }

    /**
     * Returns a list of completed processes, filtered by optional parameter values.
     * @param packageId
     * @param processId
     * @param processName
     * @param version
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @return
     */
    public Collection<WorkflowProcess> getCompletedProcessList(String packageId, String processId, String processName, String version, String sort, Boolean desc, Integer start, Integer rows) {
        return getCompletedProcessList(packageId, processId, processName, version, null, null, sort, desc, start, rows);
    }
    
    /**
     * Returns a list of completed processes, filtered by optional parameter values.
     * @param packageId
     * @param processId
     * @param processName
     * @param version
     * @param recordId
     * @param requester
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @return
     */
    public Collection<WorkflowProcess> getCompletedProcessList(String packageId, String processId, String processName, String version, String recordId, String requester, String sort, Boolean desc, Integer start, Integer rows) {
        return workflowAssignmentDao.getProcesses(packageId, null, processId, processName, version, recordId, requester, "closed", sort, desc, start, rows);
    }

    /**
     * Returns the number of completed processes, filtered by optional parameter values.
     * @param packageId
     * @param processId
     * @param processName
     * @param version
     * @return
     */
    public int getCompletedProcessSize(String packageId, String processId, String processName, String version) {
        return getCompletedProcessSize(packageId, processId, processName, version, null, null);
    }
    
    /**
     * Returns the number of completed processes, filtered by optional parameter values.
     * @param packageId
     * @param processId
     * @param processName
     * @param version
     * @param recordId
     * @param requester
     * @return
     */
    public int getCompletedProcessSize(String packageId, String processId, String processName, String version, String recordId, String requester) {
        return ((Long) workflowAssignmentDao.getProcessesSize(packageId, null, processId, processName, version, recordId, requester, "closed")).intValue();
    }

    /**
     * Returns a running process by process instance ID.
     * @param processId
     * @return
     */
    public WorkflowProcess getRunningProcessById(String processId) {

        SharkConnection sc = null;
        WorkflowProcess workflowProcess = new WorkflowProcess();
        try {
            if (processId == null || processId.trim().length() == 0) {
                return null;
            }

            sc = connect();

            Shark shark = Shark.getInstance();
            WfProcessIterator pi = sc.get_iterator_process();
            ProcessFilterBuilder pieb = shark.getProcessFilterBuilder();
            WMSessionHandle sessionHandle = sc.getSessionHandle();

            WMFilter filter = new WMFilter();

            if (processId != null && processId.trim().length() > 0) {
                filter = pieb.addIdEquals(sessionHandle, processId);
            }

            pi.set_query_expression(pieb.toIteratorExpression(sessionHandle, filter));
            WfProcess[] wfProcessList = pi.get_next_n_sequence(0);

            if (wfProcessList.length > 0) {
                WfProcess wfProcess = wfProcessList[0];
                WfProcessMgr manager = wfProcess.manager();

                workflowProcess.setId(manager.name());
                workflowProcess.setInstanceId(wfProcess.key());
                workflowProcess.setName(wfProcess.name());
                workflowProcess.setState(wfProcess.state());
                workflowProcess.setPackageId(MiscUtilities.getProcessMgrPkgId(manager.name()));
                workflowProcess.setVersion(manager.version());
                workflowProcess.setRequesterId(getUserByProcessIdAndActivityDefId(workflowProcess.getId(), workflowProcess.getInstanceId(), WorkflowUtil.ACTIVITY_DEF_ID_RUN_PROCESS));
                
                // check for hash variable
                if (WorkflowUtil.containsHashVariable(workflowProcess.getName())) {
                    WorkflowAssignment ass = new WorkflowAssignment();
                    ass.setProcessId(workflowProcess.getInstanceId());
                    ass.setProcessDefId(workflowProcess.getId());
                    ass.setProcessName(workflowProcess.getName());
                    ass.setProcessVersion(workflowProcess.getVersion());
                    ass.setProcessRequesterId(workflowProcess.getRequesterId());
                    
                    workflowProcess.setName(WorkflowUtil.processVariable(workflowProcess.getName(), null, ass));
                }
            } else {
                //fallback to completed process
                WorkflowProcess completedWorkflowProcess = workflowAssignmentDao.getProcessHistoryById(processId);
                if (completedWorkflowProcess != null) {
                    workflowProcess = completedWorkflowProcess;
                }
            }


        } catch (Exception ex) {

            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return workflowProcess;
    }
    
    /**
     * Returns a processDefId of a running process by process instance ID.
     * @param processId
     * @return
     */
    public String getProcessDefId(String processId) {

        SharkConnection sc = null;
        WorkflowProcess workflowProcess = new WorkflowProcess();
        try {
            if (processId == null || processId.trim().length() == 0) {
                return null;
            }

            sc = connect();

            Shark shark = Shark.getInstance();
            WfProcessIterator pi = sc.get_iterator_process();
            ProcessFilterBuilder pieb = shark.getProcessFilterBuilder();
            WMSessionHandle sessionHandle = sc.getSessionHandle();

            WMFilter filter = new WMFilter();

            if (processId != null && processId.trim().length() > 0) {
                filter = pieb.addIdEquals(sessionHandle, processId);
            }

            pi.set_query_expression(pieb.toIteratorExpression(sessionHandle, filter));
            WfProcess[] wfProcessList = pi.get_next_n_sequence(0);

            if (wfProcessList.length > 0) {
                WfProcess wfProcess = wfProcessList[0];
                WfProcessMgr manager = wfProcess.manager();

                return manager.name();
            }
        } catch (Exception ex) {

            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return null;
    }

    /**
     * Returns a list of running or completed activities for a process instance ID.
     * @param processId
     * @param start
     * @param rows
     * @param sort
     * @param desc
     * @return
     */
    public Collection<WorkflowActivity> getActivityList(String processId, Integer start, Integer rows, String sort, Boolean desc) {

        SharkConnection sc = null;
        List<WorkflowActivity> activityList = new ArrayList<>();

        int activitySize = 0;

        try {
            activitySize = internalGetActivitySize(processId);
            if (activitySize == 0) {
                WorkflowProcess p = workflowAssignmentDao.getProcessHistoryById(processId);
                if (p != null) {
                    return workflowAssignmentDao.getActivityHistories(processId, null, null, sort, desc, start, rows);
                }
            }

            sc = connect();

            Shark shark = Shark.getInstance();
            WfActivityIterator ai = sc.get_iterator_activity();
            ActivityFilterBuilder aieb = shark.getActivityFilterBuilder();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            AdminMisc admin = shark.getAdminMisc();

            WMFilter filter = new WMFilter();

            if (processId != null && processId.trim().length() > 0) {
                filter = aieb.addProcessIdEquals(sessionHandle, processId);
            }

            if (sort != null && sort.trim().length() > 0) {
                if (desc == null) {
                    desc = false;
                }
                switch (sort) {
                    case "id":
                        filter = aieb.setOrderById(sessionHandle, filter, !desc);
                        break;
                    case "name":
                        filter = aieb.setOrderByName(sessionHandle, filter, !desc);
                        break;
                    default:
                        filter = aieb.setOrderByActivatedTime(sessionHandle, filter, !desc);
                        break;
                }
            }

            if (start == null) {
                start = 0;
            }

            if (rows == null) {
                rows = 10;
            }

            filter = aieb.setStartPosition(sessionHandle, filter, start);
            if ((start + rows) <= activitySize) {
                filter = aieb.setLimit(sessionHandle, filter, rows);
            } else {
                filter = aieb.setLimit(sessionHandle, filter, (activitySize - start));
            }

            ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
            WfActivity[] wfActivityList = ai.get_next_n_sequence(0);

            for (int i = 0; i < wfActivityList.length; ++i) {
                WfActivity wfActivity = wfActivityList[i];
                WorkflowActivity workflowActivity = getActivityById(wfActivity.key());

                WorkflowActivity trackWflowActivity = getRunningActivityInfo(sc, wfActivity, false);
                if (trackWflowActivity != null) {
                    workflowActivity.setCreatedTime(trackWflowActivity.getCreatedTime());
                }

                activityList.add(workflowActivity);
            }

            // if "state" is the sort field, sort it after the query
            if ("state".equals(sort)) {
                Comparator<WorkflowActivity> comparator = Comparator.comparing(WorkflowActivity::getState);
                activityList.sort(desc ? comparator.reversed() : comparator);
            }

        } catch (Exception ex) {

            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return activityList;
    }

    /**
     * Returns the number of running or completed activities for a process instance ID.
     * @param processId
     * @return
     */
    public int getActivitySize(String processId) {
        int size = internalGetActivitySize(processId);
        
        //fallback for completed process
        if (size == 0) {
            WorkflowProcess p = workflowAssignmentDao.getProcessHistoryById(processId);
            if (p != null) {
                return ((Long)workflowAssignmentDao.getActivityHistoriesSize(processId, null, null)).intValue();
            }
        }
        
        return size;
    }
    
    protected int internalGetActivitySize(String processId) {
        SharkConnection sc = null;
        int size = 0;
        try {

            sc = connect();

            Shark shark = Shark.getInstance();
            WfActivityIterator ai = sc.get_iterator_activity();
            ActivityFilterBuilder aieb = shark.getActivityFilterBuilder();
            WMSessionHandle sessionHandle = sc.getSessionHandle();

            WMFilter filter = new WMFilter();

            if (processId != null && processId.trim().length() > 0) {
                filter = aieb.addProcessIdEquals(sessionHandle, processId);
            }

            ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
            size = ai.how_many();


        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        
        return size;
    }

    /**
     * Returns an activity instance based on the activity instance ID.
     * @param activityId
     * @return
     */
    public WorkflowActivity getActivityById(String activityId) {
        // Security (C4): reject SQL string-literal breakout chars in the activity id before it is
        // concatenated into the Shark filter via addIdEquals; covers all callers (e.g. getAppDefinitionForWorkflowActivity).
        if (isUnsafeWorkflowId(activityId)) {
            return null;
        }

        SharkConnection sc = null;
        WorkflowActivity workflowActivity = new WorkflowActivity();
        try {
            if (activityId == null || activityId.trim().length() == 0) {
                return null;
            }

            sc = connect();

            Shark shark = Shark.getInstance();
            AdminMisc admin = shark.getAdminMisc();
            WfActivityIterator ai = sc.get_iterator_activity();
            ActivityFilterBuilder aieb = shark.getActivityFilterBuilder();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            XPDLBrowser xpdl = shark.getXPDLBrowser();

            WMFilter filter = new WMFilter();

            if (activityId != null && activityId.trim().length() > 0) {
                filter = aieb.addIdEquals(sessionHandle, activityId);
            }

            ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
            WfActivity[] wfActivityList = ai.get_next_n_sequence(0);

            if (wfActivityList.length > 0) {
                WfActivity wfActivity = wfActivityList[0];

                workflowActivity.setId(wfActivity.key());
                WMEntity entity = admin.getActivityDefinitionInfo(sessionHandle, wfActivity.container().key(), wfActivity.key());
                workflowActivity.setActivityDefId(entity.getId());

                WfProcess process = wfActivity.container();
                WfProcessMgr manager = process.manager();

                workflowActivity.setName(wfActivity.name());
                workflowActivity.setState(wfActivity.state());
                workflowActivity.setProcessDefId(wfActivity.container().manager().name());
                workflowActivity.setProcessId(wfActivity.container().key());
                workflowActivity.setProcessName(wfActivity.container().name());
                workflowActivity.setProcessVersion(manager.version());
                workflowActivity.setPriority(String.valueOf(wfActivity.priority()));
                workflowActivity.setProcessStatus(process.state());
                
                workflowActivity.setType(WorkflowActivity.TYPE_NORMAL);
                //check activity type
                WMEntityIterator activityEntityIterator = xpdl.listEntities(sessionHandle, entity, null, true);
                while (activityEntityIterator.hasNext()) {
                    WMEntity actEnt = (WMEntity) activityEntityIterator.next();
                    if (actEnt.getType().equalsIgnoreCase("tool")) {
                        workflowActivity.setType(WorkflowActivity.TYPE_TOOL);
                        break;
                    } else if (actEnt.getType().equalsIgnoreCase("route")) {
                        workflowActivity.setType(WorkflowActivity.TYPE_ROUTE);
                        break;
                    } else if (actEnt.getType().equalsIgnoreCase("subflow")) {
                        workflowActivity.setType(WorkflowActivity.TYPE_SUBFLOW);
                        workflowActivity.setPerformer(actEnt.getId());
                        break;
                    }
                }
                
                // check for hash variable
                if (WorkflowUtil.containsHashVariable(workflowActivity.getName()) || WorkflowUtil.containsHashVariable(workflowActivity.getProcessName())) {
                    WorkflowAssignment ass = new WorkflowAssignment();
                    ass.setProcessId(workflowActivity.getProcessId());
                    ass.setProcessDefId(workflowActivity.getProcessDefId());
                    ass.setProcessName(workflowActivity.getProcessName());
                    ass.setProcessVersion(workflowActivity.getProcessVersion());
                    ass.setProcessRequesterId(getUserByProcessIdAndActivityDefId(workflowActivity.getProcessDefId(), workflowActivity.getProcessId(), WorkflowUtil.ACTIVITY_DEF_ID_RUN_PROCESS));
                    ass.setDescription(workflowActivity.getDescription());
                    ass.setActivityId(activityId);
                    ass.setActivityName(workflowActivity.getName());
                    ass.setActivityDefId(workflowActivity.getActivityDefId());
                    ass.setAssigneeId(workflowActivity.getPerformer());

                    ass.setProcessVariableList(new ArrayList(getProcessVariableList(workflowActivity.getProcessId())));
                    //process activity name variable
                    workflowActivity.setName(WorkflowUtil.processVariable(workflowActivity.getName(), null, ass));
                    workflowActivity.setProcessName(WorkflowUtil.processVariable(workflowActivity.getProcessName(), null, ass));
                }
            } else {
                //fallback to completed process activity
                WorkflowActivity temp = workflowAssignmentDao.getActivityHistoryById(activityId);
                if (temp != null) {
                    workflowActivity = temp;
                }
            }

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return workflowActivity;
    }
    
    /**
     * Returns latest activity instance based on the process instance ID and activity definition id.
     * @param processId
     * @param actDefId
     * @return 
     */
    public WorkflowActivity getActivityByProcess(String processId, String actDefId) {
        
        SharkConnection sc = null;
        WorkflowActivity workflowActivity = new WorkflowActivity();
        try {
            if (processId == null || processId.isEmpty() || actDefId == null || actDefId.isEmpty()) {
                return null;
            }

            sc = connect();

            Shark shark = Shark.getInstance();
            AdminMisc admin = shark.getAdminMisc();
            WfActivityIterator ai = sc.get_iterator_activity();
            ActivityFilterBuilder aieb = shark.getActivityFilterBuilder();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            XPDLBrowser xpdl = shark.getXPDLBrowser();

            WMFilter filter1 = aieb.addProcessIdEquals(sessionHandle, processId);
            WMFilter filter2 = aieb.addDefinitionIdEquals(sessionHandle, actDefId);
            WMFilter filter = aieb.and(sessionHandle, filter1, filter2);
            filter = aieb.setOrderByActivatedTime(sessionHandle, filter, false);
            filter = aieb.setLimit(sessionHandle, filter, 1);

            ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
            WfActivity[] wfActivityList = ai.get_next_n_sequence(0);

            if (wfActivityList.length > 0) {
                WfActivity wfActivity = wfActivityList[0];

                workflowActivity.setId(wfActivity.key());
                WMEntity entity = admin.getActivityDefinitionInfo(sessionHandle, wfActivity.container().key(), wfActivity.key());
                workflowActivity.setActivityDefId(entity.getId());

                WfProcess process = wfActivity.container();
                WfProcessMgr manager = process.manager();

                workflowActivity.setName(wfActivity.name());
                workflowActivity.setState(wfActivity.state());
                workflowActivity.setProcessDefId(wfActivity.container().manager().name());
                workflowActivity.setProcessId(wfActivity.container().key());
                workflowActivity.setProcessName(wfActivity.container().name());
                workflowActivity.setProcessVersion(manager.version());
                workflowActivity.setPriority(String.valueOf(wfActivity.priority()));
                workflowActivity.setProcessStatus(process.state());
                
                workflowActivity.setType(WorkflowActivity.TYPE_NORMAL);
                //check activity type
                WMEntityIterator activityEntityIterator = xpdl.listEntities(sessionHandle, entity, null, true);
                while (activityEntityIterator.hasNext()) {
                    WMEntity actEnt = (WMEntity) activityEntityIterator.next();
                    if (actEnt.getType().equalsIgnoreCase("tool")) {
                        workflowActivity.setType(WorkflowActivity.TYPE_TOOL);
                        break;
                    } else if (actEnt.getType().equalsIgnoreCase("route")) {
                        workflowActivity.setType(WorkflowActivity.TYPE_ROUTE);
                        break;
                    } else if (actEnt.getType().equalsIgnoreCase("subflow")) {
                        workflowActivity.setType(WorkflowActivity.TYPE_SUBFLOW);
                        workflowActivity.setPerformer(actEnt.getId());
                        break;
                    }
                }
                
                // check for hash variable
                if (WorkflowUtil.containsHashVariable(workflowActivity.getName()) || WorkflowUtil.containsHashVariable(workflowActivity.getProcessName())) {
                    WorkflowAssignment ass = new WorkflowAssignment();
                    ass.setProcessId(workflowActivity.getProcessId());
                    ass.setProcessDefId(workflowActivity.getProcessDefId());
                    ass.setProcessName(workflowActivity.getProcessName());
                    ass.setProcessVersion(workflowActivity.getProcessVersion());
                    ass.setProcessRequesterId(getUserByProcessIdAndActivityDefId(workflowActivity.getProcessDefId(), workflowActivity.getProcessId(), WorkflowUtil.ACTIVITY_DEF_ID_RUN_PROCESS));
                    ass.setDescription(workflowActivity.getDescription());
                    ass.setActivityId(workflowActivity.getId());
                    ass.setActivityName(workflowActivity.getName());
                    ass.setActivityDefId(workflowActivity.getActivityDefId());
                    ass.setAssigneeId(workflowActivity.getPerformer());

                    ass.setProcessVariableList(new ArrayList(getProcessVariableList(workflowActivity.getProcessId())));
                    //process activity name variable
                    workflowActivity.setName(WorkflowUtil.processVariable(workflowActivity.getName(), null, ass));
                    workflowActivity.setProcessName(WorkflowUtil.processVariable(workflowActivity.getProcessName(), null, ass));
                }
            }

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return workflowActivity;
    }

    /**
     * Returns the variable value based on a process instance ID.
     * @param processInstanceId
     * @param variableId
     * @return
     */
    public String getProcessVariable(String processInstanceId, String variableId) {

        SharkConnection sc = null;

        try {
            if (processInstanceId == null || processInstanceId.trim().length() == 0) {
                return null;
            }

            sc = connect();

            WfProcess wfProcess = sc.getProcess(processInstanceId);

            if (wfProcess != null) {
                Map varMap = wfProcess.process_context();
                LogUtil.debug(getClass().getName(), "varMap: " + varMap);

                if (!varMap.isEmpty()) {
                    return String.valueOf(varMap.get(variableId));
                }
            }
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }

        return null;
    }

    /**
     * Returns a list of workflow variables for the specified activity instance ID (for any user)
     * @param activityId
     * @return
     */
    public Collection<WorkflowVariable> getActivityVariableList(String activityId) {
        // Security (C4): reject SQL breakout chars in the activity id (concatenated into the Shark filter).
        if (isUnsafeWorkflowId(activityId)) {
            return new ArrayList<WorkflowVariable>();
        }
        Collection<WorkflowVariable> variableList = new ArrayList<WorkflowVariable>();

        SharkConnection sc = null;

        try {

            sc = connect();

            WfActivityIterator ai = sc.get_iterator_activity();
            Shark shark = Shark.getInstance();
            ActivityFilterBuilder aieb = shark.getActivityFilterBuilder();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            WMFilter filter = aieb.addIdEquals(sessionHandle, activityId);
            ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
            WfActivity[] acts = ai.get_next_n_sequence(0);

            if (acts.length > 0) {
                Map varMap = acts[0].process_context();
                LogUtil.debug(getClass().getName(), "varMap: " + varMap);
                for (Iterator i = varMap.keySet().iterator(); i.hasNext();) {
                    String key = (String) i.next();
                    Object val = varMap.get(key);
                    WorkflowVariable wv = new WorkflowVariable();
                    wv.setId(key);
                    wv.setName(key);
                    wv.setVal(val);
                    variableList.add(wv);
                }
            } else {
                //fallback to completed process activity
                WorkflowActivity act =  workflowAssignmentDao.getActivityHistoryById(activityId);
                if (act != null) {
                    variableList = act.getVariableList();
                }
            }
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return variableList;
    }

    /**
     * Returns a list of workflow variables for the specified process instance ID (for any user)
     * @param processId
     * @return
     */
    public Collection<WorkflowVariable> getProcessVariableList(String processId) {
        Collection<WorkflowVariable> variableList = new ArrayList<WorkflowVariable>();

        SharkConnection sc = null;

        try {

            sc = connect();

            WfProcess wfProcess = sc.getProcess(processId);

            if (wfProcess != null) {
                Map varMap = wfProcess.process_context();
                LogUtil.debug(getClass().getName(), "varMap: " + varMap);
                for (Iterator i = varMap.keySet().iterator(); i.hasNext();) {
                    String key = (String) i.next();
                    Object val = varMap.get(key);
                    WorkflowVariable wv = new WorkflowVariable();
                    wv.setId(key);
                    wv.setName(key);
                    wv.setVal(val);
                    variableList.add(wv);
                }
            } else {
                //fallback to completed process
                WorkflowProcess process =  workflowAssignmentDao.getProcessHistoryById(processId);
                if (process != null) {
                    variableList = process.getVariableList();
                }
            }

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return variableList;
    }

    /**
     * Gets the service level for a specific process instance ID.
     * @param processInstanceId
     * @return
     */
    public double getServiceLevelMonitorForRunningProcess(String processInstanceId) {
        WorkflowProcess process = getRunningProcessInfo(processInstanceId);
        if (process == null) {
            return -1;
        }
        return getServiceLevelValue(process.getStartedTime(), process.getFinishTime(), process.getDue());
    }

    /**
     * Gets the service level for a specific activity instance ID.
     * @param activityInstanceId
     * @return
     */
    public double getServiceLevelMonitorForRunningActivity(String activityInstanceId) {
        WorkflowActivity activity = getRunningActivityInfo(activityInstanceId);
        if (activity == null) {
            return -1;
        }
        return getServiceLevelValue(activity.getCreatedTime(), activity.getFinishTime(), activity.getDue());
    }

    /**
     * Returns process monitoring info (eg date creation, due dates, etc) for a process instance ID.
     * @param processInstanceId
     * @return
     */
    public WorkflowProcess getRunningProcessInfo(String processInstanceId) {

        SharkConnection sc = null;

        try {
            if (processInstanceId == null || processInstanceId.trim().length() == 0) {
                return null;
            }

            sc = connect();

            WMSessionHandle sessionHandle = sc.getSessionHandle();
            Shark shark = Shark.getInstance();

            WfProcessIterator pi = sc.get_iterator_process();
            ProcessFilterBuilder pfb = shark.getProcessFilterBuilder();

            XPDLBrowser xpdl = shark.getXPDLBrowser();

            WMFilter filter = new WMFilter();

            if (processInstanceId != null && processInstanceId.trim().length() > 0) {
                filter = pfb.addIdEquals(sessionHandle, processInstanceId);
            }

            pi.set_query_expression(pfb.toIteratorExpression(sessionHandle, filter));
            WfProcess[] wfProcessArray = pi.get_next_n_sequence(0);
            WorkflowProcess wfProcess = new WorkflowProcess();

            if (wfProcessArray != null && wfProcessArray.length > 0) {

                double limit = -1;

                //get process limit
                AdminMisc admin = shark.getAdminMisc();
                WMEntity processLimitEnt = admin.getProcessDefinitionInfo(sessionHandle, processInstanceId);


                filter = new WMFilter();
                filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
                filter.setAttributeName("Type");
                filter.setFilterString("ProcessHeader");

                WMEntityIterator processLimitEntityIterator = xpdl.listEntities(sessionHandle, processLimitEnt, filter, true);
                WMEntity[] processLimitEntityList = null;
                if (processLimitEntityIterator != null) {
                    processLimitEntityList = processLimitEntityIterator.getArray();
                }

                if (processLimitEntityList != null) {
                    WMEntity processLimitEntity = processLimitEntityList[0];

                    filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
                    filter.setAttributeName("Name");
                    filter.setFilterString("Limit");

                    WMAttributeIterator procAttributeIterator = xpdl.listAttributes(sessionHandle, processLimitEntity, filter, true);
                    WMAttribute[] procAttributeList = null;
                    if (procAttributeIterator != null) {
                        procAttributeList = procAttributeIterator.getArray();
                    }

                    if (procAttributeList != null && procAttributeList[0].getValue() != null && !procAttributeList[0].getValue().equals("")) {
                        try {
                            limit = Double.parseDouble((String) procAttributeList[0].getValue());
                        } catch (Exception e) {}
                    }
                }

                String durationUnit = "";
                if (limit != -1) {
                    //get duration unit
                    filter = new WMFilter();
                    filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
                    filter.setAttributeName("Type");
                    filter.setFilterString("ProcessHeader");

                    WMEntity processDurationEnt = admin.getProcessDefinitionInfo(sessionHandle, processInstanceId);
                    WMEntityIterator processDurationEntityIterator = xpdl.listEntities(sessionHandle, processDurationEnt, filter, true);
                    WMEntity[] processDurationEntityList = null;
                    if (processDurationEntityIterator != null) {
                        processDurationEntityList = processDurationEntityIterator.getArray();
                    }

                    if (processDurationEntityList != null) {
                        WMEntity entity = processDurationEntityList[0];

                        filter = new WMFilter();
                        filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
                        filter.setAttributeName("Name");
                        filter.setFilterString("DurationUnit");

                        WMAttributeIterator procAttributeIterator = xpdl.listAttributes(sessionHandle, entity, filter, true);
                        WMAttribute[] procAttributeList = null;
                        if (procAttributeIterator != null) {
                            procAttributeList = procAttributeIterator.getArray();
                        }

                        if (procAttributeList != null) {
                            durationUnit = (String) procAttributeList[0].getValue();
                        }
                    }
                }

                Calendar startedTimeCal = Calendar.getInstance();

                long startedTime = admin.getProcessStartedTime(sessionHandle, processInstanceId);

                startedTimeCal.setTimeInMillis(startedTime);

                wfProcess.setStartedTime(startedTimeCal.getTime());

                if (limit != -1) {
                    if (!durationUnit.equals("")) {
                        long limitInSecond = 0;
                        if (durationUnit.equals("D")) {
                            limitInSecond = Math.round(limit * 24 * 60 * 60);
                            wfProcess.setLimit(limit + " day");
                        } else if (durationUnit.equals("h")) {
                            limitInSecond = Math.round(limit * 60 * 60);
                            wfProcess.setLimit(limit + " hour(s)");
                        } else if (durationUnit.equals("m")) {
                            limitInSecond = Math.round(limit * 60);
                            wfProcess.setLimit(limit + " minute(s)");
                        } else if (durationUnit.equals("s")) {
                            limitInSecond = Math.round(limit);
                            wfProcess.setLimit(limit + " second(s)");
                        }

                        wfProcess.setDue(getDueDateProceedByPlugin(processInstanceId, "", limitInSecond, startedTimeCal.getTime(), startedTimeCal.getTime()));
                    }
                }

                Date currentDate = new Date();

                if (wfProcessArray[0].state().equals(SharkConstants.STATE_CLOSED_COMPLETED)) {
                    Calendar completionCal = Calendar.getInstance();
                    Calendar dueCal = Calendar.getInstance();

                    long finishTime = admin.getProcessFinishTime(sessionHandle, processInstanceId);

                    completionCal.setTimeInMillis(finishTime);
                    wfProcess.setFinishTime(completionCal.getTime());
                    //completion minus due if completion date is after due date, vice versa otherwise
                    if (wfProcess.getDue() != null && wfProcess.getFinishTime().after(wfProcess.getDue())) {
                        dueCal.setTime(wfProcess.getDue());
                        long delayInMilliseconds = completionCal.getTimeInMillis() - dueCal.getTimeInMillis();
                        long delayInSeconds = (long) delayInMilliseconds / 1000;

                        wfProcess.setDelayInSeconds(delayInSeconds);
                        wfProcess.setDelay(convertTimeInSecondsToString(delayInSeconds));
                    }
                } else if (wfProcess.getDue() != null && currentDate.after(wfProcess.getDue())) {
                    long delayInMilliseconds = ((wfProcess != null && wfProcess.getDue() != null) ? currentDate.getTime() - wfProcess.getDue().getTime() : 0);
                    long delayInSeconds = (long) delayInMilliseconds / 1000;

                    wfProcess.setDelayInSeconds(delayInSeconds);
                    wfProcess.setDelay(convertTimeInSecondsToString(delayInSeconds));
                }

                //time taken for completion from date started
                if (wfProcess != null && wfProcess.getFinishTime() != null) {
                    currentDate = wfProcess.getFinishTime();
                }

                long timeTakenInMilliSeconds = (wfProcess != null && wfProcess.getStartedTime() != null) ? currentDate.getTime() - wfProcess.getStartedTime().getTime() : 0;
                long timeTakenInSeconds = (long) timeTakenInMilliSeconds / 1000;

                wfProcess.setTimeConsumingFromDateStartedInSeconds(timeTakenInSeconds);
                wfProcess.setTimeConsumingFromDateStarted(convertTimeInSecondsToString(timeTakenInSeconds));

                //time taken for completion from date created
                timeTakenInMilliSeconds = (wfProcess != null && wfProcess.getCreatedTime() != null) ? currentDate.getTime() - wfProcess.getCreatedTime().getTime() : 0;
                timeTakenInSeconds = (long) timeTakenInMilliSeconds / 1000;

                wfProcess.setTimeConsumingFromDateCreatedInSeconds(timeTakenInSeconds);
                wfProcess.setTimeConsumingFromDateCreated(convertTimeInSecondsToString(timeTakenInSeconds));
            } else {
                //fallback to completed process
                WorkflowProcess temp = workflowAssignmentDao.getProcessHistoryById(processInstanceId);
                if (temp != null) {
                    wfProcess = temp;
                }
            }   

            return wfProcess;
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return null;
    }

    /**
     * Returns activity monitoring info (eg date creation, limit, due (creation + limit), delay and completion) for a process instance ID.
     * @param activityInstanceId
     * @return
     */
    public WorkflowActivity getRunningActivityInfo(String activityInstanceId) {
        SharkConnection sc = null;

        WorkflowActivity wfAct = null;

        try {

            if (activityInstanceId == null || activityInstanceId.trim().length() == 0) {
                return null;
            }

            sc = connect();

            WMSessionHandle sessionHandle = sc.getSessionHandle();
            Shark shark = Shark.getInstance();

            WfActivityIterator ai = sc.get_iterator_activity();
            ActivityFilterBuilder aieb = shark.getActivityFilterBuilder();

            WMFilter filter = new WMFilter();

            if (activityInstanceId != null && activityInstanceId.trim().length() > 0) {
                filter = aieb.addIdEquals(sessionHandle, activityInstanceId);
            }

            ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
            WfActivity[] wfActivityArray = ai.get_next_n_sequence(0);

            if (wfActivityArray.length > 0) {
                //to get participant mapping
                WfActivity wfActivity = wfActivityArray[0];

                wfAct = getRunningActivityInfo(sc, wfActivity, true);
            } else {
                //fallback to completed process activity
                WorkflowActivity temp = workflowAssignmentDao.getActivityHistoryById(activityInstanceId);
                if (temp != null) {
                    wfAct = temp;
                }
            }
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }

        return wfAct;
    }
    
    /**
     * Returns activity monitoring info (eg date creation, limit, due (creation + limit), delay and completion) for a process instance ID.
     * @param activityInstanceId
     * @return
     */
    protected WorkflowActivity getRunningActivityInfo(SharkConnection sc, WfActivity wfActivity, boolean includeAssignees) {

        WorkflowActivity wfAct = new WorkflowActivity();

        try {

            WMSessionHandle sessionHandle = sc.getSessionHandle();
            Shark shark = Shark.getInstance();
            XPDLBrowser xpdl = shark.getXPDLBrowser();

            String activityInstanceId = wfActivity.key();
            WfProcess wfProcess = wfActivity.container();
            WfProcessMgr wfProcessMgr = wfProcess.manager();
            String processInstanceId = wfProcess.key();
            String processDefId = wfProcessMgr.name();

            //get limit
            AdminMisc admin = shark.getAdminMisc();
            WMEntity actEnt = admin.getActivityDefinitionInfo(sessionHandle, processInstanceId, activityInstanceId);

            WMFilter filter = new WMFilter();
            filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
            filter.setAttributeName("Name");
            filter.setFilterString("Limit");

            WMAttributeIterator actAttributeIterator = xpdl.listAttributes(sessionHandle, actEnt, filter, true);
            WMAttribute[] actAttributeList = null;
            if (actAttributeIterator != null) {
                actAttributeList = actAttributeIterator.getArray();
            }

            CustomWfActivityWrapper wrapper = new CustomWfActivityWrapper(sessionHandle, processDefId, processInstanceId, activityInstanceId);
            String usernames = wrapper.getPerformers();
            wfAct.setNameOfAcceptedUser(usernames);  

            if (usernames == null || usernames.isEmpty()) {
                //check is sub flow
                String subflowId = wrapper.getSubflowProcessId();
                if (subflowId != null) {
                    wfAct.setNameOfAcceptedUser(subflowId);
                    wfAct.setType(WorkflowActivity.TYPE_SUBFLOW);
                }
            }
            
            double limit = -1;
            if (actAttributeList != null) {
                if (actAttributeList[0].getValue() != null && !actAttributeList[0].getValue().equals("")) {
                    try {
                        limit = Double.parseDouble((String) actAttributeList[0].getValue());
                    } catch (Exception e) {}
                }
            }

            filter = new WMFilter();
            filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
            filter.setAttributeName("Name");
            filter.setFilterString("Performer");

            actAttributeIterator = xpdl.listAttributes(sessionHandle, actEnt, filter, true);
            actAttributeList = null;
            if (actAttributeIterator != null) {
                actAttributeList = actAttributeIterator.getArray();
            }

            if (actAttributeList != null) {
                String state = wfActivity.state();
                if (state.equals(SharkConstants.STATE_OPEN_NOT_RUNNING_NOT_STARTED)) {
                    wfAct.setStatus("Pending");
                } else if (state.equals(SharkConstants.STATE_CLOSED_COMPLETED)) {
                    wfAct.setStatus("Completed");
                } else if (state.equals(SharkConstants.STATE_CLOSED_ABORTED)) {
                    wfAct.setStatus("Aborted");
                } else {
                    wfAct.setStatus("Accepted");
                }

                wfAct.setPerformer((String) actAttributeList[0].getValue());
            }
            if (includeAssignees) {
                List<String> users = wrapper.getAssignmentResourceIds(sessionHandle, processDefId, processInstanceId, activityInstanceId);
                Collections.sort(users);
                if (users != null) {
                    wfAct.setAssignmentUsers(users.toArray(new String[users.size()]));
                }
            }

            String durationUnit = "";
            if (limit != -1) {
                //get duration unit
                filter = new WMFilter();
                filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
                filter.setAttributeName("Type");
                filter.setFilterString("ProcessHeader");

                WMEntity procEnt = admin.getProcessDefinitionInfo(sessionHandle, processInstanceId);
                WMEntityIterator procEntityIterator = xpdl.listEntities(sessionHandle, procEnt, filter, true);
                WMEntity[] procEntityList = null;
                if (procEntityIterator != null) {
                    procEntityList = procEntityIterator.getArray();
                }

                if (procEntityList != null) {
                    WMEntity ent = procEntityList[0];

                    filter = new WMFilter();
                    filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
                    filter.setAttributeName("Name");
                    filter.setFilterString("DurationUnit");

                    WMAttributeIterator procAttributeIterator = xpdl.listAttributes(sessionHandle, ent, filter, true);
                    WMAttribute[] procAttributeList = null;
                    if (procAttributeIterator != null) {
                        procAttributeList = procAttributeIterator.getArray();
                    }

                    if (procAttributeList != null) {
                        durationUnit = (String) procAttributeList[0].getValue();
                    }
                }
            }

            Calendar calendar = Calendar.getInstance();

            long createdTime = admin.getActivityCreatedTime(sessionHandle, processInstanceId, activityInstanceId);
            long startedTime = admin.getActivityStartedTime(sessionHandle, processInstanceId, activityInstanceId);

            if (startedTime != SharkConstants.UNDEFINED_TIME) {
                calendar.setTimeInMillis(startedTime);
                wfAct.setStartedTime(calendar.getTime());
            }

            calendar.setTimeInMillis(createdTime);
            wfAct.setCreatedTime(calendar.getTime());

            if (limit != -1) {
                if (!durationUnit.equals("")) {
                    if (durationUnit.equals("D")) {
                        wfAct.setLimitInSeconds(Math.round(limit * 24 * 60 * 60));
                        wfAct.setLimit(limit + " day");
                    } else if (durationUnit.equals("h")) {
                        wfAct.setLimitInSeconds(Math.round(limit * 60 * 60));
                        wfAct.setLimit(limit + " hour(s)");
                    } else if (durationUnit.equals("m")) {
                        wfAct.setLimitInSeconds(Math.round(limit * 60));
                        wfAct.setLimit(limit + " minute(s)");
                    } else if (durationUnit.equals("s")) {
                        wfAct.setLimitInSeconds(Math.round(limit));
                        wfAct.setLimit(limit + " second(s)");
                    }
                    wfAct.setDue(getDueDateProceedByPlugin(processInstanceId, activityInstanceId, wfAct.getLimitInSeconds(), wfAct.getCreatedTime(), wfAct.getStartedTime()));
                }
            }

            Date currentDate = new Date();

            if (wfActivity.state().equals(SharkConstants.STATE_CLOSED_COMPLETED)) {
                Calendar completionCal = Calendar.getInstance();
                Calendar dueCal = Calendar.getInstance();

                long finishTime = admin.getActivityFinishTime(sessionHandle, processInstanceId, activityInstanceId);

                completionCal.setTimeInMillis(finishTime);
                wfAct.setFinishTime(completionCal.getTime());
                //completion minus due if completion date is after due date, vice versa otherwise
                if (wfAct.getDue() != null && wfAct.getFinishTime().after(wfAct.getDue())) {
                    dueCal.setTime(wfAct.getDue());
                    long delayInMilliseconds = completionCal.getTimeInMillis() - dueCal.getTimeInMillis();
                    long delayInSeconds = (long) delayInMilliseconds / 1000;

                    //set delay in seconds
                    wfAct.setDelayInSeconds(delayInSeconds);
                    wfAct.setDelay(convertTimeInSecondsToString(delayInSeconds));
                }

                //time taken for completion from date started
                long timeTakenInMilliSeconds = (wfAct != null && wfAct.getFinishTime() != null && wfAct.getStartedTime() != null) ? wfAct.getFinishTime().getTime() - wfAct.getStartedTime().getTime() : 0;
                long timeTakenInSeconds = (long) timeTakenInMilliSeconds / 1000;

                //set time consuming from date started in seconds
                wfAct.setTimeConsumingFromDateStartedInSeconds(timeTakenInSeconds);
                wfAct.setTimeConsumingFromDateStarted(convertTimeInSecondsToString(timeTakenInSeconds));

                //time taken for completion from date created
                timeTakenInMilliSeconds = (wfAct != null && wfAct.getFinishTime() != null && wfAct.getCreatedTime() != null) ? wfAct.getFinishTime().getTime() - wfAct.getCreatedTime().getTime() : 0;
                timeTakenInSeconds = (long) timeTakenInMilliSeconds / 1000;

                //set time consuming from date created in seconds
                wfAct.setTimeConsumingFromDateCreatedInSeconds(timeTakenInSeconds);
                wfAct.setTimeConsumingFromDateCreated(convertTimeInSecondsToString(timeTakenInSeconds));

            } else if (wfAct.getDue() != null && currentDate.after(wfAct.getDue())) {
                long delayInMilliseconds = currentDate.getTime() - wfAct.getDue().getTime();
                long delayInSeconds = (long) delayInMilliseconds / 1000;

                //set delay in seconds
                wfAct.setDelayInSeconds(delayInSeconds);
                wfAct.setDelay(convertTimeInSecondsToString(delayInSeconds));
            }

            short priority = wfActivity.priority();
            wfAct.setPriority(String.valueOf(priority));
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        }
        return wfAct;
    }

    public Map getActivityInstanceByProcessIdAndStatus(String processId, Boolean accepted) {

        SharkConnection sc = null;
        Map processMap = new HashMap();

        try {

            sc = connect();

            WfAssignment[] wItems = sc.getResourceObject().get_sequence_work_item(0);
            if (wItems != null) {
                for (int i = 0; i < wItems.length; ++i) {
                    String tempProcessId = wItems[i].activity().container().manager().name().split("#")[2];
                    if (processId.equals(tempProcessId)) {
                        WfAssignment wfa = wItems[i];
                        boolean acceptedStatus = wfa.get_accepted_status();
                        boolean validItem = ((accepted == null) || (accepted.booleanValue() && acceptedStatus) || (!accepted.booleanValue() && !acceptedStatus));
                        if (validItem) {
                            WfActivity activity = wfa.activity();
                            processMap.put(activity.name(), activity.key());
                        }
                    }
                }
            }



        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return processMap;
    }

//    public Collection<ParticipantDirectory> getNextParticipantInATool(String activityId) {
//        SharkConnection sc = null;
//
//        try {
//
//            sc = connect();
//
//            Shark shark = Shark.getInstance();
//
//            WorkflowActivity wfActivity = getActivityById(activityId);
//
//            AdminMisc adminMisc = shark.getAdminMisc();
//
//            WMSessionHandle sessionHandle = sc.getSessionHandle();
//            XPDLBrowser xpdlBrowser = shark.getXPDLBrowser();
//
//            WMEntity processEntity = adminMisc.getProcessDefinitionInfo(sessionHandle, wfActivity.getProcessId());
//            WMEntity[] activityEntities = (xpdlBrowser.listEntities(sessionHandle, processEntity, null, true)).getArray();
//
//            for (int i = 0; i < activityEntities.length; i++) {
//                WMEntity activityEntity = activityEntities[i];
//                if (wfActivity.getActivityDefId().equals(activityEntity.getActId())) {
//                    WMFilter filter = new WMFilter();
//                    filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
//                    filter.setAttributeName("Name");
//                    filter.setFilterString("Performer");
//
//                    WMAttributeIterator actAttributeIterator = xpdlBrowser.listAttributes(sessionHandle, activityEntity, filter, true);
//                    WMAttribute[] actAttributeList = null;
//
//                    if (actAttributeIterator != null) {
//                        actAttributeList = actAttributeIterator.getArray();
//                    }
//                    if (actAttributeList != null) {
//                        String processDefId = getProcessDefIdByInstanceId(wfActivity.getProcessId());
//                        String participantId = (String) actAttributeList[0].getValue();
//
//                        return participantDirectoryDao.getMappingByParticipantId(processDefId.split("#")[0], processDefId.split("#")[2], Integer.parseInt(processDefId.split("#")[1]), participantId);
//                    }
//                }
//            }
//        } catch (Exception ex) {
//            LogUtil.error(getClass().getName(), ex, "");
//        } finally {
//            try {
//                disconnect(sc);
//            } catch (Exception e) {
//                LogUtil.error(getClass().getName(), e, "");
//            }
//        }
//
//        return null;
//    }

    /*--- Process and activity monitoring update methods ---*/
    /**
     * Set the workflow variable based on an activity instance ID.
     * @param activityInstanceId
     * @param variableId
     * @param variableValue
     */
    public void activityVariable(String activityInstanceId, String variableId, Object variableValue) {

        SharkConnection sc = null;

        try {
            if (activityInstanceId == null || activityInstanceId.trim().length() == 0) {
                return;
            }

            sc = connect();

            Shark shark = Shark.getInstance();
            WfActivityIterator ai = sc.get_iterator_activity();
            ActivityFilterBuilder aieb = shark.getActivityFilterBuilder();
            WMSessionHandle sessionHandle = sc.getSessionHandle();

            WMFilter filter = new WMFilter();

            if (activityInstanceId != null && activityInstanceId.trim().length() > 0) {
                filter = aieb.addIdEquals(sessionHandle, activityInstanceId);
            }

            ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
            WfActivity[] wfActivityList = ai.get_next_n_sequence(0);


            if (wfActivityList.length > 0) {
                WfActivity wfActivity = wfActivityList[0];
                Map var = new HashMap();
                var.put(variableId, variableValue);
                
                setActivityVariables(wfActivity, var);
                
                // clear cache 
                WorkflowUtil.writeRequestCache("processId_" + wfActivity.container().key(), null);
                WorkflowUtil.writeRequestCache("activityId_" + activityInstanceId, null);
            }



        } catch (Exception ex) {
            LogUtil.warn(getClass().getName(), ex.getMessage());
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }
    
    /**
     * Set the workflow variables based on an activity instance ID.
     * @param activityInstanceId
     * @param variables
     */
    public void activityVariables(String activityInstanceId, Map<String, String> variables) {
        
        SharkConnection sc = null;

        try {
            if (activityInstanceId == null || activityInstanceId.trim().length() == 0 || variables == null || variables.isEmpty()) {
                return;
            }

            sc = connect();

            Shark shark = Shark.getInstance();
            WfActivityIterator ai = sc.get_iterator_activity();
            ActivityFilterBuilder aieb = shark.getActivityFilterBuilder();
            WMSessionHandle sessionHandle = sc.getSessionHandle();

            WMFilter filter = new WMFilter();

            if (activityInstanceId != null && activityInstanceId.trim().length() > 0) {
                filter = aieb.addIdEquals(sessionHandle, activityInstanceId);
            }

            ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
            WfActivity[] wfActivityList = ai.get_next_n_sequence(0);

            if (wfActivityList.length > 0) {
                WfActivity wfActivity = wfActivityList[0];
                
                setActivityVariables(wfActivity, variables);
                
                // clear cache 
                WorkflowUtil.writeRequestCache("processId_" + wfActivity.container().key(), null);
                WorkflowUtil.writeRequestCache("activityId_" + activityInstanceId, null);
            }
        } catch (Exception ex) {
            LogUtil.warn(getClass().getName(), ex.getMessage());
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }
    
    private void setActivityVariables(WfActivity wfActivity, Map<String, String> variables) throws Exception {
        Map varMap = wfActivity.container().process_context();
        if (varMap != null && !varMap.isEmpty()) {
            Map<String, String> temp = new HashMap<String, String>();
            for (Object k : varMap.keySet()) {
                String name = k.toString();
                if (variables.containsKey(name)) {
                    temp.put(name, variables.get(name));
                }
            }

            wfActivity.set_result(temp);
        }
    }

    /**
     * Set the workflow variable based on an process instance ID.
     * @param processInstanceId
     * @param variableId
     * @param variableValue
     */
    public void processVariable(String processInstanceId, String variableId, Object variableValue) {
        
        SharkConnection sc = null;

        try {
            if (processInstanceId == null || processInstanceId.trim().length() == 0) {
                return;
            }

            sc = connect();

            Shark shark = Shark.getInstance();
            WfProcessIterator pi = sc.get_iterator_process();
            ProcessFilterBuilder pfb = shark.getProcessFilterBuilder();
            WMSessionHandle sessionHandle = sc.getSessionHandle();

            WMFilter filter = new WMFilter();

            if (processInstanceId != null && processInstanceId.trim().length() > 0) {
                filter = pfb.addIdEquals(sessionHandle, processInstanceId);
            }

            pi.set_query_expression(pfb.toIteratorExpression(sessionHandle, filter));
            WfProcess[] wfProcessList = pi.get_next_n_sequence(0);


            if (wfProcessList.length > 0) {
                WfProcess wfProcess = wfProcessList[0];
                Map processContext = wfProcess.process_context();
                processContext.put(variableId, variableValue);
                wfProcess.set_process_context(processContext);

                //clear cache
                WorkflowUtil.writeRequestCache("processId_" + processInstanceId, null);
            }

        } catch (Exception ex) {
            LogUtil.warn(getClass().getName(), ex.getMessage());
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }
    
    /**
     * Set the workflow variables based on an process instance ID.
     * @param processInstanceId
     * @param variables
     */
    public void processVariables(String processInstanceId, Map<String, String> variables) {
        
        SharkConnection sc = null;

        try {
            if (processInstanceId == null || processInstanceId.trim().length() == 0 || variables == null || variables.isEmpty()) {
                return;
            }

            sc = connect();

            Shark shark = Shark.getInstance();
            WfProcessIterator pi = sc.get_iterator_process();
            ProcessFilterBuilder pfb = shark.getProcessFilterBuilder();
            WMSessionHandle sessionHandle = sc.getSessionHandle();

            WMFilter filter = new WMFilter();

            if (processInstanceId != null && processInstanceId.trim().length() > 0) {
                filter = pfb.addIdEquals(sessionHandle, processInstanceId);
            }

            pi.set_query_expression(pfb.toIteratorExpression(sessionHandle, filter));
            WfProcess[] wfProcessList = pi.get_next_n_sequence(0);


            if (wfProcessList.length > 0) {
                WfProcess wfProcess = wfProcessList[0];
                
                Map processContext = wfProcess.process_context();
                if (processContext != null && !processContext.isEmpty()) {
                    Map<String, String> temp = new HashMap<String, String>();
                    for (Object k : processContext.keySet()) { 
                        String name = k.toString();
                        if (variables.containsKey(name)) { //to ignore non exist variable.
                            temp.put(name, variables.get(name));
                        }
                    }
                    
                    wfProcess.set_process_context(temp);
                }

                //clear cache
                WorkflowUtil.writeRequestCache("processId_" + processInstanceId, null);
            }

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }

    /**
     * Reevaluate assignments for an activity based on an activity instance ID.
     * @param activityInstanceId
     */
    public void reevaluateAssignmentsForActivity(String activityInstanceId) {

        SharkConnection sc = null;

        try {

            sc = connect();

            WMSessionHandle sessionHandle = sc.getSessionHandle();
            Shark shark = Shark.getInstance();
            ExecutionAdministration ea = shark.getExecutionAdministration();

            ActivityFilterBuilder aieb = shark.getActivityFilterBuilder();
            WMFilter filter = aieb.addIdEquals(sessionHandle, activityInstanceId);

            ea.reevaluateAssignmentsWithFiltering(sessionHandle, filter, true);


        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }

    /**
     * Reevaluate assignments for an user
     * @param username
     */
    public void reevaluateAssignmentsForUser(String username) {
        SharkConnection sc = null;

        try {

            sc = connect();

            WMSessionHandle sessionHandle = sc.getSessionHandle();
            Shark shark = Shark.getInstance();
            ExecutionAdministration ea = shark.getExecutionAdministration();

            ActivityFilterBuilder aieb = shark.getActivityFilterBuilder();
            WMFilter filter = aieb.addHasAssignmentForUser(sessionHandle, StringEscapeUtils.escapeSql(username), 0);
            WMFilter filter2 = aieb.addStateEquals(sessionHandle, "open.not_running.not_started");
            WMFilter filter3 = aieb.addStateEquals(sessionHandle, "open.not_running.suspended");
            WMFilter filter4 = aieb.or(sessionHandle, filter2, filter3);
            filter = aieb.and(sessionHandle, filter, filter4);

            ea.reevaluateAssignmentsWithFiltering(sessionHandle, filter, true);


        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }

    /**
     * Reevaluate assignments for a process based on an process instance ID.
     * @param procInstanceId
     */
    public void reevaluateAssignmentsForProcess(String procInstanceId) {

        SharkConnection sc = null;

        try {

            sc = connect();

            WMSessionHandle sessionHandle = sc.getSessionHandle();
            Shark shark = Shark.getInstance();
            ExecutionAdministration ea = shark.getExecutionAdministration();

            ProcessFilterBuilder pieb = shark.getProcessFilterBuilder();
            WMFilter filter = pieb.addIdEquals(sessionHandle, procInstanceId);

            ea.reevaluateAssignmentsWithFiltering(sessionHandle, filter, true);


        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }

    /**
     * Reevaluate assignments for an array of processes based on the process instance IDs.
     * @param procInstanceId
     */
    public void reevaluateAssignmentsForProcesses(String[] procInstanceId) {

        SharkConnection sc = null;

        try {

            sc = connect();

            WMSessionHandle sessionHandle = sc.getSessionHandle();
            ExecutionAdministration ea = Shark.getInstance().getExecutionAdministration();

            ea.reevaluateAssignmentsForProcesses(sessionHandle, procInstanceId, true);


        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }

    /**
     * Deletes a process instance.
     * @param procInstanceId
     */
    public void removeProcessInstance(String procInstanceId) {

        SharkConnection sc = null;

        try {

            sc = connect();

            WMSessionHandle sessionHandle = sc.getSessionHandle();
            Shark shark = Shark.getInstance();
            ExecutionAdministration ea = shark.getExecutionAdministration();

            WfProcessIterator pi = sc.get_iterator_process();
            ProcessFilterBuilder pieb = shark.getProcessFilterBuilder();
            WMFilter filter = pieb.addIdEquals(sessionHandle, procInstanceId);

            pi.set_query_expression(pieb.toIteratorExpression(sessionHandle, filter));

            WfProcess[] wfProcessList = pi.get_next_n_sequence(0);
            WfProcess wfProcess = null;
            if (wfProcessList != null && wfProcessList.length > 0) {
                wfProcess = wfProcessList[0];
                
                if (wfProcess != null && !wfProcess.state().startsWith(SharkConstants.STATEPREFIX_CLOSED)) {
                    WAPI wapi = Shark.getInstance().getWAPIConnection();
                    wapi.abortProcessInstance(sessionHandle, procInstanceId);
                }

                ea.deleteProcessesWithFiltering(sessionHandle, filter);
            } else {
                //fallback to completed process
                workflowAssignmentDao.deleteProcessHistory(procInstanceId);
            }
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }

    /**
     * Abort a process instance.
     * @param processId
     * @return
     */
    public boolean processAbort(String processId) {

        SharkConnection sc = null;
        boolean aborted = false;

        try {

            sc = connect();

            Shark shark = Shark.getInstance();
            WAPI wapi = shark.getWAPIConnection();
            WMSessionHandle sessionHandle = sc.getSessionHandle();

            wapi.abortProcessInstance(sessionHandle, processId);
            aborted = true;

            // audit trail for aborted activity instances
            Collection<WorkflowActivity> activityList = getActivityList(processId, 0, 1000, null, false); //getProcessActivityInstanceList(processId);
            Object appDef = getAppDefinitionForProcess(processId);
            for (WorkflowActivity activity : activityList) {
                if (appDef != null) {
                    WorkflowUtil.addAuditTrail(this.getClass().getName(), "assignmentAbort", activity.getId(), new Class[]{activity.getId().getClass(), appDef.getClass()}, new Object[]{activity.getId(), appDef}, null);
                } else {
                    WorkflowUtil.addAuditTrail(this.getClass().getName(), "assignmentAbort", activity.getId(), new Class[]{activity.getId().getClass()}, new Object[]{activity.getId()}, null);
                }
            }
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        
        internalRemoveProcessOnComplete(processId);
        
        return aborted;
    }
    
    protected Object getAppDefinitionForProcess(String processId) {
        try {
            WorkflowHelper workflowHelper = (WorkflowHelper) WorkflowUtil.getApplicationContext().getBean("workflowHelper");
            if (workflowHelper != null) {
                return workflowHelper.getAppDefinitionForWorkflowProcess(processId);
            }
        } catch (Exception e) {
            // ignore
        }
        return null;
    }

    /**
     * Create a process instance without starting any activities.
     * @param processDefId
     * @return The created process instance ID
     */
    public String processCreateWithoutStart(String processDefId) {
        String processInstanceId = null;
        WorkflowProcessResult result = processStart(processDefId, null, null, null, null, true);
        if (result.getProcess() != null) {
            processInstanceId = result.getProcess().getInstanceId();
        }
        return processInstanceId;
    }

    /**
     * Starts a process based on the process definition ID.
     * @param processDefId
     * @return
     */
    public WorkflowProcessResult processStart(String processDefId) {
        return processStart(processDefId, null, null, null, null, false);
    }

    /**
     * Starts a process based on the process definition ID, while setting workflow variables values
     * @param processDefId
     * @param variables
     * @return
     */
    public WorkflowProcessResult processStart(String processDefId, Map<String, String> variables) {
        return processStart(processDefId, null, variables, null, null, false);
    }

    /**
     * Starts a process based on the process definition ID, while setting workflow variables values and start process username.
     * @param processDefId
     * @param variables
     * @param startProcUsername
     * @return
     */
    public WorkflowProcessResult processStart(String processDefId, Map<String, String> variables, String startProcUsername) {
        return processStart(processDefId, null, variables, startProcUsername, null, false);
    }

    /**
     * Starts a process based on the process definition ID, while setting workflow variables values, start process username and parent process id.
     * @param processDefId
     * @param variables
     * @param startProcUsername
     * @param parentProcessId
     * @return
     */
    public WorkflowProcessResult processStartWithLinking(String processDefId, Map<String, String> variables, String startProcUsername, String parentProcessId) {
        return processStart(processDefId, null, variables, startProcUsername, parentProcessId, false);
    }

    protected Map<String, Object> getRunningActivitiesTree(String processId) {
        if (processId == null || processId.isEmpty()) {
            return null;
        }
        
        Map<String, Object> tree = new HashMap<String, Object>();
        
        SharkConnection sc = null;
        try {
            sc = connect();

            Shark shark = Shark.getInstance();
            WfActivityIterator ai = sc.get_iterator_activity();
            ActivityFilterBuilder aieb = shark.getActivityFilterBuilder();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            AdminMisc admin = shark.getAdminMisc();

            WMFilter filter = aieb.addProcessIdEquals(sessionHandle, processId);
            filter = aieb.and(sessionHandle, filter, aieb.addStateStartsWith(sessionHandle, "open"));
            
            ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
            WfActivity[] wfActivityList = ai.get_next_n_sequence(0);

            for (int i = 0; i < wfActivityList.length; ++i) {
                WfActivity wfActivity = wfActivityList[i];
                Map<String, Object> actObj = new HashMap<String, Object>();
                
                //get activity details
                WMEntity entity = admin.getActivityDefinitionInfo(sessionHandle, wfActivity.container().key(), wfActivity.key());
                String activityDefId = entity.getId();
                String processDefId = wfActivity.container().manager().name();
                String activityId = wfActivity.key();
                
                //get activity pending users
                CustomWfActivityWrapper wrapper = new CustomWfActivityWrapper(sessionHandle, processDefId, processId, activityId);
                List<String> users = wrapper.getAssignmentResourceIds();
                if (users != null && !users.isEmpty()) {
                    actObj.put("users", users);
                }
                
                //get variable
                Map varMap = wfActivity.process_context();
                if (varMap != null && !varMap.isEmpty()) {
                    actObj.put("variables", varMap);
                }
                
                //check is sub flow
                String subflowId = wrapper.getSubflowProcessId();
                if (subflowId != null) {
                    Map<String, Object> subtree = getRunningActivitiesTree(subflowId);
                    if (subtree != null && !subtree.isEmpty()) {
                        actObj.put("subflow", subtree);
                    }
                }
                
                tree.put(activityDefId, actObj);
            }
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        
        return tree;
    }
    
    protected void startActivitiesBasedOnActivitiesTree(String processId, Map<String, Object> tree, WorkflowProcessResult result) {
        if (processId == null || processId.isEmpty() || tree == null || tree.isEmpty()) {
            return;
        }
        
        SharkConnection sc = null;
        try {
            sc = connect();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            Shark shark = Shark.getInstance();
            ExecutionAdministration ea = shark.getExecutionAdministration();
            AdminMisc admin = shark.getAdminMisc();
            
            //get all activity definition
            Map<String, WMEntity> activityDefinitions = new HashMap<String, WMEntity>();
            WMEntity procEntity = admin.getProcessDefinitionInfo(sessionHandle, processId);
            XPDLBrowser xpdlBrowser = shark.getXPDLBrowser();
            WMEntity[] entities = WMEntityUtilities.getOverallActivities(sessionHandle, xpdlBrowser, procEntity);
            for (WMEntity ent : entities) {
                activityDefinitions.put(ent.getId(), ent);
            }
            
            //abort intial running activity
            WfActivityIterator ai = sc.get_iterator_activity();
            ActivityFilterBuilder aieb = shark.getActivityFilterBuilder();
            WMFilter filter = aieb.addProcessIdEquals(sessionHandle, processId);
            filter = aieb.and(sessionHandle, filter, aieb.addStateStartsWith(sessionHandle, "open"));
            ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
            WfActivity[] wfActivityList = ai.get_next_n_sequence(0);
            for (int i = 0; i < wfActivityList.length; ++i) {
                WfActivity wfActivity = wfActivityList[i];
                wfActivity.abort();
            }
            
            for (String actDefId : tree.keySet()) {
                WMEntity actDef = activityDefinitions.get(actDefId);
                
                if (actDef != null) {
                    Map<String, Object> actMap = (Map<String, Object>) tree.get(actDefId);
                    
                    //set migration users
                    if (actMap.containsKey("users")) {
                        List<String> users = (List<String>) actMap.get("users");
                        ((HashMap<String, List<String>>) migrationAssignmentUserList.get()).put(processId + "_" + actDefId, users);
                    }

                    //start activity
                    ea.startActivity(sessionHandle, processId, null, actDef);
                }
            }
            
            //set workflow variable and handle subflow
            WfActivityIterator nai = sc.get_iterator_activity();
            nai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
            WfActivity[] runningWfActivityList = nai.get_next_n_sequence(0);
            for (int i = 0; i < runningWfActivityList.length; ++i) {
                WfActivity wfActivity = runningWfActivityList[i];
                WMEntity entity = admin.getActivityDefinitionInfo(sessionHandle, wfActivity.container().key(), wfActivity.key());
                String activityDefId = entity.getId();
                
                Map<String, Object> actMap = (Map<String, Object>) tree.get(activityDefId);
                
                //variables
                if (actMap.containsKey("variables")) {
                    Map vars = (Map) actMap.get("variables");
                    setActivityVariables(wfActivity, vars);
                }
                
                //subflow
                if (actMap.containsKey("subflow")) {
                    String processDefId = wfActivity.container().manager().name();
                    String activityId = wfActivity.key();
                
                    CustomWfActivityWrapper wrapper = new CustomWfActivityWrapper(sessionHandle, processDefId, processId, activityId);
                    String subflowId = wrapper.getSubflowProcessId();
                    if (subflowId != null) {
                        Map<String, Object> subtree = (Map<String, Object>) actMap.get("subflow");
                        startActivitiesBasedOnActivitiesTree(subflowId, subtree, result);
                    }
                } else {
                    WorkflowActivity act = new WorkflowActivity();
                    act.setId(wfActivity.key());
                    result.getActivities().add(act);
                }
            }
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }    
    }
    
    /**
     * Start a new process while copying variables, form data and running activities from a previous running process instance.
     * @param currentProcessId The current running process instance
     * @param newProcessDefId The new process definition ID to start
     * @param abortCurrentProcess Set to true to abort the current running process
     * @return
     */
    public WorkflowProcessResult processCopyFromInstanceId(String currentProcessId, String newProcessDefId, boolean abortCurrentProcess) {
        WorkflowProcessResult result = new WorkflowProcessResult();
        
        try {
            Map<String, Object> activitiesTree = getRunningActivitiesTree(currentProcessId);
            
            if (activitiesTree != null && !activitiesTree.isEmpty()) {
                // get current variable values
                Collection<WorkflowVariable> variableList = getProcessVariableList(currentProcessId);
                Map<String, String> variableMap = new HashMap<String, String>();
                for (WorkflowVariable variable : variableList) {
                    String val = (variable.getVal() != null) ? variable.getVal().toString() : null;
                    variableMap.put(variable.getId(), val);
                }
            
                String starter = getUserByProcessIdAndActivityDefId(newProcessDefId, currentProcessId, WorkflowUtil.ACTIVITY_DEF_ID_RUN_PROCESS);
                result = processStart(newProcessDefId, null, variableMap, starter, currentProcessId, true);
                WorkflowProcess processStarted = result.getProcess();
                
                if (processStarted != null) {
                    String newProcessId = processStarted.getInstanceId();
                    result.setActivities(new ArrayList<WorkflowActivity>());
                    startActivitiesBasedOnActivitiesTree(newProcessId, activitiesTree, result);
                    
                    // abort old process if required
                    if (abortCurrentProcess) {
                        processAbort(currentProcessId);
                    }
                }
            }
        } catch (Exception e) {
            LogUtil.error(WorkflowManagerImpl.class.getName(), e, "Error copy process instance - " + currentProcessId);
        }

        // return process result
        return result;
    }
    
    /**
     * Starts a process based on the process definition ID, while setting workflow variables values, start process username and parent process id.
     * @param processDefId
     * @param variables
     * @param startProcUsername
     * @param parentProcessId
     * @return
     */
    public WorkflowProcessResult processStartWithInstanceId(String processDefId, String processId, Map<String, String> variables) {
        return processStart(processDefId, processId, variables, null, null, false);
    }

    /**
     * Returns the configured timeout for asynchronous process calls.
     * Zero disables the timeout and makes the call synchronous.
     * @param processDefId
     * @param processId
     * @param activityId
     * @return 
     */
    public long getProcessAsyncTimeout(String processDefId, String processId, String activityId) {
        // TODO: can be enhanced to use fine-grained timeout e.g. configured in the Process Builder
        // get system async request timeout
        long timeout = PluginThread.getAsyncRequestTimeout();
        return timeout;
    }
    
    /**
     * Initialize event stream listeners
     */
    protected void initEventStreamManager() {
        // get event stream manager        
        synchronized(this) {
            if (eventStreamManager == null) {
                eventStreamManager = EventStreamManager.getEventStreamManager();
            }
        }

        // listeners are registered only after startup, see afterSingletonsInstantiated()
        if (!eventStreamManagerInitialized
                && (singletonsInstantiated || ApplicationContextState.isRefreshed(WorkflowUtil.getApplicationContext()))) {
            // event stream manager not ready, initialize if enabled
            synchronized(this) {
                if (eventStreamManager != null && eventStreamManager.isEnabled()) {
                    LogUtil.info(getClass().getName(), "EventStreamManager discovered: " + eventStreamManager);

                    // register event stream message listener for process
                    String eventStreamProcessTopic = EVENT_STREAM_TOPIC_PROCESS_START;
                    String eventStreamGroup = EVENT_STREAM_GROUP_WORKFLOW;
                    eventStreamManager.createTopic(eventStreamProcessTopic);
                    eventStreamManager.listen(eventStreamProcessTopic, eventStreamGroup, (String topic, String key, Map data) -> {
                        transactionTemplate.executeWithoutResult((TransactionStatus status) -> {
                            // start process
                            String processDefId = (String)data.get("processDefId");
                            Map variables = (Map)data.get("variables");
                            String startProcUsername = (String)data.get("startProcUsername");
                            String parentProcessId = (String)data.get("parentProcessId");
                            String startProcessId = (String)data.get("startProcessId");
                            boolean startManually = (boolean)data.get("startManually");
                            processStartActual(new WorkflowProcessResult(), processDefId, startProcessId, variables, startProcUsername, parentProcessId, startManually);
                        });
                    });
                    LogUtil.info(getClass().getName(), "Registered event stream listener for " + EVENT_STREAM_TOPIC_PROCESS_START);

                    // register event stream message listener for assignment
                    String eventStreamAssignmentTopic = EVENT_STREAM_TOPIC_ASSIGNMENT_COMPLETE;
                    eventStreamManager.createTopic(eventStreamAssignmentTopic);
                    eventStreamManager.listen(eventStreamAssignmentTopic, eventStreamGroup, (String topic, String key, Map data) -> {
                        transactionTemplate.executeWithoutResult((TransactionStatus status) -> {
                            // complete assignment
                            String activityId = (String)data.get("activityId");
                            Map variables = (Map)data.get("variables");
                            assignmentCompleteActual(activityId, variables);
                        });
                    });
                    LogUtil.info(getClass().getName(), "Registered event stream listener for " + EVENT_STREAM_TOPIC_ASSIGNMENT_COMPLETE);
                    eventStreamManagerInitialized = true;
                }
            }
        }
    }
    
    /**
     * Checks whether a specific process activity definition is configured to automatically continue to the next activity.
     * @param processDefId
     * @param activityDefId
     * @return 
     */
    protected boolean isActivityAutoContinue(String processDefId, String activityDefId) {
        boolean autoContinue = false;
        AppService appService = (AppService)WorkflowUtil.getApplicationContext().getBean("appService");
        AppDefinition appDef = AppUtil.getAppDefinitionByProcess(processDefId);
        if (appDef != null) {
            PackageActivityForm activityForm = appService.retrieveMappedForm(appDef.getAppId(), appDef.getVersion().toString(), processDefId, activityDefId);
            if (activityForm != null){
                autoContinue = activityForm.isAutoContinue();
            }
        }
        return autoContinue;
    }
    
    /**
     * Generic method to start a process with various options
     * @param processDefId The process definition ID of the process to start
     * @param processId The process instance ID of a current running process to start
     * @param variables Workflow variables values to set for the process
     * @param startProcUsername The username of the person starting the process
     * @param parentProcessId The process instance ID of a parent or calling process
     * @param startManually Set to true to prevent beginning activities from being started.
     * @return
     */
    @Override
    public WorkflowProcessResult processStart(String processDefId, String processId, Map<String, String> variables, String startProcUsername, String parentProcessId, boolean startManually) {
        WorkflowProcessResult result = new WorkflowProcessResult();
        
        // create process instance in separate transaction first so that it will be accessible in a different thread
        final WorkflowProcessResult taskResult = result;
        
        // Due to asynchronous nature of creating and starting processes, attempting to set workflow variables in
        // both threads will cause a transaction rollback error due to race condition of version updates in Shark.
        final Map<String, String> processVariables;
        if (!startManually) {
            // If block below will be executed, variables will be set in processStartImmediately method
            processVariables = null;
        } else {
            // If block below will not be executed, variables will be set in processCreate method
            processVariables = variables;
        }
        
        //only create the process when process id is null
        if (processId == null) {
            transactionTemplate.execute((TransactionStatus transactionStatus) -> processCreate(processDefId, processVariables, startProcUsername, parentProcessId, taskResult));
            processId = result.getProcess().getInstanceId();
        } else {
            WorkflowProcess processStarted = new WorkflowProcess();
            processStarted.setId(processDefId);
            processStarted.setInstanceId(processId);
            result.setProcess(processStarted);
            result.setParentProcessId(parentProcessId);
        }
        
        if (!startManually) {
            final String startProcessId = processId;
            // check whether to run async, only when activity does not automatically continue to the next
            boolean runAsync = eventStreamManager != null && eventStreamManager.isEnabled() && !isActivityAutoContinue(processDefId, WorkflowUtil.ACTIVITY_DEF_ID_RUN_PROCESS);
            if (runAsync) {
                // send process data to event stream
                String eventStreamTopic = EVENT_STREAM_TOPIC_PROCESS_START;
                Map data = new HashMap();
                data.putAll(Map.of("processDefId", processDefId, "startManually", startManually, "startProcessId", startProcessId));
                if (variables != null) {
                    data.put("variables", variables);
                }
                if (startProcUsername != null) {
                    data.put("startProcUsername", startProcUsername);
                }
                if (parentProcessId != null) {
                    data.put("parentProcessId", parentProcessId);
                }
                eventStreamManager.send(eventStreamTopic, startProcessId, data);

                // slight delay to allow listener to complete quick transactions
                // so that inbox will immediately show the next assignment if it done fast
                try {
                    Thread.sleep(100);
                } catch(InterruptedException e) {
                    // ignore
                }
            } else {
                // start process directly
                result = processStartActual(result, processDefId, startProcessId, variables, startProcUsername, parentProcessId, startManually);
            }
        }
        return result;
    }

    public WorkflowProcessResult processStartActual(WorkflowProcessResult result, String processDefId, String processId, Map<String, String> variables, String startProcUsername, String parentProcessId, boolean startManually) {
        if (result == null) {
            result = new WorkflowProcessResult();
        }
        final WorkflowProcessResult taskResult = result;
        try {
            if (!startManually) {
                final String startUser = startProcUsername;
                final String startProcessDefId = processDefId;
                final String startProcessId = processId;

                // start process asynchronously with a timeout
                try {
                    long timeout = getProcessAsyncTimeout(processDefId, processId, null);
                    result = WorkflowUtil.executeAsync(() -> processStartImmediately(startUser, startProcessDefId, startProcessId, taskResult, variables), timeout);
                } catch(TimeoutException te) {
                    result.setStatus("Pending");
                    LogUtil.info(getClass().getName(), "Timeout processStartImmediately for " + startProcessId);
                }

            }
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        }
        return result;
    }

    /**
     * Create process instance without actually starting it yet.
     * @param processDefId
     * @param variables
     * @param startProcUsername
     * @param parentProcessId
     * @param result
     * @return 
     */
    protected WorkflowProcessResult processCreate(String processDefId, Map<String, String> variables, String startProcUsername, String parentProcessId, WorkflowProcessResult result) {
        processDefId = getConvertedLatestProcessDefId(processDefId);
        String processInstanceId;
        SharkConnection sc = null;

        final WorkflowProcess processStarted = new WorkflowProcess();
        try {

            if (startProcUsername != null && startProcUsername.trim().length() > 0) {
                sc = connect(startProcUsername);
            } else {
                sc = connect();
            }
            
            // create process
            WfProcessMgr mgr = sc.getProcessMgr(processDefId);
            WfProcess wfProcess = null;

            wfProcess = mgr.create_process(null);
            processInstanceId = wfProcess.key();

            //Dummy operation just to execute a query to db after process creation.
            //It need to be a select query. Else will causing transaction rollback.
            //This is to solve always 1 variable missing during start process #907
            sc.getResource("dummy");

            validateAndSetProcessWorkflowVariables(variables, wfProcess);
            
            // if parentProcessId is not specified, set to UUID
            if (parentProcessId == null || parentProcessId.trim().length() == 0) {
                if (!"processId".equals(WorkflowUtil.getSystemSetupValue("startProcessId"))) {
                    parentProcessId = UuidGenerator.getInstance().getUuid();
                } else {
                    parentProcessId = processInstanceId;
                }
            }

            //process linking
            if (!parentProcessId.equals(processInstanceId) && getWorkflowProcessLink(processInstanceId) == null) {
                internalAddWorkflowProcessLink(parentProcessId, processInstanceId);
            }

            // set started process in result
            processStarted.setId(processDefId);
            processStarted.setInstanceId(processInstanceId);
            result.setProcess(processStarted);
            result.setParentProcessId(parentProcessId);
     
     
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return result;
    }
    
    /**
     * Start a process immediately in the current thread.
     * @param startProcUsername
     * @param processDefId
     * @param processId
     * @param result
     * @param variables
     * @return 
     */
    public WorkflowProcessResult processStartImmediately(String startProcUsername, String processDefId, String processId, WorkflowProcessResult result, Map<String, String> variables) {
        SharkConnection sc = null;

        try {
            if (startProcUsername != null && startProcUsername.trim().length() > 0) {
                sc = connect(startProcUsername);
            } else {
                sc = connect();
            }
            
            WfProcessMgr mgr = sc.getProcessMgr(processDefId);
            WfProcess wfProcess = sc.getProcess(processId);
            validateAndSetProcessWorkflowVariables(variables, wfProcess);
            wfProcess.start();
            
            //redirect to assignment view accordingly
            Shark shark = Shark.getInstance();
            AdminMisc admin = shark.getAdminMisc();
            WMSessionHandle sessionHandle = sc.getSessionHandle();

            XPDLBrowser xpdl = shark.getXPDLBrowser();
            WfActivity[] activityList = wfProcess.get_sequence_step(0);
            WorkflowActivity activity = getNextActivity(sessionHandle, mgr, admin, xpdl, wfProcess.key(), activityList);

            if (activity != null) {
                Collection<WorkflowActivity> activitiesStarted = new ArrayList<WorkflowActivity>();
                activitiesStarted.add(activity);
                result.setActivities(activitiesStarted);
            }
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return result;
    }

    private static void validateAndSetProcessWorkflowVariables(Map<String, String> workflowVariables, WfProcess wfProcess) throws Exception {
        // set workflow variables if the signature matches
        if (workflowVariables != null && !workflowVariables.isEmpty()) {
            Map contextSignature = wfProcess.manager().context_signature();
            Map<String, String> temp = new HashMap<>();
            for (Map.Entry<String, String> entry : workflowVariables.entrySet()) {
                String signature = (String) contextSignature.get(entry.getKey());
                if (signature != null && !signature.trim().isEmpty()) {
                    temp.put(entry.getKey(), entry.getValue());
                }
            }
            wfProcess.set_process_context(temp);
        }
    }

    /**
     * Check an assignment is exist or not (for current user) based on an activity instance ID.
     * @param activityId
     * @return
     */
    public Boolean isAssignmentExist(String activityId) {

        if (activityId == null || activityId.trim().length() == 0) {
            return false;
        }

        SharkConnection sc = null;

        try {
            sc = connect();

            WfAssignment wfa = getSharkAssignment(sc, activityId);
            if (wfa != null) {
                return true;
            }
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }

        return false;
    }

    /**
     * Returns an assignment for the current user based on an activity instance ID.
     * @param activityId
     * @return null if the assignment does not exist.
     */
    public WorkflowAssignment getAssignment(String activityId) {
        // Security (C4): reject SQL breakout chars in the activity id (concatenated into the Shark filter).
        if (isUnsafeWorkflowId(activityId)) {
            return null;
        }

        SharkConnection sc = null;
        WorkflowAssignment ass = null;

        try {

            sc = connect();

            WfAssignment wfa = getSharkAssignment(sc, activityId);
            if (wfa != null) {
                WfActivity activity = wfa.activity();
                WfResource assignee = wfa.assignee();
                WfProcess process = activity.container();
                WfProcessMgr manager = process.manager();
                ass = new WorkflowAssignment();
                ass.setAccepted(wfa.get_accepted_status());
                ass.setActivityId(activity.key());
                ass.setActivityName(activity.name());
                ass.setAssigneeId(assignee.resource_key());
                ass.setAssigneeName(assignee.resource_name());
                ass.setDescription(activity.description());
                ass.setPriority(Short.valueOf(activity.priority()).toString());
                ass.setProcessId(process.key());
                ass.setProcessName(process.name());
                ass.setProcessVersion(manager.version());
                ass.setProcessDefId(manager.name());
                WorkflowActivity wfActivity = getRunningActivityInfo(activityId);
                ass.setDateCreated(wfActivity.getCreatedTime());
                ass.setDueDate(wfActivity.getDue());

                ass.setAssigneeList(getAssignmentResourceIds(ass.getProcessDefId(), ass.getProcessId(), ass.getActivityId()));

                if (WorkflowUtil.containsHashVariable(ass.getActivityName()) || WorkflowUtil.containsHashVariable(ass.getProcessName())) {
                    Collection<WorkflowVariable> variableList = JSPClientUtilities.getVariableData(sc, activity, false);
                    ass.setProcessVariableList((List<WorkflowVariable>) variableList);

                    //process activity name variable
                    ass.setActivityName(WorkflowUtil.processVariable(ass.getActivityName(), null, ass));
                    ass.setProcessName(WorkflowUtil.processVariable(ass.getProcessName(), null, ass));
                }

                Shark shark = Shark.getInstance();
                AdminMisc admin = shark.getAdminMisc();
                WMSessionHandle sessionHandle = sc.getSessionHandle();
                WMEntity ent = admin.getActivityDefinitionInfo(sessionHandle, process.key(), activity.key());
                ass.setActivityDefId(ent.getId());
                ass.setProcessRequesterId(getUserByProcessIdAndActivityDefId(ass.getProcessDefId(), ass.getProcessId(), WorkflowUtil.ACTIVITY_DEF_ID_RUN_PROCESS));

                WfRequester requester = process.requester();
                if (requester != null) {
                    boolean isSubflow = (requester instanceof WfActivity);
                    if (isSubflow) {
                        WfActivity act = (WfActivity) requester;
                        ass.setSubflow(true);
                        if (getWorkflowProcessLink(process.key()) == null) {
                            internalAddWorkflowProcessLink(act.container().key(), process.key());
                        }
                    }
                }

                // get participant
                Collection<WorkflowAssignment> tempList = new ArrayList<WorkflowAssignment>();
                tempList.add(ass);
                participantsForAssignment(tempList);
            }

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }

        return ass;
    }

    /**
     * Returns a mock assignment based on an activity instance ID.
     * @param activityId
     * @return null if the assignment does not exist.
     */
    public WorkflowAssignment getMockAssignment(String activityId) {
        WorkflowAssignment mockAss = new WorkflowAssignment();

        WorkflowActivity act = getActivityById(activityId);

        if (act != null && activityId.equals(act.getId())) {
            mockAss.setProcessId(act.getProcessId());
            mockAss.setProcessDefId(act.getProcessDefId());
            mockAss.setProcessName(act.getProcessName());
            mockAss.setProcessVersion(act.getProcessVersion());
            mockAss.setProcessRequesterId(getUserByProcessIdAndActivityDefId(act.getProcessDefId(), act.getProcessId(), WorkflowUtil.ACTIVITY_DEF_ID_RUN_PROCESS));
            mockAss.setDescription(act.getDescription());
            mockAss.setActivityId(activityId);
            mockAss.setActivityName(act.getName());
            mockAss.setActivityDefId(act.getActivityDefId());
            mockAss.setAssigneeId(act.getPerformer());

            mockAss.setProcessVariableList(new ArrayList(getProcessVariableList(act.getProcessId())));

            return mockAss;
        }

        return null;
    }

    /**
     * Returns the first assignment for the current user based on a process instance ID.
     * @param processId
     * @return null if the assignment does not exist.
     */
    public WorkflowAssignment getAssignmentByProcess(String processId) {
        // Security (C4): reject SQL breakout chars in the process id before the Shark lookup.
        if (isUnsafeWorkflowId(processId)) {
            return null;
        }

        SharkConnection sc = null;
        WorkflowAssignment ass = null;

        if (processId != null && !processId.trim().isEmpty()) {
            try {

                sc = connect();

                WfProcess wfProcess = sc.getProcess(processId);
                if (wfProcess != null) {
                    Shark shark = Shark.getInstance();
                    AdminMisc admin = shark.getAdminMisc();
                    WMSessionHandle sessionHandle = sc.getSessionHandle();
                    XPDLBrowser xpdl = shark.getXPDLBrowser();

                    WfActivity[] activityList = wfProcess.get_sequence_step(0);
                    WorkflowActivity activity = getNextActivity(sessionHandle, wfProcess.manager(), admin, xpdl, wfProcess.key(), activityList);
                    if (activity != null) {
                        ass = getAssignment(activity.getId());
                    }
                }
            } catch (Exception ex) {
                LogUtil.error(getClass().getName(), ex, "");
            } finally {
                try {
                    disconnect(sc);
                } catch (Exception e) {
                    LogUtil.error(getClass().getName(), e, "");
                }
            }
        }
        return ass;
    }

    /**
     * Returns a list of assignments for the current user.
     * @param accepted
     * @param processDefId
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @return
     */
    public Collection<WorkflowAssignment> getAssignmentList(Boolean accepted, String processDefId, String sort, Boolean desc, Integer start, Integer rows) {
        if (isUnsafeWorkflowId(processDefId)) {
            return new ArrayList<WorkflowAssignment>();
        }
        if (processDefId != null) {
            processDefId = getConvertedLatestProcessDefId(processDefId);
        }
        
        SharkConnection sc = null;
        Collection<WorkflowAssignment> assignmentList = new ArrayList<WorkflowAssignment>();

        try {

            sc = connect();

            Shark shark = Shark.getInstance();
            AssignmentFilterBuilder aieb = shark.getAssignmentFilterBuilder();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            
            WMFilter filter = aieb.createEmptyFilter(sessionHandle);
            
            // filter by user
            String username = getWorkflowUserManager().getCurrentUsername();
            WMFilter userfilter = getUserFilter(sessionHandle, aieb, username);
            filter = aieb.and(sessionHandle, filter, userfilter);
            
            // filter by acceptance
            if (accepted != null && accepted.booleanValue()) {
                filter = aieb.and(sessionHandle, filter, aieb.addIsAccepted(sessionHandle));
            } else if (accepted != null && !accepted.booleanValue()) {
                WMFilter tmpFilter = aieb.and(sessionHandle, filter, aieb.addIsAccepted(sessionHandle));
                tmpFilter = aieb.not(sessionHandle, tmpFilter);
                filter = aieb.and(sessionHandle, filter, tmpFilter);
            }

            // filter by process id
            if (processDefId != null && processDefId.trim().length() > 0) {
                String pkgId = MiscUtilities.getProcessMgrPkgId(processDefId);
                String processKey = MiscUtilities.getProcessMgrProcDefId(processDefId);
                //String processVersion = MiscUtilities.getProcessMgrVersion(processDefId);
                filter = aieb.and(sessionHandle, filter, aieb.addPackageIdEquals(sessionHandle, pkgId));
                filter = aieb.and(sessionHandle, filter, aieb.addProcessDefIdEquals(sessionHandle, processKey));
                //filter = aieb.and(sessionHandle, filter, aieb.addPackageVersionEquals(sessionHandle, processVersion));
            }

            // set sort
            if (sort != null && sort.trim().length() > 0) {
                boolean asc = (desc == null) || !desc;
                filter = aieb.setOrderByCreatedTime(sessionHandle, filter, asc);
            }

            if (start != null) {
                filter.setStartPosition(start);
            }

            if (rows != null && rows > 0) {
                filter.setLimit(rows);
            }

            // execute
            WfAssignmentIterator ai = sc.get_iterator_assignment();
            ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
            WfAssignment[] wItems = ai.get_next_n_sequence(0);
            for (int i = 0; i < wItems.length; ++i) {
                WfAssignment wfa = wItems[i];
                boolean acceptedStatus = wfa.get_accepted_status();
                WorkflowAssignment ass = new WorkflowAssignment();
                ass.setAccepted(acceptedStatus);
                WfActivity activity = wfa.activity();
                WfResource assignee = wfa.assignee();
                WfProcess process = activity.container();
                WfProcessMgr manager = process.manager();
                ass.setActivityId(activity.key());
                ass.setActivityName(activity.name());
                ass.setAssigneeId(assignee.resource_key());
                ass.setAssigneeName(assignee.resource_name());
                ass.setDescription(activity.description());
                ass.setPriority(Short.valueOf(activity.priority()).toString());
                ass.setProcessId(process.key());
                ass.setProcessName(process.name());
                ass.setProcessVersion(manager.version());
                ass.setProcessDefId(manager.name());
                WorkflowActivity wfActivity = getRunningActivityInfo(activity.key());
                ass.setDateCreated(wfActivity.getCreatedTime());
                ass.setDueDate(wfActivity.getDue());

                WfRequester requester = process.requester();
                if (requester != null) {
                    boolean isSubflow = (requester instanceof WfActivity);
                    if (isSubflow) {
                        WfActivity act = (WfActivity) requester;
                        ass.setSubflow(true);
                        ass.setProcessRequesterId(act.container().key());
                        if (getWorkflowProcessLink(process.key()) == null) {
                            internalAddWorkflowProcessLink(act.container().key(), process.key());
                        }
                    }
                }

                assignmentList.add(ass);
            }

            // set participant info
            participantsForAssignment(assignmentList);

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return assignmentList;
    }

    /**
     * Returns a list of assignments for the current user.
     * @param packageId
     * @param processDefId
     * @param processId
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @return
     */
    public Collection<WorkflowAssignment> getAssignmentList(String packageId, String processDefId, String processId, String sort, Boolean desc, Integer start, Integer rows) {
        return getAssignmentList(packageId, processDefId, processId, null, sort, desc, start, rows);
    }

    /**
     * Returns a list of assignments for the current user.
     * @param packageId
     * @param processDefId
     * @param processId
     * @param activityDefId
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @return
     */
    /**
     * Identifier parameters (package/process/activity ids) are concatenated into the Shark
     * query expression, so a value carrying a SQL string delimiter or escape could break out
     * of the quoted literal and inject SQL on anonymous endpoints (e.g. the assignment list).
     * These identifiers never legitimately contain such characters; free-text parameters
     * (names, usernames which may contain a quote or a DOMAIN\\user backslash) are intentionally
     * NOT restricted here. Returns true when the value must be rejected.
     */
    private static boolean isUnsafeWorkflowId(String id) {
        if (id == null) {
            return false;
        }
        return id.indexOf('\'') >= 0 || id.indexOf('"') >= 0
                || id.indexOf('`') >= 0 || id.indexOf('\\') >= 0;
    }

    public Collection<WorkflowAssignment> getAssignmentList(String packageId, String processDefId, String processId, String activityDefId, String sort, Boolean desc, Integer start, Integer rows) {
        if (isUnsafeWorkflowId(packageId) || isUnsafeWorkflowId(processDefId) || isUnsafeWorkflowId(processId) || isUnsafeWorkflowId(activityDefId)) {
            return new ArrayList<WorkflowAssignment>();
        }
        if (processDefId != null) {
            processDefId = getConvertedLatestProcessDefId(processDefId);
        }
        
        SharkConnection sc = null;
        Collection<WorkflowAssignment> assignmentList = new ArrayList<WorkflowAssignment>();

        try {

            sc = connect();

            Shark shark = Shark.getInstance();
            AssignmentFilterBuilder aieb = shark.getAssignmentFilterBuilder();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            
            WMFilter filter = aieb.createEmptyFilter(sessionHandle);
            
            // filter by user
            String username = getWorkflowUserManager().getCurrentUsername();
            WMFilter userfilter = getUserFilter(sessionHandle, aieb, username);
            filter = aieb.and(sessionHandle, filter, userfilter);
            
            // filter by package id
            if (packageId != null && packageId.trim().length() > 0) {
                filter = aieb.and(sessionHandle, filter, aieb.addPackageIdEquals(sessionHandle, packageId));
            }

            // filter by process definition id
            if (processDefId != null && processDefId.trim().length() > 0) {
                String pkgId = MiscUtilities.getProcessMgrPkgId(processDefId);
                String processKey = MiscUtilities.getProcessMgrProcDefId(processDefId);
                //String processVersion = MiscUtilities.getProcessMgrVersion(processDefId);
                filter = aieb.and(sessionHandle, filter, aieb.addPackageIdEquals(sessionHandle, pkgId));
                filter = aieb.and(sessionHandle, filter, aieb.addProcessDefIdEquals(sessionHandle, processKey));
                //filter = aieb.and(sessionHandle, filter, aieb.addPackageVersionEquals(sessionHandle, processVersion));
            }

            // filter by process instance id
            if (processId != null && processId.trim().length() > 0) {
                filter = aieb.and(sessionHandle, filter, aieb.addProcessIdEquals(sessionHandle, processId));
            }

            // filter by activityDefId
            if (activityDefId != null && activityDefId.trim().length() > 0) {
                filter = aieb.and(sessionHandle, filter, aieb.addActivityDefIdEquals(sessionHandle, activityDefId));
            }

            // set sort
            if (sort != null && sort.trim().length() > 0) {
                boolean asc = (desc == null) || !desc;
                filter = aieb.setOrderByCreatedTime(sessionHandle, filter, asc);
            }

            if (start != null) {
                filter.setStartPosition(start);
            }

            if (rows != null && rows > 0) {
                filter.setLimit(rows);
            }
            
            // execute
            WfAssignmentIterator ai = sc.get_iterator_assignment();
            ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
            WfAssignment[] wItems = ai.get_next_n_sequence(0);
            for (int i = 0; i < wItems.length; ++i) {
                WfAssignment wfa = wItems[i];
                boolean acceptedStatus = wfa.get_accepted_status();
                WorkflowAssignment ass = new WorkflowAssignment();
                ass.setAccepted(acceptedStatus);
                WfActivity activity = wfa.activity();
                WfResource assignee = wfa.assignee();
                WfProcess process = activity.container();
                WfProcessMgr manager = process.manager();
                ass.setActivityId(activity.key());
                ass.setActivityName(activity.name());
                ass.setAssigneeId(assignee.resource_key());
                ass.setAssigneeName(assignee.resource_name());
                ass.setDescription(activity.description());
                ass.setPriority(Short.valueOf(activity.priority()).toString());
                ass.setProcessId(process.key());
                ass.setProcessName(process.name());
                ass.setProcessVersion(manager.version());
                ass.setProcessDefId(manager.name());
                WorkflowActivity wfActivity = getRunningActivityInfo(sc, activity, false);
                ass.setDateCreated(wfActivity.getCreatedTime());
                ass.setDueDate(wfActivity.getDue());

                // check for hash variable
                if (WorkflowUtil.containsHashVariable(ass.getActivityName()) || WorkflowUtil.containsHashVariable(ass.getProcessName())) {
                    Collection<WorkflowVariable> variableList = JSPClientUtilities.getVariableData(sc, activity, false);
                    ass.setProcessVariableList((List<WorkflowVariable>) variableList);

                    //process activity name variable
                    ass.setActivityName(WorkflowUtil.processVariable(ass.getActivityName(), null, ass));
                    ass.setProcessName(WorkflowUtil.processVariable(ass.getProcessName(), null, ass));
                }

                WfRequester requester = process.requester();
                if (requester != null) {
                    boolean isSubflow = (requester instanceof WfActivity);
                    if (isSubflow) {
                        WfActivity act = (WfActivity) requester;
                        ass.setSubflow(true);
                        ass.setProcessRequesterId(act.container().key());
                        if (getWorkflowProcessLink(process.key()) == null) {
                            internalAddWorkflowProcessLink(act.container().key(), process.key());
                        }
                    }
                }
                assignmentList.add(ass);
            } 
            
            // set participant info
            participantsForAssignment(assignmentList);

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return assignmentList;
    }
    
    /**
     * Returns list of process id based on running assignments for the current user.
     * @param packageId
     * @param processDefId
     * @param processId
     * @param activityDefId
     * @return 
     */
    public Set<String> getAssignmentProcessIds(String packageId, String processDefId, String processId, String activityDefId) {
        if (processDefId != null) {
            processDefId = getConvertedLatestProcessDefId(processDefId);
        }
        
        String username = getWorkflowUserManager().getCurrentUsername();
        Set<String> assignmentList = workflowAssignmentDao.getAssignmentProcessIds(packageId, processDefId, processId, activityDefId, username, "open");
        
        return assignmentList;
    }
    
    /**
     * Returns list of running assignments for the current user based on process ids.
     * @param processIds
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @return 
     */
    public Collection<WorkflowAssignment> getAssignmentsByProcessIds(Collection<String> processIds, String sort, Boolean desc, Integer start, Integer rows) {
        String username = getWorkflowUserManager().getCurrentUsername();
        Collection<WorkflowAssignment> assignmentList = workflowAssignmentDao.getAssignmentsByProcessIds(processIds, username, "open", sort, desc, start, rows);
        
        return assignmentList;
    }
    
    /**
     * Returns a list of assignments with lite info for the current user.
     * @param packageId
     * @param processDefId
     * @param processId
     * @param activityDefId
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @return 
     */
    public Collection<WorkflowAssignment> getAssignmentListLite(String packageId, String processDefId, String processId, String activityDefId, String sort, Boolean desc, Integer start, Integer rows) {
        if (processDefId != null) {
            processDefId = getConvertedLatestProcessDefId(processDefId);
        }
        
        String username = getWorkflowUserManager().getCurrentUsername();
        Collection<WorkflowAssignment> assignmentList = workflowAssignmentDao.getAssignments(packageId, processDefId, processId, activityDefId, username, "open", sort, desc, start, rows);
        
        return assignmentList;
    }

    /**
     * Returns a list of assignments for the current user filter by processDefIds.
     * @param processDefIds
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @return
     */
    public Collection<WorkflowAssignment> getAssignmentListFilterByProccessDefIds(String[] processDefIds, String sort, Boolean desc, Integer start, Integer rows) {
        SharkConnection sc = null;
        Collection<WorkflowAssignment> assignmentList = new ArrayList<WorkflowAssignment>();

        // Security (C4 DiD): reject SQL string-literal breakout chars in the processDefIds array
        // elements (concatenated into the Shark filter); IDs never legitimately contain these.
        if (processDefIds != null) {
            for (String pdi : processDefIds) {
                if (isUnsafeWorkflowId(pdi)) {
                    return new ArrayList<WorkflowAssignment>();
                }
            }
        }

        try {

            sc = connect();

            Shark shark = Shark.getInstance();
            AssignmentFilterBuilder aieb = shark.getAssignmentFilterBuilder();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            
            WMFilter filter = aieb.createEmptyFilter(sessionHandle);
            
            // filter by user
            String username = getWorkflowUserManager().getCurrentUsername();
            WMFilter userfilter = getUserFilter(sessionHandle, aieb, username);
            filter = aieb.and(sessionHandle, filter, userfilter);

            // filter by processDefIds
            if (processDefIds != null && processDefIds.length > 0) {
                WMFilter idsFilter = null;
                int i = 0;
                for (String id : processDefIds) {
                    String temp[] = id.split("#");

                    WMFilter tempFilter = aieb.addPackageIdEquals(sessionHandle, temp[0]);
                    tempFilter = aieb.and(sessionHandle, tempFilter, aieb.addPackageVersionEquals(sessionHandle, temp[1]));
                    tempFilter = aieb.and(sessionHandle, tempFilter, aieb.addProcessDefIdEquals(sessionHandle, temp[2]));

                    if (i == 0) {
                        idsFilter = tempFilter;
                        i++;
                    } else {
                        idsFilter = aieb.or(sessionHandle, idsFilter, tempFilter);
                    }
                }

                filter = aieb.and(sessionHandle, filter, idsFilter);
            }

            // set sort
            if (sort != null && sort.trim().length() > 0) {
                boolean asc = (desc == null) || !desc;
                filter = aieb.setOrderByCreatedTime(sessionHandle, filter, asc);
            }

            if (start != null) {
                filter.setStartPosition(start);
            }

            if (rows != null && rows > 0) {
                filter.setLimit(rows);
            }

            // execute
            WfAssignmentIterator ai = sc.get_iterator_assignment();
            ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
            WfAssignment[] wItems = ai.get_next_n_sequence(0);
            for (int i = 0; i < wItems.length; ++i) {
                WfAssignment wfa = wItems[i];
                boolean acceptedStatus = wfa.get_accepted_status();
                WorkflowAssignment ass = new WorkflowAssignment();
                ass.setAccepted(acceptedStatus);
                WfActivity activity = wfa.activity();
                WfResource assignee = wfa.assignee();
                WfProcess process = activity.container();
                WfProcessMgr manager = process.manager();
                ass.setActivityId(activity.key());
                ass.setActivityName(activity.name());
                ass.setAssigneeId(assignee.resource_key());
                ass.setAssigneeName(assignee.resource_name());
                ass.setDescription(activity.description());
                ass.setPriority(Short.valueOf(activity.priority()).toString());
                ass.setProcessId(process.key());
                ass.setProcessName(process.name());
                ass.setProcessVersion(manager.version());
                ass.setProcessDefId(manager.name());
                WorkflowActivity wfActivity = getRunningActivityInfo(activity.key());
                ass.setDateCreated(wfActivity.getCreatedTime());
                ass.setDueDate(wfActivity.getDue());

                // check for hash variable
                if (WorkflowUtil.containsHashVariable(ass.getActivityName()) || WorkflowUtil.containsHashVariable(ass.getProcessName())) {
                    Collection<WorkflowVariable> variableList = JSPClientUtilities.getVariableData(sc, activity, false);
                    ass.setProcessVariableList((List<WorkflowVariable>) variableList);

                    //process activity name variable
                    ass.setActivityName(WorkflowUtil.processVariable(ass.getActivityName(), null, ass));
                    ass.setProcessName(WorkflowUtil.processVariable(ass.getProcessName(), null, ass));
                }

                WfRequester requester = process.requester();
                if (requester != null) {
                    boolean isSubflow = (requester instanceof WfActivity);
                    if (isSubflow) {
                        WfActivity act = (WfActivity) requester;
                        ass.setSubflow(true);
                        ass.setProcessRequesterId(act.container().key());
                    }
                }

                assignmentList.add(ass);
            }

            // set participant info
            participantsForAssignment(assignmentList);

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return assignmentList;
    }

    /**
     * Returns the number of assignments for the current user filter by processDefIds.
     * @param processDefIds
     * @return
     */
    public int getAssignmentListFilterByProccessDefIdsSize(String[] processDefIds) {
        SharkConnection sc = null;
        int size = 0;

        // Security (C4 DiD): reject SQL string-literal breakout chars in the processDefIds array elements.
        if (processDefIds != null) {
            for (String pdi : processDefIds) {
                if (isUnsafeWorkflowId(pdi)) {
                    return 0;
                }
            }
        }

        try {

            sc = connect();

            Shark shark = Shark.getInstance();
            AssignmentFilterBuilder aieb = shark.getAssignmentFilterBuilder();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            
            WMFilter filter = aieb.createEmptyFilter(sessionHandle);
            
            // filter by user
            String username = getWorkflowUserManager().getCurrentUsername();
            WMFilter userfilter = getUserFilter(sessionHandle, aieb, username);
            filter = aieb.and(sessionHandle, filter, userfilter);

            // filter by processDefIds
            if (processDefIds != null && processDefIds.length > 0) {
                WMFilter idsFilter = null;
                int i = 0;
                for (String id : processDefIds) {
                    String temp[] = id.split("#");

                    WMFilter tempFilter = aieb.addPackageIdEquals(sessionHandle, temp[0]);
                    tempFilter = aieb.and(sessionHandle, tempFilter, aieb.addPackageVersionEquals(sessionHandle, temp[1]));
                    tempFilter = aieb.and(sessionHandle, tempFilter, aieb.addProcessDefIdEquals(sessionHandle, temp[2]));

                    if (i == 0) {
                        idsFilter = tempFilter;
                        i++;
                    } else {
                        idsFilter = aieb.or(sessionHandle, idsFilter, tempFilter);
                    }
                }

                filter = aieb.and(sessionHandle, filter, idsFilter);
            }

            // execute
            WfAssignmentIterator ai = sc.get_iterator_assignment();
            ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));

            return ai.how_many();
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return size;
    }

    /**
     * Returns the all (pending and accepted) assignments for the current user
     * @param packageId
     * @param processDefId
     * @param processId
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @return
     */
    public PagedList<WorkflowAssignment> getAssignmentPendingAndAcceptedList(String packageId, String processDefId, String processId, String sort, Boolean desc, Integer start, Integer rows) {
        List<WorkflowAssignment> assignmentList = (List<WorkflowAssignment>) getAssignmentList(packageId, processDefId, processId, sort, desc, start, rows);

        // set total
        Integer total = getAssignmentSize(packageId, processDefId, processId);

        // perform sorting and paging
        PagedList<WorkflowAssignment> pagedList = new PagedList<WorkflowAssignment>(assignmentList, sort, desc, start, rows, total);

        return pagedList;
    }

    /**
     * Returns pending assignments for the current user
     * @param processDefId
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @return
     */
    public PagedList<WorkflowAssignment> getAssignmentPendingList(String processDefId, String sort, Boolean desc, Integer start, Integer rows) {
        List<WorkflowAssignment> assignmentList = (List<WorkflowAssignment>) getAssignmentList(Boolean.FALSE, processDefId, sort, desc, start, rows);

        // set total
        Integer total = getAssignmentSize(Boolean.FALSE, processDefId);

        // perform sorting and paging
        PagedList<WorkflowAssignment> pagedList = new PagedList<WorkflowAssignment>(assignmentList, sort, desc, start, rows, total);

        return pagedList;
    }

    /**
     * Returns a list of closed activities for the current user by state.
     *
     * @param state the sub state of the closed state. If null or empty, all sub states are selected
     */
    @Override
    public Collection<WorkflowActivity> getClosedActivitiesList(String packageId, String processDefId, String processId, String activityDefId, String username, String state, String sort, Boolean desc, Integer start, Integer rows) {
        if (processDefId != null) {
            processDefId = getConvertedLatestProcessDefId(processDefId);
        }
        if (state == null || state.isEmpty()) {
            // add wildcard to search all closed states e.g.: closed.%
            state = "%";
        }
        Collection<WorkflowActivity> closedList = workflowAssignmentDao.getClosedActivities(packageId, processDefId, processId, activityDefId, username, state, sort, desc, start, rows);
        boolean includeArchived = "archive".equals(setupManager.getSettingValue("deleteProcessOnCompletion"));
        if (includeArchived) {
            Collection<WorkflowActivity> archivedList = workflowAssignmentDao.getArchivedActivities(packageId, processDefId, processId, activityDefId, username, state, sort, desc, start, rows);
            closedList.addAll(archivedList);
        }
        return closedList;
    }

    /**
     * Returns accepted assignments for the current user
     * 
     * @deprecated Since v3, the concept of accept & withdraw assignment is removed.  
     * 
     * @param processDefId
     * @param sort
     * @param desc
     * @param start
     * @param rows
     * @return
     */
    @Deprecated
    public PagedList<WorkflowAssignment> getAssignmentAcceptedList(String processDefId, String sort, Boolean desc, Integer start, Integer rows) {
        List<WorkflowAssignment> assignmentList = (List<WorkflowAssignment>) getAssignmentList(Boolean.TRUE, processDefId, sort, desc, start, rows);

        // set total
        Integer total = getAssignmentSize(Boolean.TRUE, processDefId);

        // perform sorting and paging
        PagedList<WorkflowAssignment> pagedList = new PagedList<WorkflowAssignment>(assignmentList, sort, desc, start, rows, total);

        return pagedList;
    }

    /**
     * Returns the number of assignments for the current user.
     * @param accepted
     * @param processDefId
     * @return
     */
    public int getAssignmentSize(Boolean accepted, String processDefId) {
        //accepted is not using anymore
        return getAssignmentSize(null, processDefId, null, null);
    }

    /**
     * Returns the number of assignments for the current user.
     * @param packageId
     * @return
     */
    public int getAssignmentSize(String packageId, String processDefId, String processId) {
        return getAssignmentSize(packageId, processDefId, processId, null);
    }

    /**
     * Returns the number of assignments for the current user.
     * @param packageId
     * @return
     */
    public int getAssignmentSize(String packageId, String processDefId, String processId, String activityDefId) {
        if (isUnsafeWorkflowId(packageId) || isUnsafeWorkflowId(processDefId) || isUnsafeWorkflowId(processId) || isUnsafeWorkflowId(activityDefId)) {
            return 0;
        }
        if (processDefId != null) {
            processDefId = getConvertedLatestProcessDefId(processDefId);
        }
        
        String username = getWorkflowUserManager().getCurrentUsername();
        String state = "open";
        
        return workflowAssignmentDao.getAssignmentSize(packageId, processDefId, processId, activityDefId, username, state);
    }

    /**
     * Returns the number of closed activity for the user by state.
     *
     * @param state the sub state of the closed state. If null or empty, all sub states are selected
     */
    @Override
    public int getClosedActivitiesListSize(String packageId, String processDefId, String processId, String activityDefId, String username, String state) {
        int total = 0;
        if (processDefId != null) {
            processDefId = getConvertedLatestProcessDefId(processDefId);
        }
        if (state == null || state.isEmpty()) {
            // add wildcard to search all closed states e.g.: closed.%
            state = "%";
        }
        total = workflowAssignmentDao.getClosedActivitiesSize(packageId, processDefId, processId, activityDefId, username, state);
        
        boolean includeArchived = "archive".equals(setupManager.getSettingValue("deleteProcessOnCompletion"));
        if (includeArchived) {
            total += workflowAssignmentDao.getArchivedActivitiesSize(packageId, processDefId, processId, activityDefId, username, state);
        }
        return total;
    }
    
    /**
     * Accept an assignment (for the current user) based on the activity instance ID.
     * 
     * @param activityId
     */
    public void assignmentAccept(String activityId) {

        SharkConnection sc = null;

        try {

            sc = connect();

            WfAssignment wfa = getSharkAssignment(sc, activityId);
            wfa.set_accepted_status(true);

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }

    /**
     * Withdraw an assignment (for the current user) based on the activity instance ID.
     * 
     * @deprecated Since v3, the concept of accept & withdraw assignment is removed.  
     * 
     * @param activityId
     */
    @Deprecated
    public void assignmentWithdraw(String activityId) {

        SharkConnection sc = null;

        try {

            sc = connect();

            WfAssignment wfa = getSharkAssignment(sc, activityId);
            wfa.set_accepted_status(false);

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }
    
    // Implement the new void methods for backward compatibility
    @Override
    public void assignmentComplete(String activityId) {
        assignmentCompleteWithStatus(activityId);
    }

    @Override
    public void assignmentComplete(String activityId, Map<String, String> variableMap) {
        assignmentCompleteWithStatus(activityId, variableMap);
    }

    @Override
    public String assignmentCompleteWithStatus(String activityId) {
        // complete assignment
        return assignmentCompleteWithStatus(activityId, null);
    }

    @Override
    public String assignmentCompleteWithStatus(String activityId, final Map<String, String> variableMap) {
        String result = "pending";
        boolean runAsync = eventStreamManager != null && eventStreamManager.isEnabled();
        if (runAsync) {
            // check whether activity automatically continues to the next
            WorkflowActivity activity = getActivityById(activityId);
            String processDefId = activity.getProcessDefId();        
            String activityDefId = activity.getActivityDefId();

            // set to run async only if activity does not automatically continue
            runAsync = !isActivityAutoContinue(processDefId, activityDefId);
        }
        if (runAsync) {
            try {
                // create assignment instance first
                WfAssignment wfa = assignmentCompleteInit(activityId);
                String processId = wfa.activity().container().key();

                // send activity data to event stream
                String eventStreamTopic = EVENT_STREAM_TOPIC_ASSIGNMENT_COMPLETE;
                Map data = new HashMap();
                data.putAll(Map.of("activityId", activityId));
                if (variableMap != null) {
                    data.put("variables", variableMap);
                }
                eventStreamManager.send(eventStreamTopic, processId, data);

                // clear assignment cache, this is required if in-memory caching is used for process assignments in commit 87434b0e
                SharkUtil.removeCacheWorkflowAssignment(processId, activityId, wfa.assignee().resource_key());

                // slight delay to allow listener to complete quick transactions
                // so that inbox will immediately show the next assignment if it done fast
                Thread.sleep(100);
            } catch(Exception e) {
                LogUtil.error(getClass().getName(), e, "Error completing assignment: " + e.getMessage());
            }
        } else {
            // complete assignment directly
            result = assignmentCompleteActual(activityId, variableMap);
        }
        return result;
    }

    /**
     * Reassigns the assignment to the current user if the assignee is not the current user.
     * No-op for a system/anonymous thread, to avoid misattributing the performer.
     * @param sc
     * @param wfa
     * @param activityId
     * @return true if the assignment is reassigned
     * @throws Exception
     */
    protected boolean reassignToCurrentUser(SharkConnection sc, WfAssignment wfa, String activityId) throws Exception {
        String username = getWorkflowUserManager().getCurrentUsername();
        if (WorkflowUserManager.ROLE_SYSTEM.equals(username) || WorkflowUserManager.ROLE_ANONYMOUS.equals(username)) {
            return false;
        }
        WfResource assignee = wfa.assignee();
        String originalUsername = assignee.resource_key();
        if (!username.equals(originalUsername)) {
            String processId = wfa.activity().container().key();
            WfResource res = sc.getResource(username);
            if (res == null) {
                WMSessionHandle sessionHandle = sc.getSessionHandle();
                CustomWfResourceImpl.createResource(sessionHandle, username);
                res = sc.getResource(username);
            }
            wfa.set_assignee(res);

            // The assignment may be cached under either user while delegation is active.
            SharkUtil.removeCacheWorkflowAssignment(processId, activityId, originalUsername);
            SharkUtil.removeCacheWorkflowAssignment(processId, activityId, username);

            WorkflowUtil.addAuditTrail(this.getClass().getName(), "assignmentReassignUser", activityId, new Class[]{activityId.getClass()}, new Object[]{activityId}, null);
            return true;
        }
        return false;
    }
    
    /**
     * Complete an assignment (for the current user) while setting workflow variable values
     * @param activityId
     * @param variableMap key=variable name and value=variable value.
     * @return
     */
    public String assignmentCompleteActual(String activityId, final Map<String, String> variableMap) {
        String result = null;
        SharkConnection sc = null;

        // start activity completion asynchronously with a timeout
        try {
            sc = connect();
            WfAssignment wfa = getSharkAssignment(sc, activityId);
            reassignToCurrentUser(sc, wfa, activityId);

            WfProcess process = wfa.activity().container();
            long timeout = getProcessAsyncTimeout(process.manager().name(), process.key(), activityId);
            WorkflowUtil.executeAsync(() -> assignmentCompleteImmediately(wfa, variableMap), timeout);
            result = "completed";
        } catch(TimeoutException te) {
            result = "pending";
            LogUtil.info(getClass().getName(), "Timeout assignmentCompleteImmediately for " + activityId);
        } catch(Exception e) {
            LogUtil.error(getClass().getName(), e, "");            
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return result;
    }
    
    /**
     * Create activity instance for event stream.
     * @param activityId
     * @return 
     */
    protected WfAssignment assignmentCompleteInit(String activityId) {
        WfAssignment wfa = null;
        SharkConnection sc = null;

        try {
            sc = connect();

            wfa = getSharkAssignment(sc, activityId);

            if (reassignToCurrentUser(sc, wfa, activityId)) {
                // suspend activity
                wfa.activity().suspend();
            }

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return wfa;
    }
    
    /**
     * Complete an assignment immediately in the current thread.
     * @param wfa
     * @return
     */
    protected boolean assignmentCompleteImmediately(WfAssignment wfa, Map<String, String> variableMap) {
        boolean result = false;
        SharkConnection sc = null;

        try {
            sc = connect();
            
            WfActivity activity = wfa.activity();
            if ("open.not_running.suspended".equals(activity.state())) {
                activity.resume();
            }

            /**
             * The workflow variable need to set in same thread, else the following activity is not getting its value. 
             * The route also not working correctly too.
             */
            if (variableMap != null && !variableMap.isEmpty()) {
                setActivityVariables(activity, variableMap);
            }

            activity.complete();
            result = true;            
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return result;
    }
    
    /**
     * Force completes an activity
     * @param processDefId
     * @param activityId
     * @param processId
     */
    public void activityForceComplete(String processDefId, String processId, String activityId) {
        SharkConnection sc = null;

        try {
            if (activityId == null || activityId.trim().length() == 0) {
                return;
            }

            sc = connect();
            WMSessionHandle sessionHandle = sc.getSessionHandle();

            CustomWfActivityWrapper wrapper = new CustomWfActivityWrapper(sessionHandle, processDefId, processId, activityId);
            wrapper.complete();
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }

    /**
     * Abort an activity based on the process instance Id and activity definition ID.
     * @param processId
     * @param activityDefId
     */
    public void activityAbort(String processId, String activityDefId) {

        if (processId == null || processId.trim().length() == 0 || activityDefId == null || activityDefId.trim().length() == 0) {
            return;
        }

        SharkConnection sc = null;

        try {
            sc = connect();

            Shark shark = Shark.getInstance();
            WfActivityIterator ai = sc.get_iterator_activity();
            ActivityFilterBuilder aieb = shark.getActivityFilterBuilder();
            WMSessionHandle sessionHandle = sc.getSessionHandle();

            WMFilter filter = new WMFilter();
            if (activityDefId != null && activityDefId.trim().length() > 0) {
                filter = aieb.addDefinitionIdEquals(sessionHandle, activityDefId);
            }

            WMFilter filter2 = new WMFilter();
            if (processId != null && processId.trim().length() > 0) {
                filter2 = aieb.addProcessIdEquals(sessionHandle, processId);
            }

            ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, aieb.and(sessionHandle, filter, filter2)));
            WfActivity[] wfActivityList = ai.get_next_n_sequence(0);

            if (wfActivityList.length > 0) {
                for (WfActivity wfActivity : wfActivityList) {
                    String actState = wfActivity.state();
                    if (SharkConstants.STATE_OPEN_RUNNING.equals(actState) || SharkConstants.STATE_OPEN_NOT_RUNNING_NOT_STARTED.equals(actState)) {
                        wfActivity.abort();
                    }
                }
            }

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }

    /**
     * Start a specific activity for a running process instance.
     * @param processId
     * @param activityDefId
     * @param abortRunningActivities Set to true to abort the current running activities
     * @return
     */
    public boolean activityStart(String processId, String activityDefId, boolean abortRunningActivities) {
        return activityStartAndAssignTo(processId, activityDefId, null, abortRunningActivities);
    }
    
    /**
     * Start a specific activity for a running process instance.
     * @param processId
     * @param activityDefId
     * @param usernames
     * @param abortRunningActivities Set to true to abort the current running activities
     * @return
     */
    public boolean activityStartAndAssignTo(String processId, String activityDefId, String[] usernames, boolean abortRunningActivities) {

        boolean result = false;
        SharkConnection sc = null;

        try {
            if (processId == null || processId.trim().length() == 0 || activityDefId == null || activityDefId.trim().length() == 0) {
                return false;
            }

            sc = connect();

            WfActivityIterator ai;
            ActivityFilterBuilder aieb;
            WMFilter filter;
            WfActivity[] wfActivityArray;

            WMSessionHandle sessionHandle = sc.getSessionHandle();
            Shark shark = Shark.getInstance();

            // get required activity def to start
            AdminMisc admin = shark.getAdminMisc();
            WMEntity procEntity = admin.getProcessDefinitionInfo(sessionHandle, processId);
            XPDLBrowser xpdlBrowser = shark.getXPDLBrowser();
            WMEntity[] entities = WMEntityUtilities.getOverallActivities(sessionHandle, xpdlBrowser, procEntity);
            WMEntity activityDef = null;
            for (WMEntity ent : entities) {
                if (ent.getId().equals(activityDefId) && "Activity".equals(ent.getType())) {
                    activityDef = ent;
                    break;
                }
            }
            if (activityDef == null) {
                return false;
            }
            LogUtil.debug(getClass().getName(), "Get required activity definition to start for " + activityDefId + ": " + activityDef);

            if (abortRunningActivities) {
                LogUtil.debug(getClass().getName(), "aborting running activities for " + processId);
                // get running activities for process
                ai = sc.get_iterator_activity();
                aieb = shark.getActivityFilterBuilder();
                filter = new WMFilter();
                filter = aieb.addProcessIdEquals(sessionHandle, processId);
                filter = aieb.and(sessionHandle, filter, aieb.addStateStartsWith(sessionHandle, SharkConstants.STATEPREFIX_OPEN));
                ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
                wfActivityArray = ai.get_next_n_sequence(0);

                // abort running activities
                for (WfActivity wfAct : wfActivityArray) {
                    String actState = wfAct.state();
                    if (SharkConstants.STATE_OPEN_RUNNING.equals(actState) || SharkConstants.STATE_OPEN_NOT_RUNNING_NOT_STARTED.equals(actState)) {
                        wfAct.abort();
                    }
                }
            }

            // start required activity
            String blockActivityId = null; // TODO: handle block activity?
            ExecutionAdministration ea = shark.getExecutionAdministration();
            
            if (usernames != null && usernames.length > 0) {
                ((HashMap<String, List<String>>) migrationAssignmentUserList.get()).put(processId + "_" + activityDefId, Arrays.asList(usernames));
            }
            
            ea.startActivity(sessionHandle, processId, blockActivityId, activityDef);
            
            result = true;

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "Error starting activity " + activityDefId + " for process " + processId);
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }

        LogUtil.debug(getClass().getName(), "activityStart for activity " + activityDefId + " in process " + processId + ": " + result);
        return result;
    }

    /**
     * Reassigns the assignment from a user to another user
     * @param processDefId
     * @param processId
     * @param activityId
     * @param username
     * @param replaceUser user to be replaced
     */
    public void assignmentReassign(String processDefId, String processId, String activityId, String username, String replaceUser) {
        SharkConnection sc = null;

        try {
            sc = connect();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            WfAssignment wfa = null;
            Shark shark = Shark.getInstance();
            AssignmentFilterBuilder aieb = shark.getAssignmentFilterBuilder();

            WMFilter filter = aieb.addActivityIdEquals(sessionHandle, activityId);
            filter = aieb.and(sessionHandle, filter, aieb.addUsernameEquals(sessionHandle, StringEscapeUtils.escapeSql(replaceUser)));

            // execute
            WfAssignmentIterator ai = sc.get_iterator_assignment();
            ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
            WfAssignment[] wItems = ai.get_next_n_sequence(0);
            if (wItems != null && wItems.length > 0) {
                wfa = wItems[0];
            }

            WfResource res = sc.getResource(username);

            if (res == null) {
                CustomWfResourceImpl.createResource(sessionHandle, username);
                res = sc.getResource(username);
            }

            if (wfa != null && wfa.get_accepted_status()) {
                wfa.set_accepted_status(false);
            }

            if (wfa != null && (wfa.assignee() == null || (wfa.assignee() != null && !res.resource_key().equals(wfa.assignee().resource_key())))) {
                WfResource previousAssignee = wfa.assignee();
                wfa.set_assignee(res);

                // keep the in-memory assignment cache in sync: unlike the normal create/complete
                // lifecycle (CustomWfActivityImpl.addAssignment/removeAssignment), set_assignee()
                // here does not go through Shark's assignment create/remove path, so the cache
                // must be updated explicitly for both the replaced and the new assignee.
                // the process ID and usernames are taken from the assignment and resources, as
                // callers may not pass the process ID or may pass usernames in a different case.
                if (SharkUtil.getWorkflowAssignmentCache() != null) {
                    String assignmentProcessId = wfa.activity().container().key();
                    String previousUsername = (previousAssignee != null) ? previousAssignee.resource_key() : replaceUser;
                    SharkUtil.removeCacheWorkflowAssignment(assignmentProcessId, activityId, previousUsername);
                    WorkflowAssignment mockAssignment = getMockAssignment(activityId);
                    if (mockAssignment != null) {
                        SharkUtil.addCacheWorkflowAssignment(mockAssignment, SharkUtil.getResourceUsername(sessionHandle, res.resource_key()));
                    }
                }
            }
            
            WorkflowUtil.addAuditTrail(this.getClass().getName(), "assignmentReassignUser", activityId, new Class[]{activityId.getClass()}, new Object[]{activityId}, null);

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }
    
    /**
     * Complete current assignment with replaceUser and reassigns the new assignment to a user
     * @param processDefId
     * @param processId
     * @param activityId
     * @param username
     * @param replaceUser user to be replaced
     */
    @Override
    public void completeAssignmentAndReassign(String processDefId, String processId, String activityId, String username, String replaceUser) {
        SharkConnection sc = null;

        try {
            if (activityId == null || activityId.trim().length() == 0) {
                return;
            }

            sc = connect(replaceUser);
            WMSessionHandle sessionHandle = sc.getSessionHandle();

            CustomWfActivityWrapper wrapper = new CustomWfActivityWrapper(sessionHandle, processDefId, processId, activityId);
            wrapper.getProcessImpl().setReadOnly(false);
            WfAssignment wfa = getSharkAssignment(sc, activityId);
            wfa.set_accepted_status(true);
            String actDefId = wrapper.getActivityImpl().activity_definition_id(sessionHandle);
            wrapper.completeWithoutContinue();
            List<String> users = new ArrayList<String>();
            users.add(username);
            ((HashMap<String, List<String>>) migrationAssignmentUserList.get()).put(processId + "_" + actDefId, users);
            wrapper.getProcessImpl().start_activity(sessionHandle, actDefId, null);
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }
    
    /**
     * Complete an assignment and start a activity
     * @param processDefId
     * @param processId
     * @param activityId
     * @param startActivityDefId
     * 
     */
    @Override
    public void completeAssignmentAndStart(String processDefId, String processId, String activityId, String startActivityDefId) {
        SharkConnection sc = null;

        try {
            if (activityId == null || activityId.trim().length() == 0) {
                return;
            }

            sc = connect();
            WMSessionHandle sessionHandle = sc.getSessionHandle();

            CustomWfActivityWrapper wrapper = new CustomWfActivityWrapper(sessionHandle, processDefId, processId, activityId);
            wrapper.getProcessImpl().setReadOnly(false);
            WfAssignment wfa = getSharkAssignment(sc, activityId);
            wfa.set_accepted_status(true);
            String actDefId = wrapper.getActivityImpl().activity_definition_id(sessionHandle);
            wrapper.completeWithoutContinue();
            wrapper.getProcessImpl().start_activity(sessionHandle, startActivityDefId, null);
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }
    
    /**
     * Complete an assignment of a single assignee
     * @param processDefId
     * @param processId
     * @param activityId
     * 
     */
    @Override
    public void completeSingleAssignment(String processDefId, String processId, String activityId) {
        SharkConnection sc = null;

        try {
            if (activityId == null || activityId.trim().length() == 0) {
                return;
            }

            sc = connect();
            WMSessionHandle sessionHandle = sc.getSessionHandle();

            CustomWfActivityWrapper wrapper = new CustomWfActivityWrapper(sessionHandle, processDefId, processId, activityId);
            wrapper.getProcessImpl().setReadOnly(false);
            CustomWfActivityImpl activity = (CustomWfActivityImpl) wrapper.getActivityImpl();
            activity.setHandleAllAssignments(sessionHandle, true);
            activity.set_accepted_status(sessionHandle, true, getWorkflowUserManager().getCurrentUsername());
            activity.complete(sessionHandle);
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }

    /**
     * Force completes an assignment of a user
     * @param processDefId
     * @param processId
     * @param activityId
     * @param username 
     */
    public void assignmentForceComplete(String processDefId, String processId, String activityId, String username) {
        SharkConnection sc = null;

        try {
            removeDuplicateAssignments(activityId);

            sc = connect(username);
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            WfResource res = sc.getResource(username);

            Shark shark = Shark.getInstance();
            AssignmentFilterBuilder aieb = shark.getAssignmentFilterBuilder();

            WMFilter filter = aieb.addActivityIdEquals(sessionHandle, activityId);

            // execute
            WfAssignmentIterator ai = sc.get_iterator_assignment();
            ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
            WfAssignment[] wItems = ai.get_next_n_sequence(0);
            WfAssignment wfa;
            
            if (wItems != null && wItems.length > 0) {
                wfa = wItems[0];
                for (int i = 0; i < wItems.length; i++) {
                    if (wItems[i].assignee().resource_key().equals(res.resource_key())) {
                        wfa = wItems[i];
                    }
                }
            }else{
                wfa = null;
            }
           
            if (res == null) {
                CustomWfResourceImpl.createResource(sessionHandle, username);
                res = sc.getResource(username);
            }
            
            if (wfa != null) {
                if (wfa.assignee() == null || (wfa.assignee() != null && !res.resource_key().equals(wfa.assignee().resource_key()))) {
                    wfa.set_assignee(res);
                }

                if (!wfa.get_accepted_status()) {
                    wfa.set_accepted_status(true);
                }

                wfa.activity().complete();
            }
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }
    
    /**
     * The engine expects one assignment per activity and assignee, but SHKAssignmentsTable only
     * enforces uniqueness on (Activity, TheResource). Duplicates for the same activity and
     * ResourceId make every engine lookup of that assignment fail with NonUniqueQueryException.
     * Keep the row whose TheResource is the resource of that ResourceId (else the oldest row),
     * remove the rest and point the kept row to the right resource.
     * Every change is audited, even if the cleanup fails partway.
     * @param activityId
     */
    protected void removeDuplicateAssignments(String activityId) {
        List<String> changes = new ArrayList<String>();
        DataSource ds = (DataSource) WorkflowUtil.getApplicationContext().getBean("setupDataSource");
        try (Connection con = ds.getConnection()) {
            removeDuplicateAssignments(con, activityId, changes);
        } catch (Exception e) {
            LogUtil.error(getClass().getName(), e, "Failed to remove duplicate assignments of activity " + activityId);
        } finally {
            if (!changes.isEmpty()) {
                WorkflowUtil.addAuditTrail(this.getClass().getName(), "removeDuplicateAssignments", activityId + ": " + String.join("; ", changes), new Class[]{String.class}, new Object[]{activityId}, null);
            }
        }
    }

    /**
     * Remove the duplicate assignments of an activity, see {@link #removeDuplicateAssignments(String)}.
     * Whether two ResourceId are the same user is decided by the database (its collation), the same
     * as in the engine's lookup of an assignment, so variants that differ only in case, trailing space
     * or accents are cleaned only where the engine would also treat them as one user.
     * @param con
     * @param activityId
     * @param changes receives a description of each removed or corrected assignment as it is made
     * @throws SQLException
     */
    static void removeDuplicateAssignments(Connection con, String activityId, List<String> changes) throws SQLException {
        List<String> resourceIds = new ArrayList<String>();
        try (PreparedStatement ps = con.prepareStatement("SELECT ResourceId FROM SHKAssignmentsTable WHERE ActivityId = ? GROUP BY ResourceId HAVING COUNT(*) > 1")) {
            ps.setString(1, activityId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    resourceIds.add(rs.getString(1));
                }
            }
        }
        for (String resourceId : resourceIds) {
            // rows of {oid, Activity, TheResource, oid of the resource of ResourceId (0 if none)}
            List<long[]> rows = new ArrayList<long[]>();
            try (PreparedStatement ps = con.prepareStatement("SELECT a.oid, a.Activity, a.TheResource, r.oid FROM SHKAssignmentsTable a LEFT JOIN SHKResourcesTable r ON r.Username = a.ResourceId WHERE a.ActivityId = ? AND a.ResourceId = ? ORDER BY a.oid")) {
                ps.setString(1, activityId);
                ps.setString(2, resourceId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        rows.add(new long[]{rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)});
                    }
                }
            }
            if (rows.size() < 2) {
                continue;
            }
            long[] keep = rows.get(0);
            for (long[] row : rows) {
                if (row[3] != 0 && row[2] == row[3]) {
                    keep = row;
                    break;
                }
            }
            for (long[] row : rows) {
                if (row != keep) {
                    int deleted;
                    try (PreparedStatement ps = con.prepareStatement("DELETE FROM SHKAssignmentsTable WHERE oid = ?")) {
                        ps.setLong(1, row[0]);
                        deleted = ps.executeUpdate();
                    }
                    // nothing to record if a concurrent request already removed it
                    if (deleted > 0) {
                        String change = "Removed duplicate assignment " + row[0] + " of " + resourceId;
                        changes.add(change);
                        LogUtil.warn(WorkflowManagerImpl.class.getName(), change + " for activity " + activityId);
                    }
                }
            }
            if (keep[3] != 0 && keep[2] != keep[3]) {
                // (Activity, TheResource) is unique, do not correct if another assignment of the activity already uses that resource
                boolean used = false;
                try (PreparedStatement ps = con.prepareStatement("SELECT COUNT(*) FROM SHKAssignmentsTable WHERE Activity = ? AND TheResource = ?")) {
                    ps.setLong(1, keep[1]);
                    ps.setLong(2, keep[3]);
                    try (ResultSet rs = ps.executeQuery()) {
                        used = rs.next() && rs.getLong(1) > 0;
                    }
                }
                if (used) {
                    LogUtil.warn(WorkflowManagerImpl.class.getName(), "Resource of assignment " + keep[0] + " of " + resourceId + " for activity " + activityId + " not corrected, the resource is used by another assignment");
                } else {
                    int corrected;
                    try (PreparedStatement ps = con.prepareStatement("UPDATE SHKAssignmentsTable SET TheResource = ? WHERE oid = ? AND TheResource <> ?")) {
                        ps.setLong(1, keep[3]);
                        ps.setLong(2, keep[0]);
                        ps.setLong(3, keep[3]);
                        corrected = ps.executeUpdate();
                    }
                    // nothing to record if a concurrent request already corrected it
                    if (corrected > 0) {
                        String change = "Corrected resource of assignment " + keep[0] + " of " + resourceId;
                        changes.add(change);
                        LogUtil.warn(WorkflowManagerImpl.class.getName(), change + " for activity " + activityId);
                    }
                }
            }
        }
    }

    /**
     * Set workflow variable value based on activity instance ID. This only works when the current user is assigned to the activity.
     * @param activityId
     * @param variableName
     * @param variableValue
     */
    public void assignmentVariable(String activityId, String variableName, String variableValue) {

        SharkConnection sc = null;

        try {

            sc = connect();

            WfAssignment a = getSharkAssignment(sc, activityId);
            if (a == null) { // getSharkAssignment already allows the assignee and valid delegates (replacement users)
                throw new Exception("I don't own activity " + activityId);
            }

            Map _m = new HashMap();
            Object c = a.activity().process_context().get(variableName);

            if (c instanceof Long) {
                c = Long.valueOf(variableValue);
            } else if (c instanceof Boolean) {
                c = Boolean.valueOf(variableValue);
            } else if (c instanceof Double) {
                c = Double.valueOf(variableValue);
            } else {
                c = variableValue;
            }

            _m.put(variableName, c);
            setActivityVariables(a.activity(), _m);

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }

    /**
     *  Set workflow variables value based on activity instance ID. 
     * This only works when the current user is assigned to the activity.
     * 
     * @param activityId
     * @param variableMap key=variable name and value=variable value
     */
    public void assignmentVariables(String activityId, Map<String, String> variableMap) {
        if (variableMap == null) {
            return;
        }
        
        SharkConnection sc = null;

        try {

            sc = connect();

            WfAssignment a = getSharkAssignment(sc, activityId);
            if (a == null) { // getSharkAssignment already allows the assignee and valid delegates (replacement users)
                throw new Exception("I don't own activity " + activityId);
            }
            
            setActivityVariables(a.activity(), variableMap);

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }

    /**
     * Returns the name of the user that accepted/completed activity.
     * @param processDefId Unused for now
     * @param processId
     * @param activityDefId
     * @return
     */
    public String getUserByProcessIdAndActivityDefId(String processDefId, String processId, String activityDefId) {
        String username = getPerformer(processId, activityDefId);
        if (username == null || username.trim().length() == 0) {
            // look for performer in linked origin process
            WorkflowProcessLink link = getWorkflowProcessLink(processId);
            if (link != null) {
                String originProcessId = link.getOriginProcessId();
                if (originProcessId != null && !originProcessId.equals(processId)) {
                    username = getPerformer(originProcessId, activityDefId);
                }
            }
        }
        return username;
    }

    /**
     * Returns the name of the user that accepted/completed an activity.
     * @param processInstanceId
     * @param activityDefId
     * @return
     */
    protected String getPerformer(String processId, String activityDefId) {
        SharkConnection sc = null;

        try {

            sc = connect();

            Shark shark = Shark.getInstance();
            AdminMisc admin = shark.getAdminMisc();
            WMSessionHandle sessionHandle = sc.getSessionHandle();

            WfProcess process = sc.getProcess(processId);

            if (process != null) {
                if (activityDefId.equals(WorkflowUtil.ACTIVITY_DEF_ID_RUN_PROCESS)) {
                    return admin.getProcessRequesterUsername(sessionHandle, processId);
                } else {
                    WfActivityIterator iter = process.get_iterator_step();

                    for (int i = 0; i < iter.how_many(); i++) {
                        WfActivity activity = iter.get_next_object();

                        if (activity != null) {
                            WMEntity entity = admin.getActivityDefinitionInfo(sessionHandle, activity.container().key(), activity.key());

                            if (entity.getId().equals(activityDefId)) {
                                return admin.getActivityResourceUsername(sessionHandle, activity.container().key(), activity.key());
                            }
                        }
                    }
                }
            }

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }

        return "";
    }

    /**
     * Returns a list of workflow variables for the specified activity instance ID (only if assigned to the current user)
     * @param activityId
     * @return
     */
    public Collection<WorkflowVariable> getAssignmentVariableList(String activityId) {
        Collection<WorkflowVariable> variableList = new ArrayList<WorkflowVariable>();

        SharkConnection sc = null;

        try {

            sc = connect();

            WfAssignment wfa = getSharkAssignment(sc, activityId);
            variableList = JSPClientUtilities.getVariableData(sc, wfa.activity());

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return variableList;
    }

    /**
     * Returns a list of usernames that are assigned to a specific activity instance.
     * @param processId
     * @param processInstanceId
     * @param activityInstanceId
     * @return
     */
    public List<String> getAssignmentResourceIds(String processId, String processInstanceId, String activityInstanceId) {
        SharkConnection sc = null;
        List<String> resourceIds = null;
        try {

            sc = connect();
            WMSessionHandle shandle = sc.getSessionHandle();
            resourceIds = CustomWfActivityWrapper.getAssignmentResourceIds(shandle, processId, processInstanceId, activityInstanceId);

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return resourceIds;
    }
    
    @Override
    public Map<String, String> getNonExceptionalOutgoingTransitions(String processDefId, String actDefId) {
        Map<String, String> transitions = new HashMap<String, String>();
        SharkConnection sc = null;
        try {
            sc = connect();
            WMSessionHandle sessionHandle = sc.getSessionHandle();

            transitions = SharkUtil.getNonExceptionalOutgoingTransitions(sessionHandle, processDefId, actDefId);

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return transitions;
    }

    protected SharkConnection connect() throws Exception {
        return connect(null);
    }

    /*--- Internal methods to Shark ---*/
    // The SharkUtilities.currentUsrId handle, made accessible
    // once and cached, so connect()'s per-call reflection never re-enters SecurityManager.checkPermission.
    private static volatile Field sharkCurrentUsrIdField;

    private static Field sharkCurrentUsrIdField() throws NoSuchFieldException {
        Field f = sharkCurrentUsrIdField;
        if (f == null) {
            synchronized (WorkflowManagerImpl.class) {
                f = sharkCurrentUsrIdField;
                if (f == null) {
                    f = SharkUtilities.class.getDeclaredField("currentUsrId");
                    f.setAccessible(true);
                    sharkCurrentUsrIdField = f;
                }
            }
        }
        return f;
    }

    /**
     * Connect to the Shark engine using the current username.
     * @return
     * @throws Exception
     */
    protected SharkConnection connect(String username) throws Exception {
        // initialize event stream manager
        initEventStreamManager();

        // connect to shark
        SharkConnection sConn = Shark.getInstance().getSharkConnection();
        if (username == null) {
            username = getWorkflowUserManager().getCurrentUsername();
        }
        
        //check if the connection key counter in shark engine are larger than max integer, then reset it
        try {
            // setAccessible done once and the handle cached, so
            // this per-connect reflection is not refused when a non-admin tenant's BeanShell frame is on
            // the stack (the platform's own connects at startup/admin populate it from a clean stack).
            Field field = sharkCurrentUsrIdField();

            int counter = (int) field.get(null);
            
            if (counter >= Integer.MAX_VALUE - 1) {
                //reset the counter
                field.set(null, 0);
                LogUtil.info(WorkflowManagerImpl.class.getName(), "Reset shark engine connection counter due to reaching max integer");
            }
        } catch (Exception ex) {
            LogUtil.error(WorkflowManagerImpl.class.getName(), ex, "Fail to reset connection. Please restart server.");
        }
        
        WMConnectInfo wmconnInfo = new WMConnectInfo(username, username, "WorkflowManager", "");
        synchronized (username) { //to prevent concurrent requests create resource for the nonexist username and causing duplicate key issue 
            sConn.connect(wmconnInfo);
        }
        return sConn;
    }

    /**
     * Disconnect from the Shark engine. Must be called in a finally block.
     * @param sConn
     * @throws Exception
     */
    protected void disconnect(SharkConnection sConn) throws Exception {
        if (sConn != null) {
            sConn.disconnect();
        }
    }

    /**
     * Returns internal process state IDs used by Shark.
     * @return
     * @throws NonUniqueQueryException
     * @throws DataObjectException
     * @throws QueryException
     */
    protected Map getProcessStateMap() throws NonUniqueQueryException, DataObjectException, QueryException {
        // get states
        if (this.processStateMap == null) {
            this.processStateMap = new HashMap();
            for (int i = 0; i < SharkConstants.POSSIBLE_PROCESS_STATES.length; i++) {
                ProcessStateQuery psq = new ProcessStateQuery();
                psq.setQueryKeyValue(SharkConstants.POSSIBLE_PROCESS_STATES[i]);
                psq.requireUniqueInstance();
                ProcessStateDO obj = psq.getNextDO();
                if (obj != null) {
                    processStateMap.put(SharkConstants.POSSIBLE_PROCESS_STATES[i], obj);
                }
            }
        }
        return this.processStateMap;
    }

    /**
     * Populates the 'participant' property for each assignment in the Collection based on the XPDL definition.
     * @param assignmentList
     */
    protected void participantsForAssignment(Collection<WorkflowAssignment> assignmentList) {
        SharkConnection sc = null;

        try {
            sc = connect();

            Shark shark = Shark.getInstance();
            AdminMisc admin = shark.getAdminMisc();
            XPDLBrowser xpdlBrowser = shark.getXPDLBrowser();
            for (Iterator<WorkflowAssignment> i = assignmentList.iterator(); i.hasNext();) {
                WorkflowAssignment assignment = (WorkflowAssignment) i.next();


                // get activity and process
                WMSessionHandle sessionHandle = sc.getSessionHandle();
                WMEntity activityEntity = admin.getActivityDefinitionInfo(sessionHandle, assignment.getProcessId(), assignment.getActivityId());

                // get performer
                WMFilter filter = new WMFilter("Name", WMFilter.EQ, "Performer");
                filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
                WMAttribute[] performers = xpdlBrowser.listAttributes(sessionHandle, activityEntity, filter, true).getArray();
                if (performers.length > 0) {
                    WMAttribute performer = performers[0];

                    // get participant
                    String performerId = performer.getValue().toString();
                    Map<String, WorkflowParticipant> participantMap = getParticipantMap(assignment.getProcessDefId());
                    WorkflowParticipant participant = (WorkflowParticipant) participantMap.get(performerId);
                    if (participant != null) {
                        assignment.setParticipant(participant.getName());
                    }
                }
            }

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }

    /**
     * Retrieves a Shark assignment object based on an activity instance ID.
     * @param sc
     * @param activityId
     * @return
     * @throws Exception
     */
    protected WfAssignment getSharkAssignment(SharkConnection sc, String activityId) throws Exception {
        // Security (C4): choke point for all ~13 single-assignment callers (view/accept/withdraw/complete/
        // variable/etc.). Reject SQL string-literal breakout chars in the activity id before it is
        // concatenated into the Shark filter (addActivityIdEquals). Same as "assignment not found".
        if (isUnsafeWorkflowId(activityId)) {
            return null;
        }

        Shark shark = Shark.getInstance();
        AssignmentFilterBuilder aieb = shark.getAssignmentFilterBuilder();
        WMSessionHandle sessionHandle = sc.getSessionHandle();
        
        // filter by activity id
        WMFilter filter = aieb.addActivityIdEquals(sessionHandle, activityId);
        
        // filter by user
        String username = getWorkflowUserManager().getCurrentUsername();
        WMFilter userfilter = getUserFilter(sessionHandle, aieb, username);
        filter = aieb.and(sessionHandle, filter, userfilter);
        
        // execute
        WfAssignmentIterator ai = sc.get_iterator_assignment();
        ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
        WfAssignment[] wItems = ai.get_next_n_sequence(0);
        if (wItems != null && wItems.length > 0) {
            return wItems[0];
        } else {
            return null;
        }
    }

    /**
     * Retrieves the next Shark assignment based on a process instance ID.
     * @param sc
     * @param processId
     * @return
     * @throws Exception
     */
    protected WfAssignment getSharkAssignmentByProcess(SharkConnection sc, String processId) throws Exception {

        Shark shark = Shark.getInstance();
        AssignmentFilterBuilder aieb = shark.getAssignmentFilterBuilder();
        WMSessionHandle sessionHandle = sc.getSessionHandle();
        
        // filter by process id
        WMFilter filter = aieb.addProcessIdEquals(sessionHandle, processId);
        
        // filter by user
        String username = getWorkflowUserManager().getCurrentUsername();
        WMFilter userfilter = getUserFilter(sessionHandle, aieb, username);
        filter = aieb.and(sessionHandle, filter, userfilter);

        // execute
        WfAssignmentIterator ai = sc.get_iterator_assignment();
        ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
        WfAssignment[] wItems = ai.get_next_n_sequence(0);
        if (wItems != null && wItems.length > 0) {
            return wItems[0];
        } else {
            return null;
        }
    }

    /**
     * Retrieves the next Shark assignment based on a activity ID.
     * @param sc
     * @param activityId
     * @return
     * @throws Exception
     */
    protected WfAssignment getWfAssignmentByActivityId(SharkConnection sc, String activityId) throws Exception {

        Shark shark = Shark.getInstance();
        AssignmentFilterBuilder aieb = shark.getAssignmentFilterBuilder();
        WMSessionHandle sessionHandle = sc.getSessionHandle();

        WMFilter filter = aieb.addActivityIdEquals(sessionHandle, activityId);

        // execute
        WfAssignmentIterator ai = sc.get_iterator_assignment();
        ai.set_query_expression(aieb.toIteratorExpression(sessionHandle, filter));
        WfAssignment[] wItems = ai.get_next_n_sequence(0);
        if (wItems != null && wItems.length > 0) {
            return wItems[0];
        } else {
            return null;
        }
    }

    /*--- Internal methods (audit trail not captured) ---*/
    /**
     * Internal method used to updates deadline checker time interval
     */
    public void internalUpdateDeadlineChecker() {
        try {
            String deadlineCheckerInterval = getSetupManager().getSettingValue("deadlineCheckerInterval");
            long deadlineCheckerIntervalValue = 0;
            if (deadlineCheckerInterval != null && deadlineCheckerInterval.trim().length() > 0) {
                try {
                    deadlineCheckerIntervalValue = Long.parseLong(deadlineCheckerInterval);
                } catch (Exception ex) {
                    deadlineCheckerIntervalValue = 0;
                }
            }

            long intervalInMillis = deadlineCheckerIntervalValue * 1000;
            DeadlineThreadManager.startThread(intervalInMillis);
        } catch(Exception e) {
            // ignore initial error
        }
    }
    
    /**
     * Internal method used to recover stuck activities (tool, route, subflow) due to improper shutdown
     */
    @Override
    public void internalRecoverStuckToolActivities() {
        if (!WorkflowRecoveryUtil.isRecoveryEnabled()) {
            LogUtil.info(WorkflowManagerImpl.class.getName(), "Skipping stuck activity recovery because it is disabled via system property " + WorkflowRecoveryUtil.RECOVERY_ENABLED_SYSTEM_PROPERTY);
            return;
        }
        final String profile = DynamicDataSourceManager.getCurrentProfile();
        // Prevent duplicate recovery workers in this JVM before taking the cross-node DB lock below.
        if (!WorkflowRecoveryUtil.tryStartRecovery(profile)) {
            LogUtil.info(WorkflowManagerImpl.class.getName(), "Skipping stuck activity recovery start for profile " + profile + " because a recovery is already in progress in this JVM");
            return;
        }

        // The context this worker belongs to, taken now rather than on its first poll: a context that fails and
        // is replaced within that first wait would otherwise hand the worker the replacement while it still holds
        // this (dead) context's beans. WorkflowUtil's bean is created before this one, so during startup this is
        // already the starting context; null only outside a Spring context.
        final ApplicationContext startContext = WorkflowUtil.getApplicationContext();

        // Not capturing the request: this is reachable from a request thread, and the worker can run for a
        // whole scan, which would pin that one user's HttpSession for as long. The profile is captured
        // either way.
        Thread stuckActivitiesRecover = new PluginThread(new Runnable() {

            @Override
            public void run() {
              try {
                // Wait until the platform context has finished starting, not just until it exists: this worker is
                // started while the context is still creating its singletons (from the workflow manager's own
                // setup), and a bean looked up from here before then is created alongside startup, outside Spring's
                // startup lock, where the two threads can block each other and leave startup hanging. The worker
                // belongs to the context current when it was started (or, failing that, the first one it sees): if
                // that context fails to start, is closed or is replaced, the worker gives up (releasing this
                // profile's in-progress mark in the finally below) rather than waiting forever or running on a dead
                // context's beans; the follow-up scan and the deadline checker's recovery tick cover what it would
                // have recovered.
                try {
                    ApplicationContext context = startContext;
                    while (true) {
                        Thread.sleep(5000);
                        ApplicationContext current = WorkflowUtil.getApplicationContext();
                        if (context == null) {
                            context = current;
                        }
                        if (context == null) {
                            continue;
                        }
                        if (current != context || !WorkflowUtil.isApplicationContextActive(context)) {
                            LogUtil.info(WorkflowManagerImpl.class.getName(), "Skipping stuck activity recovery for profile " + profile + " because its application context failed to start or was replaced");
                            return;
                        }
                        if (WorkflowUtil.isApplicationContextRefreshed(context)) {
                            break;
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return; // the finally below releases this profile's in-progress mark
                }

                final String ownerId;
                final long staleTimeout;
                final String lockKey;
                boolean lockAcquired;
                try {
                    ownerId = WorkflowRecoveryUtil.getOwnerId();
                    staleTimeout = WorkflowRecoveryUtil.getStaleTimeoutMillis();
                    lockKey = WorkflowRecoveryUtil.getRecoveryLockKey(DynamicDataSourceManager.getCurrentProfile());
                    // Only one cluster node should scan and restart stale activities for a tenant at a time.
                    lockAcquired = workflowAssignmentDao.acquireRecoveryLock(lockKey, ownerId, staleTimeout);
                } catch (Exception e) {
                    LogUtil.error(WorkflowManagerImpl.class.getName(), e, "Failed to initialize stuck activity recovery");
                    return;
                }

                if (!lockAcquired) {
                    LogUtil.info(WorkflowManagerImpl.class.getName(), "Skipping stuck activity recovery because another node is handling it");
                    return;
                }

                AtomicBoolean recoveryLeaseOwned = new AtomicBoolean(true);
                AtomicBoolean scanIncomplete = new AtomicBoolean(false);
                final long scanStartNanos = System.nanoTime();
                // Keep the DB lock fresh while recovery is running, so another node only takes over
                // if this worker dies or stops heartbeating past the stale timeout.
                Thread lockHeartbeatThread = startRecoveryLockHeartbeatThread(lockKey, ownerId, staleTimeout, recoveryLeaseOwned);
                int recoveredCount = 0;

                try {
                    try {
                        // Closed activities can retain recovery markers after an abrupt shutdown; clear them
                        // before scanning so old metadata does not block future recovery decisions.
                        int cleaned = workflowAssignmentDao.cleanupOrphanedActivityRecoveryMarkers();
                        if (cleaned > 0) {
                            LogUtil.info(WorkflowManagerImpl.class.getName(), "Cleaned up " + cleaned + " orphaned workflow activity recovery marker(s)");
                        }
                    } catch (Exception e) {
                        LogUtil.error(getClass().getName(), e, "Fail to clean up orphaned workflow activity recovery markers");
                    }

                    Collection<Object[]> stuckActivities = workflowAssignmentDao.getRecoverableStuckToolsUsingDatabaseTime(staleTimeout);
                    if (stuckActivities == null || stuckActivities.isEmpty()) {
                        WorkflowRecoveryUtil.recordCompletedScan(profile, scanStartNanos);
                        return;
                    }
                    LogUtil.info(WorkflowManagerImpl.class.getName(), "Found possible stuck activities. Trying to recover it...");

                    for (Object[] sa : stuckActivities) {
                        // Each claim renews the lease first and clears recoveryLeaseOwned if that fails,
                        // as does the background renewer, so no separate lock update is needed here.
                        if (!recoveryLeaseOwned.get()) {
                            LogUtil.warn(WorkflowManagerImpl.class.getName(),
                                    "Stopping stuck activity recovery because the recovery lease was lost for " + lockKey);
                            break;
                        }
                        if (recoverOneStuckActivity(sa[0].toString(), sa[1].toString(), sa[2].toString(), ownerId, staleTimeout, lockKey, recoveryLeaseOwned, scanIncomplete)) {
                            recoveredCount++;
                        }
                    }

                    LogUtil.info(WorkflowManagerImpl.class.getName(), "Recovered " + recoveredCount + " stuck activities");
                    // A restart that failed with an error leaves its activity stuck, so such a scan does
                    // not count as having covered its candidates and the follow-up scan tries again.
                    if (recoveryLeaseOwned.get() && !scanIncomplete.get()) {
                        WorkflowRecoveryUtil.recordCompletedScan(profile, scanStartNanos);
                    }
                } catch (Exception ex) {
                    LogUtil.error(getClass().getName(), ex, "");
                } finally {
                    recoveryLeaseOwned.set(false);
                    if (lockHeartbeatThread != null) {
                        lockHeartbeatThread.interrupt();
                    }
                    try {
                        workflowAssignmentDao.releaseRecoveryLock(lockKey, ownerId);
                    } catch (Exception e) {
                        LogUtil.error(getClass().getName(), e, "Fail to release workflow recovery lock " + lockKey);
                    }
                }
              } finally {
                  WorkflowRecoveryUtil.finishRecovery(profile);
              }
            }
        }, false);
        try {
            stuckActivitiesRecover.setDaemon(true);
            stuckActivitiesRecover.start();
        } catch (RuntimeException | Error e) {
            // The reservation is otherwise released only by the worker's own finally block, so a worker
            // that never started would block every later scan of this profile for the life of the JVM.
            WorkflowRecoveryUtil.finishRecovery(profile);
            throw e;
        }
    }
    
    /**
     * Claims one stale activity for this node, restarts it, and releases the claim afterwards.
     *
     * Kept separate from {@link #internalRecoverStuckToolActivities()} so the claim guard can be
     * exercised without Shark or a recovery thread: an activity this node did not claim must have its
     * execution marker left completely alone, because that marker is what stops a tool still running
     * on another node from being restarted underneath itself. See issue #1531.
     *
     * @param processDefId
     * @param processId
     * @param activityId
     * @param ownerId this node's recovery owner id
     * @param staleTimeout how long without a heartbeat before an execution counts as abandoned
     * @param lockKey the cross-node recovery lock to keep alive while this activity is handled
     * @param recoveryLeaseOwned cleared when the lease renewal that precedes the claim fails, so the
     *                           caller stops the scan
     * @param scanIncomplete set when the restart failed with an error rather than being skipped, so the
     *                       caller does not report the scan as having covered this activity
     * @return true when the activity was actually restarted
     */
    protected boolean recoverOneStuckActivity(final String processDefId, final String processId, final String activityId, final String ownerId, final long staleTimeout, final String lockKey, final AtomicBoolean recoveryLeaseOwned, final AtomicBoolean scanIncomplete) {
        boolean activityClaimed = false;

        try {
            // Claim each activity separately because the initial candidate list may already be stale.
            WorkflowAssignmentDao.RecoveryClaim claim = workflowAssignmentDao.claimActivityForRecoveryIfLockOwned(
                    lockKey, activityId, ownerId, staleTimeout);
            if (claim == WorkflowAssignmentDao.RecoveryClaim.LEASE_LOST) {
                recoveryLeaseOwned.set(false);
                return false;
            }
            if (claim != WorkflowAssignmentDao.RecoveryClaim.CLAIMED) {
                // The live owner can be this very node, so never report it as "another node" - name it.
                String executionOwner = getActivityExecutionOwnerQuietly(activityId);
                LogUtil.info(WorkflowManagerImpl.class.getName(), "Skipping recovery for " + activityId
                        + " because it could not be claimed"
                        + (executionOwner != null ? " - it is still being executed by " + executionOwner : ""));
                return false;
            }
            activityClaimed = true;

            Boolean recovered = doRecoverInTransaction(processDefId, processId, activityId, ownerId, staleTimeout);
            if (Boolean.TRUE.equals(recovered)) {
                LogUtil.info(WorkflowManagerImpl.class.getName(), "Recovered " + activityId);
                return true;
            }
            if (recovered == null) {
                scanIncomplete.set(true);
            }
            return false;
        } catch (Exception e) {
            LogUtil.error(getClass().getName(), e, "Fail to restart activity " + activityId);
            scanIncomplete.set(true);
            return false;
        } finally {
            // Only release a claim this node actually took. Clearing a marker that belongs to a live
            // execution elsewhere would remove that execution's protection against being recovered.
            // Only the RECOVERING claim is released: if the restart ran the tool and rolled back, the
            // tool's own RUNNING marker is deliberately left to age into stale recovery.
            if (activityClaimed) {
                try {
                    workflowAssignmentDao.releaseActivityRecoveryClaim(activityId, ownerId);
                } catch (Exception e) {
                    LogUtil.error(getClass().getName(), e, "Fail to release recovery claim for " + activityId);
                }
            }
        }
    }

    /**
     * Restarts one already-claimed activity through Shark, in its own transaction.
     *
     * <p>Split out of {@link #recoverOneStuckActivity} so the claim guard around it can be unit tested
     * without a Shark engine: this is the only part of the per-activity path that needs one.
     *
     * <p>Rechecks eligibility as its first act inside the transaction, because the candidate list was
     * read before the claim and the activity may have moved on since. Exceptions are logged and reported
     * as a null result rather than propagated, so one bad activity cannot abort the whole scan.
     *
     * @param processDefId
     * @param processId
     * @param activityId the activity this node has already claimed via
     *                   {@link org.joget.workflow.model.dao.WorkflowAssignmentDao#claimActivityForRecovery}
     * @param ownerId this node's recovery owner id, used to confirm the claim is still ours
     * @param staleTimeout how long without a heartbeat before an execution counts as abandoned, in millis
     * @return {@link Boolean#TRUE} only if Shark actually restarted the activity, {@link Boolean#FALSE}
     *         when it was skipped, null when the restart failed with an error
     */
    protected Boolean doRecoverInTransaction(final String processDefId, final String processId, final String activityId, final String ownerId, final long staleTimeout) {
        return transactionTemplate.execute(new TransactionCallback<Boolean>() {
            @Override
            public Boolean doInTransaction(TransactionStatus transactionStatus) {
                SharkConnection sc = null;

                try {
                    // Recheck inside the recovery transaction in case a tool resumed after the candidate
                    // list was read. Passing the process id matters: the recheck locks the process row
                    // before the activity row, matching the order CustomWfActivityWrapper takes them in
                    // below, so recovery queues behind concurrent engine traffic instead of deadlocking
                    // with it. See issue #1531.
                    if (!workflowAssignmentDao.isActivityRecoverableForOwnerUsingDatabaseTime(processId, activityId, ownerId, staleTimeout)) {
                        LogUtil.info(WorkflowManagerImpl.class.getName(), "Skipping recovery for " + activityId + " because it is no longer a recovery candidate");
                        return Boolean.FALSE;
                    }

                    sc = connect();
                    WMSessionHandle sessionHandle = sc.getSessionHandle();

                    CustomWfActivityWrapper wrapper = new CustomWfActivityWrapper(sessionHandle, processDefId, processId, activityId);
                    wrapper.getProcessImpl().setReadOnly(false);
                    CustomWfActivityImpl activity = (CustomWfActivityImpl) wrapper.getActivityImpl();
                    return activity.recoverStuckActivity(sessionHandle);
                } catch (Exception e) {
                    LogUtil.error(getClass().getName(), e, "Fail to restart activity " + activityId);
                } finally {
                    try {
                        disconnect(sc);
                    } catch (Exception e) {
                        LogUtil.error(getClass().getName(), e, "");
                    }
                }

                return null;
            }
        });
    }

    /**
     * Best-effort lookup of the node executing an activity, for log messages only.
     *
     * <p>Exists so the skip message can name the node that actually holds the execution. That node can be
     * the scanning node itself, and the message used to assert "another node" unconditionally, which
     * misleads triage during exactly the incident this recovery exists for. When there is nothing to
     * name, callers omit the clause rather than guess.
     *
     * @param activityId
     * @return the owning node's id, or null when there is no marker, the owner id is blank, or the read
     *         failed - a diagnostic lookup must never abort the scan of the remaining candidates
     */
    protected String getActivityExecutionOwnerQuietly(String activityId) {
        try {
            String ownerId = workflowAssignmentDao.getActivityExecutionOwner(activityId);
            if (ownerId != null && !ownerId.trim().isEmpty()) {
                return ownerId;
            }
        } catch (Exception e) {
            LogUtil.debug(WorkflowManagerImpl.class.getName(), "Could not read the execution owner of " + activityId + ": " + e.getMessage());
        }
        return null;
    }

    /**
     * Starts a daemon thread that keeps this node's recovery lock fresh for as long as the scan runs.
     *
     * <p>Without it, a scan that takes longer than the stale timeout would let its own lock expire and a
     * second node would start scanning alongside it. The caller owns the returned thread and must clear
     * {@code running} and interrupt it when the scan ends. An interrupt while {@code running} is still
     * set is not a stop and does not delay the next heartbeat: any code holding the thread can send one,
     * and ending or postponing the heartbeat would let the lease expire under a scan that is still running.
     *
     * @param lockKey the lock to refresh
     * @param ownerId this node's recovery owner id
     * @param staleTimeout how long a lock survives without a heartbeat, in millis; the heartbeat interval
     *                     is derived from it so the lock is refreshed several times over before expiring
     * @param running set to false by the caller to stop the thread
     * @return the started thread
     */
    protected Thread startRecoveryLockHeartbeatThread(final String lockKey, final String ownerId, final long staleTimeout, final AtomicBoolean running) {
        Thread heartbeatThread = new PluginThread(new Runnable() {
            @Override
            public void run() {
                // Heartbeat often enough to survive long recovery batches, but cap the rate to avoid noisy DB writes.
                long interval = Math.min(WorkflowRecoveryUtil.DEFAULT_HEARTBEAT_INTERVAL_SECONDS * 1000, Math.max(10000, staleTimeout / WorkflowRecoveryUtil.HEARTBEATS_PER_STALE_TIMEOUT));
                long next = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(interval);
                while (running.get()) {
                    try {
                        long remaining = next - System.nanoTime();
                        if (remaining > 0) {
                            TimeUnit.NANOSECONDS.sleep(remaining);
                        }
                        next = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(interval);
                        if (running.get()) {
                            if (!workflowAssignmentDao.heartbeatRecoveryLock(lockKey, ownerId)) {
                                running.set(false);
                                LogUtil.warn(WorkflowManagerImpl.class.getName(),
                                        "Workflow recovery lease was lost for " + lockKey);
                            }
                        }
                    } catch (InterruptedException e) {
                        // the loop ends only once the caller has cleared running
                    } catch (Exception e) {
                        LogUtil.error(WorkflowManagerImpl.class.getName(), e, "Could not update workflow recovery lock heartbeat for " + lockKey);
                    }
                }
            }
        }, false);
        heartbeatThread.setDaemon(true);
        heartbeatThread.start();
        return heartbeatThread;
    }

    /**
     * Internal method used to checks deadlines.
     * @param instancesPerTransaction
     * @param failuresToIgnore
     * @deprecated deadline checking is batched by {@link org.joget.workflow.shark.DeadlineChecker}
     */
    @Deprecated
    public void internalCheckDeadlines(int instancesPerTransaction, int failuresToIgnore) {
        SharkConnection sc = null;

        try {
            sc = connect();

            WMSessionHandle shandle = sc.getSessionHandle();
            Shark shark = Shark.getInstance();

            shark.getExecutionAdministration().checkDeadlinesWithFiltering(shandle, null);
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }
    
    /**
     * Internal method used to updates workflow variable and deadline of migrated process instance
     * @param process
     * @param acts
     */
    public void internalUpdateMigratedProcess(MigrateProcess process, Collection<MigrateActivity> acts) {
        SharkConnection sc = null;

        try {
            sc = connect();

            WMSessionHandle shandle = sc.getSessionHandle();
            Shark shark = Shark.getInstance();
            
            boolean updatedProcess = false;
            Set<String> missingVariables = null;
            for (MigrateActivity a : acts) {
                CustomWfActivityWrapper wrapper = new CustomWfActivityWrapper(shandle, process.getName(), a.getProcessId(), a.getId());
                if (!updatedProcess) {
                    missingVariables = ((CustomWfProcessImpl) wrapper.getProcessImpl()).migration(shandle);
                    updatedProcess = true;
                }
                ((CustomWfActivityImpl) wrapper.getActivityImpl()).migration(shandle, missingVariables);
            }
            
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }
    
    /**
     * Returns all the id of running process instances
     * @return 
     */
    public Collection<String> getRunningProcessIds() {
        return workflowAssignmentDao.getProcessIdsByRequester(null, null, null, "open.running");
    }
    
    /**
     * Returns all the id of running process instances by requester
     * @param packageId
     * @param processDefId
     * @param username
     * @return 
     */
    public Collection<String> getRunningProcessIdsByRequester(String packageId, String processDefId, String username) {
        return workflowAssignmentDao.getProcessIdsByRequester(packageId, processDefId, username, "open");
    }
    
    /**
     * Internal method used to checks deadlines for selected process instances.
     * <p>
     * The caller is responsible for claiming or otherwise serializing these process ids before invoking
     * this method. This method intentionally performs only the Shark deadline execution.
     *
     * @param pids
     * @return the status of the method call
     */
    public boolean internalCheckDeadlines(String[] pids) {
        SharkConnection sc = null;
        boolean success = false;

        try {
            sc = connect();
            WMSessionHandle shandle = sc.getSessionHandle();
            Shark shark = Shark.getInstance();

            shark.getExecutionAdministration().checkDeadlinesForProcesses(shandle, pids);
            success = true;
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        return success;
    }

    /**
     * Internal method used to delete a process instance only if it is completed.
     * @param procInstanceId 
     */
    public void internalRemoveProcessOnComplete(String procInstanceId) {
        SharkConnection sc = null;
        try {
            sc = connect();

            WMSessionHandle sessionHandle = sc.getSessionHandle();
            Shark shark = Shark.getInstance();
            ExecutionAdministration ea = shark.getExecutionAdministration();

            WfProcessIterator pi = sc.get_iterator_process();
            ProcessFilterBuilder pieb = shark.getProcessFilterBuilder();
            WMFilter filter = pieb.addIdEquals(sessionHandle, procInstanceId);

            pi.set_query_expression(pieb.toIteratorExpression(sessionHandle, filter));

            WfProcess[] wfProcessList = pi.get_next_n_sequence(0);
            WfProcess wfProcess = null;

            if (wfProcessList != null && wfProcessList.length > 0) {
                wfProcess = wfProcessList[0];
            }

            if (wfProcess != null && wfProcess.state().startsWith(SharkConstants.STATEPREFIX_CLOSED)) {
                try {
                    WorkflowHelper workflowHelper = (WorkflowHelper) WorkflowUtil.getApplicationContext().getBean("workflowHelper");
                    if (workflowHelper != null) {
                        Object appDef = workflowHelper.getAppDefinitionForWorkflowProcess(procInstanceId);
                        if (appDef != null) {
                            workflowHelper.setCurrentAppDefinition(appDef);
                        }
                    }
                } catch (Exception e) {
                    // ignore if app-related classes are not available
                }
                
                WorkflowUtil.addAuditTrail(this.getClass().getName(), "processCompleted", procInstanceId, new Class[]{procInstanceId.getClass()}, new Object[]{procInstanceId}, null);

                try {
                    WorkflowHelper workflowHelper = (WorkflowHelper) WorkflowUtil.getApplicationContext().getBean("workflowHelper");
                    if (workflowHelper != null) {
                        workflowHelper.resetAppDefinition();
                    }
                } catch (Exception e) {
                    // ignore
                }
                
                String processOnCompletion = WorkflowUtil.getSystemSetupValue("deleteProcessOnCompletion");
                if ("true".equalsIgnoreCase(processOnCompletion) || "archive".equalsIgnoreCase(processOnCompletion)) {
                    
                    if ("archive".equalsIgnoreCase(processOnCompletion)) {
                        //save process link history
                        WorkflowProcessLink link = getWorkflowProcessLink(procInstanceId);
                        if (link != null) {
                            workflowProcessLinkDao.addWorkflowProcessLinkHistory(link);
                        }
                        
                        saveProcessHistory(wfProcess, sessionHandle, null);
                    }
                    
                    ea.deleteProcessesWithFiltering(sessionHandle, filter);
                }
            }
        } catch (Exception e) {
            LogUtil.error(WorkflowManagerImpl.class.getName(), e, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
    }

    /**
     * Gets the parent process instance id of a process instance
     * @param processId
     * @return 
     */
    public WorkflowProcessLink getWorkflowProcessLink(String processId) {
        return workflowProcessLinkDao.getWorkflowProcessLink(processId);
    }

    
    public void internalAddWorkflowProcessLink(String parentProcessId, String processInstanceId) {
        workflowProcessLinkDao.addWorkflowProcessLink(parentProcessId, processInstanceId);
    }

    /**
     * Internal method used to delete the processes link
     * @param wfProcessLink 
     */
    public void internalDeleteWorkflowProcessLink(WorkflowProcessLink wfProcessLink) {
        workflowProcessLinkDao.delete(wfProcessLink);
    }

    /**
     * Replaces the WorkflowManager.LATEST in process def id to the latest process def id 
     * @param processDefId
     * @return 
     */
    public String getConvertedLatestProcessDefId(String processDefId) {
        if (processDefId.contains(":")) {
            processDefId = processDefId.replaceAll(":", "#");
        }
        
        if (processDefId != null && processDefId.contains(LATEST)) {
            ApplicationContext appContext = WorkflowUtil.getApplicationContext();
            WorkflowHelper workflowMapper = (WorkflowHelper) appContext.getBean("workflowHelper");
        
            String currentVersion = workflowMapper.getPublishedPackageVersion(processDefId.split("#")[0]);

            if (currentVersion != null && currentVersion.trim().length() > 0) {
                processDefId = processDefId.replace(LATEST, currentVersion);
            }
        }
        return processDefId;
    }

    /**
     * Checks the current user is allow to start a process
     * @param processDefId
     * @return 
     */
    public Boolean isUserInWhiteList(String processDefId) {
        String temp[] = processDefId.split("#");
        if (temp.length != 3) {
            return true;
        }

        processDefId = getConvertedLatestProcessDefId(processDefId);

        String tempInfo[] = processDefId.split("#");

        String currentUsername = getWorkflowUserManager().getCurrentUsername();

        List<String> userlist = WorkflowUtil.getAssignmentUsers(tempInfo[0], processDefId, "", tempInfo[1], "", "", "processStartWhiteList");
        if (userlist != null && userlist.size() > 0) {
            boolean inWhiteList = false;
            for (String username : userlist) {
                if (username.equals(currentUsername)) {
                    inWhiteList = true;
                    break;
                }
            }

            return inWhiteList;
        } else {
            return false;
        }
    }
    
    /**
     * Gets the usernames of process activity for process version migration
     * @param processId
     * @param activityDefId
     * @return 
     */
    public List<String> getMigrationAssignmentUserList(String processId, String activityDefId) {
        String key = processId + "_" + activityDefId;
        HashMap<String, List<String>> userListMap = (HashMap<String, List<String>>) migrationAssignmentUserList.get();
        
        //remove after retrieved
        List<String> users = userListMap.get(key);
        if (users != null) {
            userListMap.remove(key);
            return users;
        }

        // Fallback lookup mechanism in the case of truncated key
        for (String storedKey : userListMap.keySet()) {
            if (storedKey.startsWith(key)) {
                users = userListMap.get(storedKey);
                userListMap.remove(storedKey);
                return users;
            }
        }
        
        return null;
    }

    protected PackageAdministration getSharkPackageAdmin(WMSessionHandle sessionHandle) throws Exception {
        Shark shark = Shark.getInstance();
        PackageAdministration pa = shark.getPackageAdministration();

        // check for changed profile
        String currentProfile = DynamicDataSourceManager.getCurrentProfile();
        boolean profileChanged = (currentProfile != null && !currentProfile.equals(previousProfile));
        previousProfile = currentProfile;
        if (profileChanged) {
            // clear process definition cache
            synchronized (this) {
                pa.clearXPDLCache(sessionHandle);
            }
        }

        return pa;
    }

    public Date getDueDateProceedByPlugin(String processId, String activityId, long limitInSecond, Date createdTime, Date startTime) {
        WorkflowDeadline deadline = new WorkflowDeadline();
        deadline.setDeadlineLimit(limitInSecond * 1000);

        ApplicationContext appContext = WorkflowUtil.getApplicationContext();
        WorkflowHelper workflowMapper = (WorkflowHelper) appContext.getBean("workflowHelper");

        WorkflowDeadline newDeadline = workflowMapper.executeDeadlinePlugin(processId, activityId, deadline, null, startTime, createdTime);

        Calendar calendar = Calendar.getInstance();
        calendar.setTime(createdTime);
        calendar.add(Calendar.SECOND, (int) (newDeadline.getDeadlineLimit()/1000));
        return calendar.getTime();
    }

    public double getServiceLevelValue(Date startedDate, Date finishDate, Date dueDate) {
        Date todayDate = new Date();
        if (startedDate != null && dueDate != null) {
            try {
                long currentTime = todayDate.getTime();
                long startedTime = startedDate.getTime();
                long dueTime = dueDate.getTime();

                if (finishDate != null) {
                    long completedTime = finishDate.getTime();
                    if (completedTime < dueTime) {
                        return 100 - ((((double) (completedTime - startedTime)) / ((double) (dueTime - startedTime))) * 100);
                    } else {
                        return 0;
                    }
                } else {
                    if (currentTime < dueTime) {
                        return 100 - ((((double) (currentTime - startedTime)) / ((double) (dueTime - startedTime))) * 100);
                    } else {
                        return 0;
                    }
                }
            } catch (Exception e) {
                LogUtil.error(WorkflowManagerImpl.class.getName(), e, "");
            }
        }
        return -1;
    }
    
    protected String convertTimeInSecondsToString(long timeInSeconds) {
        long timeInMinutes = (long) timeInSeconds / 60;
        long timeInHours = (long) timeInMinutes / 60;
        long timeInDays = (long) timeInHours / 24;
                    
        String temp = "";
        
        if (timeInSeconds < 60) {
            temp = timeInSeconds + " second(s)";
        } else if (timeInSeconds >= 60 && timeInMinutes < 60) {
            temp = timeInMinutes + " minutes(s) " + (timeInSeconds % 60) + " second(s)";
        } else if (timeInMinutes >= 60 && timeInHours < 24) {
            temp = timeInHours + " hour(s) " + (timeInMinutes % 60) + " minute(s) " + (timeInSeconds % 60) + " second(s)";
        } else if (timeInHours >= 24) {
            temp = timeInDays + " day(s) " + (timeInHours % 24) + " hour(s) " + (timeInMinutes % 60) + " minutes(s) " + (timeInSeconds % 60) + " second(s)";
        }
        
        return temp;
    }
    
    protected WorkflowActivity getNextActivity(WMSessionHandle sessionHandle, WfProcessMgr mgr, AdminMisc admin, XPDLBrowser xpdl, String processId, WfActivity[] activityList) {
        try {
            for (WfActivity wfAct : activityList) {
                String activityId = wfAct.key();
                WMEntity activityEntity = admin.getActivityDefinitionInfo(sessionHandle, processId, activityId);

                //check for tool
                WMEntityIterator activityEntityIterator = xpdl.listEntities(sessionHandle, activityEntity, null, true);
                while (activityEntityIterator.hasNext()) {
                    WMEntity entity = (WMEntity) activityEntityIterator.next();
                    if (entity.getType().equalsIgnoreCase("tool") || entity.getType().equalsIgnoreCase("route")) {
                        break;
                    } else if (entity.getType().equalsIgnoreCase("subflow")) { //redirect to the first activity id from sub flow
                        WfProcess[] wfProcesses = wfAct.get_sequence_performer(0);
                        WfProcess wfProcess = (wfProcesses.length > 0 ? wfProcesses[0] : null);
                        if (wfProcess != null) {
                            WfActivity[] wfActivityTempList = wfProcess.get_sequence_step(0);
                            WorkflowActivity act = getNextActivity(sessionHandle, mgr, admin, xpdl, wfProcess.key(), wfActivityTempList);
                            if (act != null) {
                                return act;
                            }
                        }
                    } else {
                        WfAssignment ass = getSharkAssignment(connect(), activityId);
                        if (ass != null) {
                            WorkflowActivity activityStarted = new WorkflowActivity();
                            activityStarted.setId(activityId);
                            return activityStarted;
                        }
                    }
                }
            }
        } catch (Exception e) {}
        return null;
    }
    
    public long getActivityLimit(String processDefId, String activityDefId) {
        SharkConnection sc = null;
        long limitInS = -1;
        try {
            sc = connect();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            Shark shark = Shark.getInstance();
            XPDLBrowser xpdl = shark.getXPDLBrowser();
            
            org.enhydra.shark.xpdl.elements.WorkflowProcess wp = SharkUtil.getWorkflowProcess(sessionHandle, processDefId);
            Activity wa = wp.getActivity(activityDefId);
            
            //get limit
            double limit = -1;
            WMFilter filter = new WMFilter();
            filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
            filter.setAttributeName("Name");
            filter.setFilterString("Limit");
            
            WMAttributeIterator actAttributeIterator = xpdl.listAttributes(sessionHandle, SharkUtil.createBasicEntity(wa), filter, true);
            WMAttribute[] actAttributeList = null;
            if (actAttributeIterator != null) {
                actAttributeList = actAttributeIterator.getArray();
            }
            
            if (actAttributeList != null) {
                if (actAttributeList[0].getValue() != null && !actAttributeList[0].getValue().equals("")) {
                    try {
                        limit = Double.parseDouble((String) actAttributeList[0].getValue());
                    } catch (Exception e) {}
                }
            }
            
            if (limit != -1) {
                //get duration unit
                String durationUnit = "";
                filter = new WMFilter();
                filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
                filter.setAttributeName("Type");
                filter.setFilterString("ProcessHeader");
                
                WMEntityIterator procEntityIterator = xpdl.listEntities(sessionHandle, SharkUtil.createBasicEntity(wp), filter, true);
                WMEntity[] procEntityList = null;
                if (procEntityIterator != null) {
                    procEntityList = procEntityIterator.getArray();
                }

                if (procEntityList != null) {
                    WMEntity ent = procEntityList[0];

                    filter = new WMFilter();
                    filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
                    filter.setAttributeName("Name");
                    filter.setFilterString("DurationUnit");

                    WMAttributeIterator procAttributeIterator = xpdl.listAttributes(sessionHandle, ent, filter, true);
                    WMAttribute[] procAttributeList = null;
                    if (procAttributeIterator != null) {
                        procAttributeList = procAttributeIterator.getArray();
                    }

                    if (procAttributeList != null) {
                        durationUnit = (String) procAttributeList[0].getValue();
                    }
                }
            
                if (!durationUnit.equals("")) {
                    if (durationUnit.equals("D")) {
                        limitInS = Math.round(limit * 24 * 60 * 60);
                    } else if (durationUnit.equals("h")) {
                        limitInS = Math.round(limit * 60 * 60);
                    } else if (durationUnit.equals("m")) {
                        limitInS = Math.round(limit * 60);
                    } else if (durationUnit.equals("s")) {
                        limitInS = Math.round(limit);
                    }
                }
            }
            
        } catch (Exception e) {
            LogUtil.error(getClass().getName(), e, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
            
        return limitInS;    
    }
    
    protected WMFilter getUserFilter(WMSessionHandle sessionHandle, AssignmentFilterBuilder aieb, String username) throws Exception {
        Map<String, Collection<String>> replacementUsers = WorkflowUtil.getReplacementUsers(username);

        if (replacementUsers == null || replacementUsers.isEmpty()) {
            return aieb.addUsernameEquals(sessionHandle, StringEscapeUtils.escapeSql(username));
        } else {
            Collection<WMFilter> filters = new ArrayList<WMFilter>();
            filters.add(aieb.addUsernameEquals(sessionHandle, StringEscapeUtils.escapeSql(username)));
            
            for (String u : replacementUsers.keySet()) {
                Collection<String> processes = replacementUsers.get(u);
                WMFilter tempFilter = aieb.addUsernameEquals(sessionHandle, StringEscapeUtils.escapeSql(u));
                
                if (processes != null && !processes.isEmpty()) {
                    Collection<WMFilter> processesfilters = new ArrayList<WMFilter>();
                    for (String p : processes) {
                        String[] temp = p.split(":");
                        if (temp.length > 0 && !temp[0].isEmpty()) {
                            WMFilter pFilter = aieb.addPackageIdEquals(sessionHandle, temp[0]);
                            if (temp.length > 1 && !temp[1].isEmpty()) {
                                pFilter = aieb.and(sessionHandle, pFilter, aieb.addProcessDefIdEquals(sessionHandle, temp[1]));
                            }
                            processesfilters.add(pFilter);
                        }
                    }
                    if (!processesfilters.isEmpty()) {
                        tempFilter = aieb.and(sessionHandle, tempFilter, aieb.orForArray(sessionHandle, processesfilters.toArray(new WMFilter[0])));
                    }
                }
                
                filters.add(tempFilter);
            }
            return aieb.orForArray(sessionHandle, filters.toArray(new WMFilter[0]));
        }
    }

    /**
     * Gets previous activities already executed in the current process, up until and including the current active activity
     * @param activityId
     * @param includeTools Set to true to also include Tool elements in the results
     * @return null if specified activity not found
     */
    public Collection<WorkflowActivity> getPreviousActivities(String activityId, boolean includeTools) {
        Collection<WorkflowActivity> previousActivities = new ArrayList<WorkflowActivity>();
        
        if (activityId != null && !activityId.isEmpty()) {
            // get activity
            WorkflowActivity currentActivity = getActivityById(activityId);
            if (currentActivity == null || currentActivity.getProcessId() == null) {
                return null;
            }
            SharkConnection sc = null;
            try {
                sc = connect();
                Shark shark = Shark.getInstance();
                AdminMisc admin = shark.getAdminMisc();
                WMSessionHandle sessionHandle = sc.getSessionHandle();
                XPDLBrowser xpdl = shark.getXPDLBrowser();
                String processId = currentActivity.getProcessId();
                // get and loop through linked processes
                Collection<WorkflowProcessLink> processLinks = workflowProcessLinkDao.getLinks(processId);
                for (WorkflowProcessLink l : processLinks) {
                    // get and loop through completed activities
                    List<WorkflowActivity> activityList = (List<WorkflowActivity>)getActivityList(l.getProcessId(), 0, Integer.MAX_VALUE, "dateCreated", false);
                    if (activityList != null && !activityList.isEmpty()) {
                        for (WorkflowActivity act : activityList) {
                            // determine activity type
                            WMEntity activityEntity = admin.getActivityDefinitionInfo(sessionHandle, l.getProcessId(), act.getId());
                            WMEntityIterator activityEntityIterator = xpdl.listEntities(sessionHandle, activityEntity, null, true);
                            if (activityEntityIterator.hasNext()) {
                                WMEntity entity = (WMEntity) activityEntityIterator.next();
                                if (entity.getType().equalsIgnoreCase("tool") || entity.getType().equalsIgnoreCase("route") || entity.getType().equalsIgnoreCase("subflow")) {
                                    if (includeTools && entity.getType().equalsIgnoreCase("tool")) {
                                        act.setType(entity.getType());
                                    } else {
                                        continue;
                                    }
                                }
                            }
                            // add activity to result
                            WorkflowActivity tact = getRunningActivityInfo(act.getId());
                            act.setCreatedTime(tact.getCreatedTime());
                            act.setFinishTime(tact.getFinishTime());
                            act.setPerformer(tact.getPerformer());
                            act.setAssignmentUsers(tact.getAssignmentUsers());
                            act.setStatus(tact.getStatus());
                            previousActivities.add(act);
                        }
                    }
                }
            } catch (Exception ex) {
                LogUtil.error(getClass().getName(), ex, "Error retrieving previous activities");
            } finally {
                try {
                    disconnect(sc);
                } catch (Exception e) {
                    LogUtil.error(getClass().getName(), e, "Error closing Shark connection");
                }
            }
        }
        return previousActivities;
    }
    
    /**
     * Gets the next possible activities
     * @param activityId
     * @param includeTools Set to true to also include Tool elements in the results
     * @return null if specified activity not found
     */
    public Collection<WorkflowActivity> getNextActivities(String activityId, boolean includeTools) {
        return getNextActivities(activityId, includeTools, null);
    }
    
    /**
     * Gets the next possible activities
     * @param activityId
     * @param includeTools Set to true to also include Tool elements in the results
     * @param activities
     * @return null if specified activity not found
     */
    protected Collection<WorkflowActivity> getNextActivities(String activityId, boolean includeTools, Collection<WorkflowActivity> activities) {
        Collection<WorkflowActivity> nextActivities = (activities != null) ? activities : new ArrayList<WorkflowActivity>();
        if (activityId != null && !activityId.trim().isEmpty()) {
            WorkflowActivity currentActivity = getActivityById(activityId);
            if (currentActivity == null || currentActivity.getProcessId() == null) {
                return null;
            }
            String processDefId = currentActivity.getProcessDefId();
            nextActivities = SharkUtil.getNextActivities(processDefId, currentActivity.getActivityDefId(), currentActivity.getProcessId(), activityId, includeTools, nextActivities);
        }                
        return nextActivities;
    }
    
    /**
     * Gets running activity id by using form record id
     * 
     * @param id
     * @param processDefId
     * @param activityDefId
     * @param username
     * @return 
     */
    public String getRunningActivityIdByRecordId(String id, String processDefId, String activityDefId, String username) {
        return workflowAssignmentDao.getRunningActivityIdByRecordId(id, processDefId, activityDefId, username);
    }
    
    /**
     * Gets assignment by using form record id
     * 
     * @param id
     * @param processDefId
     * @param activityDefId
     * @param username
     * @return 
     */
    public WorkflowAssignment getAssignmentByRecordId(String id, String processDefId, String activityDefId, String username) {
        return workflowAssignmentDao.getAssignmentByRecordId(id, processDefId, activityDefId, username);
    }
    
    /**
     * Gets next assignment by current completed assignment
     * 
     * @param assignment
     * @return 
     */
    public WorkflowAssignment getNextAssignmentByCurrentAssignment(WorkflowAssignment assignment) {
        if (assignment == null) {
            return null;
        }
        WorkflowAssignment nextAss = getAssignmentByProcess(assignment.getProcessId());
        if (nextAss == null && assignment.isSubflow()) {
            //get parent process id and try get assignment again
            WorkflowProcessLink link = workflowProcessLinkDao.getWorkflowProcessLink(assignment.getProcessId());
            if (link != null) {
                String parentProcessId = link.getParentProcessId();
                nextAss = getAssignmentByProcess(parentProcessId);
            }
        }
        return nextAss;
    }
    
    /**
     * Check participant has human activities
     * 
     * @param processDefId
     * @param participantId
     * @return 
     */
    @Override
    public boolean participantHasActivities(String processDefId, String participantId) {
        boolean hasActivities = false;

        SharkConnection sc = null;

        try {

            sc = connect();

            Shark shark = Shark.getInstance();
            AdminMisc admin = shark.getAdminMisc();
            WMSessionHandle sessionHandle = sc.getSessionHandle();
            getSharkPackageAdmin(sessionHandle); // invoke this to clear xpdl cache

            WMEntity ent = admin.getProcessDefinitionInfoByUniqueProcessDefinitionName(sessionHandle, processDefId);
            XPDLBrowser xpdlBrowser = shark.getXPDLBrowser();
            
            WMEntity[] activities = WMEntityUtilities.getAllActivities(sessionHandle, xpdlBrowser, ent);
            for (int i = 0; i < activities.length; i++) {
                WMEntity entity = activities[i];
                
                String performer = WMEntityUtilities.getAttributeValue(sessionHandle, xpdlBrowser, entity, "Performer");
                if (performer == null || !performer.equals(participantId)) {
                    continue;
                }
                
                //check activity type
                WMEntityIterator activityEntityIterator = xpdlBrowser.listEntities(sessionHandle, entity, null, true);
                while (activityEntityIterator.hasNext()) {
                    WMEntity actEnt = (WMEntity) activityEntityIterator.next();
                    if (actEnt.getType().equalsIgnoreCase("tool") || actEnt.getType().equalsIgnoreCase("route")) {
                        break;
                    } else if (actEnt.getType().equalsIgnoreCase("subflow") || actEnt.getType().equalsIgnoreCase("no")) {
                        hasActivities = true;
                        break;
                    }
                }
                if (hasActivities) {
                    return hasActivities;
                }
            }

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            try {
                disconnect(sc);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "");
            }
        }
        
        try {
            Object appDef = null;
            WorkflowHelper workflowHelper = (WorkflowHelper) WorkflowUtil.getApplicationContext().getBean("workflowHelper");
            if (workflowHelper != null) {
                appDef = workflowHelper.getAppDefinitionWithProcessDefId(processDefId);
            }
            if (appDef != null) {
                WorkflowUtil.addAuditTrail(this.getClass().getName(), "participantHasActivities", null, new Class[]{String.class, String.class, appDef.getClass()}, new Object[]{processDefId, participantId, appDef}, hasActivities);
            } else {
                WorkflowUtil.addAuditTrail(this.getClass().getName(), "participantHasActivities", null, new Class[]{String.class, String.class}, new Object[]{processDefId, participantId}, hasActivities);
            }
        } catch (Exception e) {
            // ignore
        }
        
        return hasActivities;
    }
    
    protected void saveProcessHistory(WfProcess wfProcess, WMSessionHandle sessionHandle, Map<String, Object> tempCache) throws Exception {
        if (tempCache == null) {
            tempCache = new HashMap<String, Object>();
        }
        
        SharkProcessHistory history = new SharkProcessHistory();
        CustomWfProcessImpl process = SharkUtil.getProcess(sessionHandle, wfProcess.key());
        WfProcessMgr manager = wfProcess.manager();

        history.setProcessDefId(manager.name());
        history.setProcessId(wfProcess.key());
        history.setProcessName(wfProcess.name());
        history.setState(wfProcess.state());
        history.setVersion(manager.version());
        history.setResourceRequesterId(process.getResourceRequesterId(sessionHandle));
        history.setProcessRequesterId(process.getActivityRequesterProcessId(sessionHandle));
        history.setCreated(process.getCreationTime(sessionHandle));
        history.setStarted(process.getStartTime(sessionHandle));
        history.setLastStateTime(process.last_state_time(sessionHandle).getTime());
        
        WorkflowProcessLink link = workflowProcessLinkDao.getWorkflowProcessLinkHistory(history.getProcessId());
        if (link == null) {
            //For first time migration, get from process link table
            link = workflowProcessLinkDao.getWorkflowProcessLink(history.getProcessId());         
            if (link == null) {
                link = new WorkflowProcessLink();
                link.setProcessId(history.getProcessId());
                link.setParentProcessId(history.getProcessId());
                link.setOriginProcessId(history.getProcessId());
            }           
            workflowProcessLinkDao.addWorkflowProcessLinkHistory(link);
        }
        history.setLink(link);

        long limitInSecond = 0;
        String limitStr = "";
        String durationUnit = "";
        if (tempCache.containsKey("LIMIT::"+history.getProcessDefId())) {
            limitInSecond = (long) tempCache.get("LIMIT::"+history.getProcessDefId());
            limitStr = (String) tempCache.get("LIMIT_STR::"+history.getProcessDefId());
            durationUnit = (String) tempCache.get("UNIT::"+history.getProcessDefId());
        } else {
            double limit = -1;
            Shark shark = Shark.getInstance();
            XPDLBrowser xpdl = shark.getXPDLBrowser();
            AdminMisc admin = shark.getAdminMisc();
            WMEntity processEnt = admin.getProcessDefinitionInfoByUniqueProcessDefinitionName(sessionHandle, history.getProcessDefId());
            
            WMFilter filter = new WMFilter();
            filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
            filter.setAttributeName("Type");
            filter.setFilterString("ProcessHeader");

            WMEntityIterator processLimitEntityIterator = xpdl.listEntities(sessionHandle, processEnt, filter, true);
            WMEntity[] processLimitEntityList = null;
            if (processLimitEntityIterator != null) {
                processLimitEntityList = processLimitEntityIterator.getArray();
            }

            if (processLimitEntityList != null) {
                WMEntity processLimitEntity = processLimitEntityList[0];

                filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
                filter.setAttributeName("Name");
                filter.setFilterString("Limit");

                WMAttributeIterator procAttributeIterator = xpdl.listAttributes(sessionHandle, processLimitEntity, filter, true);
                WMAttribute[] procAttributeList = null;
                if (procAttributeIterator != null) {
                    procAttributeList = procAttributeIterator.getArray();
                }

                if (procAttributeList != null && procAttributeList[0].getValue() != null && !procAttributeList[0].getValue().equals("")) {
                    try {
                        limit = Double.parseDouble((String) procAttributeList[0].getValue());
                    } catch (Exception e) {}
                }
            }
            
            if (limit != -1) {
                //get duration unit
                filter = new WMFilter();
                filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
                filter.setAttributeName("Type");
                filter.setFilterString("ProcessHeader");

                WMEntityIterator processDurationEntityIterator = xpdl.listEntities(sessionHandle, processEnt, filter, true);
                WMEntity[] processDurationEntityList = null;
                if (processDurationEntityIterator != null) {
                    processDurationEntityList = processDurationEntityIterator.getArray();
                }

                if (processDurationEntityList != null) {
                    WMEntity entity = processDurationEntityList[0];

                    filter = new WMFilter();
                    filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
                    filter.setAttributeName("Name");
                    filter.setFilterString("DurationUnit");

                    WMAttributeIterator procAttributeIterator = xpdl.listAttributes(sessionHandle, entity, filter, true);
                    WMAttribute[] procAttributeList = null;
                    if (procAttributeIterator != null) {
                        procAttributeList = procAttributeIterator.getArray();
                    }

                    if (procAttributeList != null) {
                        durationUnit = (String) procAttributeList[0].getValue();
                    }
                }
            }
            
            if (!durationUnit.equals("")) {
                if (durationUnit.equals("D")) {
                    limitInSecond = Math.round(limit * 24 * 60 * 60);
                    limitStr = limit + " day";
                } else if (durationUnit.equals("h")) {
                    limitInSecond = Math.round(limit * 60 * 60);
                    limitStr = limit + " hour(s)";
                } else if (durationUnit.equals("m")) {
                    limitInSecond = Math.round(limit * 60);
                    limitStr = limit + " minute(s)";
                } else if (durationUnit.equals("s")) {
                    limitInSecond = Math.round(limit);
                    limitStr = limit + " second(s)";
                }
            }
            
            tempCache.put("LIMIT::"+history.getProcessDefId(), limitInSecond);
            tempCache.put("LIMIT_STR::"+history.getProcessDefId(), limitStr);
            tempCache.put("UNIT::"+history.getProcessDefId(), durationUnit);
        }
        
        if (limitInSecond > 0) {
            history.setLimit(limitStr);
            
            Calendar startedTimeCal = Calendar.getInstance();
            startedTimeCal.setTimeInMillis(history.getStarted());
            history.setDue(getDueDateProceedByPlugin(history.getProcessId(), "", limitInSecond, startedTimeCal.getTime(), startedTimeCal.getTime()));
        }

        Map varMap = wfProcess.process_context();
        JSONObject var = new JSONObject();
        for (Iterator j = varMap.keySet().iterator(); j.hasNext();) {
            String key = (String) j.next();
            Object valObj = varMap.get(key);
            String val = (valObj != null)?valObj.toString():"";
            var.put(key, val);
        }
        history.setVariables(var.toString());

        WorkflowAssignment ass = new WorkflowAssignment();
        ass.setProcessId(history.getProcessId());
        ass.setProcessDefId(history.getProcessDefId());
        ass.setProcessName(history.getProcessName());
        ass.setProcessVersion(history.getVersion());
        ass.setProcessRequesterId(history.getResourceRequesterId());

        // check for hash variable
        if (WorkflowUtil.containsHashVariable(history.getProcessName())) {
            history.setProcessName(WorkflowUtil.processVariable(history.getProcessName(), null, ass));
        }

        ((SharkWorkflowAssignmentDao) workflowAssignmentDao).saveProcessHistory(history);

        List activitiesList = process.getAllActivities(sessionHandle);
        for (int k = 0; k < activitiesList.size(); ++k) {
            CustomWfActivityImpl activity = (CustomWfActivityImpl) activitiesList.get(k);
            SharkActivityHistory aHistory = new SharkActivityHistory();
            aHistory.setProcess(history);
            aHistory.setActivityId(activity.key(sessionHandle));
            aHistory.setActivityDefId(activity.activity_definition_id(sessionHandle));
            aHistory.setActivityName(activity.activity_definition_name(sessionHandle));
            aHistory.setAccepted(activity.getCreationTime(sessionHandle));
            aHistory.setActivated(activity.getCreationTime(sessionHandle));
            aHistory.setLastStateTime(activity.last_state_time(sessionHandle).getTime());
            aHistory.setState(activity.state(sessionHandle));
            aHistory.setPerformer(activity.getResourceUsername(sessionHandle));
            aHistory.setProcessId(history.getProcessId());
            
            long alimitInSecond = 0;
            String alimitStr = "";
            String type = WorkflowActivity.TYPE_NORMAL;
            String subflowId = "";
            String participantId = "";
            if (tempCache.containsKey("LIMIT::"+history.getProcessDefId()+"::"+aHistory.getActivityDefId())) {
                alimitInSecond = (long) tempCache.get("LIMIT::"+history.getProcessDefId()+"::"+aHistory.getActivityDefId());
                alimitStr = (String) tempCache.get("LIMIT_STR::"+history.getProcessDefId()+"::"+aHistory.getActivityDefId());
                type = (String) tempCache.get("TYPE::"+history.getProcessDefId()+"::"+aHistory.getActivityDefId());
                subflowId = (String) tempCache.get("SUBFLOW::"+history.getProcessDefId()+"::"+aHistory.getActivityDefId());
                participantId = (String) tempCache.get("PARTICIPANT::"+history.getProcessDefId()+"::"+aHistory.getActivityDefId());
            } else {
                double limit = -1;
                Shark shark = Shark.getInstance();
                XPDLBrowser xpdl = shark.getXPDLBrowser();
                AdminMisc admin = shark.getAdminMisc();
                WMEntity actEntity = admin.getActivityDefinitionInfo(sessionHandle, history.getProcessId(), aHistory.getActivityId());
                
                //check activity type
                WMEntityIterator activityEntityIterator = xpdl.listEntities(sessionHandle, actEntity, null, true);
                while (activityEntityIterator.hasNext()) {
                    WMEntity actEnt = (WMEntity) activityEntityIterator.next();
                    if (actEnt.getType().equalsIgnoreCase("tool")) {
                        type = WorkflowActivity.TYPE_TOOL;
                        break;
                    } else if (actEnt.getType().equalsIgnoreCase("route")) {
                        type = WorkflowActivity.TYPE_ROUTE;
                        break;
                    } else if (actEnt.getType().equalsIgnoreCase("subflow")) {
                        type = WorkflowActivity.TYPE_SUBFLOW;
                        subflowId = actEnt.getId();
                        break;
                    }
                }
                
                WMFilter filter = new WMFilter();
                filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
                filter.setAttributeName("Name");
                filter.setFilterString("Limit");

                WMAttributeIterator actAttributeIterator = xpdl.listAttributes(sessionHandle, actEntity, filter, true);
                WMAttribute[] actAttributeList = null;
                if (actAttributeIterator != null) {
                    actAttributeList = actAttributeIterator.getArray();
                }
                
                if (actAttributeList != null) {
                    if (actAttributeList[0].getValue() != null && !actAttributeList[0].getValue().equals("")) {
                        try {
                            limit = Double.parseDouble((String) actAttributeList[0].getValue());
                        } catch (Exception e) {}
                    }
                }
                
                if (limit != -1) {
                    if (!durationUnit.equals("")) {
                        if (durationUnit.equals("D")) {
                            alimitInSecond = Math.round(limit * 24 * 60 * 60);
                            alimitStr = limit + " day";
                        } else if (durationUnit.equals("h")) {
                            alimitInSecond = Math.round(limit * 60 * 60);
                            alimitStr = limit + " hour(s)";
                        } else if (durationUnit.equals("m")) {
                            alimitInSecond = Math.round(limit * 60);
                            alimitStr = limit + " minute(s)";
                        } else if (durationUnit.equals("s")) {
                            alimitInSecond = Math.round(limit);
                            alimitStr = limit + " second(s)";
                        }
                    }
                }
                
                filter = new WMFilter();
                filter.setFilterType(XPDLBrowser.SIMPLE_TYPE_XPDL);
                filter.setAttributeName("Name");
                filter.setFilterString("Performer");

                actAttributeIterator = xpdl.listAttributes(sessionHandle, actEntity, filter, true);
                actAttributeList = null;
                if (actAttributeIterator != null) {
                    actAttributeList = actAttributeIterator.getArray();
                }

                if (actAttributeList != null) {
                    participantId = (String) actAttributeList[0].getValue();
                }
                
                tempCache.put("LIMIT::"+history.getProcessDefId()+"::"+aHistory.getActivityDefId(), alimitInSecond);
                tempCache.put("LIMIT_STR::"+history.getProcessDefId()+"::"+aHistory.getActivityDefId(), alimitStr);
                tempCache.put("TYPE::"+history.getProcessDefId()+"::"+aHistory.getActivityDefId(), type);
                tempCache.put("SUBFLOW::"+history.getProcessDefId()+"::"+aHistory.getActivityDefId(), subflowId);
                tempCache.put("PARTICIPANT::"+history.getProcessDefId()+"::"+aHistory.getActivityDefId(), participantId);
            }
            
            if (!subflowId.isEmpty()) {
                aHistory.setPerformer(activity.getPerformerId(sessionHandle));
            }
            aHistory.setType(type);
            aHistory.setParticipantId(participantId);
            
            List<String> users = activity.getAssignmentResourceIds(sessionHandle);
            Collections.sort(users);
            if (users != null) {
                aHistory.setAssignmentUsers(String.join(";", users));
            }
            
            if (alimitInSecond > 0) {
                aHistory.setLimit(alimitStr);

                Calendar startedTimeCal = Calendar.getInstance();
                startedTimeCal.setTimeInMillis(aHistory.getActivated());
                aHistory.setDue(getDueDateProceedByPlugin(history.getProcessId(), "", limitInSecond, startedTimeCal.getTime(), startedTimeCal.getTime()));
            }
            aHistory.setLimit(null);
            
            Map avarMap = activity.getContext(sessionHandle);
            JSONObject avar = new JSONObject();
            for (Iterator j = avarMap.keySet().iterator(); j.hasNext();) {
                String key = (String) j.next();
                Object valObj = avarMap.get(key);
                String val = (valObj != null)?valObj.toString():"";
                avar.put(key, val);
            }
            aHistory.setVariables(avar.toString());
            
            // check for hash variable
            if (WorkflowUtil.containsHashVariable(aHistory.getActivityName())) {
                ass.setActivityId(aHistory.getActivityId());
                ass.setActivityName(aHistory.getActivityName());
                ass.setActivityDefId(aHistory.getActivityDefId());
                aHistory.setActivityName(WorkflowUtil.processVariable(aHistory.getActivityName(), null, ass));
            }
            
            ((SharkWorkflowAssignmentDao) workflowAssignmentDao).saveActivityHistory(aHistory);
        }
    }
    
    /**
     * Start the archiving processing thread
     */
    @Override
    public void internalMigrateProcessHistories() {
        String mode = setupManager.getSettingValue("deleteProcessOnCompletion");
        if ("archive".equals(mode)) {
            final SetupDao setupDao = (SetupDao) WorkflowUtil.getApplicationContext().getBean("setupDao");
            Collection<Setting> result = setupDao.find("WHERE property = ?", new String[]{WorkflowManager.ARCHIVE_SETTING}, null, null, null, null);
            final Setting status = (result.isEmpty()) ? null : result.iterator().next();
            
            if (status == null || status.getValue().equals("PAUSE")) {
                //change pause to restart again, using transactionTemplate so that the value writes to db immediately and available to retrieve again by internalBatchMigrateProcessHistories.
                if (status != null && status.getValue().equals("PAUSE")) {
                    transactionTemplate.execute(new TransactionCallbackWithoutResult() {
                        @Override
                        public void doInTransactionWithoutResult(TransactionStatus transactionStatus) {
                            status.setValue("RESTART");
                            setupDao.saveOrUpdate(status);
                        }
                    });
                }
                
                LogUtil.info(WorkflowManagerImpl.class.getName(), "Process history record migration started.");

                //run it in background with thread
                Thread thread = new PluginThread(new Runnable() {

                    @Override
                    public void run() {
                        boolean stop = false;
                        Map<String, Object> tempCache = new HashMap<String, Object>();
                        while (!stop) { //continue to run migration if nothing stop it
                            stop = internalBatchMigrateProcessHistories(tempCache);
                        }

                        LogUtil.info(WorkflowManagerImpl.class.getName(), "Process history record migration stopped.");
                    }
                });
                thread.setDaemon(true);
                thread.start();
            } else {
                LogUtil.info(WorkflowManagerImpl.class.getName(), "Process history record migration can't start due to there is already another thread running.");
            }
        }
    }
    
    /**
     * Run the archiving by batch of 10
     * @return 
     */
    public boolean internalBatchMigrateProcessHistories(final Map<String, Object> tempCache) {
        //processing the batch in a new transaction
        Boolean result = transactionTemplate.execute(new TransactionCallback<Boolean>() {

            @Override
            public Boolean doInTransaction(TransactionStatus transactionStatus) {
                SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
                SetupDao setupDao = (SetupDao) WorkflowUtil.getApplicationContext().getBean("setupDao");
                WorkflowAssignmentDao assDao = (WorkflowAssignmentDao) WorkflowUtil.getApplicationContext().getBean("workflowAssignmentDao");
                
                //create a status in setting table to show progress
                Collection<Setting> result = setupDao.find("WHERE property like ?", new String[]{ARCHIVE_PREFIX}, null, null, null, null);

                Setting status = null;
                Setting statusProgress = null;

                for (Setting s : result) {
                    if (s.getProperty().equals(ARCHIVE_SETTING)) {
                        status = s;
                    } else if (s.getProperty().equals(ARCHIVE_PROGRESS_SETTING)) {
                        statusProgress = s;
                    }
                }

                JSONObject statusProgressObj = null;
                if (statusProgress == null) {
                    statusProgress = new Setting();
                    statusProgress.setProperty(ARCHIVE_PROGRESS_SETTING);

                    statusProgressObj = new JSONObject();
                    //get total completed process instances
                    statusProgressObj.put("total", assDao.getProcessesSize(null, null, null, null, null, null, null, "closed"));
                    statusProgressObj.put("completed", 0);
                } else {
                    try {
                        statusProgressObj = new JSONObject(statusProgress.getValue());
                    } catch (Exception e) {
                        LogUtil.debug(WorkflowManagerImpl.class.getName(), "Fail to parse archive processing status.");
                    }
                }

                if (statusProgressObj != null) {
                    //change the status to STARTED
                    if (status == null || "RESTART".equals(status.getValue())) {
                        if (status == null) {
                            status = new Setting();
                            status.setProperty(ARCHIVE_SETTING);
                        }

                        status.setValue("STARTED");
                        setupDao.saveOrUpdate(status);

                        statusProgressObj.put("lastRun", sdf.format(new Date()));
                        statusProgress.setValue(statusProgressObj.toString());
                        setupDao.saveOrUpdate(statusProgress);
                    }

                    if ("STARTED".equals(status.getValue())) {
                        SharkConnection sc = null;
                        try {
                            sc = connect();

                            Shark shark = Shark.getInstance();
                            WfProcessIterator pi = sc.get_iterator_process();
                            ProcessFilterBuilder pieb = shark.getProcessFilterBuilder();
                            WMSessionHandle sessionHandle = sc.getSessionHandle();
                            ExecutionAdministration ea = shark.getExecutionAdministration();

                            //retrieve 10 closed process instances
                            WMFilter filter = new WMFilter();
                            filter = pieb.addStateStartsWith(sessionHandle, "closed");
                            filter = pieb.setOrderByCreatedTime(sessionHandle, filter, false);
                            filter = pieb.setLimit(sessionHandle, filter, 10); //only return 10 per batch

                            pi.set_query_expression(pieb.toIteratorExpression(sessionHandle, filter));
                            WfProcess[] wfProcessList = pi.get_next_n_sequence(0);
                            if (wfProcessList.length > 0) {
                                Collection<String> pIds = new ArrayList<String>();

                                for (int i = 0; i < wfProcessList.length; i++) {
                                    saveProcessHistory(wfProcessList[i], sessionHandle, tempCache);
                                    pIds.add(wfProcessList[i].key());
                                }

                                //remove it after migration done
                                ea.deleteProcesses(sessionHandle, pIds.toArray(new String[0]));
                                LogUtil.debug(WorkflowManagerImpl.class.getName(), "Migrated " + pIds.size() + " processes. " + pIds.toString());

                                try {
                                    statusProgressObj = new JSONObject(statusProgress.getValue());
                                } catch (Exception e) {
                                    LogUtil.debug(WorkflowManagerImpl.class.getName(), "Fail to parse archive processing status.");
                                }

                                statusProgressObj.put("completed", statusProgressObj.getInt("completed") + pIds.size());
                                statusProgressObj.put("lastRun", sdf.format(new Date()));
                                statusProgress.setValue(statusProgressObj.toString());

                                setupDao.saveOrUpdate(statusProgress);
                            } else {
                                //completed, remove the setting for status tracking
                                setupDao.delete(status);
                                setupDao.delete(statusProgress);
                                LogUtil.info(WorkflowManagerImpl.class.getName(), "Process history record migration completed.");
                                return true;
                            }
                        } catch (Exception e) {
                            LogUtil.error(WorkflowManagerImpl.class.getName(), e, "");

                            try {
                                //if there is error and already retry for 15mins, pause it
                                if ((new Date()).getTime() - sdf.parse(statusProgressObj.getString("lastRun")).getTime() > (15 * 60 * 1000)) {
                                    status.setValue("PAUSE");
                                    setupDao.saveOrUpdate(status);
                                    return true;
                                }
                            } catch (Exception ex) {
                                LogUtil.error(WorkflowManagerImpl.class.getName(), ex, "");
                            }
                        } finally {
                            try {
                                disconnect(sc);
                            } catch (Exception e) {
                                LogUtil.error(getClass().getName(), e, "");
                            }
                        }
                        return false;
                    } else if ("PAUSE".equals(status.getValue())) {
                        LogUtil.info(WorkflowManagerImpl.class.getName(), "Process history record migration paused.");
                    }
                }
                return true; //stop the thread
            }
        });
         
        return Boolean.TRUE.equals(result); // Safe unboxing
    }
    
    /**
     * Start the delete all completed processes thread
     */
    @Override
    public void internalDeleteAllCompletedProcesses() {
        final SetupDao setupDao = (SetupDao) WorkflowUtil.getApplicationContext().getBean("setupDao");
        Collection<Setting> result = setupDao.find("WHERE property = ?", new String[]{WorkflowManager.DELETE_ALL_COMPLETED_SETTING}, null, null, null, null);
        final Setting status = (result.isEmpty()) ? null : result.iterator().next();

        if (status == null || status.getValue().equals("PAUSE") || status.getValue().equals("ABORT")) {
            //change pause to restarted again, using transactionTemplate so that the value write to db immediatly and available to retrieve again by internalDeleteAllCompletedProcesses.
            if (status != null && (status.getValue().equals("PAUSE") || status.getValue().equals("ABORT"))) {
                transactionTemplate.execute(new TransactionCallbackWithoutResult() {
                    @Override
                    public void doInTransactionWithoutResult(TransactionStatus transactionStatus) {
                        if (status.getValue().equals("PAUSE")) {
                            status.setValue("RESTART");
                            setupDao.saveOrUpdate(status);
                        } else {
                            setupDao.delete(status);
                            setupDao.delete(WorkflowManager.DELETE_ALL_COMPLETED_PROGRESS_SETTING);
                        }
                    }
                });
            }

            LogUtil.info(WorkflowManagerImpl.class.getName(), "Delete all completed processes started.");

            //run it in background with thread
            Thread thread = new PluginThread(new Runnable() {

                @Override
                public void run() {
                    boolean stop = false;
                    while (!stop) { //continue to run delete if nothing stop it
                        stop = internalBatchDeleteAllCompletedProcesses();
                    }

                    LogUtil.info(WorkflowManagerImpl.class.getName(), "Delete all completed processes stopped.");
                }
            });
            thread.setDaemon(true);
            thread.start();
        } else {
            LogUtil.info(WorkflowManagerImpl.class.getName(), "Delete all completed processes can't start due to there is already another thread running.");
        }
    }
    
    /**
     * Run the archiving by batch of 10
     * @return 
     */
    public boolean internalBatchDeleteAllCompletedProcesses() {
        //processing the batch in a new transaction
        Boolean result = transactionTemplate.execute(new TransactionCallback<Boolean>() {

            @Override
            public Boolean doInTransaction(TransactionStatus transactionStatus) {
                SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
                SetupDao setupDao = (SetupDao) WorkflowUtil.getApplicationContext().getBean("setupDao");
                WorkflowAssignmentDao assDao = (WorkflowAssignmentDao) WorkflowUtil.getApplicationContext().getBean("workflowAssignmentDao");
                
                //create a status in setting table to show progress
                Collection<Setting> result = setupDao.find("WHERE property like ?", new String[]{WorkflowManager.DELETE_ALL_COMPLETED_PREFIX}, null, null, null, null);
                
                Setting status = null;
                Setting statusProgress = null;

                for (Setting s : result) {
                    if (s.getProperty().equals(WorkflowManager.DELETE_ALL_COMPLETED_SETTING)) {
                        status = s;
                    } else if (s.getProperty().equals(WorkflowManager.DELETE_ALL_COMPLETED_PROGRESS_SETTING)) {
                        statusProgress = s;
                    }
                }
                
                JSONObject statusProgressObj = null;
                if (statusProgress == null) {
                    statusProgress = new Setting();
                    statusProgress.setProperty(WorkflowManager.DELETE_ALL_COMPLETED_PROGRESS_SETTING);
                    
                    statusProgressObj = new JSONObject();
                    //get total completed process instances
                    statusProgressObj.put("total", assDao.getProcessesSize(null, null, null, null, null, null, null, "closed"));
                    statusProgressObj.put("completed", 0);
                } else {
                    try {
                        statusProgressObj = new JSONObject(statusProgress.getValue());
                    } catch (Exception e) {
                        LogUtil.debug(WorkflowManagerImpl.class.getName(), "Fail to parse archive processing status.");
                    }
                }

                if (statusProgressObj != null) {
                    
                    //change the status to STARTED
                    if (status == null || "RESTART".equals(status.getValue())) {
                        if (status == null) {
                            status = new Setting();
                            status.setProperty(WorkflowManager.DELETE_ALL_COMPLETED_SETTING);
                        }
                        
                        status.setValue("STARTED");
                        setupDao.saveOrUpdate(status);
                        
                        statusProgressObj.put("lastRun", sdf.format(new Date()));
                        statusProgress.setValue(statusProgressObj.toString());
                        setupDao.saveOrUpdate(statusProgress);
                    }
                   
                    if ("STARTED".equals(status.getValue())) {
                        
                        SharkConnection sc = null;
                        try {
                            sc = connect();

                            Shark shark = Shark.getInstance();
                            WfProcessIterator pi = sc.get_iterator_process();
                            ProcessFilterBuilder pieb = shark.getProcessFilterBuilder();
                            WMSessionHandle sessionHandle = sc.getSessionHandle();
                            ExecutionAdministration ea = shark.getExecutionAdministration();
                            
                            //retrieve 10 closed process instances
                            WMFilter filter = new WMFilter();
                            filter = pieb.addStateStartsWith(sessionHandle, "closed");
                            filter = pieb.setOrderByCreatedTime(sessionHandle, filter, false);
                            filter = pieb.setLimit(sessionHandle, filter, 10); //only return 10 per batch

                            pi.set_query_expression(pieb.toIteratorExpression(sessionHandle, filter));
                            WfProcess[] wfProcessList = pi.get_next_n_sequence(0);
                            if (wfProcessList.length > 0) {
                                Collection<String> pIds = new ArrayList<String>();
                                
                                for (int i = 0; i < wfProcessList.length; i++) {
                                    pIds.add(wfProcessList[i].key());
                                }

                                //remove it 
                                ea.deleteProcesses(sessionHandle, pIds.toArray(new String[0]));
                                LogUtil.debug(WorkflowManagerImpl.class.getName(), "Deleted " + pIds.size() + " processes. " + pIds.toString());
                                
                                try {
                                    statusProgressObj = new JSONObject(status.getValue());
                                } catch (Exception e) {
                                    LogUtil.debug(WorkflowManagerImpl.class.getName(), "Fail to parse archive processing status.");
                                }
                                
                                statusProgressObj.put("completed", statusProgressObj.getInt("completed") + pIds.size());
                                statusProgressObj.put("lastRun", sdf.format(new Date()));
                                statusProgress.setValue(statusProgressObj.toString());
                                
                                setupDao.saveOrUpdate(statusProgress);
                            } else {
                                //completed
                                status.setValue("COMPLETED");
                                setupDao.saveOrUpdate(status);
                                
                                LogUtil.info(WorkflowManagerImpl.class.getName(), "Delete all completed processes completed.");
                                return true;
                            }
                        } catch (Exception e) {
                            LogUtil.error(WorkflowManagerImpl.class.getName(), e, "");
                            
                            try {
                                //if there is error and already retry for 15mins, pause it
                                if ((new Date()).getTime() - sdf.parse(statusProgressObj.getString("lastRun")).getTime() > (15 * 60 * 1000)) {
                                    status.setValue("PAUSE");
                                    setupDao.saveOrUpdate(status);
                                    return true;
                                }
                            } catch (Exception ex) {
                                LogUtil.error(WorkflowManagerImpl.class.getName(), ex, "");
                            }
                        } finally {
                            try {
                                disconnect(sc);
                            } catch (Exception e) {
                                LogUtil.error(getClass().getName(), e, "");
                            }
                        }
                        return false; 
                    } else if ("PAUSE".equals(status.getValue())) {
                        LogUtil.info(WorkflowManagerImpl.class.getName(), "Delete all completed processes paused.");
                    } else if ("ABORT".equals(status.getValue())) {
                        //aborted, remove the setting for status tracking
                        setupDao.delete(status);
                        setupDao.delete(statusProgress);
                        LogUtil.info(WorkflowManagerImpl.class.getName(), "Delete all completed processes aborted.");
                    }
                }
                return true; //stop the thread
            }
        });
         
        return Boolean.TRUE.equals(result); // Safe unboxing
    }
    
    @Override
    public DataListInboxSetting processInboxSetting(DataListInboxSetting setting) {
        return setting;
    }
    
    @Override
    public InboxFilterQueryObject buildInboxCondition(DataListInboxSetting inboxSetting, InboxFilterQueryObject queryObj, String driver) {
        Collection<String> values = new ArrayList<String>();
            
        String conds = "";
        if (inboxSetting.getActvityDefIds() != null && inboxSetting.getActvityDefIds().length > 0) {
            String prefix = "_";
            String actIdConds = "";
            if (inboxSetting.getAppId() != null && !inboxSetting.getAppId().isEmpty()) {
                prefix += inboxSetting.getAppId() + "_";
            }
            if (inboxSetting.getProcessDefId() != null && !inboxSetting.getProcessDefId().isEmpty()) {
                prefix += inboxSetting.getProcessDefId() + "_";
            }
            for (String actId : inboxSetting.getActvityDefIds()) {
                if (!actIdConds.isEmpty()) {
                    actIdConds += " OR ";
                }
                actIdConds += "ass.ActivityId LIKE ?";
                values.add("%"+prefix+actId);
            }
            conds += " AND ("+actIdConds+") ";
        } else {
            String value = "";
            if (inboxSetting.getAppId() != null && !inboxSetting.getAppId().isEmpty()) {
                value = inboxSetting.getAppId() + "#%";
            }
            if (inboxSetting.getProcessDefId() != null && !inboxSetting.getProcessDefId().isEmpty()) {
                if (value.isEmpty()) {
                    value = "%";
                }
                value += "#" + inboxSetting.getProcessDefId();
            }
            if (!value.isEmpty()) {
                conds += " AND ass.ActivityProcessDefName LIKE ?";
                values.add(value);
            }
        }

        if (inboxSetting.getUsername() != null && !inboxSetting.getUsername().isEmpty()) {
            Map<String, Collection<String>> replacementUsers = WorkflowUtil.getReplacementUsers(inboxSetting.getUsername());

            //handle task dalegation
            if (replacementUsers == null || replacementUsers.isEmpty()) {
                conds += " AND ass.ResourceId = ?";
                values.add(inboxSetting.getUsername());
            } else {
                String temCond = "";
                for (String u : replacementUsers.keySet()) {
                    String replaceCond = "";
                    Collection<String> processes = replacementUsers.get(u);
                    for (String p : processes) {
                        String[] tempPid = p.split(":");  //appId:processId
                        if (tempPid.length > 0 && !tempPid[0].isEmpty()) {
                            if (!replaceCond.isEmpty()) {
                                replaceCond += " OR ";
                            }
                            String value = tempPid[0] + "#%";
                            if (tempPid.length > 1 && !tempPid[1].isEmpty()) {
                                value += "#" + tempPid[1];
                            }
                            replaceCond += "ass.ActivityProcessDefName LIKE ?";
                            values.add(value);
                        }
                    }

                    if (!temCond.isEmpty()) {
                        temCond += "OR ";
                    }
                    if (!replaceCond.isEmpty()) {
                        replaceCond = "(" + replaceCond + ") AND "; //appId & processId matching
                    }
                    temCond += "(" + replaceCond + "ass.ResourceId = ?)"; //processIds belong to the replacement user
                    values.add(u);
                }

                conds += " AND (("+temCond+") OR ass.ResourceId = ?)"; //or the current user
                values.add(inboxSetting.getUsername());
            }
        }

        conds += " AND ass.IsValid IS TRUE";

        queryObj.setOperator("AND");
        queryObj.setQuery(conds);
        queryObj.setValues(values.toArray(new String[0]));
        
        return queryObj;
    }
}
