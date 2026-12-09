package org.joget.plugin.base;

import freemarker.template.*;
import freemarker.core.TemplateClassResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.collections.map.ListOrderedMap;
import org.apache.commons.io.filefilter.FileFilterUtils;
import org.apache.commons.io.monitor.FileAlterationListener;
import org.apache.commons.io.monitor.FileAlterationListenerAdaptor;
import org.apache.commons.io.monitor.FileAlterationMonitor;
import org.apache.commons.io.monitor.FileAlterationObserver;
import org.apache.commons.lang.StringEscapeUtils;
import org.apache.felix.framework.Felix;
import org.apache.felix.framework.util.StringMap;
import org.aspectj.lang.NoAspectBoundException;
import org.joget.commons.spring.model.ResourceBundleMessageDao;
import org.joget.commons.util.*;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.util.ClassUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.io.*;
import java.lang.reflect.Modifier;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.apache.tomcat.jakartaee.JogetPluginMigration;
import org.joget.commons.spring.model.ResourceBundleMessage;
import org.joget.commons.spring.model.Setting;
import org.joget.plugin.property.service.PropertyUtil;
import org.osgi.framework.BundleException;

/**
 * Service methods used to manage plugins
 * 
 */
public class PluginManager implements ApplicationContextAware {

    protected static final String ERROR_BASE_PLUGIN_DUPLICATE = "A plugin with the same bundle identity is already installed as a platform plugin and cannot be replaced from Manage Plugins.";
    protected static final String ERROR_BASE_PLUGIN_REPLACE_NOT_ALLOWED = "This plugin is provided by the platform and cannot be replaced from Manage Plugins.";
    protected static final String ERROR_INSTALL_FAILED = "The plugin could not be installed. Please verify that it is a valid Joget plugin and that all required dependencies are available.";
    protected static final String ERROR_INVALID_JAR = "The uploaded file is not a valid plugin JAR. Please verify the file and try again.";
    protected static final String ERROR_INVALID_PLUGIN_NAME = "The plugin file name is invalid. Please upload a plugin JAR with a valid file name.";
    protected static final String ERROR_WRITE_FAILED = "The plugin file could not be saved. Please check the plugin upload folder permissions and available disk space.";

    private Felix felix = null;
    private String baseDirectory = SetupManager.getBaseSharedDirectory() + File.separator + "app_plugins";
    private static ApplicationContext applicationContext;
    private static ProfilePluginCache pluginCache = new ProfilePluginCache();
    private Set<String> blackList;
    private Set<String> scanPackageList;
    protected Set<String> filesInProgress = new HashSet<String>(); // don't need to consider profile as the plugin for each profile has different absolute paths
    protected final Set<String> lockOwnership = new HashSet<>();

    public final static String ESCAPE_JAVASCRIPT = "javascript";
    protected final static String COMPLETED = "COMPLETED::";

    // Sentinel stored in resourceBundleCache when a bundle is absent, so the cache can
    // represent both "found" and "not found" without storing null.
    private static final ResourceBundle BUNDLE_NOT_FOUND = new ResourceBundle() {
        @Override protected Object handleGetObject(String key) { return null; }
        @Override public Enumeration<String> getKeys() { return Collections.emptyEnumeration(); }
    };
    
    private FileAlterationMonitor monitor = null;
    // All classpath plugins scanned once at init() time; keyed by plugin name.
    // internalLoadPluginMap filters this by type instead of re-scanning the classpath.
    private static volatile Map<String, Plugin> allClasspathPlugins = null;
    
    /**
     * Used by system to initialize Plugin manager
     */
    public PluginManager() {
        init();
    }

    /**
     * Used by system to initialize Plugin manager
     */
    public PluginManager(String baseDirectory) {
        if (baseDirectory != null) {
            this.baseDirectory = baseDirectory;
        }
        init();
    }

    /**
     * Used by system to retrieves a list of black list plugin classname 
     */
    public Set<String> getBlackList() {
        return blackList;
    }

    /**
     * Used by system to sets a list of black list plugin classname 
     * @param blackList 
     */
    public void setBlackList(Set<String> blackList) {
        this.blackList = blackList;
    }

    /**
     * Used by system to retrieves a list of custom scanning packages
     * @return 
     */
    public Set<String> getScanPackageList() {
        return scanPackageList;
    }

    /**
     * Used by system to sets a list of custom scanning packages
     * @param blackList 
     */
    public void setScanPackageList(Set<String> scanPackageList) {
        this.scanPackageList = scanPackageList;
    }

    /**
     * Retrieves plugin base directory from system setup
     */
    public String getBaseDirectory() {
        try {
            SetupManager setupManager = (SetupManager) applicationContext.getBean("setupManager");
            String dataFileBasePath = setupManager.getSettingValue("dataFileBasePath");
            // Not honoured in multi-tenant mode (see FileUtil.getUploadPath): prevents a tenant redirecting its plugin
            // base directory into another profile via a self-set wf_setup value.
            if (!org.joget.commons.util.HostManager.isVirtualHostEnabled()
                    && dataFileBasePath != null && dataFileBasePath.length() > 0) {
                return dataFileBasePath + File.separator + "plugins";
            } else {
                return baseDirectory;
            }
        } catch (Exception ex) {
            return baseDirectory;
        }
    }

    /**
     * Helper method to check if the plugin is removable or not
     */
    public boolean isPluginRemovable(Bundle bundleName) {
        return uninstallable(bundleName.getSymbolicName());
    }
    
    /**
     * Initializes the plugin manager
     */
    protected void init() {
        Properties config = new Properties();
        InputStream in = null;
        try {
            in = getClass().getClassLoader().getResourceAsStream("felix_config.properties");
            config.load(in);
        } catch (IOException ex) {
            LogUtil.error(PluginManager.class.getName(), ex, "");
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch(IOException e) {                
            }
        }

        // workaround for log4j classloading issues
        System.setProperty("log4j.ignoreTCL", "true");
        
        // Create a case-insensitive configuration property map.
        Map configMap = new StringMap();
        configMap.putAll(config);
        // Configure the Felix instance to be embedded.

        // Explicitly specify the directory to use for caching bundles.
        String targetCache = "target/felix-cache/";
        String tempDir = System.getProperty("java.io.tmpdir");
        File targetDir = new File(tempDir, targetCache);
        File targetCacheDir = new File(targetDir, "cache");

        if (HostManager.isVirtualHostEnabled()) {
            // locate empty cache directory to use
            boolean proceed = false;
            int count = 0;
            while (!proceed) {
                // check for existing cache
                String dirName = "cache" + count;
                targetCacheDir = new File(targetDir, dirName);
                File[] bundles = targetCacheDir.listFiles();
                proceed = bundles == null || bundles.length <= 1;
                count++;
            }
        }
        // set configuration
        configMap.put("org.osgi.framework.storage", targetCacheDir.getAbsolutePath());
        configMap.put("felix.log.level", "0");
        configMap.put("org.osgi.framework.storage.clean", "onFirstInit");
        configMap.put("felix.cache.locking", "false");

        try {
            if (felix == null) {
                felix = new Felix(configMap);
                felix.start();
            }
            //refresh();
            LogUtil.info(PluginManager.class.getName(), "PluginManager initialized");
        } catch (Exception ex) {
            LogUtil.error(PluginManager.class.getName(), ex, "Could not create framework");
        }

        if (baseDirectory != null) {
            try {
                FileAlterationListener listener = new FileAlterationListenerAdaptor() {
                    @Override
                    public void onFileCreate(File file) {
                        handleFileChange(file);
                    }
                    
                    @Override
                    public void onFileChange(File file) {
                        handleFileChange(file);
                    }

                    @Override
                    public void onFileDelete(File file) {
                        handleFileDelete(file);
                    }
                };
                
                monitor = new FileAlterationMonitor(20000); //change to 20s
                
                if (!(new File(baseDirectory)).exists()) {
                    (new File(baseDirectory)).mkdirs();
                }
                
                FileAlterationObserver observer = new FileAlterationObserver(baseDirectory, FileFilterUtils.suffixFileFilter(".jar"));
                observer.addListener(listener);
                monitor.addObserver(observer);
                monitor.start();
            } catch (Exception e) {
                LogUtil.error(PluginManager.class.getName(), e, "UNABLE TO MONITOR SERVER");
            }
        }
    }
    
    // Package-private: the cache holds the plugin maps that platform code invokes directly, so a
    // tenant plugin subclassing PluginManager must not reach it to insert its own unwoven objects.
    // A tenant class declared in this package is a different runtime package and cannot access it.
    static PluginManagerCache getCache() {
        return pluginCache.getCache();
    }
    
    protected Felix getOsgiContainer() {
        return felix;
    }
    
    protected void handleFileChange(File file) {
        String fullFileName = null;
        try {
            if (filesInProgress.contains(file.getAbsolutePath())) {
                filesInProgress.remove(COMPLETED + file.getAbsolutePath()); //remove it just in case there is previous 1 did not remove.
                LogUtil.debug(PluginManager.class.getName(), "Plugin " + file.getName() + " detected. Skip it due to already in progress installing it.");
                return;
            }
            if (filesInProgress.contains(COMPLETED + file.getAbsolutePath())) {
                filesInProgress.remove(COMPLETED + file.getAbsolutePath());
                LogUtil.debug(PluginManager.class.getName(), "Plugin " + file.getName() + " is just installed with upload feature. Skip it.");
                return;
            }

            // if locked, means still processing. skip this round.
            File lock = new File(file.getAbsolutePath() + ".lock");
            if (lock.exists()) {
                return;
            }

            fullFileName = file.getAbsolutePath();
            LogUtil.debug(PluginManager.class.getName(), "Plugin " + fullFileName + " installing in progress.");
            filesInProgress.add(fullFileName);

            // wait and check for file upload finish
            long prevSize = 0;
            do {
                prevSize = file.length();
                Thread.sleep(50);
            } while (prevSize < file.length());
            
            //try uninstall first
            try {
                uninstallBundle(file.toURI().toURL().toExternalForm());
            } catch (UninstallablePluginException ex) {
                LogUtil.info(PluginManager.class.getName(), "Can't uninstalled base plugin " + file.toURI().toURL().toExternalForm() + " for " + HostManager.getCurrentProfile());
                return;
            }
            
            Bundle bundle = installBundle(file.toURI().toURL().toExternalForm());
            if (bundle != null) {
                if (startBundle(bundle)) {
                    checkDependency(bundle);
                }
                LogUtil.info(PluginManager.class.getName(), "Installed plugin " + file.getName());
            }
        } catch (Exception e) {
            LogUtil.error(PluginManager.class.getName(), e, "");
        } finally {
            if (fullFileName != null) {
                filesInProgress.remove(fullFileName);
                LogUtil.debug(PluginManager.class.getName(), "Plugin " + fullFileName + " installing completed.");
            }
        }
    }
    
    protected void handleFileDelete(File file) {
        try {
            uninstallBundle(file.toURI().toURL().toExternalForm());
            LogUtil.info(PluginManager.class.getName(), "Uninstalled plugin " + file.getName());
        } catch (UninstallablePluginException ex) {
            LogUtil.info(PluginManager.class.getName(), "Can't uninstalled base plugin " + file.getName() + " for " + HostManager.getCurrentProfile());
        } catch (Exception e) {
            LogUtil.error(PluginManager.class.getName(), e, "");
        }
    }
    
    public void refresh() {
        refresh(true);
    }

    /**
     * Performs a single-flight plugin refresh.
     *
     * <p>This method ensures that only one thread performs the actual refresh
     * (uninstalling and reinstalling bundles) at a time. If another thread
     * calls this method while a refresh is already in progress, it will block
     * until the first refresh completes. If any refresh completed while it was
     * waiting, the queued call is treated as coalesced and returns without
     * performing another refresh.
     *
     * <p>Behavior:
     * <ul>
     *   <li><b>Leader</b>: The first thread acquires the write lock and runs
     *       {@link #uninstallAll(boolean) uninstallAll(false)} followed by {@link #installBundles() installBundles()}.</li>
     *   <li><b>Followers</b>: Subsequent threads acquire a read lock, which
     *       blocks until the write lock is released - effectively waiting for
     *       the leader's refresh to finish, then return as "refresh complete."</li>
     * </ul>
     *
     * <p>Prevents concurrent refresh conflicts and redundant plugin
     * reloads while allowing all callers to receive a consistent post-refresh
     * state once the active refresh completes. This intentionally coalesces by
     * completion generation, not by filesystem-change generation; callers that
     * need every bundle-directory change observed after refresh enumeration
     * should add a separate request/change generation.
     */
    public void refresh(boolean unloadPlugins) {
        PluginManagerCache cache = getCache();
        ReentrantLock pluginListLock = cache.getPluginListLock();
        long refreshGeneration = cache.getRefreshGeneration();

        if (!pluginListLock.tryLock()) {
            pluginListLock.lock();
            try {
                if (cache.getRefreshGeneration() != refreshGeneration) {
                    // Another refresh completed while this caller waited, so
                    // coalesce this request instead of immediately refreshing
                    // the same bundle directory again.
                    return;
                }
                performRefresh(cache, unloadPlugins);
            } finally {
                pluginListLock.unlock();
            }
            return;
        }

        try {
            performRefresh(cache, unloadPlugins);
        } finally {
            pluginListLock.unlock();
        }
    }

    private void performRefresh(PluginManagerCache cache, boolean unloadPlugins) {
        try {
            if (unloadPlugins) {
                uninstallAll(false);
            }
            installBundles();
        } finally {
            cache.incrementRefreshGeneration();
        }
    }

    protected void installBundles() {

        Collection<URL> urlList = new ArrayList<URL>();
        File baseDirFile = new File(getBaseDirectory());
        recurseDirectory(urlList, baseDirFile);

        Collection<Bundle> bundleList = new ArrayList<Bundle>();
        for (URL url : urlList) {
            // install the JAR file as a bundle
            String location = url.toExternalForm();

            try {
                Bundle bundle = installBundle(location);
                if (bundle != null) {
                    bundleList.add(bundle);
                }
            } catch (Exception e) {
                LogUtil.error(PluginManager.class.getName(), e, location);
            }
        }

        for (Bundle bundle : bundleList) {
            startBundle(bundle);
        }


    }

    protected void recurseDirectory(Collection<URL> urlList, File baseDirFile) {
        File[] files = baseDirFile.listFiles();
        
        if (files != null) {
            // Sort the files in alphanumeric order
            Arrays.sort(files, new Comparator<File>() {
                @Override
                public int compare(File file1, File file2) {
                    return file1.getName().compareToIgnoreCase(file2.getName());
                }
            });
                
            for (File file : files) {
                //LogUtil.info(getClass().getName(), " -" + file.getName());
                if (file.isFile() && file.getName().toLowerCase().endsWith(".jar")) {
                    try {
                        urlList.add(file.toURI().toURL());
                        LogUtil.debug(PluginManager.class.getName(), " found jar " + file.toURI().toURL());
                    } catch (MalformedURLException ex) {
                        LogUtil.error(PluginManager.class.getName(), ex, "");
                    }
                } else if (file.isDirectory()) {
                    recurseDirectory(urlList, file);
                }
            }
        }
    }
   
    protected Bundle installBundle(String location) {
        if (location == null) {
            LogUtil.warn(getClass().getName(), "null location during bundle installation");
            return null;
        }
        try {
            // attempt to migrate plugin before install
            if (!attemptMigration(location)) {
                return null;
            }

            Felix osgiContainer = getOsgiContainer();
            if (osgiContainer != null) {
                BundleContext context = osgiContainer.getBundleContext();
                Bundle newBundle = context.installBundle(location);
                if (newBundle.getSymbolicName() == null) {
                    newBundle.uninstall();
                    newBundle = null;
                } else {
                    // Re-read from the install location, not the no-arg update() which honours the jar's own
                    // Bundle-UpdateLocation header -- a tenant-uploaded jar could otherwise make the platform fetch an
                    // attacker-chosen URL (SSRF) or install different content.
                    try (java.io.InputStream bundleContent = new java.net.URL(location).openStream()) {
                        newBundle.update(bundleContent);
                    }
                }  
                
                // clear cache
                clearCache();
                return newBundle;
            }
        } catch (BundleException e) {
            if (e.getMessage() != null && e.getMessage().contains("not unique")) {
                throw new BasePluginException(getPluginErrorMessage("console.setting.plugin.error.basePluginDuplicate", ERROR_BASE_PLUGIN_DUPLICATE));
            } else {
                LogUtil.error(PluginManager.class.getName(), e, "Failed bundle installation from " + location + ": " + e.toString());
                return null;
            }
        } catch (Exception be) {
            LogUtil.error(PluginManager.class.getName(), be, "Failed bundle installation from " + location + ": " + be.toString());
        }
        return null;
    }
    
    /**
     * Used to check dependency plugin for addon builder after upload or file change.
     * 
     * @param bundle
     * @return 
     */
    protected void checkDependency(Bundle bundle) {
        try {
            Felix osgiContainer = getOsgiContainer();
            if (osgiContainer != null) {
                BundleContext context = osgiContainer.getBundleContext();
            
                //if addon builder, relaod dependent plugins
                if (isAddonBuilder(context, bundle)) {
                    if (reloadDependentPlugins(bundle)) {
                        // clear cache
                        clearCache();
                    }
                } else {
                    checkAndReloadDependentPlugins(context, bundle);
                }
            }
        } catch (Exception be) {
            LogUtil.error(PluginManager.class.getName(), be, "Failed to check dependency: " + be.toString());
        }
    }

    /**
     * Checks if a bundle's services share the same classloader with any custom plugin interfaces ...
     * ... and reloads dependent plugins if needed to ensure consistent classloading.
     * 
     * @param bundle
     * @return 
     */
    protected void checkAndReloadDependentPlugins(BundleContext context, Bundle bundle) {
        // Get all services registered by this bundle
        ServiceReference[] refs = bundle.getRegisteredServices();
        if (refs != null) {
            for (ServiceReference sr : refs) {
                Object obj = context.getService(sr);
                context.ungetService(sr);
                Class pluginClass = obj.getClass();

                // Check against all custom plugin interfaces
                for (CustomPluginInterface pluginInterface : getCache().getCustomPluginInterfaces().values()) {
                    Class interfaceClass = pluginInterface.getClassObj();

                    // Check if the plugin class and interface class are loaded by the same classloader
                    // This prevents the classloader mismatch issue ...
                    // ... which results in `clazz.isInstance(plugin)` returning `false` in PluginJsonController.writePluginsResponse()
                    if (pluginClass.getClassLoader().equals(interfaceClass.getClassLoader())) {
                        // If they share the same classloader, reload dependent plugins ...
                        // ... to ensure all related bundles are using the same classloader instance
                        if (reloadDependentPlugins(bundle)) {
                            // clear cache
                            clearCache();
                        }
                        break; //it only need to reload once for each bundle
                    }
                }
                break; // Only need to check the first service because all services in the bundle share the same classloader
            }
        }
    }
    
    /**
     * Check the plugin bundle has any addon builder or not
     * 
     * @param bundle
     * @return 
     */
    protected boolean isAddonBuilder(BundleContext context, Bundle bundle) {
        boolean isAddonBuilder = false;
        try {
            Class addonBuilder = Class.forName("org.joget.apps.app.model.CustomBuilder");
            
            ServiceReference[] refs = bundle.getRegisteredServices();
            if (refs != null) {
                for (ServiceReference sr : refs) {
                    LogUtil.debug(PluginManager.class.getName(), " bundle service: " + sr);
                    Object obj = context.getService(sr);
                    context.ungetService(sr);
                    if (addonBuilder.isInstance(obj)) {
                        isAddonBuilder = true;
                        break;
                    }
                }
            }
        } catch (Exception be) {
            LogUtil.error(PluginManager.class.getName(), be, "");
        }
        
        return isAddonBuilder;
    }
    
    /**
     * Used to reload other dependent plugins of addon builder plugin after addon builder installed
     * 
     * @param bundle 
     * @return  
     */
    protected boolean reloadDependentPlugins(Bundle bundle) {
        Collection<Bundle> bundleList = new ArrayList<Bundle>();
        
        try {
            String groupId = getBundleGroupId(bundle);
            
            if (groupId != null) {
                Felix osgiContainer = getOsgiContainer();
                if (osgiContainer != null) {
                    BundleContext context = osgiContainer.getBundleContext();
                    for (Bundle b : context.getBundles()) {
                        if (!b.equals(bundle) && isDependentPlugins(b, groupId)) {
                            try {
                                uninstallBundle(b.getLocation());
                            } catch (UninstallablePluginException ex) {
                                LogUtil.info(PluginManager.class.getName(), "Can't uninstalled base plugin " + b.getLocation() + " for " + HostManager.getCurrentProfile());
                                continue;
                            }
                            
                            try {
                                Bundle newBundle = installBundle(b.getLocation());
                                if (newBundle != null) {
                                    bundleList.add(newBundle);
                                }
                            } catch (BasePluginException ex) {
                                LogUtil.warn(PluginManager.class.getName(), ex.getMessage() + " Installation skipped for " + b.getLocation());
                            } catch (Exception e) {
                                LogUtil.error(PluginManager.class.getName(), e, b.getLocation());
                            }
                        }
                    }

                    //start all dependent plugins all together after all bundle re-installed
                    //so that same CustomPluginInterface is used
                    for (Bundle b : bundleList) {
                        startBundle(b); 
                        LogUtil.info(PluginManager.class.getName(), "Reloaded plugin " + b.getSymbolicName());
                    }
                }
            }
        } catch (Exception be) {
            LogUtil.error(PluginManager.class.getName(), be, "");
        }
        return !bundleList.isEmpty();
    }
    
    /**
     * To retrieve the pom file resource URL of a plugin bundle
     * 
     * @param bundle
     * @param ext
     * @return 
     */
    protected URL getBundlePomResourceUrl(Bundle bundle, String ext) {
        String path = bundle.getSymbolicName();
        path = path.substring(0, path.lastIndexOf(".")) + "/" + path.substring(path.lastIndexOf(".") + 1);
        URL resourceUrl = bundle.getResource("META-INF/maven/"+path+"/pom." + ext);
        if (resourceUrl == null) {
            path = bundle.getSymbolicName();
            
            Dictionary<String,String> dic = bundle.getHeaders();
            String name = dic.get("Bundle-Name");
            path = path.substring(0, path.lastIndexOf(".")) + "/" + name;

            resourceUrl = bundle.getResource("META-INF/maven/"+path+"/pom." + ext);
        }
        return resourceUrl;
    }
    
    /**
     * To retrieve the plugin group id of a plugin bundle
     * 
     * @param bundle
     * @return 
     */
    protected String getBundleGroupId(Bundle bundle) {
        try {
            URL resourceUrl = getBundlePomResourceUrl(bundle, "properties");
            if (resourceUrl != null) {
                try (InputStream inputStream = resourceUrl.openStream()) {
                    Properties properties = new Properties();
                    properties.load(inputStream);

                    return properties.getProperty("groupId");
                }
            }
        } catch (Exception be) {
            LogUtil.error(PluginManager.class.getName(), be, "");
        }
        return null;
    }
    
    /**
     * To check this plugin bundle is dependent on another add on bundle based on group id
     * @param bundle
     * @param groupId
     * @return 
     */
    protected boolean isDependentPlugins(Bundle bundle, String groupId) {
        URL resourceUrl = getBundlePomResourceUrl(bundle, "xml");
        
        if (resourceUrl != null) {
            // Open the stream and read the content
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(resourceUrl.openStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.contains("<groupId>"+groupId+"</groupId>")) {
                         return true;
                    }
                }
            } catch (Exception be) {
                LogUtil.error(PluginManager.class.getName(), be, "");
            }
        }
        return false;
    }

    protected void uninstallBundle(String location) {
        try {
            Felix osgiContainer = getOsgiContainer();
            if (osgiContainer != null) {
                BundleContext context = osgiContainer.getBundleContext();
                Bundle bundle = context.getBundle(location);
                if (bundle != null) {
                    if (!uninstallable(bundle.getSymbolicName())) {
                        throw new UninstallablePluginException();
                    }
                    
                    //find ActivationAwarePlugin plugin to call beforeUnregister method
                    ServiceReference[] refs = bundle.getRegisteredServices();
                    if (refs != null) {
                        for (ServiceReference sr : refs) {
                            Object obj = context.getService(sr);
                            if (obj instanceof ActivationAwarePlugin) {
                                Plugin plugin = weavePluginAspect((Plugin) obj); //plugin could be null if having error in multitenant
                                if (plugin != null) {
                                    ((ActivationAwarePlugin) obj).beforeUnregister();
                                }
                            }
                            context.ungetService(sr);
                        }
                    }

                    bundle.stop();
                    bundle.uninstall();

                    // clear cache
                    clearCache();
                }
            }
        } catch (UninstallablePluginException be) {
            throw be;
        } catch (Exception be) {
            LogUtil.error(PluginManager.class.getName(), be, "Failed bundle uninstallation from " + location + ": " + be.toString());
        }
    }
    
    public void clearCache() {
        PluginManagerCache cache = getCache();
        ReentrantLock pluginListLock = cache.getPluginListLock();
        try {
            pluginListLock.lock();
            cache.clearCache();
        } finally {
            pluginListLock.unlock();
        }
    }
    
    /**
     * Retrieve the cache last cleared date
     * 
     * @return 
     */
    public Date lastClearedCache() {
        return getCache().getLastCleared();
    }
    
    protected boolean validateBundle(Bundle bundle) {
        return true;
    }

    protected boolean startBundle(Bundle bundle) {
        boolean started;
        try {
            //bundle.update();
            bundle.start();
            LogUtil.info(PluginManager.class.getName(), "Bundle " + bundle.getSymbolicName() + " started");
            
            //find ActivationAwarePlugin plugin to call afterRegister method
            Felix osgiContainer = getOsgiContainer();
            if (osgiContainer != null) {
                BundleContext context = osgiContainer.getBundleContext();
                ServiceReference[] refs = bundle.getRegisteredServices();
                if (refs != null) {
                    for (ServiceReference sr : refs) {
                        Object obj = context.getService(sr);
                        if (obj instanceof ActivationAwarePlugin) {
                            Plugin plugin = weavePluginAspect((Plugin) obj); //plugin could be null if having error in multitenant
                            if (plugin != null) {
                                ((ActivationAwarePlugin) obj).afterRegister();
                            }
                        }
                        context.ungetService(sr);
                    }
                }
            }
            
            started = validateBundle(bundle);

            // clear cache
            clearCache();
        } catch (Exception be) {
            LogUtil.error(PluginManager.class.getName(), be, "Failed bundle start for " + bundle + ": " + be.toString());
            started = false;
        }
        return started;
    }

    public Map<String, Object> getInstalledBundles(List<String> classes, List<String> filterClasses, boolean getVersionOnly) {
        Map<String, Object> bundles = new HashMap<String, Object>();
        Set<String> checked = new HashSet<String>(); 
        
        Felix osgiContainer = getOsgiContainer();
        if (osgiContainer != null) {
            BundleContext context = osgiContainer.getBundleContext();

            //retrieve all osgi plugins based on filter class
            Collection<Plugin> plugins; 
            if (classes == null || classes.isEmpty()) {
                plugins = listOsgiPlugin(null);
            } else {
                plugins = new ArrayList<Plugin>();

                for (String c : classes) {
                    try {
                        Class clazz;
                        CustomPluginInterface cpi = getCustomPluginInterface(c);
                        if (cpi != null) {
                            clazz = cpi.getClassObj();
                        } else {
                            clazz = Class.forName(c);
                        }

                        plugins.addAll(listOsgiPlugin(clazz));
                    } catch (Exception e) {
                        LogUtil.warn(PluginManager.class.getName(), c + " not found!");
                    }
                }
            }

            //find the bundle and add to JSON object
            for (Plugin p : plugins) {
                String pluginClass = ClassUtils.getUserClass(p).getName();

                if (filterClasses != null) {
                    if (!filterClasses.contains(pluginClass)) {
                        continue;
                    }
                }

                ServiceReference sr = context.getServiceReference(pluginClass);
                if (sr != null) {
                    try {
                        Bundle bundle = sr.getBundle();

                        if (checked.contains(bundle.getSymbolicName())) {
                            continue;
                        }

                        Dictionary<String,String> dic = bundle.getHeaders();
                        String name = dic.get("Bundle-Name");

                        String version = bundle.getVersion().toString();
                        String filename = bundle.getLocation();
                        filename = filename.substring(filename.lastIndexOf("/") + 1);

                        if (!filename.contains(name) && !filename.contains(version)) { //need to be same with Marketplace
                            // Remove the extension (.jar) first
                            String withoutExtension = filename.substring(0, filename.lastIndexOf("."));

                            // Split based on the first occurrence of a digit
                            String[] parts = withoutExtension.split("-(?=\\d)", 2); 

                            if (parts.length == 2) {
                                name = parts[0];  
                                version = parts[1];  
                            }
                        } else if (!filename.contains(version)) {
                            //the bundle version may converted the 8.0-BETA to 8.0.0.BETA, read it from properties
                            String path = bundle.getSymbolicName();
                            path = path.substring(0, path.lastIndexOf(".")) + "/" + path.substring(path.lastIndexOf(".") + 1);
                            URL resourceUrl = bundle.getResource("META-INF/maven/"+path+"/pom.properties");
                            if (resourceUrl == null) {
                                path = bundle.getSymbolicName();
                                path = path.substring(0, path.lastIndexOf(".")) + "/" + name;

                                resourceUrl = bundle.getResource("META-INF/maven/"+path+"/pom.properties");
                            }
                            if (resourceUrl != null) {
                                try (InputStream inputStream = resourceUrl.openStream()) {
                                    Properties properties = new Properties();
                                    properties.load(inputStream);

                                    version = properties.getProperty("version");
                                }
                            }
                        }

                        if (getVersionOnly) {
                            bundles.put(name, version);
                        } else {
                            Map<String, String> data = new HashMap<String, String>();

                            data.put("version", version);
                            data.put("id", filename);
                            data.put("label", dic.get("Joget-Name") != null?dic.get("Joget-Name"):dic.get("Bundle-Name"));
                            data.put("description", dic.get("Joget-Description") != null?dic.get("Joget-Description"):"");
                            data.put("pluginClass", ClassUtils.getUserClass(p).getName()); //just add 1 for easy locate the bundle later

                            bundles.put(name, data);
                        }

                        checked.add(bundle.getSymbolicName());
                    } catch (Exception ex) {
                        LogUtil.error(PluginManager.class.getName(), ex, "");
                    }
                }
            }
        }
        
        return bundles;
    }

    /**
     * List registered plugins
     * @return
     */
    public Collection<Plugin> list() {
        return list(null);
    }

    /**
     * Returns a list of plugins, both from the OSGI container and the classpath.
     * Plugins from the OSGI container will take priority if there are conflicting classes.
     * @param clazz Optional filter for type of plugins to return, null will return all.
     * @return
     */
    public Collection<Plugin> list(Class clazz) {
        // lookup in cache
        Map<String, Plugin> pluginMap = getPluginsByClass(clazz);
        return new ArrayList<>(pluginMap.values());
    }

    protected Map<String, Plugin> getPluginsByClass(Class<?> clazz) {
        PluginManagerCache cache = getCache();
        
        Class classFilter = (clazz != null) ? clazz : Plugin.class;

        // Plain get first — avoids any locking on the hot path.
        Map<String, Plugin> plugins = cache.getPluginCache().get(classFilter);
        if (plugins != null) {
            return plugins;
        }
        
        ReentrantLock pluginListLock = cache.getPluginListLock();
        try {
            pluginListLock.lock();

            plugins = cache.getPluginCache().get(classFilter);
            if (plugins != null) {
                return plugins;
            }

            // Compute outside the cache update so plugin loading does not hold
            // ConcurrentHashMap internals while doing heavier work.
            plugins = internalLoadPluginMap(clazz);

            cache.getPluginCache().putIfAbsent(classFilter, plugins);

            return cache.getPluginCache().get(classFilter);
        } finally {
            pluginListLock.unlock();
        }    
    }

    /**
     * Returns a list of plugins from the OSGI container only.
     * @param clazz Optional filter for type of plugins to return, null will return all.
     * @return
     */
    public Collection<Plugin> listOsgiPlugin(Class clazz) {
        PluginManagerCache cache = getCache();
        ReentrantLock pluginListLock = cache.getPluginListLock();
        try {
            pluginListLock.lock();
            
            Map<String, Plugin> pluginMap = new TreeMap<String, Plugin>();

            // find OSGI plugins
            Collection<Plugin> pluginList = getOsgiPlugins(clazz);
            for (Plugin plugin : pluginList) {
                if (clazz == null || clazz.isAssignableFrom(plugin.getClass())) {
                    pluginMap.put(plugin.getName(), plugin);
                }
            }

            return pluginMap.values();
        } finally {
            pluginListLock.unlock();
        }      
    }
    
    /**
     * Returns a list of plugins same bundle with provided class name
     * @param className
     * @return
     */
    public Collection<Plugin> listBundlePlugins(String className) {
        PluginManagerCache cache = getCache();
        ReentrantLock pluginListLock = cache.getPluginListLock();
        try {
            pluginListLock.lock();
            
            Collection<Plugin> pluginList = new ArrayList<>();

            Plugin plugin = loadOsgiPlugin(className);
            if (plugin != null) { //check plugin is exist to retrieve it bundle
                Felix osgiContainer = getOsgiContainer();
                if (osgiContainer != null) {
                    BundleContext context = osgiContainer.getBundleContext();

                    ServiceReference psr = context.getServiceReference(className);
                    if (psr != null) {
                        //find bundle from the service reference of the plugin class
                        Bundle bundle = psr.getBundle(); 
                        context.ungetService(psr);

                        //retrieve all plugins in the bundle
                        ServiceReference[] refs = bundle.getRegisteredServices();
                        if (refs != null) {
                            for (ServiceReference sr : refs) {
                                LogUtil.debug(PluginManager.class.getName(), " bundle service: " + sr);
                                Object obj = context.getService(sr);
                                if (obj instanceof Plugin) {
                                    Plugin tempPlugin = weavePluginAspect((Plugin) obj); //plugin could be null if having error in multitenant
                                    if (tempPlugin != null) {
                                        pluginList.add(tempPlugin);
                                    }
                                }
                                context.ungetService(sr);
                            }
                        }
                    }
                }
            }

            return pluginList;
        } finally {
            pluginListLock.unlock();
        }     
    }

    /**
     * Returns a map of plugins with class name as key, both from the OSGI container and the classpath.
     * Plugins from the OSGI container will take priority if there are conflicting classes.
     * @param clazz Optional filter for type of plugins to return, null will return all.
     * @return
     */
    public Map<String, Plugin> loadPluginMap(Class clazz) {
        Map<String, Plugin> pluginMap = new HashMap<String, Plugin>();
        for (Plugin plugin : list(clazz)) {
            pluginMap.put(ClassUtils.getUserClass(plugin).getName(), plugin);
        }
        return pluginMap;
    }

    /**
     * Returns a list of plugins, both from the OSGI container and the classpath.
     * Plugins from the OSGI container will take priority if there are conflicting classes.
     * @param clazz Optional filter for type of plugins to return, null will return all.
     * @return A Map of name=pluginObject
     */
    protected Map<String, Plugin> internalLoadPluginMap(Class clazz) {
        if (allClasspathPlugins == null) {
            scanAllClasspathPlugins();
        }

        // Filter the pre-built allClasspathPlugins master cache by type.
        Map<String, Plugin> pluginMap = new HashMap<String, Plugin>();
        for (Plugin plugin : allClasspathPlugins.values()) {
            if (clazz == null || clazz.isAssignableFrom(plugin.getClass())) {
                pluginMap.put(plugin.getName(), plugin);
            }
        }

        // find OSGI plugins (only the plugins of the requested type are woven)
        for (Plugin plugin : getOsgiPlugins(clazz)) {
            if (clazz == null || clazz.isAssignableFrom(ClassUtils.getUserClass(plugin))) {
                if (blackList == null || !blackList.contains(ClassUtils.getUserClass(plugin).getName())) {
                    pluginMap.put(plugin.getName(), plugin);
                }
            }
        }

        LogUtil.debug(PluginManager.class.getName(), " Loaded plugins from classpath and OSGI container");

        // sort only once when return; unmodifiable so a caller that reaches this cached per-type map
        // (e.g. a tenant PluginManager subclass via the protected getPluginsByClass) cannot inject a
        // raw, unwoven plugin into it that platform code would later invoke with the SM inactive.
        return Collections.unmodifiableSortedMap(new TreeMap<String, Plugin>(pluginMap));
    }

    /**
     * Returns all OSGi plugins for the current profile, each woven with any
     * required aspect. Weaves every plugin of the profile, so prefer
     * {@link #getOsgiPlugins(Class)} when only one type is needed.
     * @return A Map of name=pluginObject (unmodifiable)
     */
    protected Map<String, Plugin> getAllOsgiPlugins() {
        Map<String, Plugin> osgiPlugins = new HashMap<String, Plugin>();
        for (Plugin plugin : getOsgiPlugins(null)) {
            osgiPlugins.put(plugin.getName(), plugin);
        }
        return Collections.unmodifiableMap(osgiPlugins);
    }

    /**
     * Returns the woven OSGi plugins of the current profile that are assignable to
     * clazz, in bundle/service order. The unwoven service objects are collected once
     * per profile and cached in the per-profile {@link PluginManagerCache}; only the
     * plugins matching clazz are woven, and each is woven at most once until
     * {@link #clearCache()}. Weaving is the expensive step in a multi-tenant
     * deployment, so listing one plugin type no longer weaves every plugin.
     *
     * The type check uses the service object's class only; no plugin method runs
     * before the plugin is woven.
     * @param clazz Optional filter for type of plugins to return, null will return all.
     * @return the woven plugins, excluding any that failed to weave
     */
    protected List<Plugin> getOsgiPlugins(Class<?> clazz) {
        PluginManagerCache cache = getCache();
        ReentrantLock pluginListLock = cache.getPluginListLock();
        pluginListLock.lock();
        try {
            PluginManagerCache.OsgiPluginIndex index = cache.getOsgiPluginIndex();
            if (index == null) {
                List<Plugin> services = loadOsgiPluginServices();
                if (services == null) {
                    // no OSGi container yet; don't cache, so the next call retries it
                    return new ArrayList<Plugin>();
                }
                index = new PluginManagerCache.OsgiPluginIndex(services);
                cache.setOsgiPluginIndex(index);
            }
            List<Plugin> plugins = new ArrayList<Plugin>();
            for (Plugin service : index.getServices()) {
                if (clazz != null && !clazz.isAssignableFrom(service.getClass())) {
                    continue;
                }
                Plugin plugin;
                if (index.isWoven(service)) {
                    plugin = index.getWoven(service);
                } else {
                    plugin = weavePluginAspect(service); //plugin could be null if having error in multitenant
                    index.putWoven(service, plugin);
                }
                if (plugin != null) {
                    plugins.add(plugin);
                }
            }
            return plugins;
        } finally {
            pluginListLock.unlock();
        }
    }

    // Scan all Plugin subclasses from the classpath once
    // internalLoadPluginMap filters this map by type rather than re-scanning.
    private void scanAllClasspathPlugins() {
        synchronized (PluginManager.class) {
            if (allClasspathPlugins == null) {
                ClassPathScanningCandidateComponentProvider provider = new ClassPathScanningCandidateComponentProvider(false);
                provider.addIncludeFilter(new AssignableTypeFilter(Plugin.class));
                Set<BeanDefinition> components = provider.findCandidateComponents("org.joget");
                if (scanPackageList != null) {
                    for (String scanPackage : scanPackageList) {
                        components.addAll(provider.findCandidateComponents(scanPackage));
                    }
                }
                Map<String, Plugin> built = new HashMap<String, Plugin>();
                for (BeanDefinition component : components) {
                    String beanClassName = component.getBeanClassName() != null ? component.getBeanClassName() : component.getClass().getName();
                    try {
                        Class<? extends Plugin> beanClass = Class.forName(beanClassName).asSubclass(Plugin.class);
                        Plugin plugin = beanClass.getDeclaredConstructor().newInstance();
                        if (blackList == null || !blackList.contains(plugin.getClass().getName())) {
                            built.put(plugin.getName(), plugin);
                        }
                    } catch (Exception ex) {
                        if (!beanClassName.startsWith("org.joget")) {
                            LogUtil.warn(PluginManager.class.getName(), "Error loading plugin class " + beanClassName);
                        }
                    }
                }
                allClasspathPlugins = Collections.unmodifiableMap(built);
                LogUtil.info(PluginManager.class.getName(), "Classpath plugin scan complete: " + allClasspathPlugins.size() + " plugins found");
            }
        }
    }

    /**
     * Load all plugins from the OSGI container
     * @return
     */
    protected Collection<Plugin> loadOsgiPlugins() {
        Collection<Plugin> list = new ArrayList<Plugin>();
        List<Plugin> services = loadOsgiPluginServices();
        if (services == null) {
            return list;
        }
        for (Plugin service : services) {
            Plugin plugin = weavePluginAspect(service); //plugin could be null if having error in multitenant
            if (plugin != null) {
                list.add(plugin);
            }
        }
        return list;
    }

    /**
     * Collect the unwoven plugin service objects from the OSGI container, in bundle/service order.
     * @return the services, or null if the OSGI container is not available
     */
    protected List<Plugin> loadOsgiPluginServices() {
        Felix osgiContainer = getOsgiContainer();
        if (osgiContainer == null) {
            return null;
        }
        List<Plugin> list = new ArrayList<Plugin>();
        BundleContext context = osgiContainer.getBundleContext();
        Bundle[] bundles = context.getBundles();
        for (Bundle b : bundles) {
            ServiceReference[] refs = b.getRegisteredServices();
            if (refs != null) {
                for (ServiceReference sr : refs) {
                    LogUtil.debug(PluginManager.class.getName(), " bundle service: " + sr);
                    Object obj = context.getService(sr);
                    if (obj instanceof Plugin) {
                        list.add((Plugin) obj);
                    }
                    context.ungetService(sr);
                }
            }
        }
        return list;
    }

    /**
     * Disable plugin
     * @param name
     */
    public boolean disable(String name) {
        boolean result = false;
        Felix osgiContainer = getOsgiContainer();
        if (osgiContainer != null) {
            BundleContext context = osgiContainer.getBundleContext();
            ServiceReference sr = context.getServiceReference(name);
            if (sr != null) {
                try {
                    sr.getBundle().stop();
                    context.ungetService(sr);
                    result = true;
                    // Invalidate the per-type caches (incl. the lazy OSGi plugin index) so the stopped
                    // bundle's plugins are not kept served for newly-requested types after disable.
                    clearCache();
                } catch (Exception ex) {
                    LogUtil.error(PluginManager.class.getName(), ex, "");
                }
            }
        }
        return result;
    }
    
    protected String getUploadDir() {
        return getBaseDirectory();
    }
    
    /**
     * Install a new plugin
     * @return
     */
    public boolean upload(String filename, InputStream in) {
        String location = null;
        File outputFile = null;
        
        filename = SecurityUtil.normalizedFileName(filename);
        
        String fullFileName = null;
        try {
            // check filename
            if (filename == null || filename.trim().length() == 0) {
                try {
                    if (in != null) {
                        in.close();
                    }
                } catch (IOException ex) {
                    LogUtil.error(PluginManager.class.getName(), ex, "");
                }
                throw new PluginException(getPluginErrorMessage("console.setting.plugin.error.invalidPluginName", ERROR_INVALID_PLUGIN_NAME));
            }
            // A filename containing a path separator would otherwise reach the ancestor-containment
            // check below, but that check is check-then-act: NOFOLLOW_LINKS at write time only
            // protects the leaf path component, not an ancestor directory. If an ancestor doesn't
            // exist yet at check time (the normal case for a new subdirectory), the check trivially
            // passes, and a concurrent actor could replace it with a symlink before the write runs.
            // No legitimate upload needs a subdirectory, so reject any path separator outright
            // instead of trying to make the containment check atomic with the write.
            if (filename.contains("/") || filename.contains("\\")) {
                throw new PluginException(getPluginErrorMessage("console.setting.plugin.error.invalidPluginName", ERROR_INVALID_PLUGIN_NAME));
            }
            if (!filename.endsWith(".jar")) {
                filename += ".jar";
            }
            
            boolean isOverrideExisting = false;

            // write file
            OutputStream out = null;
            try {
                outputFile = new File(getUploadDir(), filename);

                // The symlink checks below only guard outputFile's own leaf path component.
                // SecurityUtil.normalizedFileName(..) rejects "../" traversal but not a plain
                // subdirectory segment, so an ancestor directory under getUploadDir() planted as a
                // symlink elsewhere could resolve this write outside the intended upload directory
                // even though the leaf itself is never a symlink. getCanonicalFile() resolves
                // symlinks for every existing path segment (and safely normalizes segments that
                // don't exist yet); if the result doesn't stay under getUploadDir()'s own canonical
                // directory, refuse before the file lock/mkdirs/write below ever run -- the same
                // containment-check shape MultiTenantPluginManager.isBaseSharedPluginLocation(..)
                // uses for the analogous base-plugin-location check.
                try {
                    File canonicalOutputFile = outputFile.getCanonicalFile();
                    File canonicalUploadDir = new File(getUploadDir()).getCanonicalFile();
                    if (!canonicalOutputFile.toPath().startsWith(canonicalUploadDir.toPath())) {
                        LogUtil.warn(PluginManager.class.getName(), "Refusing to upload " + filename
                                + " -- its path resolves outside the intended upload directory "
                                + "(an ancestor directory escapes " + canonicalUploadDir.getAbsolutePath() + ").");
                        throw new PluginException(getPluginErrorMessage("console.setting.plugin.error.invalidPluginName", ERROR_INVALID_PLUGIN_NAME));
                    }
                } catch (IOException ex) {
                    throw new PluginException(getPluginErrorMessage("console.setting.plugin.error.invalidPluginName", ERROR_INVALID_PLUGIN_NAME));
                }

                // In a multi-tenant Cloud deployment, getUploadDir() is a per-tenant profile
                // directory (MultiTenantPluginManager.getUploadDir() -> getBaseProfileDirectory())
                // that the same tenant's own OSGi/BeanShell code can write inside of, including
                // planting a symlink under a chosen filename pointing outside that directory (the
                // containment check above only inspects a not-yet-existing path's nearest existing
                // ancestor at creation time, so creating the link itself always succeeds regardless
                // of where it points). A later upload to that same filename -- by anyone with
                // upload access to this tenant's plugin directory, not necessarily the same caller
                // -- would then silently write through the planted symlink instead of the plain
                // regular file this call believes it is creating. Refuse to write through a
                // pre-existing symlink and remove it first, so this call always creates a fresh,
                // ordinary file at the literal path it was asked to write to, regardless of who
                // planted the symlink or why. Done before the file lock below so a stale symlink
                // can never be lock-protected into looking legitimate.
                if (java.nio.file.Files.isSymbolicLink(outputFile.toPath())) {
                    LogUtil.warn(PluginManager.class.getName(), "Refusing to upload through a "
                            + "pre-existing symlink at " + outputFile.getAbsolutePath()
                            + " -- removing it and writing a fresh regular file at the same path instead.");
                    java.nio.file.Files.delete(outputFile.toPath());
                }
                // obtain lock before writing file, ensure no other nodes/threads access it
                if (obtainPluginFileLock(outputFile)) {
                    try {
                        if (outputFile.exists()) {
                            isOverrideExisting = true;
                        }

                        File outputDir = outputFile.getParentFile();
                        if (!outputDir.exists()) {
                            outputDir.mkdirs();
                        }

                        fullFileName = outputFile.getAbsolutePath();
                        LogUtil.debug(PluginManager.class.getName(), "Plugin " + fullFileName + " installing in progress.");
                        filesInProgress.add(fullFileName);

                        // The symlink check/delete above happens before obtainPluginFileLock(..) (a
                        // cluster-wide lock, potentially slow), so the tenant who owns this
                        // directory could re-plant a symlink at the exact same path during that
                        // window, and a plain FileOutputStream follows symlinks unconditionally.
                        // NOFOLLOW_LINKS makes this throw instead of silently writing through a
                        // re-planted link, regardless of when it was planted relative to the delete
                        // above -- CREATE + TRUNCATE_EXISTING preserves the exact overwrite
                        // semantics a plain FileOutputStream already had for an ordinary
                        // (non-symlink) existing file.
                        out = Files.newOutputStream(outputFile.toPath(), StandardOpenOption.CREATE,
                                StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING,
                                LinkOption.NOFOLLOW_LINKS);
                        BufferedInputStream bin = new BufferedInputStream(in);
                        int len = 0;
                        byte[] buffer = new byte[4096];
                        while ((len = bin.read(buffer)) > 0) {
                            out.write(buffer, 0, len);
                        }
                        out.flush();
                        location = outputFile.toURI().toURL().toExternalForm();
                    } finally {
                        releasePluginFileLock(outputFile);
                    }
                } else {
                    throw new PluginException("Unable to obtain lock for plugin upload, cancelling upload.");
                }
            } finally {
                try {
                    if (out != null) {
                        out.close();
                    }
                } catch (IOException ex) {
                    LogUtil.error(PluginManager.class.getName(), ex, "");
                }
                try {
                    if (in != null) {
                        in.close();
                    }
                } catch (IOException ex) {
                    LogUtil.error(PluginManager.class.getName(), ex, "");
                }
            }

            // validate jar file
            boolean isValid = false;
            JarFile jarFile = null;
            try {
                jarFile = new JarFile(outputFile);
                
                if (!isOverrideExisting) {
                    //try uninstall previous version
                    Enumeration<JarEntry> entries = jarFile.entries();
                    while (entries.hasMoreElements()) {
                        String classLocation = entries.nextElement().getName();
                        if (classLocation.endsWith(".class")) {
                            String classname = classLocation.replace(".class", "").replace("/", ".");
                            if (uninstall(classname, true)){
                                break;
                            } 
                        }
                    }
                } else {
                    uninstallBundle(location);
                }
                isValid = true;
            } catch (UninstallablePluginException ex) {
                if (outputFile != null) {
                    try {
                        outputFile.delete();
                    } catch (Exception e) {
                        LogUtil.error(PluginManager.class.getName(), e, "");
                    }
                }
                throw new PluginException(getPluginErrorMessage("console.setting.plugin.error.basePluginReplaceNotAllowed", ERROR_BASE_PLUGIN_REPLACE_NOT_ALLOWED));
            } catch (IOException ex) {
                //delete invalid file
                try {
                    outputFile.delete();
                } catch (Exception e) {
                    LogUtil.error(PluginManager.class.getName(), ex, "");
                }

                LogUtil.error(PluginManager.class.getName(), ex, "");
                throw new PluginException(getPluginErrorMessage("console.setting.plugin.error.invalidJar", ERROR_INVALID_JAR));
            } catch (Exception ex) {
                LogUtil.error(PluginManager.class.getName(), ex, "");
                throw new PluginException(getPluginErrorMessage("console.setting.plugin.error.invalidJar", ERROR_INVALID_JAR));
            } finally {
                if (jarFile != null) {
                    jarFile.close();
                }
            }
            // install
            if (location != null && isValid) {
                Bundle newBundle = installBundle(location);
                if (newBundle != null) {
                    if (startBundle(newBundle)) {
                        checkDependency(newBundle);
                    }
                } else {
                    //delete invalid file
                    try {
                        outputFile.delete();
                    } catch (Exception e) {
                        LogUtil.error(PluginManager.class.getName(), e, "");
                    }
                    throw new PluginException(getPluginErrorMessage("console.setting.plugin.error.installFailed", ERROR_INSTALL_FAILED));
                }
            }

            return true;
        } catch (PluginException ex) {
            //delete invalid file
            try {
                outputFile.delete();
            } catch (Exception e) {
                LogUtil.error(PluginManager.class.getName(), e, "");
            }

            throw ex;
        } catch (Exception ex) {
            LogUtil.error(PluginManager.class.getName(), ex, "");
            throw new PluginException(getPluginErrorMessage("console.setting.plugin.error.writeFailed", ERROR_WRITE_FAILED), ex);
        } finally {
            if (fullFileName != null) {
                filesInProgress.remove(fullFileName);
                LogUtil.debug(PluginManager.class.getName(), "Plugin " + fullFileName + " installing completed.");
                
                //add to skip one observer file change
                filesInProgress.add(COMPLETED + fullFileName);
            }
        }
    }

    /**
     * Check if the JAR file requires migration from Java EE to Jakarta EE namespaces.
     *
     * @param file the file to perform checking
     * @return {@code true} if requires migration; {@code false} otherwise
     * @throws IOException if the JAR file does not contain a manifest file at {@code META-INF/MANIFEST.MF}
     */
    protected boolean requiresMigration(File file) throws IOException {
        try (JarFile jarFile = new JarFile(file)) {
            Manifest manifest = jarFile.getManifest();
            if (manifest == null) {
                throw new FileNotFoundException("MANIFEST file not found in " + file.getName());
            }

            // Return true if any manifest attribute contains the javax.servlet
            return manifest
                    .getMainAttributes()
                    .values()
                    .stream()
                    .anyMatch(val -> val.toString().contains("javax.servlet"));
        }
    }

    /**
     * Migrates a plugin JAR using Java EE to Jakarta EE namespace, replacing the original file.
     *
     * @param pluginJar file of the plugin
     */
    public void migratePlugin(File pluginJar) throws IOException {
        File transformed = new File(pluginJar.getAbsolutePath() + ".transformed");

        JogetPluginMigration migration = new JogetPluginMigration();
        migration.setSource(pluginJar);
        migration.setDestination(transformed);
        
        // Set up a custom log handler to forward message from org.apache.tomcat.jakartaee.Migration
        Logger migrationLogger = Logger.getLogger("org.apache.tomcat.jakartaee.Migration");
        Handler jogetLogHandler = new JogetMigrationLogHandler(Thread.currentThread());
        migrationLogger.addHandler(jogetLogHandler);
        try {
            migration.execute();
        } finally {
            migrationLogger.removeHandler(jogetLogHandler);
        }
        
        //backup old plugin
        File backup = new File(pluginJar.getAbsolutePath() + ".original");
        Files.copy(pluginJar.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING);

        // replace old plugin JAR
        Files.move(transformed.toPath(), pluginJar.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * Forwards Jakarta EE migration messages emitted on the current migration thread
     * from java.util.logging to Joget's logging system.
     */
    private static class JogetMigrationLogHandler extends Handler {

        private final Thread migrationThread;

        JogetMigrationLogHandler(Thread migrationThread) {
            this.migrationThread = migrationThread;
            setLevel(Level.ALL);
        }

        @Override
        public void publish(LogRecord record) {
            if (record == null || Thread.currentThread() != migrationThread || !isLoggable(record)) {
                return;
            }

            String loggerName = record.getLoggerName();
            if (loggerName == null || loggerName.isEmpty()) {
                loggerName = JogetPluginMigration.class.getName();
            }

            String message = record.getMessage();
            int level = record.getLevel().intValue();
            if (level >= Level.SEVERE.intValue()) {
                LogUtil.error(loggerName, record.getThrown(), message);
            } else if (level >= Level.WARNING.intValue()) {
                LogUtil.warn(loggerName, message);
            } else if (level >= Level.INFO.intValue()) {
                LogUtil.info(loggerName, message);
            } else {
                LogUtil.debug(loggerName, message);
            }
        }

        @Override
        public void flush() {
            // LogUtil delegates flushing to the configured Log4j2 appenders.
        }

        @Override
        public void close() {
            // No resources to release.
        }
    }

    /**
     * Migrates plugin if required, adding locks to prevent plugin from installing again after migrating.
     *
     * @param location the path to the plugin
     * @return {@code true} if migration success or not required; {@code false} otherwise
     */
    protected boolean attemptMigration(String location) throws IOException {
        URI uri = URI.create(location);
        File file = new File(uri);
        if (!requiresMigration(file)) {
            return true;
        }
        if (!obtainPluginFileLock(file)) {
            // prevent installation of plugin
            return false;
        }
        try {
            String fullFilePath = file.getAbsolutePath();
            filesInProgress.add(fullFilePath);
            migratePlugin(file);
            filesInProgress.remove(fullFilePath);
            filesInProgress.add(COMPLETED + fullFilePath);
            return true;
        } finally {
            releasePluginFileLock(file);
        }
    }

    /**
     * This method creates a lock to support plugin file handling across multiple nodes.
     * Logical locks for a file are established by creating a {@code filename.lock} file alongside the original file.
     * <br>
     * This method does not put in place filesystem locks. This method will return {@code true} if a lock for this file
     * is already created (but not yet released).
     *
     * @param file the file object to create a lock
     * @return {@code true} if a lock is registered and created, or already obtained by this node; false otherwise
     */
    protected synchronized boolean obtainPluginFileLock(File file) {
        try {
            File lock = new File(file.getAbsolutePath() + ".lock");
            boolean isOwned = lockOwnership.contains(lock.getAbsolutePath());

            if (lock.exists()) {
                return isOwned; // Return true if owned, false if not
            } else {
                boolean created = lock.createNewFile();
                if (created && !isOwned) {
                    lockOwnership.add(lock.getAbsolutePath());
                }
                return created; // Return whether the lock was created
            }
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Works inversely to {@link PluginManager#obtainPluginFileLock(File)} where the lock for the corresponding file is
     * released. The lock will be released only if it was previously obtained by the same node.
     * <br>
     * This method will always return {@code true} if no lock for the file exists.
     *
     * @param file the file object to release the lock
     * @return {@code true} if the lock obtained by this node has been unregistered and released, or if no valid lock is
     * found; {@code false} otherwise
     */
    protected synchronized boolean releasePluginFileLock(File file) {
        try {
            File lock = new File(file.getAbsolutePath() + ".lock");
            if (!lock.exists()) {
                return true;
            }
            if (lockOwnership.contains(lock.getAbsolutePath())) {
                return lock.delete() && lockOwnership.remove(lock.getAbsolutePath());
            } else {
                // if lock exist but this node is not the owner, cannot release lock
                return false;
            }
        } catch (Exception e) {
            return false;
        }
    }
    
    public String getJarFileName(String pluginName) {
        Felix osgiContainer = getOsgiContainer();
        if (osgiContainer != null) {
            BundleContext context = osgiContainer.getBundleContext();
            ServiceReference sr = context.getServiceReference(pluginName);
            if (sr != null) {
                try {
                    Bundle bundle = sr.getBundle();
                    if (uninstallable(bundle.getSymbolicName())) {
                        String location = bundle.getLocation();

                        if (location != null) {
                            return location.substring(location.lastIndexOf("/") + 1);
                        }
                    }
                } catch (Exception ex) {
                    LogUtil.error(PluginManager.class.getName(), ex, "");
                }
            }
        }
        return null;
    }

    /**
     * Uninstall/remove all plugin, option to deleting the plugin file
     * @param name
     * @return
     */
    public void uninstallAll(boolean deleteFiles) {
        Collection<Plugin> pluginList = this.list();
        for (Plugin plugin : pluginList) {
            try {
                uninstall(ClassUtils.getUserClass(plugin).getName(), deleteFiles);
            } catch (UninstallablePluginException e) {
                LogUtil.warn(PluginManager.class.getName(), "Should not uninstalled base plugin " + plugin.getName() + ". Prevented!");
            }
        }
    }

    /**
     * Uninstall/remove a plugin, and delete the plugin file
     * @param name
     * @return
     */
    public boolean uninstall(String name) {
        return uninstall(name, true);
    }

    /**
     * Uninstall/remove a plugin, option to deleting the plugin file
     * @param name
     * @return
     */
    public boolean uninstall(String name, boolean deleteFile) {
        boolean result = false;
        Felix osgiContainer = getOsgiContainer();
        if (osgiContainer != null) {
            BundleContext context = osgiContainer.getBundleContext();
            ServiceReference sr = context.getServiceReference(name);
            if (sr != null) {
                try {
                    Bundle bundle = sr.getBundle();
                    if (bundle != null && uninstallable(bundle.getSymbolicName())) {
                        String location = bundle.getLocation();
                        uninstallBundle(location);

                        // delete location
                        if (deleteFile) {
                            File file = new File(new URI(location));
                            file.delete();
                        }
                        result = true;
                    }
                } catch (UninstallablePluginException e) {
                    throw e;
                } catch (Exception ex) {
                    LogUtil.error(PluginManager.class.getName(), ex, "");
                }
            }
        }
        return result;
    }
    
    protected boolean uninstallable(String bundleName) {
        return true;
    }

    /**
     * Returns a plugin, from either the OSGI container and the classpath.
     * Plugins from the OSGI container will take priority if there are conflicting classes.
     * @param name Class name of the required plugin
     * @return
     */
    public Plugin getPlugin(String name) {
        if (blackList != null && blackList.contains(name)) {
            return null;
        }
        
        if (name != null && name.trim().length() > 0 && !"null".equalsIgnoreCase(name)) {
            Plugin plugin = loadOsgiPlugin(name);
            if (plugin == null) {
                plugin = loadClassPathPlugin(name);
            }
            
            //if it is system configurable plugin, retrieve the global setting 
            if (plugin instanceof SystemConfigurablePlugin) {
                SetupManager setupManager = (SetupManager) applicationContext.getBean("setupManager");
                Setting setting = setupManager.getSettingByProperty("plugin_config_" + name);
                if (setting != null) {
                    ((SystemConfigurablePlugin) plugin).setProperties(PropertyUtil.getPropertiesValueFromJson(setting.getValue()));
                }
            }
            
            return plugin;
        } else {
            return null;
        }
    }
    
    /**
     * Returns a plugin class, from either the OSGI container and the classpath.
     * Plugins from the OSGI container will take priority if there are conflicting classes.
     * 
     * @param name Class name of the required plugin
     * @return
     */
    private Class getPluginClass(String name) {
        if ((blackList != null && blackList.contains(name)) ||
                !(name != null && name.trim().length() > 0
                && !"null".equalsIgnoreCase(name))) {
            return null;
        }

        //get OSGI first
        try {
            Class clazz = resolveOsgiPluginClass(name);
            if (clazz != null) {
                return clazz;
            }
        } catch (ClassNotFoundException ex) {
            LogUtil.warn(PluginManager.class.getName(), "Plugin " + name + " could not be retrieved. Error : " + ex.getMessage());
        }

        //try get classpath plugin
        Plugin plugin = loadClassPathPlugin(name);
        return (plugin != null) ? plugin.getClass() : null;
    }

    /**
     * Resolves a plugin class from the OSGI container without instantiating it, guarding against
     * the failed to start container or has since been shut down.
     *
     * @param name Class name of the plugin to resolve
     * @return the resolved Class, or null if it isn't currently registered in a running OSGI container
     */
    private Class resolveOsgiPluginClass(String name) throws ClassNotFoundException {
        if (getCache().getNoOsgiPluginClassCache().contains(name)) {
            return null;
        }

        Class clazz = getCache().getOsgiPluginClassCache().get(name);
        if (clazz != null) {
            return clazz;
        }

        Felix osgiContainer = getOsgiContainer();
        if (osgiContainer == null) {
            return null;
        }
        BundleContext context = osgiContainer.getBundleContext();
        if (context == null) {
            return null;
        }

        ServiceReference sr = context.getServiceReference(name);
        if (sr != null) {
            clazz = sr.getBundle().loadClass(name);
            getCache().getOsgiPluginClassCache().put(name, clazz);
            context.ungetService(sr);
        }
        return clazz;
    }

    /**
     * Checks whether a plugin class can be resolved, either through the OSGI container or the
     * classpath, without instantiating it.
     * Cheaper to use purely as an existence check (e.g. to validate app definitions in bulk).
     *
     * @param name Class name of the plugin to check
     * @return true if the class can be resolved, false otherwise
     */
    public boolean isPluginClassResolvable(String name) {
        if ((blackList != null && blackList.contains(name)) ||
                !(name != null && name.trim().length() > 0
                && !"null".equalsIgnoreCase(name))) {
            return false;
        }

        //check OSGI first
        try {
            if (resolveOsgiPluginClass(name) != null) {
                return true;
            }
        } catch (ClassNotFoundException ex) {
            LogUtil.warn(PluginManager.class.getName(), "Plugin " + name + " could not be retrieved. Error : " + ex.getMessage());
        }

        //try get classpath plugin without instantiating the class
        try {
            Class clazz = Class.forName(name, false, PluginManager.class.getClassLoader());
            if (!Plugin.class.isAssignableFrom(clazz) || Modifier.isAbstract(clazz.getModifiers())) {
                return false;
            }
            clazz.getDeclaredConstructor(); // no accessible no-arg constructor
            return true;
        } catch (Throwable ex) {
            return false;
        }
    }

    /**
     * Returns a plugin by type and name, from either the OSGI container and the classpath.
     *
     * @param pluginType
     * @param name name of the required plugin
     * @return
     */
    public Plugin getPluginByTypeAndName(Class pluginType, String name) {
        if (pluginType != null && name != null && !name.isEmpty()) {
            Map<String, Plugin> pluginMap = getPluginsByClass(pluginType);

            Plugin plugin = pluginMap.get(name);
            if (plugin != null) {
                return getPlugin(ClassUtils.getUserClass(plugin).getName());
            }
        }
        return null;
    }

    /**
     * Retrieve a plugin from the OSGI container
     * @param name Fully qualified class name for the required plugin
     * @return
     */
    protected Plugin loadOsgiPlugin(String name) {
        Plugin plugin = null;
        if (!getCache().getNoOsgiPluginClassCache().contains(name)) {
            try {
                Class clazz = resolveOsgiPluginClass(name);

                if (clazz != null) {
                    Object obj = clazz.newInstance();
                    boolean isPlugin = obj instanceof Plugin;
                    LogUtil.debug(PluginManager.class.getName(), " plugin obj " + obj + " class: " + obj.getClass().getName() + " " + isPlugin);
                    LogUtil.debug(PluginManager.class.getName(), " plugin classloader: " + obj.getClass().getClassLoader());
                    LogUtil.debug(PluginManager.class.getName(), " current classloader: " + Plugin.class.getClassLoader());
                    if (isPlugin) {
                        plugin = (Plugin) obj;
                        plugin = weavePluginAspect(plugin);
                        
                        // A null here is a failed weave, not a missing class. The multitenant manager decides
                        // whether to cache it: it caches a failure no caller can change, and leaves a security
                        // refusal uncached so that another caller can retry.
                    }
                } else {
                    getCache().getNoOsgiPluginClassCache().add(name);
                }
            } catch (Exception ex) {
                LogUtil.error(PluginManager.class.getName(), ex, "");
                throw new PluginException("Plugin " + name + " could not be retrieved", ex);
            }
        }
        return plugin;
    }
    
    protected Plugin weavePluginAspect(Plugin plugin) throws NoAspectBoundException {
        return plugin;
    }

    /**
     * Retrieve a plugin using the system classloader
     * @param name Fully qualified class name for the required plugin
     * @return
     */
    protected Plugin loadClassPathPlugin(String name) {
        return instantiateClassPathPlugin(name, PluginManager.class.getClassLoader());
    }

    /**
     * Instantiates the named class from the given class loader when it is a plugin. The name can come
     * from a request URL, so the class is loaded without running its static initializer, and a class
     * that is not a {@link Plugin} is never instantiated.
     * @param name the class name
     * @param classLoader the class loader to load it from
     * @return the plugin, or null when the class is missing, not a plugin or cannot be instantiated
     */
    static Plugin instantiateClassPathPlugin(String name, ClassLoader classLoader) {
        Plugin plugin = null;
        try {
            Class clazz = Class.forName(name, false, classLoader);
            if (!Plugin.class.isAssignableFrom(clazz)) {
                LogUtil.debug(PluginManager.class.getName(), "class " + name + " is not a plugin");
                return null;
            }
            Object obj = clazz.newInstance();
            plugin = (Plugin) obj;
        } catch (Exception ex) {
            LogUtil.debug(PluginManager.class.getName(), "plugin " + name + " not found in classpath");
        }
        return plugin;
    }

    /**
     * Retrieves an InputStream to a resource from a plugin. The plugin may either be from OSGI container or system classpath.
     * @param pluginName
     * @param resourceUrl
     * @return
     * @throws IOException
     */
    public InputStream getPluginResource(String pluginName, String resourceUrl) throws IOException {
        InputStream result = null;
        
        URL url = getPluginResourceURL(pluginName, resourceUrl);
        if (url != null) {
            // get inputstream from url
            if (url != null) {
                result = url.openConnection().getInputStream();
            }
        }

        return result;
    }

    /**
     * Reads a resource from a plugin. java.util.Formatter text patterns supported.
     * @param pluginName
     * @param resourceUrl
     * @param arguments
     * @param removeNewLines
     * @param translationPath
     * @return null if the resource is not found or in the case of an exception
     * @see java.util.Formatter
     */
    public String readPluginResourceAsString(String pluginName, String resourceUrl, Object[] arguments, boolean removeNewLines, String translationPath) {
        String output = null;
        InputStream input = null;
        ByteArrayOutputStream stream = null;
        if (pluginName != null && resourceUrl != null) {
            try {
                input = getPluginResource(pluginName, resourceUrl);
                if (input != null) {
                    // write output
                    stream = new ByteArrayOutputStream();
                    byte[] bbuf = new byte[65536];
                    int length = 0;
                    while ((input != null) && ((length = input.read(bbuf)) != -1)) {
                        stream.write(bbuf, 0, length);
                    }
                }
            } catch (Exception e) {
                LogUtil.error(PluginManager.class.getName(), e, "Error reading resource ");
            } finally {
                try {
                    if (stream != null) {
                        stream.flush();
                        stream.close();
                    }
                } catch (Exception e) {
                    LogUtil.error(PluginManager.class.getName(), e, "Error closing IO");
                }
                try {
                    if (input != null) {
                        input.close();
                    }
                } catch (Exception e) {
                    LogUtil.error(PluginManager.class.getName(), e, "Error closing IO");
                }
            }
            
            // set and return output
            if (stream != null) {
                output = new String(stream.toByteArray());

                if (arguments != null && arguments.length > 0) {
                    // format arguments
                    output = String.format(output, arguments);
                }

                if (removeNewLines) {
                    // compress by removing new lines
                    output = output.replace('\n', ' ');
                    output = output.replace('\r', ' ');
                    output = output.trim();
                }
            }

            String escapeType = null;

            if (resourceUrl.endsWith(".json") || resourceUrl.endsWith(".js")) {
                escapeType = ESCAPE_JAVASCRIPT;
            }

            output = processPluginTranslation(output, pluginName, translationPath, escapeType);
        }

        return output;
    }

    /**
     * Reads a message bundle from a plugin.
     * @param pluginName
     * @param translationPath
     * @return null if the resource bundle is not found or in the case of an exception
     */
    public ResourceBundle getPluginMessageBundle(String pluginName, String translationPath) {
        String cacheKey = pluginName + "_" + translationPath + "_" + LocaleContextHolder.getLocale().toString();
        Map<String, ResourceBundle> bundleCache = getCache().getResourceBundleCache();

        // Plain get first — avoids any locking on the hot path.
        ResourceBundle cached = bundleCache.get(cacheKey);
        if (cached != null) {
            return cached == BUNDLE_NOT_FOUND ? null : cached;
        }

        // Compute outside computeIfAbsent so bundle resolution never holds a
        // ConcurrentHashMap bin lock while doing plugin or DAO work.
        Class pluginClass = getPluginClass(pluginName);
        ResourceBundle bundle = BUNDLE_NOT_FOUND;
        if (pluginClass != null) {
            ResourceBundle b = getMessageBundle(pluginClass, translationPath);
            if (b != null) {
                bundle = b;
            }
        }

        // putIfAbsent ensures only one result wins if two threads raced past the get above.
        ResourceBundle existing = bundleCache.putIfAbsent(cacheKey, bundle);
        ResourceBundle result = existing != null ? existing : bundle;
        return result == BUNDLE_NOT_FOUND ? null : result;
    }
    
    /**
     * Reads a message bundle from a plugin.
     * @param pluginClass
     * @param translationPath
     * @return null if the resource bundle is not found or in the case of an exception
     */
    public static ResourceBundle getMessageBundle(Class pluginClass, String translationPath) {
        Locale locale = LocaleContextHolder.getLocale();
        String cacheKey = pluginClass.getName() + "_" + translationPath + "_" + locale.toString();
        PluginManagerCache cache = getCache();
        Map<String, ResourceBundle> bundleCache = cache.getResourceBundleCache();

        ResourceBundle cached = bundleCache.get(cacheKey);
        if (cached != null) {
            return cached == BUNDLE_NOT_FOUND ? null : cached;
        }

        // Only serialize competing cold loads for nearby bundle keys; plugin
        // listing and refresh must not wait on translation I/O or DAO calls.
        ReentrantLock resourceBundleLock = cache.getResourceBundleLock(cacheKey);
        try {
            resourceBundleLock.lock();

            cached = bundleCache.get(cacheKey);
            if (cached != null) {
                return cached == BUNDLE_NOT_FOUND ? null : cached;
            }

            // Compute outside computeIfAbsent so slow bundle/DAO work cannot hold a
            // ConcurrentHashMap bin lock while clearCache() is clearing this map.
            // Use a dedicated bundle lock so translations do not block plugin list
            // loads or refreshes guarded by pluginListLock.
            ResourceBundle bundle = BUNDLE_NOT_FOUND;
            try {
                ResourceBundle rawBundle = ResourceBundle.getBundle(translationPath, locale, pluginClass.getClassLoader());
                Map<String, String> bundleMessages = new HashMap<>();
                Enumeration<String> keys = rawBundle.getKeys();
                while (keys.hasMoreElements()) {
                    String key = keys.nextElement();
                    bundleMessages.put(key, rawBundle.getString(key));
                }

                // Fetch all DAO overrides for this locale in a single query so the returned
                // bundle never needs to call the DAO again after it is cached.
                ResourceBundleMessageDao dao = (ResourceBundleMessageDao) applicationContext.getBean("resourceBundleMessageDao");
                String localeStr = locale.toString();
                Set<String> bundleKeys = bundleMessages.keySet();
                String placeholders = String.join(",", Collections.nCopies(bundleKeys.size(), "?"));
                List<String> params = new ArrayList<>();
                params.add(localeStr);
                params.addAll(bundleKeys);
                List<ResourceBundleMessage> daoMessages = dao.getMessages(
                        "WHERE e.locale = ? AND e.key IN (" + placeholders + ")",
                        params.toArray(new String[0]), null, null, null, null);
                for (ResourceBundleMessage m : daoMessages) {
                    bundleMessages.put(m.getKey(), m.getMessage());
                }

                final Map<String, String> resolved = bundleMessages;
                bundle = new ResourceBundle() {
                    @Override
                    protected Object handleGetObject(String key) {
                        return resolved.get(key);
                    }
                    @Override
                    public Enumeration<String> getKeys() {
                        return Collections.enumeration(resolved.keySet());
                    }
                };
            } catch (Exception e) {
                LogUtil.debug(PluginManager.class.getName(), translationPath + " translation file not found");
            }

            ResourceBundle existing = bundleCache.putIfAbsent(cacheKey, bundle);
            ResourceBundle result = existing != null ? existing : bundle;
            return result == BUNDLE_NOT_FOUND ? null : result;
        } finally {
            resourceBundleLock.unlock();
        }
    }
    
    /**
     * Method used to parse the message key to message in a content based on plugin
     * message bundle
     * @param content
     * @param pluginName
     * @param translationPath
     * @return 
     */
    public String processPluginTranslation(String content, String pluginName, String translationPath) {
        return processPluginTranslation(content, pluginName, translationPath, null);
    }

    /**
     * Method used to parse the message key to message in a content based on plugin
     * message bundle. Option to escape javascript in the message 
     * @param content
     * @param pluginName
     * @param translationPath
     * @param escapeType
     * @return 
     */
    public String processPluginTranslation(String content, String pluginName, String translationPath, String escapeType) {
        ResourceBundle bundle = null;
            
        if (translationPath != null && !translationPath.isEmpty()) {
            bundle = getPluginMessageBundle(pluginName, translationPath);
        }
        return processPluginTranslation(content, bundle, escapeType);
    }
    
    /**
     * Method used to parse the message key to message in a content based on plugin
     * message bundle. Option to escape javascript in the message 
     * @param content
     * @param bundle
     * @param escapeType
     * @return 
     */
    public static String processPluginTranslation(String content, ResourceBundle bundle, String escapeType) {
        if (!(content != null && content.indexOf("@@") >= 0)) {
            return content;
        }

        // Single-pass replacement: scan content once, writing resolved tokens into a StringBuilder.
        // Resolution priority (plugin bundle vs platform DAO) is handled inside the bundle wrapper
        // created by getMessageBundle, so a plain getString() call gives the correct value.
        StringBuilder result = new StringBuilder(content.length());
        int i = 0;
        int len = content.length();
        boolean changed = false;

        while (i < len) {
            int start = content.indexOf("@@", i);
            if (start == -1) {
                result.append(content, i, len);
                break;
            }
            int end = content.indexOf("@@", start + 2);
            if (end == -1) {
                result.append(content, i, len);
                break;
            }

            String tempKey = content.substring(start + 2, end);
            // Mirror original validation: reject keys with quotes, spaces, or no dot
            if (tempKey.contains("\"") || tempKey.contains(" ") || !tempKey.contains(".")) {
                // Second @@ may open the next valid token — rewind to it
                result.append(content, i, end);
                i = end;
                continue;
            }

            String label = null;
            if (bundle != null && bundle.containsKey(tempKey)) {
                label = bundle.getString(tempKey);
            }
            if (label == null) {
                label = ResourceBundleUtil.getMessage(tempKey);
            }

            if (label != null) {
                if (ESCAPE_JAVASCRIPT.equals(escapeType)) {
                    label = StringEscapeUtils.escapeJavaScript(label);
                }
                result.append(content, i, start);
                result.append(label);
                changed = true;
            } else {
                result.append(content, i, end + 2);
            }
            i = end + 2;
        }

        return changed ? result.toString() : content;
    }

    /**
     * Method used to get message from plugin message bundle
     * @param key
     * @param pluginName
     * @param translationPath
     * @return 
     */
    public String getMessage(String key, String pluginName, String translationPath) {
        return processPluginTranslation("@@" + key + "@@", pluginName, translationPath);
    }

    /**
     * Method used to gets freemarker template from plugin jar
     * @param data
     * @param pluginName
     * @param templatePath
     * @param translationPath
     * @return 
     */
    public String getPluginFreeMarkerTemplate(Map data, final String pluginName, final String templatePath, String translationPath) {
        // add request into data model
        if (!data.containsKey("request")) {
            try {
                if (RequestContextHolder.currentRequestAttributes() != null) {
                    HttpServletRequest request = ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
                    data.put("request", request);
                } else {
                    data.put("request", new MockRequest());
                }
            } catch (Exception e) {
                // ignore if servlet request is not available
                data.put("request", new MockRequest());
            }
        }
        
        String result = "";
        try {
            String cacheKey = pluginName + "_" + templatePath + "_" + LocaleContextHolder.getLocale().toString();
            Template temp = getCache().getTemplateCache().get(cacheKey);
            if (temp == null) {

                // init configuration
                Configuration configuration = new Configuration();

                // A plugin's template source is spliced with tenant-editable @@i18n@@ message values before it compiles,
                // so a message value could carry FreeMarker directives. Deny ?new of arbitrary classes (ObjectConstructor,
                // Execute) so such an injection cannot instantiate platform classes and read another tenant's files.
                configuration.setNewBuiltinClassResolver(TemplateClassResolver.SAFER_RESOLVER);

                configuration.setObjectWrapper(new DefaultObjectWrapper() {
                    // override object wrapper for Maps to support list-ordered maps

                    @Override
                    public TemplateModel wrap(Object obj) throws TemplateModelException {
                        if (obj instanceof Map) {
                            return new ListOrderedHash((Map) obj, this);
                        } else {
                            return super.wrap(obj);
                        }
                    }
                });

                // set template loader with custom String loader which using a translation processed template
                String template = readPluginResourceAsString(pluginName, templatePath, null, false, translationPath);
                PluginTemplateLoader templateLoader = new PluginTemplateLoader(template);
                configuration.setTemplateLoader(templateLoader);

                // Get or create a template
                temp = configuration.getTemplate(templatePath);
                getCache().getTemplateCache().put(cacheKey, temp);
            }

            // Merge data-model with template
            Writer out = new StringWriter();
            temp.process(data, out);
            out.flush();
            result = out.toString();

        } catch (Exception ex) {
            LogUtil.error(PluginManager.class.getName(), ex, "");
            result = ResourceBundleUtil.getMessage("general.error.error500");
        }
        return result;
    }

    /**
     * Retrieves a URL to a resource from a plugin. The plugin may either be from OSGI container or system classpath.
     * @param pluginName
     * @param resourceUrl
     * @return
     */
    public URL getPluginResourceURL(String pluginName, String resourceUrl) {
        URL url = null;

        // get plugin
        Class pluginClass = getPluginClass(pluginName);

        if (pluginClass != null) {
            // get class loader for plugin
            ClassLoader loader = pluginClass.getClassLoader();

            // get resource url, remove first /
            if (resourceUrl.startsWith("/")) {
                resourceUrl = resourceUrl.substring(1);
            }
            // if filename no have extension, consider it is a directory
            String filename = resourceUrl.substring(resourceUrl.lastIndexOf("/") + 1);
            if (!filename.contains(".")) {
                return null;
            }
            url = loader.getResource(resourceUrl);
        }

        return url;
    }
    
    /**
     * Execute a plugin
     * @param name The fully qualified class name of the plugin
     * @param properties
     * @return
     */
    public Object execute(String name, Map properties) {
        Object result = null;
        Plugin plugin = getPlugin(name);
        if (plugin != null) {
            result = plugin.execute(properties);
            LogUtil.info(PluginManager.class.getName(), " Executed plugin " + plugin + ": " + result);
        } else {
            LogUtil.info(PluginManager.class.getName(), " Plugin " + name + " not found");
        }
        return result;
    }

    /**
     * Method used by Felix Framework to Stop the plugin manager
     */
    public synchronized void shutdown() {
        Felix osgiContainer = getOsgiContainer();
        if (osgiContainer != null) {
            try {
                if (monitor != null) {
                    monitor.stop();
                }
                
                uninstallAll(false);
                LogUtil.info(PluginManager.class.getName(), "Waiting 5s for PluginManager to shutdown ...");
                osgiContainer.waitForStop(5 * 1000); //wait for 5s for Felix Resolver to shutdown
                osgiContainer.stop();
            } catch (Exception ex) {
                LogUtil.error(PluginManager.class.getName(), ex, "Could not stop Felix");
            }
            felix = null;
        }
    }

    /**
     * Method used by Felix Framework to shutdown the plugin manager
     */
    @Override
    protected void finalize() throws Throwable {
        shutdown();
        super.finalize();
    }

    /**
     * Method used to test a plugin
     * 
     * @param name
     * @param location
     * @param properties
     * @param override
     * @return 
     */
    public Object testPlugin(String name, String location, Map properties, boolean override) {
        LogUtil.info(PluginManager.class.getName(), "====testPlugin====");
        // check for existing plugin
        Plugin plugin = getPlugin(name);
        boolean existing = (plugin != null);
        boolean install = (location != null && location.trim().length() > 0);

        // install plugin
        if (install && (!existing || override)) {
            InputStream in = null;
            try {
                LogUtil.info(PluginManager.class.getName(), " ===install=== ");
                File file = new File(location);
                if (file.exists()) {
                    in = new FileInputStream(file);
                    upload(file.getName(), in);
                }
            } catch (Exception ex) {
                LogUtil.error(PluginManager.class.getName(), ex, "");
            } finally {
                try {
                    if (in != null) {
                        in.close();
                    }
                } catch (IOException ex) {
                    LogUtil.error(PluginManager.class.getName(), ex, "");
                }
            }
        }

        // execute plugin
        LogUtil.info(PluginManager.class.getName(), " ===execute=== ");
        Object result = execute(name, properties);
        LogUtil.info(PluginManager.class.getName(), "  result: " + result);

        // uninstall plugin
        if (install && (!existing || override)) {
            LogUtil.info(PluginManager.class.getName(), " ===uninstall=== ");
            uninstall(name);
        }
        LogUtil.info(PluginManager.class.getName(), "====testPlugin end====");

        return result;
    }

    /**
     * Methods used by Felix Framework
     * @param args 
     */
    public static void main(String[] args) {
//        String pluginDirectory = "target/wflow-bundles";
        PluginManager pm = new PluginManager();

        FileInputStream in = null;
        try {
            LogUtil.info(PluginManager.class.getName(), " ===Plugin List=== ");
            for (Plugin p : pm.list()) {
                LogUtil.info(PluginManager.class.getName(), " plugin: " + p.getName() + "; " + p.getClass().getName());
            }
            String samplePluginFile = "../wflow-plugins/wflow-plugin-sample/target/wflow-plugin-sample.jar";
            String samplePlugin = "org.joget.plugin.sample.SamplePlugin";

            try {
                LogUtil.info(PluginManager.class.getName(), " ===Install SamplePlugin=== ");
                File file = new File(samplePluginFile);
                in = new FileInputStream(file);
                pm.upload(file.getName(), in);
            } catch (Exception ex) {
                LogUtil.error(PluginManager.class.getName(), ex, "");
            } finally {
                try {
                    if (in != null) {
                        in.close();
                    }
                } catch (IOException ex) {
                    LogUtil.error(PluginManager.class.getName(), ex, "");
                }
            }

            LogUtil.info(PluginManager.class.getName(), " ===Plugin List after install=== ");
            for (Plugin p : pm.list()) {
                LogUtil.info(PluginManager.class.getName(), " plugin: " + p.getName() + "; " + p.getClass().getName());
            }

            LogUtil.info(PluginManager.class.getName(), " ===Execute SamplePlugin=== ");
            pm.execute(samplePlugin, null);

            LogUtil.info(PluginManager.class.getName(), " ===Uninstall SamplePlugin=== ");
            pm.uninstall(samplePlugin);
            LogUtil.info(PluginManager.class.getName(), " ===New Plugin List after removal=== ");
            for (Plugin p : pm.list()) {
                LogUtil.info(PluginManager.class.getName(), " plugin: " + p.getName() + "; " + p.getClass().getName());
            }
            pm.refresh();
            LogUtil.info(PluginManager.class.getName(), " ===New Plugin List after refresh=== ");
            for (Plugin p : pm.list()) {
                LogUtil.info(PluginManager.class.getName(), " plugin: " + p.getName() + "; " + p.getClass().getName());
            }

            pm.testPlugin(samplePlugin, samplePluginFile, null, true);
        } finally {
            pm.shutdown();
        }
    }
    
    /**
     * Gets the current Http Request
     * @return 
     */
    public HttpServletRequest getHttpServletRequest() {
        try {
            HttpServletRequest request = ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
            return request;
        } catch (NoClassDefFoundError e) {
            // ignore if servlet request class is not available
            return null;
        } catch (IllegalStateException e) {
            // ignore if servlet request is not available, e.g. when triggered from a deadline
            return null;
        }
    }

    /**
     * Gets a class bean from ApplicationContext
     * @param beanName
     * @return 
     */
    public Object getBean(String beanName) {
        Object bean = null;
        if (applicationContext != null) {
            bean = applicationContext.getBean(beanName);
        }
        return bean;
    }
    
    /**
     * Gets a class bean from ApplicationContext
     * @param beanName
     * @return 
     */
    public static PluginManager getInstance() {
        PluginManager pluginManager = null;
        if (applicationContext != null) {
            pluginManager = (PluginManager) applicationContext.getBean("pluginManager");
        }
        return pluginManager;
    }

    /**
     * Method used for system to set ApplicationContext
     * @param context
     * @throws BeansException 
     */
    public void setApplicationContext(ApplicationContext appContext) throws BeansException {
        this.applicationContext = appContext;
        refresh();
    }
    
    public static Map<String, String> getPluginType() {
        Map<String, String> pluginTypeMap = new ListOrderedMap();
        pluginTypeMap.put("org.joget.plugin.base.AuditTrailPlugin", ResourceBundleUtil.getMessage("setting.plugin.auditTrail"));
        pluginTypeMap.put("org.joget.apps.datalist.model.DataListAction", ResourceBundleUtil.getMessage("setting.plugin.datalistAction"));
        pluginTypeMap.put("org.joget.apps.datalist.model.DataListBinder", ResourceBundleUtil.getMessage("setting.plugin.datalistBinder"));
        pluginTypeMap.put("org.joget.apps.datalist.model.DataListColumnFormat", ResourceBundleUtil.getMessage("setting.plugin.datalistColumnFormatter"));
        pluginTypeMap.put("org.joget.apps.datalist.model.DataListDisplayColumn", ResourceBundleUtil.getMessage("setting.plugin.datalistDisplayColumn"));
        pluginTypeMap.put("org.joget.apps.datalist.model.DataListFilterType", ResourceBundleUtil.getMessage("setting.plugin.datalistFilterType"));
        pluginTypeMap.put("org.joget.apps.datalist.model.DataListTemplate", ResourceBundleUtil.getMessage("setting.plugin.dataListTemplate"));
        pluginTypeMap.put("org.joget.workflow.model.DeadlinePlugin", ResourceBundleUtil.getMessage("setting.plugin.deadline"));
        pluginTypeMap.put("org.joget.directory.model.service.DirectoryManagerPlugin", ResourceBundleUtil.getMessage("setting.plugin.directoryManager"));
        pluginTypeMap.put("org.joget.apps.form.model.Element", ResourceBundleUtil.getMessage("setting.plugin.formElement"));
        pluginTypeMap.put("org.joget.apps.form.model.FormLoadElementBinder", ResourceBundleUtil.getMessage("setting.plugin.formLoadBinder"));
        pluginTypeMap.put("org.joget.apps.form.model.FormLoadOptionsBinder", ResourceBundleUtil.getMessage("setting.plugin.formOptionsBinder"));
        pluginTypeMap.put("org.joget.apps.form.model.FormStoreBinder", ResourceBundleUtil.getMessage("setting.plugin.formStoreBinder"));
        pluginTypeMap.put("org.joget.apps.form.model.FormPermission", ResourceBundleUtil.getMessage("setting.plugin.formPermission"));
        pluginTypeMap.put("org.joget.apps.form.model.Validator", ResourceBundleUtil.getMessage("setting.plugin.formValidator"));
        pluginTypeMap.put("org.joget.apps.generator.model.GeneratorPlugin", ResourceBundleUtil.getMessage("setting.plugin.generator"));
        pluginTypeMap.put("org.joget.apps.app.model.HashVariablePlugin", ResourceBundleUtil.getMessage("setting.plugin.hashVariable"));
        pluginTypeMap.put("org.joget.workflow.model.ParticipantPlugin", ResourceBundleUtil.getMessage("setting.plugin.processParticipant"));
        pluginTypeMap.put("org.joget.plugin.base.ApplicationPlugin", ResourceBundleUtil.getMessage("setting.plugin.processTool"));
        pluginTypeMap.put("org.joget.apps.app.model.ProcessFormModifier", ResourceBundleUtil.getMessage("setting.plugin.processFormModifier"));
        pluginTypeMap.put("org.joget.apps.userview.model.UserviewMenu", ResourceBundleUtil.getMessage("setting.plugin.userviewMenu"));
        pluginTypeMap.put("org.joget.apps.userview.model.UserviewPermission", ResourceBundleUtil.getMessage("setting.plugin.userviewPermission"));
        pluginTypeMap.put("org.joget.apps.userview.model.UserviewTheme", ResourceBundleUtil.getMessage("setting.plugin.userviewTheme"));
        pluginTypeMap.put("org.joget.apps.userview.model.PageComponent", ResourceBundleUtil.getMessage("setting.plugin.pageComponent"));
        pluginTypeMap.put("org.joget.plugin.base.PluginWebSupport", ResourceBundleUtil.getMessage("setting.plugin.webService"));
        pluginTypeMap.put("org.joget.apps.app.service.MfaAuthenticator", ResourceBundleUtil.getMessage("setting.plugin.mfaAuthenticator"));
        pluginTypeMap.put("org.joget.apps.app.model.CustomBuilder", ResourceBundleUtil.getMessage("setting.plugin.customBuilder"));
        pluginTypeMap.put("org.joget.workflow.model.DecisionPlugin", ResourceBundleUtil.getMessage("setting.plugin.DecisionPlugin"));
        pluginTypeMap.put("org.joget.governance.model.GovHealthCheckAbstract", ResourceBundleUtil.getMessage("setting.plugin.govHealthCheck"));
        pluginTypeMap.put("org.joget.plugin.base.PluginWebSocket", ResourceBundleUtil.getMessage("setting.plugin.webSocket"));
        pluginTypeMap.put("org.joget.apps.app.model.CreateAppOption", ResourceBundleUtil.getMessage("setting.plugin.createAppOption"));
        pluginTypeMap.put("org.joget.plugin.base.UiHtmlInjectorPlugin", ResourceBundleUtil.getMessage("setting.plugin.uiHtmlInjectorPlugin"));
        pluginTypeMap.put("org.joget.plugin.base.ConsolePagePlugin", ResourceBundleUtil.getMessage("setting.plugin.consolePagePlugin"));
        pluginTypeMap.put("org.joget.plugin.base.PluginWebFilter", ResourceBundleUtil.getMessage("setting.plugin.pluginWebFilter"));
       
        if (!getCache().getCustomPluginInterfaces().isEmpty()) {
            for (String className : getCache().getCustomPluginInterfaces().keySet()) {
                CustomPluginInterface i = getCache().getCustomPluginInterfaces().get(className);
                
                String label = processPluginTranslation("@@"+i.getLabelKey()+"@@", getMessageBundle(i.getClassObj(), i.getResourceBundlePath()), null);
                
                pluginTypeMap.put(className, label);
            }
        }
        
        return PagingUtils.sortMapByValue(pluginTypeMap, false);
    }
    
    public boolean isOsgi(String classname) {
        Felix osgiContainer = getOsgiContainer();
        if (osgiContainer != null) {
            BundleContext context = osgiContainer.getBundleContext();
            ServiceReference sr = context.getServiceReference(classname);
            if (sr != null) {
                context.ungetService(sr);
                return true;
            }
        }
        return false;
    }
    
    public String getOsgiPluginPath(String className) {
        String path = null;
        Felix osgiContainer = getOsgiContainer();
        if (osgiContainer != null) {
            BundleContext context = osgiContainer.getBundleContext();
            ServiceReference sr = context.getServiceReference(className);
            if (sr != null) {
                try {
                    Bundle bundle = sr.getBundle();
                    String location = bundle.getLocation();            
                    File file = new File(new URI(location));
                    path = file.getAbsolutePath();
                 } catch (Exception ex) {
                    LogUtil.error(PluginManager.class.getName(), ex, ex.getMessage());
                }
            }
        }
        return path;
    }
    
    public boolean hasConfigurablePlugins() {
        return !list(SystemConfigurablePlugin.class).isEmpty();
    }
    
    public static void registerCustomPluginInterface(CustomPluginInterface interfaceClass) {
        getCache().getCustomPluginInterfaces().put(interfaceClass.getClassname(), interfaceClass);
        getCache().getPluginCache().remove(interfaceClass.getClassObj());
    }
    
    public static void unregisterCustomPluginInterface(String className) {
        if (getCache().getCustomPluginInterfaces().containsKey(className)) {
            getCache().getPluginCache().remove(getCache().getCustomPluginInterfaces().get(className).getClassObj());
            getCache().getCustomPluginInterfaces().remove(className);
        }
    }
    
    public static CustomPluginInterface getCustomPluginInterface(String className) {
        return getCache().getCustomPluginInterfaces().get(className);
    }

    protected static String getPluginErrorMessage(String key, String defaultMessage) {
        String message = ResourceBundleUtil.getMessage(key, defaultMessage);
        return (message != null) ? message : defaultMessage;
    }

    protected class UninstallablePluginException extends RuntimeException {
    }

    protected class BasePluginException extends PluginException {
        public BasePluginException(String message) {
            super(message);
        }
    }
}
