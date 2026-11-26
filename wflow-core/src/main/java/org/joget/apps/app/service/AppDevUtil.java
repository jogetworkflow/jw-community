package org.joget.apps.app.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotLinkException;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.cache.Cache;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.ArrayUtils;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.ListBranchCommand;
import org.eclipse.jgit.api.MergeResult;
import org.eclipse.jgit.api.PullResult;
import org.eclipse.jgit.api.RemoteAddCommand;
import org.eclipse.jgit.api.RemoteListCommand;
import org.eclipse.jgit.api.RemoteRemoveCommand;
import org.eclipse.jgit.api.ResetCommand;
import org.eclipse.jgit.api.errors.*;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.lib.ConfigConstants;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.RepositoryCache;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.merge.MergeStrategy;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.transport.FetchResult;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.RemoteConfig;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.TrackingRefUpdate;
import org.eclipse.jgit.transport.URIish;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.eclipse.jgit.storage.file.WindowCacheConfig;
import org.eclipse.jgit.util.FS;
import org.eclipse.jgit.util.FS_POSIX;
import org.eclipse.jgit.util.FS_Win32;
import org.eclipse.jgit.util.FS_Win32_Cygwin;
import org.eclipse.jgit.util.SystemReader;
import org.hibernate.proxy.HibernateProxy;
import org.joget.apps.app.dao.*;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.AppResource;
import org.joget.apps.app.model.DatalistDefinition;
import org.joget.apps.app.model.EnvironmentVariable;
import org.joget.apps.app.model.FormDefinition;
import org.joget.apps.app.model.Message;
import org.joget.apps.app.model.PackageDefinition;
import org.joget.apps.app.model.PluginDefaultProperties;
import org.joget.apps.app.model.UserviewDefinition;
import org.joget.apps.app.model.AbstractAppVersionedObject;
import org.joget.apps.app.model.BuilderDefinition;
import org.joget.apps.app.model.DefaultHashVariablePlugin;
import org.joget.apps.app.model.HashVariablePlugin;
import org.joget.apps.app.model.PackageActivityPlugin;
import org.joget.apps.app.model.PackageParticipant;
import org.joget.apps.form.dao.FormDataDaoImpl;
import org.joget.apps.form.service.CustomFormDataTableUtil;
import org.joget.apps.workflow.security.EnhancedWorkflowUserManager;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.PluginThread;
import org.joget.commons.util.SecurityUtil;
import org.joget.commons.util.SetupManager;
import org.joget.directory.model.User;
import org.joget.plugin.base.Plugin;
import org.joget.plugin.base.PluginManager;
import org.joget.plugin.property.service.PropertyUtil;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.joget.workflow.util.WorkflowUtil;
import org.json.JSONException;
import org.json.JSONObject;
import org.simpleframework.xml.Serializer;
import org.simpleframework.xml.core.Persister;
import org.joget.directory.dao.UserDao;
import org.joget.directory.model.Role;
import org.joget.directory.model.service.DirectoryManager;
import org.joget.directory.model.service.DirectoryManagerProxyImpl;
import org.springframework.beans.BeansException;
import org.springframework.util.ClassUtils;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.nio.file.FileVisitResult;
import java.nio.file.SimpleFileVisitor;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import org.eclipse.jgit.treewalk.filter.PathFilter;

public class AppDevUtil {

    public static final String FILE_APP_PROPERTIES = "app.properties";
    public static final String PROPERTY_GIT_URI = "gitUri";
    public static final String PROPERTY_GIT_USERNAME = "gitUsername";
    public static final String PROPERTY_GIT_PASSWORD = "gitPassword";
    public static final String PROPERTY_GIT_CONFIG_PULL = "gitConfigPull";
    public static final String PROPERTY_GIT_CONFIG_EXCLUDE_COMMIT = "gitConfigExcludeCommit";
    public static final String ATTRIBUTE_GIT_PULL_REQUEST = "GIT_PULL_REQUEST";
    public static final String ATTRIBUTE_GIT_PUSH_REQUEST = "GIT_PUSH_REQUEST";
    public static final String ATTRIBUTE_GIT_COMMIT_REQUEST = "GIT_COMMIT_REQUEST";
    public static final String ATTRIBUTE_GIT_SYNC_APP = "GIT_SYNC_APP";
    public static final String PROPERTY_GIT_CONFIG_AUTO_SYNC = "gitConfigAutoSync";
    public static final String PROPERTY_EXPORT_FORM_DATA_APP_CREATOR = "exportFormDataAppCreator";
    public static final String PROPERTY_EXPORT_FORM_DATA_DELEGATED_DESIGNER = "exportFormDataDelegatedDesigner";
    public static final String PROPERTY_ALLOW_APP_CREATOR_MANAGE_EXPORT_PERMISSIONS = "allowAppCreatorManageExportPermissions";
    private static final String CONCAT_APP_DEF = "CONCAT_APP_DEF";
    
    private static final ConcurrentHashMap<String, ReentrantReadWriteLock> pullLocks = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> lastPullTimeMap = new ConcurrentHashMap<>();
    private static final long GIT_PULL_COOLDOWN_MS;
    protected static Random random = new Random();

    public static final long GIT_TEMP_CLEANER_INTERVAL_MS = 12 * 60 * 60 * 1000; // 12 hours
    public static final long GIT_TEMP_EXPIRES_MS = 24 * 60 * 60 * 1000; // 24 hours (safe for clustered shared storage)

    /**
     * #2261: git-maintenance workers created with {@code inheritThreadLocals=false} so they do NOT
     * inherit the multi-tenant security "active" flag (set during bundle-startup activate()), which otherwise
     * made checkFilePermission deny the cleaner's own app_src reads. These workers compute each path explicitly.
     */
    private static final java.util.concurrent.ThreadFactory GIT_MAINTENANCE_THREAD_FACTORY =
            new java.util.concurrent.ThreadFactory() {
                private final AtomicInteger counter = new AtomicInteger(1);
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(null, r, "git-maintenance-" + counter.getAndIncrement(), 0, false);
                    t.setDaemon(true);
                    return t;
                }
            };

    protected static final ScheduledExecutorService gitTempCleanerExecutor =
            Executors.newScheduledThreadPool(1, GIT_MAINTENANCE_THREAD_FACTORY);

    // Git GC configuration
    private static final boolean GIT_GC_DISABLED;
    private static final long GIT_GC_INTERVAL_MS;
    private static final int GIT_GC_EXPIRE_SECONDS;
    private static final int GIT_GC_COMMIT_THRESHOLD;
    protected static final ScheduledExecutorService gitGcExecutor =
            Executors.newScheduledThreadPool(1, GIT_MAINTENANCE_THREAD_FACTORY);
    // Tracks commit count per repo since last GC (for commit-threshold trigger)
    private static final ConcurrentHashMap<String, AtomicInteger> gcCommitCounters = new ConcurrentHashMap<>();

    /**
     * Lets multi-tenant security code (Cloud/Enterprise edition) recognize these two shared
     * executors as protected dispatch targets without ever exposing a live reference to either.
     * A public getter returning the {@code ScheduledExecutorService} itself would let any caller
     * -- including an OSGi plugin, which can reach public static methods across module boundaries
     * -- call {@code shutdown()}/{@code shutdownNow()} on it, or downcast to
     * {@code ScheduledThreadPoolExecutor} and shrink its pool, killing git cleanup/GC
     * cluster-wide. This identity check gives the same recognition without that exposure.
     * @param candidate the object to test
     * @return true if candidate is exactly the shared git-temp-cleanup or git-gc executor
     */
    public static boolean isSharedGitExecutor(Object candidate) {
        return candidate == gitTempCleanerExecutor || candidate == gitGcExecutor;
    }

    static ThreadLocal<Boolean> importApp = new ThreadLocal<>();
    static ThreadLocal<Map<String, GitCommitHelper>> backgroundSync = new ThreadLocal<>();

    private static final boolean GIT_DISABLED;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    
    // Bounded LRU caches to prevent unbounded memory growth across many apps
    private static final int MAX_MODIFIED_CACHE_ENTRIES;

    static {
        GIT_DISABLED = "true".equalsIgnoreCase(System.getProperty("git.disabled"));
        if (GIT_DISABLED) {
            LogUtil.info(AppDevUtil.class.getName(), "Git feature is disabled.");
        }

        installGitWindowCacheConfig();

        int maxCacheEntries;
        int defaultCacheSize = 50;
        if (HostManager.isVirtualHostEnabled()) {
            defaultCacheSize = 500;
        }
        try {
            maxCacheEntries = Integer.parseInt(System.getProperty("wflow.appDevCacheSize", String.valueOf(defaultCacheSize)));
        } catch (NumberFormatException e) {
            maxCacheEntries = defaultCacheSize;
        }
        MAX_MODIFIED_CACHE_ENTRIES = maxCacheEntries;

        long cooldownSeconds;
        try {
            cooldownSeconds = Long.parseLong(System.getProperty("git.pull.cooldown.seconds", "30"));
        } catch (NumberFormatException e) {
            cooldownSeconds = 30;
        }
        GIT_PULL_COOLDOWN_MS = cooldownSeconds * 1000L;

        // Schedule periodic cleanup of orphaned git temp directories with random initial delay to stagger across cluster nodes
        long initialDelay = ThreadLocalRandom.current().nextLong(60000, 3600000); // 1-60 minutes
        gitTempCleanerExecutor.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                performCleanGitTempDirectories();
            }
        }, initialDelay, GIT_TEMP_CLEANER_INTERVAL_MS, TimeUnit.MILLISECONDS);
        LogUtil.info(AppDevUtil.class.getName(), "Git Temp Cleaner scheduled: interval=12h, initialDelay=" + (initialDelay / 60000) + "min");

        // Git GC configuration
        GIT_GC_DISABLED = "true".equalsIgnoreCase(System.getProperty("git.gc.disabled"));
        long gcIntervalHours;
        try {
            gcIntervalHours = Long.parseLong(System.getProperty("git.gc.interval.hours", "24"));
        } catch (NumberFormatException e) {
            gcIntervalHours = 24;
        }
        GIT_GC_INTERVAL_MS = gcIntervalHours * 60 * 60 * 1000;
        int gcExpire;
        try {
            gcExpire = Integer.parseInt(System.getProperty("git.gc.expire.seconds", "1209600"));
        } catch (NumberFormatException e) {
            gcExpire = 1209600; // 14 days
        }
        GIT_GC_EXPIRE_SECONDS = gcExpire;
        int gcCommitThreshold;
        try {
            gcCommitThreshold = Integer.parseInt(System.getProperty("git.gc.commit.threshold", "0"));
        } catch (NumberFormatException e) {
            gcCommitThreshold = 0;
        }
        GIT_GC_COMMIT_THRESHOLD = gcCommitThreshold;

        if (!GIT_DISABLED && !GIT_GC_DISABLED) {
            // Stagger initial delay 5-90 minutes to avoid cluster thundering herd
            long gcInitialDelay = ThreadLocalRandom.current().nextLong(300000, 5400000);
            gitGcExecutor.scheduleAtFixedRate(new Runnable() {
                @Override
                public void run() {
                    performGitGarbageCollection();
                }
            }, gcInitialDelay, GIT_GC_INTERVAL_MS, TimeUnit.MILLISECONDS);
            LogUtil.info(AppDevUtil.class.getName(), "Git GC scheduled: interval=" + gcIntervalHours + "h, initialDelay=" + (gcInitialDelay / 60000) + "min");
        } else {
            LogUtil.info(AppDevUtil.class.getName(), "Git GC is disabled.");
        }
    }

    /**
     * When a repository is closed, JGit purges its pack files from the shared WindowCache in
     * blocks of 1024 table slots, but only for (tableSize / 1024) whole blocks. With the default
     * config (10MB limit, 8KB windows) the table has 3200 slots, so slots 3072-3199 are never
     * purged and ~4% of closed packs keep their file handle open. On Windows that open handle
     * locks the pack file and the temporary git working directory cannot be deleted.
     * A 16MB limit gives 5120 slots (exactly 5 blocks), so every closed pack is released.
     */
    protected static void installGitWindowCacheConfig() {
        try {
            WindowCacheConfig cfg = new WindowCacheConfig();
            cfg.setPackedGitLimit(16 * WindowCacheConfig.MB);
            cfg.install();
        } catch (Exception e) {
            LogUtil.warn(AppDevUtil.class.getName(), "Failed to install Git window cache config: " + e.getMessage());
        }
    }

    private static final Map<String, Set<String>> prevFileNamesMap = Collections.synchronizedMap(
        new LinkedHashMap<String, Set<String>>(MAX_MODIFIED_CACHE_ENTRIES, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Set<String>> eldest) {
                return size() > MAX_MODIFIED_CACHE_ENTRIES;
            }
        }
    );

    private static final Map<String, Object> GIT_LOCKS = new ConcurrentHashMap<>();

    // Cache of plugin fingerprints per app to skip redundant syncAppPlugins work
    private static final Map<String, Set<String>> pluginFingerprintCache = Collections.synchronizedMap(
        new LinkedHashMap<String, Set<String>>(MAX_MODIFIED_CACHE_ENTRIES, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Set<String>> eldest) {
                return size() > MAX_MODIFIED_CACHE_ENTRIES;
            }
        }
    );
    
    public static boolean isGitDisabled() {
        return GIT_DISABLED;
    }
    
    
    public static String getAppDevBaseDirectory() {
        String dir = SetupManager.getBaseDirectory() + File.separator + "app_src";
        return dir;
    }

    /**
     * Periodically cleans up orphaned git temporary working directories.
     * Supports multi-tenant environments by iterating all profiles.
     */
    public static void performCleanGitTempDirectories() {
        LogUtil.debug(AppDevUtil.class.getName(), "Performing git temp directory cleaning...");
        try {
            if (HostManager.isVirtualHostEnabled()) {
                Properties profiles = DynamicDataSourceManager.getProfileProperties();
                Set<String> profileSet = new HashSet(profiles.values());
                for (String profile : profileSet) {
                    if (profile.contains(",")) {
                        continue;
                    }
                    LogUtil.debug(AppDevUtil.class.getName(), "Performing git temp directory cleaning for " + profile);
                    String baseDirectory = SetupManager.getBaseSharedDirectory() + File.separator + SetupManager.DIRECTORY_PROFILES + File.separator + profile + File.separator + "app_src";
                    cleanGitTempDirectories(baseDirectory);
                }
            } else {
                String baseDirectory = SetupManager.getBaseSharedDirectory() + File.separator + "app_src";
                cleanGitTempDirectories(baseDirectory);
            }
        } catch (Exception e) {
            LogUtil.error(AppDevUtil.class.getName(), e, "Error cleaning git temp directories");
        }
        LogUtil.debug(AppDevUtil.class.getName(), "Performing git temp directory cleaning completed.");
    }

    /**
     * Iterates app directories under the given base dir and deletes stale temp working directories.
     * Permanent dirs match {appId}_{version} (small integer); temp dirs are everything else.
     * Cluster-safe: handles concurrent deletion by ignoring NoSuchFileException.
     */
    protected static void cleanGitTempDirectories(String baseDir) {
        File appSrcDir = new File(baseDir);
        if (!appSrcDir.exists() || !appSrcDir.isDirectory()) {
            return;
        }
        File[] appDirs = appSrcDir.listFiles();
        if (appDirs == null) {
            return;
        }
        long now = new Date().getTime();
        for (File appIdDir : appDirs) {
            if (!appIdDir.isDirectory()) {
                continue;
            }
            String appId = appIdDir.getName();
            String permanentPrefix = appId + "_";
            File[] children = appIdDir.listFiles();
            if (children == null) {
                continue;
            }
            for (File child : children) {
                if (!child.isDirectory()) {
                    continue;
                }
                String dirName = child.getName();
                // Identify permanent directories: {appId}_{version} where version is a short integer
                boolean isPermanent = false;
                if (dirName.startsWith(permanentPrefix)) {
                    String suffix = dirName.substring(permanentPrefix.length());
                    if (suffix.matches("\\d+") && suffix.length() <= 10) {
                        isPermanent = true;
                    }
                }
                if (!isPermanent) {
                    long diff = now - child.lastModified();
                    if (diff > GIT_TEMP_EXPIRES_MS) {
                        try {
                            FileUtils.deleteDirectory(child);
                            LogUtil.info(AppDevUtil.class.getName(), "Cleaned orphaned git temp directory: " + child.getAbsolutePath());
                        } catch (Exception e) {
                            // Directory may have been deleted by another cluster node — ignore
                            if (!(e instanceof java.io.FileNotFoundException) && !(e.getCause() instanceof java.io.FileNotFoundException)) {
                                LogUtil.warn(AppDevUtil.class.getName(), "Failed to clean git temp directory: " + child.getAbsolutePath() + " - " + e.getMessage());
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Shuts down the git temp directory cleaner executor.
     */
    public static void shutdownGitTempCleaner() {
        gitTempCleanerExecutor.shutdown();
    }

    /**
     * Shuts down the git GC executor.
     */
    public static void shutdownGitGcExecutor() {
        gitGcExecutor.shutdown();
    }

    /**
     * Periodically runs JGit garbage collection on all permanent app repositories.
     * Compacts loose objects, prunes unreachable objects, and expires old reflogs.
     * Supports multi-tenant environments by iterating all profiles.
     */
    public static void performGitGarbageCollection() {
        LogUtil.info(AppDevUtil.class.getName(), "Performing git garbage collection...");
        long startTime = System.currentTimeMillis();
        int repoCount = 0;
        int errorCount = 0;
        try {
            if (HostManager.isVirtualHostEnabled()) {
                Properties profiles = DynamicDataSourceManager.getProfileProperties();
                Set<String> profileSet = new HashSet(profiles.values());
                for (String profile : profileSet) {
                    if (profile.contains(",")) {
                        continue;
                    }
                    String baseDirectory = SetupManager.getBaseSharedDirectory() + File.separator + SetupManager.DIRECTORY_PROFILES + File.separator + profile + File.separator + "app_src";
                    int[] results = gcAllRepositories(baseDirectory);
                    repoCount += results[0];
                    errorCount += results[1];
                }
            } else {
                String baseDirectory = SetupManager.getBaseSharedDirectory() + File.separator + "app_src";
                int[] results = gcAllRepositories(baseDirectory);
                repoCount += results[0];
                errorCount += results[1];
            }
        } catch (Exception e) {
            LogUtil.error(AppDevUtil.class.getName(), e, "Error during git garbage collection");
        }
        long elapsed = System.currentTimeMillis() - startTime;
        LogUtil.info(AppDevUtil.class.getName(), "Git garbage collection completed: " + repoCount + " repos processed, " + errorCount + " errors, " + elapsed + "ms elapsed");
    }

    /**
     * Iterates app directories under the given base dir and runs GC on each permanent repository.
     * Permanent dirs match {appId}_{version} (small integer version suffix).
     * Returns int[]{repoCount, errorCount}.
     */
    protected static int[] gcAllRepositories(String baseDir) {
        int repoCount = 0;
        int errorCount = 0;
        File appSrcDir = new File(baseDir);
        if (!appSrcDir.exists() || !appSrcDir.isDirectory()) {
            return new int[]{0, 0};
        }
        File[] appDirs = appSrcDir.listFiles();
        if (appDirs == null) {
            return new int[]{0, 0};
        }
        for (File appIdDir : appDirs) {
            if (!appIdDir.isDirectory()) {
                continue;
            }
            String appId = appIdDir.getName();
            String permanentPrefix = appId + "_";
            File[] children = appIdDir.listFiles();
            if (children == null) {
                continue;
            }
            for (File child : children) {
                if (!child.isDirectory()) {
                    continue;
                }
                String dirName = child.getName();
                boolean isPermanent = false;
                if (dirName.startsWith(permanentPrefix)) {
                    String suffix = dirName.substring(permanentPrefix.length());
                    if (suffix.matches("\\d+") && suffix.length() <= 10) {
                        isPermanent = true;
                    }
                }
                if (isPermanent) {
                    File gitDir = new File(child, ".git");
                    if (gitDir.exists() && gitDir.isDirectory()) {
                        try {
                            gcRepository(child);
                            repoCount++;
                            gcCommitCounters.remove(child.getAbsolutePath());
                        } catch (Exception e) {
                            errorCount++;
                            LogUtil.warn(AppDevUtil.class.getName(), "Git GC failed for " + child.getAbsolutePath() + ": " + e.getMessage());
                        }
                    }
                }
            }
        }
        return new int[]{repoCount, errorCount};
    }

    /**
     * Runs JGit garbage collection on a single repository directory.
     * Packs loose objects, prunes unreachable objects, and expires old reflogs.
     */
    protected static void gcRepository(File repoDir) throws Exception {
        LogUtil.debug(AppDevUtil.class.getName(), "Running git GC on: " + repoDir.getAbsolutePath());
        long start = System.currentTimeMillis();
        Git repoGit = null;
        try {
            repoGit = Git.open(repoDir);
            Date expireDate = new Date(System.currentTimeMillis() - (GIT_GC_EXPIRE_SECONDS * 1000L));
            repoGit.gc()
                    .setExpire(expireDate)
                    .setAggressive(false)
                    .call();
            long elapsed = System.currentTimeMillis() - start;
            LogUtil.debug(AppDevUtil.class.getName(), "Git GC completed on: " + repoDir.getAbsolutePath() + " in " + elapsed + "ms");
        } finally {
            if (repoGit != null) {
                repoGit.close();
            }
        }
    }

    /**
     * Increments the commit counter for the given repo and triggers GC if the
     * threshold is reached. Only active when git.gc.commit.threshold > 0.
     * GC runs in a background thread to avoid blocking the commit path.
     */
    public static void maybeGcAfterCommit(File repoDir) {
        if (GIT_GC_DISABLED || GIT_DISABLED || GIT_GC_COMMIT_THRESHOLD <= 0) {
            return;
        }
        String repoKey = repoDir.getAbsolutePath();
        AtomicInteger counter = gcCommitCounters.computeIfAbsent(repoKey, k -> new AtomicInteger(0));
        int count = counter.incrementAndGet();
        if (count >= GIT_GC_COMMIT_THRESHOLD) {
            if (counter.compareAndSet(count, 0)) {
                new PluginThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            gcRepository(repoDir);
                            LogUtil.info(AppDevUtil.class.getName(), "Commit-triggered GC completed for " + repoDir.getAbsolutePath() + " (threshold=" + GIT_GC_COMMIT_THRESHOLD + ")");
                        } catch (Exception e) {
                            LogUtil.warn(AppDevUtil.class.getName(), "Commit-triggered GC failed for " + repoDir.getAbsolutePath() + ": " + e.getMessage());
                        }
                    }
                }).start();
            }
        }
    }

    public static Properties getAppDevProperties(AppDefinition appDef) {
        // load from FILE_APP_PROPERTIES
        Properties props = new Properties();
        String baseDir = AppDevUtil.getAppDevBaseDirectory();
        String projectDirName = SecurityUtil.normalizedFileName(appDef.getAppId());
        File projectDir = AppDevUtil.dirSetup(baseDir, projectDirName);
        File file = new File(projectDir, FILE_APP_PROPERTIES);
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(file);
            props.load(fis);
        } catch(IOException e) {
            LogUtil.debug(AppDevUtil.class.getName(), FILE_APP_PROPERTIES + " could not be loaded for " + appDef.getAppId());
        } finally {
            if (fis != null) {
                try {
                    fis.close();
                } catch(IOException e) {
                    // ignore
                }
            }
        }
        String gitPassword = props.getProperty(PROPERTY_GIT_PASSWORD);
        if (gitPassword != null) {
            String decryptedPass = SecurityUtil.decrypt(gitPassword);
            props.setProperty(PROPERTY_GIT_PASSWORD, decryptedPass);
        }
        return props;
    }

    /**
     * Reads the app's dev properties (designers, git settings) for a read-only check, without
     * creating the app's project directory and without decrypting the git password. A missing
     * properties file means no properties.
     * @param appDef
     * @return the stored properties, empty when there are none
     */
    public static Properties readAppDevPropertiesIfPresent(AppDefinition appDef) {
        Properties props = new Properties();
        if (appDef == null || appDef.getAppId() == null) {
            return props;
        }
        File projectDir = new File(getAppDevBaseDirectory(), SecurityUtil.normalizedFileName(appDef.getAppId()));
        File file = new File(projectDir, FILE_APP_PROPERTIES);
        if (file.isFile()) {
            try (FileInputStream fis = new FileInputStream(file)) {
                props.load(fis);
            } catch (IOException e) {
                LogUtil.debug(AppDevUtil.class.getName(), FILE_APP_PROPERTIES + " could not be loaded for " + appDef.getAppId());
            }
        }
        return props;
    }

    /**
     * Returns the git password in the form sent to the property editor: inside the secure value
     * envelope (encrypted when a data encryption implementation exists), so that
     * PropertyUtil.propertiesJsonLoadProcessing masks it in the page and
     * PropertyUtil.propertiesJsonStoreProcessing restores it when the password is not retyped.
     * @param password the decrypted password from getAppDevProperties
     * @return
     */
    public static String protectGitPassword(String password) {
        if (password == null || password.isEmpty()) {
            return password;
        }
        String protectedPassword = SecurityUtil.encrypt(password);
        if (!SecurityUtil.hasSecurityEnvelope(protectedPassword)) {
            // no data encryption available: the envelope alone still lets the page mask the value
            protectedPassword = SecurityUtil.ENVELOPE + password + SecurityUtil.ENVELOPE;
        }
        return protectedPassword;
    }

    /**
     * Reverses the envelope-only form of protectGitPassword (used when no data encryption is
     * available) before the submitted password is stored. Encrypted values are returned unchanged.
     * Without data encryption, a real password that itself starts and ends with the envelope
     * (SecurityUtil.ENVELOPE) loses that leading and trailing envelope when stored.
     * @param password the submitted password after PropertyUtil.propertiesJsonStoreProcessing
     * @return
     */
    public static String unprotectGitPassword(String password) {
        String envelope = SecurityUtil.ENVELOPE;
        if (password != null && password.length() >= envelope.length() * 2
                && password.startsWith(envelope) && password.endsWith(envelope)
                && !SecurityUtil.hasSecurityEnvelope(password)) {
            return password.substring(envelope.length(), password.length() - envelope.length());
        }
        return password;
    }

    public static void setAppDevProperties(AppDefinition appDef, Properties props) throws IOException {
        String baseDir = AppDevUtil.getAppDevBaseDirectory();
        String projectDirName = SecurityUtil.normalizedFileName(appDef.getAppId());
        File projectDir = AppDevUtil.dirSetup(baseDir, projectDirName);
        File file = new File(projectDir, FILE_APP_PROPERTIES);
        Properties currentProps = new Properties();
        if (file.exists()) {
            try (FileInputStream fis = new FileInputStream(file)) {
                currentProps.load(fis);
            }
        }
        currentProps.putAll(props);
        try (FileOutputStream fos = new FileOutputStream(file)) {
            currentProps.store(fos, "");
        }
    }

    /**
     * A real system Admin's ability to export form data cannot be restricted
     * via the "Delegate Export Form Data Permissions" settings, so it is not
     * gated by any saved property. The app's App Creator is judged by the
     * App Creator checkbox alone, even when they are also a Delegated App
     * Designer: the App Creator controls the delegated designer list, so
     * adding themselves (or a group they belong to) must not widen what Admin
     * allows them. Any other user is allowed only if they are a Delegated App
     * Designer and that checkbox is enabled.
     *
     * Shared by both the App Composer settings UI (ConsoleWebController) and
     * the actual export enforcement (AppServiceImpl.exportApp) so the two
     * stay in sync.
     *
     * Roles are resolved from the user's granted authorities and the app's
     * delegation settings rather than from the ROLE_APP_DESIGNER session flag:
     * that flag is also set for the App Creator (who reaches the App Composer
     * through the same delegation path), and it is cleared and recomputed as
     * the session moves between apps, so reading it gives inconsistent answers.
     */
    public static boolean isExportFormDataAllowedForCurrentUser(AppDefinition appDef) {
        if (isCurrentUserNativeAdmin()) {
            return true;
        }

        Properties props = AppDevUtil.getAppDevProperties(appDef);
        if (isCurrentUserAppCreatorOf(appDef)) {
            return "true".equals(props.getProperty(PROPERTY_EXPORT_FORM_DATA_APP_CREATOR, "true"));
        }
        return isDelegatedAppDesigner(props, WorkflowUtil.getCurrentUsername())
                && "true".equals(props.getProperty(PROPERTY_EXPORT_FORM_DATA_DELEGATED_DESIGNER, "true"));
    }

    /**
     * Whether the current user holds the App Creator role in their own right
     * and created this app, so they are the app's App Creator rather than
     * only one of its delegated App Designers.
     */
    public static boolean isCurrentUserAppCreatorOf(AppDefinition appDef) {
        String username = WorkflowUtil.getCurrentUsername();
        return username != null && username.equals(appDef.getCreatedBy())
                && getCurrentUserNativeRoles().contains(WorkflowUserManager.ROLE_APP_CREATOR);
    }

    /**
     * Whether an export request asks for form data the current user is not permitted to export,
     * or for the form data of a table that none of the app's forms use.
     * If so, records the refused attempt in the audit trail against the calling endpoint, so each
     * export endpoint applies the same rule and logs it the same way.
     *
     * @param request the export request; form data is requested through its "tablenames" parameter
     * @param appDef the app being exported
     * @param clazz the class name of the calling endpoint, recorded in the audit trail
     * @param method the method name of the calling endpoint, recorded in the audit trail
     * @return true if the request must be refused
     */
    public static boolean isExportFormDataRequestRefused(HttpServletRequest request, AppDefinition appDef, String clazz, String method) {
        String[] tableNames = request.getParameterValues("tablenames");
        if (tableNames == null || tableNames.length == 0
                || (isExportFormDataTablesOfApp(appDef, tableNames) && isExportFormDataAllowedForCurrentUser(appDef))) {
            return false;
        }

        String tables = String.join(",", tableNames).replaceAll("[^0-9a-zA-Z_\\-#:,]", "");
        // the client IP may come from the caller-supplied X-Forwarded-For header, so keep only IP characters
        String clientIp = AppUtil.getClientIp(request);
        clientIp = (clientIp != null) ? clientIp.replaceAll("[^0-9a-fA-F:.,]", "") : "";
        AuditTrailManager auditTrailManager = (AuditTrailManager) AppUtil.getApplicationContext().getBean("auditTrailManager");
        auditTrailManager.addAuditTrail(clazz, method,
                "Export form data denied for user " + WorkflowUtil.getCurrentUsername() + " (" + clientIp + ") : app "
                + appDef.getAppId() + " version " + appDef.getVersion() + ", tables " + tables, null, null, null);
        return true;
    }

    /**
     * Whether every requested table is used by one of the app's forms. Form tables are shared across
     * apps, so without this the export permission of one app would reach another app's form data.
     */
    protected static boolean isExportFormDataTablesOfApp(AppDefinition appDef, String[] tableNames) {
        FormDefinitionDao formDefinitionDao = (FormDefinitionDao) AppUtil.getApplicationContext().getBean("formDefinitionDao");
        Collection<String> appTables = formDefinitionDao.getTableNameList(appDef);
        return appTables != null && appTables.containsAll(Arrays.asList(tableNames));
    }

    /**
     * Whether the current user holds the Admin role in their own right, as
     * opposed to the ROLE_ADMIN that EnhancedWorkflowUserManager adds for the
     * App Creator and delegated App Designers while they are in the App Composer.
     */
    public static boolean isCurrentUserNativeAdmin() {
        return getCurrentUserNativeRoles().contains(WorkflowUserManager.ROLE_ADMIN);
    }

    private static Collection<String> getCurrentUserNativeRoles() {
        // read the roles assigned in the directory itself: both the security context's authorities
        // and the "directoryManager" bean (EnhancedDirectoryManagerProxyImpl) add ROLE_ADMIN for
        // the App Creator and delegated App Designers, so bypass the proxy to the underlying impl
        Collection<String> roles = new HashSet<>();
        String username = WorkflowUtil.getCurrentUsername();
        if (username != null && !WorkflowUserManager.ROLE_ANONYMOUS.equals(username)) {
            DirectoryManager directoryManager = (DirectoryManager) AppUtil.getApplicationContext().getBean("directoryManager");
            if (directoryManager instanceof DirectoryManagerProxyImpl) {
                directoryManager = ((DirectoryManagerProxyImpl) directoryManager).getDirectoryManagerImpl();
            }
            Collection<Role> userRoles = directoryManager.getUserRoles(username);
            if (userRoles != null) {
                for (Role role : userRoles) {
                    roles.add(role.getId());
                }
            }
        }
        return roles;
    }

    /**
     * Whether the user is assigned, directly or through a group, in the app's
     * "Delegate App Designer Role" settings.
     */
    private static boolean isDelegatedAppDesigner(Properties props, String username) {
        if (username == null) {
            return false;
        }
        String roleAdmin = props.getProperty(WorkflowUserManager.ROLE_ADMIN);
        if (roleAdmin != null && Arrays.asList(roleAdmin.split("[;,]")).stream().map(String::trim).anyMatch(username::equals)) {
            return true;
        }
        String roleAdminGroup = props.getProperty(EnhancedWorkflowUserManager.ROLE_ADMIN_GROUP);
        if (roleAdminGroup != null && !roleAdminGroup.trim().isEmpty()) {
            UserDao userDao = (UserDao) AppUtil.getApplicationContext().getBean("userDao");
            for (String groupId : roleAdminGroup.split("[;,]")) {
                groupId = groupId.trim();
                if (groupId.isEmpty()) {
                    continue;
                }
                Collection<User> groupUsers = userDao.getUsers(null, null, null, null, groupId, null, "1", null, null, null, null);
                if (groupUsers != null) {
                    for (User user : groupUsers) {
                        if (username.equals(user.getUsername())) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    public static File dirSetup(String baseDir, String projectDirName) {
        // create project directory
        projectDirName = SecurityUtil.normalizedFileName(projectDirName);
        File projectDir = new File(baseDir, projectDirName);
        if (!projectDir.exists()) {
            projectDir.mkdirs();
            LogUtil.debug(AppDevUtil.class.getName(), "Create app project directory");
        }
        return projectDir;
    }

    public static void gitClone(String gitUri, String gitUsername, String gitPassword, File targetDir) throws GitAPIException {
        // clone git project into the specified target directory
        LogUtil.debug(AppDevUtil.class.getName(), "Clone Git repository: " + gitUri);
        // clone without checkout, so symbolic links are disabled before any file is written
        Git cloned = Git.cloneRepository()
                .setURI(gitUri)
                .setDirectory(targetDir)
                .setCredentialsProvider(new UsernamePasswordCredentialsProvider(gitUsername, gitPassword))
                .setFs(withoutSymlinks(FS.DETECTED))
                .setNoCheckout(true)
                .call();
        try (Git git = reopen(cloned, FS.DETECTED)) {
            gitDisableSymlinks(git, true);
            if (git.getRepository().resolve(Constants.HEAD) != null) {
                git.reset().setMode(ResetCommand.ResetType.HARD).call();
            }
        } catch (IOException e) {
            throw new JGitInternalException(e.getMessage(), e);
        }
    }

    /**
     * A copy of {@code fs} that reports no symbolic link support. When JGit creates a repository on
     * a file system that supports links it probes by creating {@code .git/tmplink}, and only
     * catches an IOException. On Joget Cloud tenant code may not create links, so the probe threw
     * a SecurityException that aborted the init or clone before the repository's config was
     * written. With this file system JGit skips the probe and writes core.symlinks=false itself.
     * Only for creating the repository: see {@link #reopen(Git, FS)}.
     */
    protected static FS withoutSymlinks(FS fs) {
        return withLinkSupport(fs, false);
    }

    /**
     * The copies of {@link FS#DETECTED} made by {@link #withLinkSupport}, one per answer and user
     * home. JGit reads the umask with a shell process once per file system instance, so a fresh
     * copy for every repository started one process per app save. Keyed by the user home because
     * {@link #gitInit} points it at the calling profile's directory on Joget Cloud, and a copy
     * keeps the home it was made with.
     */
    private static final Map<String, FS> detectedCopies = new ConcurrentHashMap<String, FS>();

    /**
     * A copy of {@code fs} whose {@link FS#supportsSymlinks()} always answers {@code supported}. A
     * file system of a type JGit does not ship is returned unchanged. Copies of
     * {@link FS#DETECTED} are reused (see {@link #detectedCopies}).
     */
    protected static FS withLinkSupport(FS fs, boolean supported) {
        if (fs != FS.DETECTED) {
            return newLinkSupportCopy(fs, supported);
        }
        File home = fs.userHome();
        String key = supported + "|" + (home == null ? "" : home.getAbsolutePath());
        FS copy = detectedCopies.get(key);
        if (copy == null) {
            FS created = newLinkSupportCopy(fs, supported);
            // The home the key was built from: another profile's gitInit may have changed
            // DETECTED's since, and the copy would keep that one for good.
            if (home != null) {
                created.setUserHome(home);
            }
            copy = detectedCopies.putIfAbsent(key, created);
            if (copy == null) {
                copy = created;
            }
        }
        return copy;
    }

    private static FS newLinkSupportCopy(FS fs, boolean supported) {
        // the subclass keeps the platform's own behaviour; FS_Win32_Cygwin extends FS_Win32
        if (fs instanceof FS_Win32_Cygwin) {
            return new FixedLinkSupportCygwinFS(fs, supported);
        } else if (fs instanceof FS_Win32) {
            return new FixedLinkSupportWin32FS(fs, supported);
        } else if (fs instanceof FS_POSIX) {
            return new FixedLinkSupportPosixFS(fs, supported);
        }
        return fs;
    }

    /**
     * Closes a repository created with {@link #withoutSymlinks(FS)} and opens it again with a copy
     * of {@code fs} that reports link support. JGit keeps a repository's file system for every
     * later checkout, pull and merge, and checkout removes a link standing in place of a parent
     * directory before writing below it only on a file system that reports link support.
     * {@link FS#DETECTED} answers that once per JVM, and caches "unsupported" if the first check
     * runs on a thread that may not create links (tenant code on Joget Cloud), which would let
     * every later checkout on the node write through such a link. Deleting a link needs no right
     * to create one, and core.symlinks=false still stops checkout from creating links.
     *
     * <p>The work tree stays the one {@code git} was created with. Opened by its Git folder alone,
     * a repository takes its work tree from {@code core.worktree} in its own config, a file tenant
     * code may write on Joget Cloud: the platform's next checkout would then write the committed
     * files into whichever folder that named, another profile's included.
     */
    protected static Git reopen(Git git, FS fs) throws IOException {
        Repository created = git.getRepository();
        File gitDir = created.getDirectory();
        File workTree = created.isBare() ? null : created.getWorkTree();
        git.close();
        FileRepositoryBuilder builder = new FileRepositoryBuilder()
                .setFS(withLinkSupport(fs, true))
                .setGitDir(gitDir)
                .setMustExist(true);
        if (workTree != null) {
            builder.setWorkTree(workTree);
        } else {
            builder.setBare();
        }
        return new RepositoryOwningGit(builder.build());
    }

    /** A {@link Git} that closes its repository when closed, as one from {@link Git#open} does. */
    private static final class RepositoryOwningGit extends Git {
        RepositoryOwningGit(Repository repository) {
            super(repository);
        }

        @Override
        public void close() {
            getRepository().close();
        }
    }

    // JGit's own file system for each platform with a fixed answer to supportsSymlinks();
    // newInstance() keeps that answer too, should anything copy one (JGit itself does not).
    private static final class FixedLinkSupportPosixFS extends FS_POSIX {
        private final boolean supported;

        FixedLinkSupportPosixFS(FS src, boolean supported) {
            super(src);
            this.supported = supported;
        }

        @Override
        public boolean supportsSymlinks() {
            return supported;
        }

        @Override
        public FS newInstance() {
            return new FixedLinkSupportPosixFS(this, supported);
        }
    }

    private static final class FixedLinkSupportWin32FS extends FS_Win32 {
        private final boolean supported;

        FixedLinkSupportWin32FS(FS src, boolean supported) {
            super(src);
            this.supported = supported;
        }

        @Override
        public boolean supportsSymlinks() {
            return supported;
        }

        @Override
        public FS newInstance() {
            return new FixedLinkSupportWin32FS(this, supported);
        }
    }

    private static final class FixedLinkSupportCygwinFS extends FS_Win32_Cygwin {
        private final boolean supported;

        FixedLinkSupportCygwinFS(FS src, boolean supported) {
            super(src);
            this.supported = supported;
        }

        @Override
        public boolean supportsSymlinks() {
            return supported;
        }

        @Override
        public FS newInstance() {
            return new FixedLinkSupportCygwinFS(this, supported);
        }
    }

    /** Joget's own repository config section and key recording a completed link sweep. */
    static final String CONFIG_JOGET_SECTION = "joget";
    static final String CONFIG_KEY_SYMLINKS_SWEPT = "symlinksSwept";

    /**
     * Stops checkout, pull and merge from creating the symbolic links committed in the repository.
     * The Git URI is set by the app admin, so a committed link would let the app's source files
     * point at any file on the server. Git then writes the link target as a plain file instead, as
     * on a file system without symbolic links.
     *
     * <p>Links already on disk are replaced the same way, once per repository: a walk that
     * completes records {@code joget.symlinksSwept=true} in the repository's config, and one that
     * could not replace every link records nothing, so the next gitInit walks again. The marker
     * is Joget's own, not {@code core.symlinks=false}, which JGit also writes by itself (a
     * repository created on a file system it believes has no links). Only a working directory
     * inside the calling profile's app_src is walked, since gitInit can be called on any folder.
     * The walk runs at the first gitInit of the repository after the upgrade, which can be a read
     * (the builder, the branch list) as well as a save.
     */
    protected static void gitDisableSymlinks(Git git, boolean newRepository) throws IOException {
        StoredConfig config = git.getRepository().getConfig();
        if (!"false".equals(config.getString(ConfigConstants.CONFIG_CORE_SECTION, null, ConfigConstants.CONFIG_KEY_SYMLINKS))) {
            config.setBoolean(ConfigConstants.CONFIG_CORE_SECTION, null, ConfigConstants.CONFIG_KEY_SYMLINKS, false);
            try {
                config.save();
            } catch (IOException e) {
                // e.g. config locked by a concurrent init of the same repo; this instance keeps the setting in memory and the next init saves it
                LogUtil.warn(AppDevUtil.class.getName(), "Could not save core.symlinks=false for " + git.getRepository().getDirectory() + ": " + e.getMessage());
                return;
            }
        }
        if (!newRepository && config.getBoolean(CONFIG_JOGET_SECTION, null, CONFIG_KEY_SYMLINKS_SWEPT, false)) {
            return;
        }

        File workTree = git.getRepository().isBare() ? null : git.getRepository().getWorkTree();
        if (workTree == null || !workTree.isDirectory()) {
            return;
        }
        if (!isFileInDirectory(new File(getAppDevBaseDirectory()), workTree)) {
            LogUtil.debug(AppDevUtil.class.getName(), "Symbolic links left in place, not inside this profile's app_src: " + workTree);
            return;
        }
        final Path gitDir = git.getRepository().getDirectory().toPath();
        final Path dotGit = workTree.toPath().resolve(Constants.DOT_GIT);
        final boolean[] incomplete = {false};
        Files.walkFileTree(workTree.toPath(), new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                return dir.equals(gitDir) || dir.equals(dotGit) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                // The work tree's own .git, whatever it is (a folder, a gitdir file, or an
                // administrator's link to the repository), is Git's, not app content.
                if (attrs.isSymbolicLink() && !file.equals(dotGit) && !file.equals(gitDir)) {
                    try {
                        String target = Files.readSymbolicLink(file).toString();
                        Files.delete(file);
                        Files.write(file, target.getBytes("UTF-8"));
                        LogUtil.warn(AppDevUtil.class.getName(), "Replaced symbolic link in Git working directory: " + file);
                    } catch (NoSuchFileException | NotLinkException e) {
                        // a concurrent gitInit of the same folder has already replaced it
                    } catch (IOException e) {
                        incomplete[0] = true;
                        LogUtil.warn(AppDevUtil.class.getName(), "Could not replace symbolic link in Git working directory: " + file + ": " + e);
                    }
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                if (!(e instanceof NoSuchFileException)) {
                    // NoSuchFileException: removed by a concurrent gitInit after the folder was listed
                    incomplete[0] = true;
                    LogUtil.warn(AppDevUtil.class.getName(), "Could not check for symbolic links: " + file + ": " + e);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException e) {
                if (e != null) {
                    incomplete[0] = true;
                    LogUtil.warn(AppDevUtil.class.getName(), "Could not check for symbolic links: " + dir + ": " + e);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        if (incomplete[0]) {
            // not recorded: the next gitInit walks again
            return;
        }
        config.setBoolean(CONFIG_JOGET_SECTION, null, CONFIG_KEY_SYMLINKS_SWEPT, true);
        try {
            config.save();
        } catch (IOException e) {
            LogUtil.warn(AppDevUtil.class.getName(), "Could not save joget.symlinksSwept for " + git.getRepository().getDirectory() + ": " + e.getMessage());
        }
    }

    /**
     * Checks that a file in a Git working directory is no symbolic link and really lies inside that
     * directory, so a link (on the file itself or on a parent directory) cannot redirect a read.
     */
    protected static boolean isFileInDirectory(File dir, File file) {
        try {
            return isFileInRealDirectory(dir.toPath().toRealPath(), file);
        } catch (IOException e) {
            return false;
        }
    }

    /** As {@link #isFileInDirectory}, for a directory whose real path the caller resolved once. */
    private static boolean isFileInRealDirectory(java.nio.file.Path realDir, File file) {
        try {
            if (Files.isSymbolicLink(file.toPath())) {
                return false;
            }
            return file.toPath().toRealPath().startsWith(realDir);
        } catch (IOException e) {
            return false;
        }
    }
    
    /** Refuses {@code projectDir} unless it lies inside {@code appSrc}, links resolved. */
    protected static void checkInsideAppSrc(File projectDir, File appSrc) {
        if (!isFileInDirectory(appSrc, projectDir)) {
            throw new IllegalStateException("Git repository folder is not inside this profile's app_src, or does not exist: " + projectDir);
        }
    }

    public static Git gitInit(File projectDir) throws GitAPIException, IllegalStateException {
        // init git directory
//        LogUtil.debug(GitUtil.class.getName(), "Init Git repository");
        if (HostManager.isVirtualHostEnabled()) {
            // With virtual hosts (Joget Cloud) each profile has its own app_src, and every
            // platform caller passes a folder in it; a script must not create or configure a
            // repository in another profile's folder or outside every profile.
            File appSrc = new File(getAppDevBaseDirectory());
            checkInsideAppSrc(projectDir, appSrc);
            // The work tree's .git may be a link (an administrator's, or a tenant's from before
            // links were denied); it must not lead to another profile's repository.
            Path dotGit = new File(projectDir, Constants.DOT_GIT).toPath();
            if (Files.isSymbolicLink(dotGit)) {
                boolean inside;
                try {
                    inside = dotGit.toRealPath().startsWith(appSrc.toPath().toRealPath());
                } catch (IOException e) {
                    inside = false;
                }
                if (!inside) {
                    throw new IllegalStateException("Git repository folder is not inside this profile's app_src, or does not exist: " + dotGit);
                }
            }
        }
        FS fs = FS.DETECTED;
        if (HostManager.isVirtualHostEnabled()) {
            fs.setUserHome(new File(getAppDevBaseDirectory()));

            //to support multitenant read config
            if (!(SystemReader.getInstance() instanceof MultiTenantGitSystemReader)) {
                SystemReader.setInstance(new MultiTenantGitSystemReader());
            }
        }

        // Whether Git.init() creates the repository, which the config cannot tell afterwards; a
        // .git folder alone (an empty one, say) does not make a repository.
        boolean newRepository = !RepositoryCache.FileKey.isGitRepository(new File(projectDir, Constants.DOT_GIT), fs);
        Git created = Git.init()
                .setFs(withoutSymlinks(fs))
                .setDirectory(projectDir)
                .call();
        Git git;
        try {
            git = reopen(created, fs);
        } catch (IOException e) {
            throw new JGitInternalException(e.getMessage(), e);
        }
        try {
            gitDisableSymlinks(git, newRepository);
        } catch (IOException e) {
            git.close();
            throw new JGitInternalException(e.getMessage(), e);
        }
        return git;
    }

    public static void gitAddRemote(Git git, String gitUri) throws URISyntaxException, GitAPIException {
        RemoteListCommand remoteListCommand = git.remoteList();
        List<RemoteConfig> call = remoteListCommand.call();
        boolean isDiff = true;
        if (call != null) {
            for (RemoteConfig con : call) {
                if (con.getName().equals("origin")) {
                    for (URIish uri : con.getURIs()) {
                        if (uri.toString().equals(gitUri)) {
                            isDiff = false;
                            break;
                        }
                    }
                    break;
                }
            }
        }
        
        if (isDiff) {
            // remove existing remote repo
            LogUtil.debug(AppDevUtil.class.getName(), "Remove existing Git remote repo");
            RemoteRemoveCommand remoteRemoveCommand = git.remoteRemove();
            remoteRemoveCommand.setName("origin");
            remoteRemoveCommand.call();

            // add remote repo
            if (!gitUri.isEmpty()) {
                LogUtil.debug(AppDevUtil.class.getName(), "Add Git remote repo: " + gitUri);
                RemoteAddCommand remoteAddCommand = git.remoteAdd();
                remoteAddCommand.setName("origin");
                remoteAddCommand.setUri(new URIish(gitUri));
                remoteAddCommand.call();
            }
        }
    }
    
    public static void gitCheckout(Git git, String gitBranch) throws GitAPIException, IOException {
        gitCheckout(git, gitBranch, 0, 0);
    }
    
    public static void gitCheckout(Git git, String gitBranch, int lockedCount, int conflictCount) throws GitAPIException, IOException {
        // Iterative approach to avoid deep recursion (conflict×lock could previously reach 50 frames)
        int currentLockedCount = lockedCount;
        int currentConflictCount = conflictCount;
        while (true) {
            String currentBranch = git.getRepository().getBranch();
            if (currentBranch != null && currentBranch.equals(gitBranch)) {
                break; // already on the target branch
            }
            LogUtil.debug(AppDevUtil.class.getName(), "Checkout branch: " + gitBranch);
            boolean createBranch = !ObjectId.isId(gitBranch);
            if (createBranch) {
                Ref ref = git.getRepository().exactRef("refs/heads/" + gitBranch);
                if (ref != null) {
                    createBranch = false;
                }
            }
            try {
                git.checkout()
                        .setCreateBranch(createBranch)
                        .setName(gitBranch)
                        .call();
                break; // success
            } catch (CheckoutConflictException e) {
                if (currentConflictCount < 5) {
                    String username = WorkflowUserManager.ROLE_ANONYMOUS;
                    String email = "";
                    WorkflowUserManager wum = (WorkflowUserManager)AppUtil.getApplicationContext().getBean("workflowUserManager");
                    User user = wum.getCurrentUser();
                    if (user != null) {
                        username = user.getUsername();
                        email = user.getEmail();
                        if (email == null) {
                            email = "";
                        }
                    }
                    String commitMessage = "Fixing checkout conflict";
                    try {
                        if (e.getConflictingPaths() != null && !e.getConflictingPaths().isEmpty()) {
                            commitMessage += ": ";
                            for (String p : e.getConflictingPaths()) {
                                commitMessage += "\n" + p;
                                git.add().addFilepattern(p).call();
                            }
                        }
                    } catch (Exception ce) {
                        LogUtil.error(AppDevUtil.class.getName(), ce, "");
                    }
                    try {
                        LogUtil.info(AppDevUtil.class.getName(), "Commit to Git repo by " + username + ": " + commitMessage);
                        git.commit()
                                .setAuthor(username, email)
                                .setMessage(commitMessage)
                                .call();
                    } catch (Exception ce) {
                        LogUtil.error(AppDevUtil.class.getName(), ce, commitMessage);
                    }
                    currentConflictCount++;
                    // continue loop to retry checkout
                } else {
                    throw e;
                }
            } catch (JGitInternalException e) {
                if (e.getMessage().contains("Cannot lock") && currentLockedCount <= 10) {
                    LogUtil.info(AppDevUtil.class.getName(), "Git is locked. Wait 100ms...");
                    try {
                        Thread.sleep(100);
                    } catch (Exception ex) {}
                    currentLockedCount++;
                    // continue loop to retry checkout
                } else {
                    throw e;
                }
            }
        }
    }
    
    public static List<String> gitBranches(Git git) throws GitAPIException, IOException {
        LogUtil.debug(AppDevUtil.class.getName(), "List branches:");
        List<String> branchList = new ArrayList<>();
        List<Ref> branchRefs = git.branchList()
                .setListMode(ListBranchCommand.ListMode.ALL)
                .call();
        for (Ref ref : branchRefs) {
            String branchName = Repository.shortenRefName(ref.getName());
            if (branchName.startsWith("origin/")) {
                branchName = branchName.substring("origin/".length(), branchName.length());
            }
            if (branchList.contains(branchName)) {
                branchList.remove(branchName);
            }
            branchList.add(0, branchName);
            LogUtil.debug(AppDevUtil.class.getName(), " -> " + branchName);
        }
        return branchList;
    }
    
    public static List<String> gitDiff(Git git, String[] extensions) throws GitAPIException {
        // get diff paths
        List<DiffEntry> diffEntries = git.diff()
                .call();
        List<String> paths = new ArrayList<>();
        for (DiffEntry entry: diffEntries) {
            String path = entry.getPath(DiffEntry.Side.NEW);
            if ("/dev/null".equals(path)) {
                continue;
            }
            int dotIndex = path.lastIndexOf(".");
            String ext = (dotIndex >= 0) ? path.substring(dotIndex + 1) : path;
            if (extensions == null || ArrayUtils.contains(extensions, ext)) {
                paths.add(path);
            }
        }
        return paths;
    }
    
    public static boolean gitFileDiff(Git git, String filepath) throws GitAPIException {
        // get diff paths
        List<DiffEntry> diffEntries = git.diff()
                .call();
        for (DiffEntry entry: diffEntries) {
            String path = entry.getPath(DiffEntry.Side.NEW);
            if ("/dev/null".equals(path)) {
                continue;
            }
            if (filepath.equals(path)) {
                return true;
            }
        }
        return false;
    }

    public static List<String> gitDeletedDiff(Git git, String[] extensions) throws GitAPIException {
        // get diff paths
        List<DiffEntry> diffEntries = git.diff()
                .call();
        List<String> paths = new ArrayList<>();
        for (DiffEntry entry: diffEntries) {
            String path = entry.getPath(DiffEntry.Side.NEW);
            if ("/dev/null".equals(path)) {
                path = entry.getOldPath();
                int dotIndex = path.lastIndexOf(".");
                String ext = (dotIndex >= 0) ? path.substring(dotIndex + 1) : path;
                if (extensions == null || ArrayUtils.contains(extensions, ext)) {
                    paths.add(path);
                }
            }
        }
        return paths;
    }
    
    public static void gitAdd(Git git, String path) throws GitAPIException {
        // add file to repo
        LogUtil.debug(AppDevUtil.class.getName(), "Add file to Git repo: " + path);
        git.add()
                .addFilepattern(path)
                .call();
    }
    
    public static void gitRemove(Git git, String path) throws GitAPIException {
        // add file to repo
        LogUtil.debug(AppDevUtil.class.getName(), "Remove file from Git repo: " + path);
        git.rm()
                .addFilepattern(path)
                .call();
    }
    
    public static void gitCommit(AppDefinition appDef, Git git, File workingDir, String commitMessage) throws GitAPIException {
        // commit to repo
        String username = WorkflowUserManager.ROLE_ANONYMOUS;
        String email = "";
        WorkflowUserManager wum = (WorkflowUserManager)AppUtil.getApplicationContext().getBean("workflowUserManager");
        User user = wum.getCurrentUser();
        if (user != null) {
            username = user.getUsername();
            email = user.getEmail();
            if (email == null) {
                email = "";
            }
        }
        LogUtil.info(AppDevUtil.class.getName(), "Commit to Git repo by " + username + ": " + commitMessage);
        git.commit()
                .setAuthor(username, email)
                .setMessage(commitMessage)
                .call();
        
        String baseDir = AppDevUtil.getAppDevBaseDirectory();
        String projectDirName = getAppGitDirectory(appDef);
        File projectDir = AppDevUtil.dirSetup(baseDir, projectDirName);
        if (!projectDir.equals(workingDir)) {
            gitPushLocal(appDef, git, workingDir); //push if it is a temporary working dir
        }
    }

    public static void gitPullAndCommit(AppDefinition appDef, Git git, File workingDir, String commitMessage) throws GitAPIException {
        try {
            AppDevUtil.gitPullLocal(appDef, git, workingDir);
        } catch (Exception e) {
            LogUtil.debug(AppDevUtil.class.getName(), "Fail to pull from Git local repo " + appDef.getAppId() + ". Reason :" + e.getMessage());
        }
        
        gitCommit(appDef, git, workingDir, commitMessage);
    }

    public static void gitRenameBranch(Git git, String gitBranch) throws GitAPIException {
        git.branchRename()
                .setNewName(gitBranch)
                .call();      
    }
    
    public static void gitFetchMerge(File projectDir, Git git, String gitUri, String gitUsername, String gitPassword, MergeStrategy mergeStrategy, AppDefinition appDef) throws GitAPIException, IOException {
        // pull from repo
        LogUtil.info(AppDevUtil.class.getName(), "Pull from Git remote repo: " + gitUri);
        FetchResult fetchResult = git.fetch()
                .setRemote("origin")
                .setCredentialsProvider(new UsernamePasswordCredentialsProvider(gitUsername, gitPassword))
                .call();
        MergeResult mergeResult = git.merge()
                .setCommit(true)
                .setStrategy(mergeStrategy)
                .include(git.getRepository().findRef("FETCH_HEAD"))
                .call();
        if (fetchResult != null) {
            for (TrackingRefUpdate ref: fetchResult.getTrackingRefUpdates()) {
                LogUtil.debug(AppDevUtil.class.getName(), "Fetch result: " + ref.getResult());
            }
        }
        
        if (mergeResult != null) {
            gitMergeCommit(mergeResult, projectDir, git, appDef);
        }
    }
    
    public static void gitPullLocal(AppDefinition appDef, Git git, File workingDir) throws GitAPIException, IOException {
        String gitBranch = getGitBranchName(appDef);
        try {
            // pull from repo
            LogUtil.debug(AppDevUtil.class.getName(), "Pull from Git local repo: " + appDef.getAppId());

            PullResult pullResult = git.pull()
                    .setRemote("local")
                    .setRemoteBranchName(gitBranch)
                    .call();
            FetchResult fetchResult = pullResult.getFetchResult();
            LogUtil.debug(AppDevUtil.class.getName(), "Pull successful from Git local repo: " + appDef.getAppId() + " - "+ pullResult.isSuccessful());
            
            if (fetchResult != null) {
                LogUtil.debug(AppDevUtil.class.getName(), "Fetch messages: " + fetchResult.getMessages());
            }
            MergeResult mergeResult = pullResult.getMergeResult();
            if (mergeResult != null) {
                gitMergeCommit(mergeResult, workingDir, git, appDef);
            }
        } catch(Exception ne) {
            LogUtil.debug(AppDevUtil.class.getName(), "gitPullLocal failed for " + appDef.getAppId() + ": " + ne.getClass().getSimpleName() + " - " + ne.getMessage());
        }
    }

    public static void gitPull(File projectDir, Git git, String gitBranch, String gitUri, String gitUsername, String gitPassword, MergeStrategy mergeStrategy, AppDefinition appDef) throws GitAPIException, IOException {
        // pull from repo
        LogUtil.info(AppDevUtil.class.getName(), "Pull from Git remote repo: " + gitUri);
        
        PullResult pullResult = git.pull()
                .setRemote("origin")
                .setRemoteBranchName(gitBranch)
                .setStrategy(mergeStrategy)
                .setCredentialsProvider(new UsernamePasswordCredentialsProvider(gitUsername, gitPassword))
                .call();
        FetchResult fetchResult = pullResult.getFetchResult();
        LogUtil.info(AppDevUtil.class.getName(), "Pull successful: " + pullResult.isSuccessful());
        if (fetchResult != null) {
            LogUtil.debug(AppDevUtil.class.getName(), "Fetch messages: " + fetchResult.getMessages());
        }
        MergeResult mergeResult = pullResult.getMergeResult();
        if (mergeResult != null) {
            gitMergeCommit(mergeResult, projectDir, git, appDef);
        }
    }    
    
    public static void gitMergeCommit(MergeResult mergeResult, File projectDir, Git git, AppDefinition appDef) throws IOException, GitAPIException {
        LogUtil.debug(AppDevUtil.class.getName(), "Merge result: " + mergeResult.getMergeStatus());
        if (mergeResult.getMergeStatus().equals(MergeResult.MergeStatus.CONFLICTING)) {
            Map<String, int[][]> allConflicts = mergeResult.getConflicts();
            for (String path : allConflicts.keySet()) {
                int[][] c = allConflicts.get(path);
                // display conflicts
                LogUtil.debug(AppDevUtil.class.getName(), "Conflicts in file " + path);
                for (int i = 0; i < c.length; ++i) {
                    LogUtil.debug(AppDevUtil.class.getName(), "  Conflict #" + i);
                    for (int j = 0; j < (c[i].length) - 1; ++j) {
                        if (c[i][j] >= 0) {
                            LogUtil.debug(AppDevUtil.class.getName(), "    Chunk for "
                                    + mergeResult.getMergedCommits()[j] + " starts on line #"
                                    + c[i][j]);
                        }
                    }
                }
                // merge file conflicts and commit
                fileMergeOurs(projectDir, path);
                gitAdd(git, path);
            }
            gitCommit(appDef, git, projectDir, "merged conflicts");
            getGitCommitHelper(appDef).incrementMergeAttempts();
        }
    }
    
    public static void fileMergeOurs(File projectDir, String path) throws IOException {
        LogUtil.debug(AppDevUtil.class.getName(), "Merge ours: " + path);

        path = SecurityUtil.normalizedFileName(path);
        boolean isAppDefXml = path.endsWith("appDefinition.xml");
        File file = new File(projectDir, path);

        // Process conflict markers line-by-line to avoid O(n²) repeated indexOf on large strings
        List<String> lines = FileUtils.readLines(file, "UTF-8");
        List<String> result = new ArrayList<>(lines.size());

        int state = 0; // 0=normal, 1=collecting-ours, 2=collecting-theirs
        boolean keepTheirs = false;
        List<String> ourLines = new ArrayList<>();
        List<String> theirLines = new ArrayList<>();

        for (String line : lines) {
            if (state == 0) {
                if (line.startsWith("<<<<<<< HEAD")) {
                    state = 1;
                    ourLines.clear();
                    theirLines.clear();
                    keepTheirs = false;
                } else {
                    result.add(line);
                }
            } else if (state == 1) {
                if (line.startsWith("=======")) {
                    // Special case: if our side is just a packageDefinitionList placeholder, keep theirs instead
                    if (isAppDefXml) {
                        String ourContent = String.join("\n", ourLines);
                        keepTheirs = ourContent.contains("<packageDefinitionList/>");
                    }
                    state = 2;
                } else {
                    ourLines.add(line);
                }
            } else { // state == 2
                if (line.startsWith(">>>>>>>")) {
                    LogUtil.debug(AppDevUtil.class.getName(), "Merge conflict resolved: " + (keepTheirs ? "keeping theirs" : "keeping ours"));
                    result.addAll(keepTheirs ? theirLines : ourLines);
                    ourLines.clear();
                    theirLines.clear();
                    state = 0;
                } else {
                    theirLines.add(line);
                }
            }
        }

        FileUtils.writeStringToFile(file, String.join("\r\n", result), "UTF-8");
    }
    
    public static void gitPushLocal(AppDefinition appDef, Git git, File workingDir) throws GitAPIException {
        gitPushLocal(appDef, git, workingDir, 0);
    }

    private static void gitPushLocal(AppDefinition appDef, Git git, File workingDir, int depth) throws GitAPIException {
        if (depth >= 3) {
            LogUtil.warn(AppDevUtil.class.getName(), "Max push retry attempts reached for " + appDef.getAppId());
            return;
        }

        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request == null) {
            //do nothing
            return;
        }
        
        // push to remote
        LogUtil.debug(AppDevUtil.class.getName(), "Push to Git local repo " + appDef.getAppId());
        GitCommitHelper gitCommitHelper = getGitCommitHelper(appDef);
        
        try {
            AppDevUtil.gitCheckout(gitCommitHelper.getLocalGit(), "master");
        } catch (Exception e) {
            LogUtil.debug(AppDevUtil.class.getName(), "Fail to checkout local repo " + appDef.getAppId() + " - " + e.getMessage());
        }
        
        Iterable<PushResult> pushResults = git.push()
                .setRemote("local")
                .call();
        for (PushResult pr: pushResults) {
            for (RemoteRefUpdate ref: pr.getRemoteUpdates()) {
                RemoteRefUpdate.Status refStatus = ref.getStatus();
                LogUtil.debug(AppDevUtil.class.getName(), "Push to Git local repo " + appDef.getAppId() + " result: " + refStatus);
                // Edge case:
                // If previously attempted to merge, but conflict again, we get latest definitions from database
                if (refStatus == RemoteRefUpdate.Status.REJECTED_NONFASTFORWARD && gitCommitHelper.getMergeAttempts() > 1) {
                    LogUtil.warn(AppDevUtil.class.getName(), "Fail to fast forward local commits.");
                    // get latest json defs
                    Map<String, String> defMap = getLatestJsonDefinitions(appDef);
                    // save each file + commit
                    defMap.forEach((path, json) -> {
                        String commitMessage = path + ": resolve NO-FF - get from DB";
                        fileSave(appDef, path, json, commitMessage);
                    });
                }
                if (refStatus.toString().startsWith("REJECTED_")) {
                    try {
                        gitPullLocal(appDef, git, workingDir);
                    } catch (Exception e) {
                        LogUtil.debug(AppDevUtil.class.getName(), "Fail to pull from Git local repo " + appDef.getAppId() + ". Reason :" + e.getMessage());
                    }
                    gitPushLocal(appDef, git, workingDir, depth + 1);
                }
            }
        }
        String gitBranch = getGitBranchName(appDef);
        try {
            AppDevUtil.gitCheckout(gitCommitHelper.getLocalGit(), gitBranch);
        } catch (Exception e) {
            LogUtil.debug(AppDevUtil.class.getName(), "Fail to checkout local repo " + appDef.getAppId() + " - " + e.getMessage());
        }
    }

    /**
     * Gets the latest *Definition of the App
     * @param appDef the AppDefinition
     * @return A map containing key-value pairs of relative paths within the app directory and the respective definitions in JSON string
     */
    public static Map<String, String> getLatestJsonDefinitions(final AppDefinition appDef) {
        final Map<String, String> defMap = new HashMap<>();
        FormDefinitionDao formDefinitionDao = (FormDefinitionDao) AppUtil.getApplicationContext().getBean("formDefinitionDao");
        DatalistDefinitionDao datalistDefinitionDao = (DatalistDefinitionDao) AppUtil.getApplicationContext().getBean("datalistDefinitionDao");
        UserviewDefinitionDao userviewDefinitionDao = (UserviewDefinitionDao) AppUtil.getApplicationContext().getBean("userviewDefinitionDao");
        BuilderDefinitionDao builderDefinitionDao = (BuilderDefinitionDao) AppUtil.getApplicationContext().getBean("builderDefinitionDao");

        for (FormDefinition def : formDefinitionDao.getFormDefinitionList(null, appDef, null, null, null, null)) {
            String path = "forms" + File.separator + def.getId();
            String json = formatJson(def.getJson());
            defMap.put(path, json);
        }
        for (DatalistDefinition def : datalistDefinitionDao.getDatalistDefinitionList(null, appDef, null, null, null, null)) {
            String path = "lists" + File.separator + def.getId();
            String json = formatJson(def.getJson());
            defMap.put(path, json);
        }
        for (UserviewDefinition def : userviewDefinitionDao.getUserviewDefinitionList(null, appDef, null, null, null, null)) {
            String path = "userviews" + File.separator + def.getId();
            String json = formatJson(def.getJson());
            defMap.put(path, json);
        }
        for (BuilderDefinition def : builderDefinitionDao.getBuilderDefinitionList(null,null, appDef, null, null, null, null)) {
            String path = "builder" + File.separator + def.getType() + File.separator + def.getId();
            String json = formatJson(def.getJson());
            defMap.put(path, json);
        }

        String appDefPath = "appDefinition.xml";
        String appDefXml = getAppDefinitionXml(appDef);
        defMap.put(appDefPath, appDefXml);

        String appConfigPath = "appConfig.xml";
        String appConfigXml = getAppConfigXml(appDef);
        defMap.put(appConfigPath, appConfigXml);

        String packageXpdlPath = "package.xpdl";
        String packageXpdl = getPackageXpdl(appDef);
        defMap.put(packageXpdlPath, packageXpdl);

        return defMap;
    }

    public static void gitPullAndPush(File projectDir, Git git, String gitBranch, String gitUri, String gitUsername, String gitPassword, MergeStrategy mergeStrategy, AppDefinition appDef) throws GitAPIException {
        gitPullAndPush(projectDir, git, gitBranch, gitUri, gitUsername, gitPassword, mergeStrategy, appDef, 0);
    }

    private static void gitPullAndPush(File projectDir, Git git, String gitBranch, String gitUri, String gitUsername, String gitPassword, MergeStrategy mergeStrategy, AppDefinition appDef, int depth) throws GitAPIException {
        if (depth >= 3) {
            LogUtil.warn(AppDevUtil.class.getName(), "Max pull-and-push retry attempts reached for " + appDef.getAppId());
            return;
        }
        String projectDirName = AppDevUtil.getAppGitDirectory(appDef);
        ReentrantReadWriteLock lock = getPullLock(projectDirName);
        Iterable<PushResult> pushResults = null;
        try {
            if (lock.writeLock().tryLock(getPullLockTimeout(), TimeUnit.SECONDS)) {
                try {
                    // pull then push while holding the write lock to prevent interleaving
                    try {
                        gitPull(projectDir, git, gitBranch, gitUri, gitUsername, gitPassword, mergeStrategy, appDef);
                    } catch (Exception e) {
                        LogUtil.debug(AppDevUtil.class.getName(), "Fail to pull from Git remote repo " + appDef.getAppId() + ". Reason :" + e.getMessage());
                    }
                    LogUtil.info(AppDevUtil.class.getName(), "Push to Git remote repo: " + gitUri);
                    pushResults = git.push()
                            .setCredentialsProvider(new UsernamePasswordCredentialsProvider(gitUsername, gitPassword))
                            .call();
                    // update pull cooldown timestamp so the next request doesn't re-pull immediately after a push
                    lastPullTimeMap.put(pullLockKey(projectDirName), System.currentTimeMillis());
                    // snapshot file state so isAppModified() doesn't falsely detect changes after push
                    snapshotAppFileState(appDef);
                } finally {
                    lock.writeLock().unlock();
                }
            } else {
                LogUtil.warn(AppDevUtil.class.getName(), "Timed out waiting for pull-push lock for " + projectDirName);
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            LogUtil.warn(AppDevUtil.class.getName(), "Interrupted while waiting for pull-push lock for " + projectDirName);
        }
        if (pushResults != null) {
            for (PushResult pr: pushResults) {
                for (RemoteRefUpdate ref: pr.getRemoteUpdates()) {
                    LogUtil.info(AppDevUtil.class.getName(), "Push result: " + ref.getStatus());
                    if ("REJECTED_OTHER_REASON".equals(ref.getStatus().toString())) {
                        gitPullAndPush(projectDir, git, gitBranch, gitUri, gitUsername, gitPassword, mergeStrategy, appDef, depth + 1);
                    }
                }
            }
        }
    }

    /**
     * Snapshots the current file state into the isAppModified caches so that a push does not
     * trigger a false-positive change detection on the next sync check.
     */
    private static void snapshotAppFileState(AppDefinition appDef) {
        try {
            Set<String> fingerprint = computeAppFileFingerprint(appDef);
            if (fingerprint != null) {
                prevFileNamesMap.put(getAppCacheKey(appDef), fingerprint);
            }
        } catch (Exception e) {
            LogUtil.debug(AppDevUtil.class.getName(), "Failed to snapshot app file state for " + appDef.getAppId() + ": " + e.getMessage());
        }
    }

    private static long getPullLockTimeout() {
        try {
            return Long.parseLong(System.getProperty("git.pull.lock.timeout.seconds", "30"));
        } catch (NumberFormatException e) {
            return 30L;
        }
    }

    public static void gitLog(Git git, int start, int count) throws GitAPIException {
        // list commits
        LogUtil.debug(AppDevUtil.class.getName(), "Git log " + count + " commits from " + start);
        Iterable<RevCommit> commits = git.log()
                .setSkip(start)
                .setMaxCount(count)
                .call();
        for (RevCommit commit : commits) {
            LogUtil.debug(AppDevUtil.class.getName(), " -> " + commit.getName() + "; "
                    + commit.getAuthorIdent().getName() + "; "
                    + new Date(commit.getCommitTime() * 1000L) + "; "
                    + commit.getFullMessage());
        }
    }
    
    public static String formatJson(String json) {
        String formattedJson = json;
        if (formattedJson != null && !formattedJson.isEmpty()) {
            try {
                int jsonIndentFactor = 4;
                formattedJson = new JSONObject(json).toString(jsonIndentFactor);
            } catch (Exception e) {
                // ignore
            }
        }
        return formattedJson;
    }

    public static String getGitBranchName(AppDefinition appDef) {
        String branchName = SecurityUtil.normalizedFileName(appDef.getAppId() + "_" + appDef.getVersion());
        return branchName;
    }
    
    public static String getAppGitDirectory(AppDefinition appDef) {
        String dir = SecurityUtil.normalizedFileName(appDef.getAppId() + System.getProperty("file.separator") + getGitBranchName(appDef));
        return dir;
    }
    
    public static String getWorkingGitDirectory(AppDefinition appDef) {
        String dir = SecurityUtil.normalizedFileName(appDef.getAppId() + System.getProperty("file.separator") + appDef.getAppId() + System.nanoTime());
        return dir;
    }
    
    private static String pullLockKey(String projectDirName) {
        String profile = HostManager.getCurrentProfile();
        return (profile != null ? profile : "default") + "/" + projectDirName;
    }

    private static ReentrantReadWriteLock getPullLock(String projectDirName) {
        return pullLocks.computeIfAbsent(pullLockKey(projectDirName), k -> new ReentrantReadWriteLock());
    }

    public static Map<String, GitCommitHelper> fileInitCommit(AppDefinition appDef, String commitMessage) {
        String appId = appDef.getAppId();
        Map<String, GitCommitHelper> gitCommitMap = null;

        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null) {
            gitCommitMap = getBackgroundSync();
            if (gitCommitMap == null) {
                gitCommitMap = (Map<String, GitCommitHelper>)request.getAttribute(ATTRIBUTE_GIT_COMMIT_REQUEST);
            }
        }
        if (gitCommitMap == null) {
            gitCommitMap = new LinkedHashMap<>();
        }
        GitCommitHelper gitCommitHelper = gitCommitMap.get(appId);
        if (gitCommitHelper == null) {
            gitCommitHelper = new GitCommitHelper();
            gitCommitHelper.setAppDefinition(appDef);
            gitCommitMap.put(appId, gitCommitHelper);
        }
        gitCommitHelper.addCommitMessage(commitMessage);

        if (request != null && getBackgroundSync() == null) {
            request.setAttribute(ATTRIBUTE_GIT_COMMIT_REQUEST, gitCommitMap);
        }

        return gitCommitMap;
    }

    public static void initGitCommitHelper(GitCommitHelper gitCommitHelper) {
        if (gitCommitHelper.getGit() != null) {
            return; // Already initialized
        }
        AppDefinition appDef = gitCommitHelper.getAppDefinition();
        String appId = appDef.getAppId();
        String gitBranch = getGitBranchName(appDef);
        String baseDir = AppDevUtil.getAppDevBaseDirectory();
        String projectDirName = getAppGitDirectory(appDef);
        File projectWorkingDir = null;
        Git localGit = null;
        Git git = null;

        try {
            File projectDir = AppDevUtil.dirSetup(baseDir, projectDirName);
            localGit = AppDevUtil.gitInit(projectDir);
            try {
                AppDevUtil.gitCheckout(localGit, gitBranch);

                Properties gitProperties = getAppDevProperties(appDef);
                if (gitProperties != null) {
                    boolean alwaysPull = Boolean.parseBoolean(gitProperties.getProperty(PROPERTY_GIT_CONFIG_PULL));
                    if (alwaysPull) {
                        // ensure git pull only done once per request
                        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
                        boolean gitPullRequestDone = request != null && "true".equals(request.getAttribute(ATTRIBUTE_GIT_PULL_REQUEST + appId));
                        if (!gitPullRequestDone) {
                            ReentrantReadWriteLock pullLock = getPullLock(projectDirName);
                            if (pullLock.writeLock().tryLock()) {
                                try {
                                    // perform git pull
                                    String gitUri = gitProperties.getProperty(PROPERTY_GIT_URI);
                                    String gitUsername = gitProperties.getProperty(PROPERTY_GIT_USERNAME);
                                    String gitPassword = gitProperties.getProperty(PROPERTY_GIT_PASSWORD);
                                    if (gitUri != null && !gitUri.trim().isEmpty()) {
                                        AppDevUtil.gitAddRemote(localGit, gitUri);
                                        AppDevUtil.gitPull(projectDir, localGit, gitBranch, gitUri, gitUsername, gitPassword, MergeStrategy.RECURSIVE, appDef);
                                    }
                                } finally {
                                    pullLock.writeLock().unlock();
                                }
                            } else {
                                // another pull in progress for the same repo; wait up to 2s for it to finish
                                try {
                                    if (pullLock.readLock().tryLock(2, TimeUnit.SECONDS)) {
                                        pullLock.readLock().unlock();
                                    } else {
                                        LogUtil.warn(AppDevUtil.class.getName(), "Timed out waiting for in-progress pull for " + projectDirName);
                                    }
                                } catch (InterruptedException ie) {
                                    Thread.currentThread().interrupt();
                                    LogUtil.warn(AppDevUtil.class.getName(), "Interrupted while waiting for in-progress pull for " + projectDirName);
                                }
                            }

                            // set flag to prevent further pulls in the same request
                            if (request != null) {
                                request.setAttribute(ATTRIBUTE_GIT_PULL_REQUEST + appId, "true");
                            }
                        }
                    }
                }
            } catch(Exception ne) {
                LogUtil.debug(AppDevUtil.class.getName(), "Fail to pull from Git remote repo " + appDef.getAppId() + ". Reason :" + ne.getMessage());
            }

            //create temporary git working folder
            String projectWorkingDirName = getWorkingGitDirectory(appDef);
            projectWorkingDir = AppDevUtil.dirSetup(baseDir, projectWorkingDirName);
            git = AppDevUtil.gitInit(projectWorkingDir);
            RemoteAddCommand remoteAddCommand = git.remoteAdd();
            remoteAddCommand.setName("local");
            remoteAddCommand.setUri(new URIish(projectDir.getAbsolutePath()));
            remoteAddCommand.call();

            // Shallow fetch (depth=1) from local repo to avoid transferring full git history
            // The temp working dir only needs the latest file state, not the full commit history
            try {
                git.fetch()
                        .setRemote("local")
                        .setRefSpecs(new RefSpec("+refs/heads/" + gitBranch + ":refs/remotes/local/" + gitBranch))
                        .setDepth(1)
                        .call();

                // Create local branch from the fetched remote tracking ref
                Ref remoteRef = git.getRepository().exactRef("refs/remotes/local/" + gitBranch);
                if (remoteRef != null) {
                    Ref localRef = git.getRepository().exactRef("refs/heads/" + gitBranch);
                    git.checkout()
                            .setCreateBranch(localRef == null)
                            .setName(gitBranch)
                            .setStartPoint("remotes/local/" + gitBranch)
                            .call();
                }
            } catch(Exception ne) {
                LogUtil.warn(AppDevUtil.class.getName(), "Shallow fetch failed for " + appDef.getAppId() + ", falling back to full pull: " + ne.getMessage());
                // Fallback to full pull if shallow fetch is not supported (e.g. older git protocol)
                AppDevUtil.gitPullLocal(appDef, git, projectWorkingDir);
                try {
                    AppDevUtil.gitCheckout(git, gitBranch);
                } catch(RefNotFoundException rne) {
                    // ignore
                }
            }

            gitCommitHelper.setWorkingDir(projectWorkingDir);
            gitCommitHelper.setLocalGit(localGit);
            gitCommitHelper.setGit(git);

        } catch (IOException | IllegalStateException | GitAPIException | URISyntaxException ex) {
            LogUtil.error(AppDevUtil.class.getName(), ex, ex.getMessage());
            closeAndCleanUp(git, localGit, projectWorkingDir);
        } catch (RuntimeException ex) {
            // e.g. JGitInternalException or SecurityException from gitInit: propagated, but
            // without leaving the repositories open or the working folder behind
            closeAndCleanUp(git, localGit, projectWorkingDir);
            throw ex;
        }
    }

    /** Closes the repositories initGitCommitHelper opened and removes its temporary working folder. */
    private static void closeAndCleanUp(Git git, Git localGit, File projectWorkingDir) {
        if (git != null) {
            git.close();
        }
        if (localGit != null) {
            localGit.close();
        }
        if (projectWorkingDir != null && projectWorkingDir.exists()) {
            try {
                FileUtils.deleteDirectory(projectWorkingDir);
            } catch (IOException ioe) {
                LogUtil.warn(AppDevUtil.class.getName(), "Failed to clean orphaned git temp directory: " + projectWorkingDir.getAbsolutePath());
            }
        }
    }
    
    public static GitCommitHelper getGitCommitHelper(AppDefinition appDef) {
        Map<String, GitCommitHelper> gitCommitMap = null;
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null) {
            gitCommitMap = getBackgroundSync();
            if (gitCommitMap == null) {
                gitCommitMap = (Map<String, GitCommitHelper>)request.getAttribute(ATTRIBUTE_GIT_COMMIT_REQUEST);
            }
        }
        if (gitCommitMap == null) {
            gitCommitMap = fileInitCommit(appDef, "");
        }
        if (gitCommitMap == null) {
            LogUtil.warn(AppDevUtil.class.getName(), "Failed to initialize git commit map for " + appDef.getAppId());
            return null;
        }
        GitCommitHelper gitCommitHelper = gitCommitMap.get(appDef.getAppId());
        if (gitCommitHelper == null) {
            // Retry init once; do not recurse further to avoid an infinite loop
            gitCommitMap = fileInitCommit(appDef, "");
            gitCommitHelper = (gitCommitMap != null) ? gitCommitMap.get(appDef.getAppId()) : null;
        }
        if (gitCommitHelper == null) {
            LogUtil.warn(AppDevUtil.class.getName(), "GitCommitHelper not found for " + appDef.getAppId());
            return null;
        }
        gitCommitHelper.setAppDefinition(appDef);
        return gitCommitHelper;
    }
    
    
    /**
     * Returns a lock object per appId for serializing Git operations.
     */
    public static Object getAppLock(AppDefinition appDef) {
        String key = getAppCacheKey(appDef);;
        return GIT_LOCKS.computeIfAbsent(key, k -> new Object());
    }
    
    public static void fileSave(AppDefinition appDef, String path, String fileContents, String commitMessage) {
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request == null && getBackgroundSync() == null) {
            //do nothing
            return;
        }

        if (fileContents == null) {
            fileContents = "";
        }

        path = SecurityUtil.normalizedFileName(path);
        fileContents = compatibleNewline(fileContents);

        try {
            GitCommitHelper gitCommitHelper = getGitCommitHelper(appDef);
            if (gitCommitHelper != null) {
                    
                String baseDir = AppDevUtil.getAppDevBaseDirectory();
                String projectDirName = getAppGitDirectory(appDef);
                File projectDir = AppDevUtil.dirSetup(baseDir, projectDirName);
                File file = new File(projectDir, path);

                boolean toSave = true;
                try {
                    //if the same path already exist in the save list, always save it
                    if (file.exists() && !gitCommitHelper.getPendingFilesToSave().containsKey(path)) {
                        String currentContents = FileUtils.readFileToString(file, "UTF-8");
                        toSave = !cleanForCompare(currentContents).equals(cleanForCompare(fileContents));
                    }
                } catch(Exception e) {
                    // ignore
                }

                if (toSave) {
                    gitCommitHelper.addPendingFileToSave(path, fileContents);
                    if (commitMessage != null) {
                        gitCommitHelper.addCommitMessage(commitMessage);
                    }
                }
            }
        } catch (Exception ex) {
            LogUtil.error(AppDevUtil.class.getName(), ex, ex.getMessage());
        }
    }

    public static void fileDelete(AppDefinition appDefinition, String path, String commitMessage) {
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request == null && getBackgroundSync() == null) {
            //do nothing
            return;
        }

        path = SecurityUtil.normalizedFileName(path);

        GitCommitHelper gitCommitHelper = getGitCommitHelper(appDefinition);
        if (gitCommitHelper != null) {
            gitCommitHelper.addPendingFileToDelete(path);
            if (commitMessage != null) {
                gitCommitHelper.addCommitMessage(commitMessage);
            }
        }
    }

    /**
     * Converts Map to YAML string
     * @param map
     * @return YAML string in Block flowstyle
     */
    public static String mapToYamlString (Map<String, Object> map) {
        try {
            DumperOptions options = new DumperOptions();
            options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
            options.setPrettyFlow(true);

            Yaml yaml = new Yaml(options);
            return yaml.dump(map);
        } catch (Exception e) {
            LogUtil.error(AppDevUtil.class.getName(), e, "");
        }

        return "";
    }

    /**
     * Converts escaped JSON string in 'pluginProperties' to Map
     * @param obj
     */
    public static void processPluginProperties(Map<String, Object> obj) {
        if (obj == null){ return; }

        Object packageDefListObj = obj.get("packageDefinitionList");
        if (!(packageDefListObj instanceof Map)){ return; }
        Map<String, Object> packageDefList = (Map<String, Object>) packageDefListObj;

        Object packageDefObj = packageDefList.get("packageDefinition");
        if (!(packageDefObj instanceof Map)){ return; }
        Map<String, Object> packageDef = (Map<String, Object>) packageDefObj;

        Object pluginMapObj = packageDef.get("packageActivityPluginMap");
        if (!(pluginMapObj instanceof Map)){ return; }
        Map<String, Object> pluginMap = (Map<String, Object>) pluginMapObj;

        Object entryObj = pluginMap.get("entry");
        List<?> entryList = null;
        if (entryObj instanceof List) {
            entryList = (List<?>) entryObj;
        } else if (entryObj instanceof Map) {
            entryList = List.of(entryObj); // wrap single map in a list
        } else {
            return;
        }

        for (Object entryItem : entryList) {
            if (!(entryItem instanceof Map)){ continue; }
            Map<String, Object> entry = (Map<String, Object>) entryItem;

            Object pluginObj = entry.get("packageActivityPlugin");
            if (!(pluginObj instanceof Map)){ continue; }
            Map<String, Object> plugin = (Map<String, Object>) pluginObj;

            Object pluginPropsObj = plugin.get("pluginProperties");
            if (!(pluginPropsObj instanceof String)){ continue; }
            String pluginProps = (String) pluginPropsObj;

            try {
                Map<String, Object> parsed = MAPPER.readValue(pluginProps, new TypeReference<Map<String, Object>>(){});
                plugin.put("pluginProperties", parsed);
            } catch (Exception e) {
                LogUtil.error(AppDevUtil.class.getName(), e, "");
            }
        }
    }

    public static String workingFileReadToString(AppDefinition appDefinition, String path) {
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request == null) {
            //do nothing
            return null;
        }

        path = SecurityUtil.normalizedFileName(path);

        try {
            // checkout branch only if needed
            String gitBranch = getGitBranchName(appDefinition);
            GitCommitHelper gitCommitHelper = getGitCommitHelper(appDefinition);
            Git git = gitCommitHelper.getGit();
            String currentBranch = git.getRepository().getBranch();
            if (!gitBranch.equals(currentBranch)) {
                try {
                    AppDevUtil.gitCheckout(git, gitBranch);
                } catch(RefNotFoundException ne) {
                    LogUtil.debug(AppDevUtil.class.getName(), "Fail to checkout branch " + gitBranch + ". Reason :" + ne.getMessage());
                }
            }

            File file = new File(gitCommitHelper.getWorkingDir(), path);
            if (file != null && file.isFile() && isFileInDirectory(gitCommitHelper.getWorkingDir(), file)) {
                try {
                    return FileUtils.readFileToString(file, "UTF-8");
                } catch (NoSuchFileException ex) {
                    LogUtil.debug(AppDevUtil.class.getName(), "File " + path + " not found");
                }
            } else {
                LogUtil.debug(AppDevUtil.class.getName(), "File " + path + " not found");
            }
        } catch (IOException | GitAPIException ex) {
            LogUtil.error(AppDevUtil.class.getName(), ex, ex.getMessage());
        }
        return null;
    }
    
    public static String fileReadToString(AppDefinition appDefinition, String path, boolean pull) {
        path = SecurityUtil.normalizedFileName(path);
        
        String json = null;
        try {
            File file = fileGetFileObject(appDefinition, path, pull);
            if (file != null && file.isFile()) {
                try {
                    json = FileUtils.readFileToString(file, "UTF-8");
                } catch (NoSuchFileException ex) {
                    LogUtil.debug(AppDevUtil.class.getName(), "File " + path + " not found");
                }
            } else {
                LogUtil.debug(AppDevUtil.class.getName(), "File " + path + " not found");                
            }
        } catch (IOException | URISyntaxException | GitAPIException ex) {
            LogUtil.error(AppDevUtil.class.getName(), ex, ex.getMessage());
        }        
        return json;
    }

    public static File fileGetFileObject(AppDefinition appDefinition, String path, boolean pull) throws IOException, GitAPIException, URISyntaxException {
        path = SecurityUtil.normalizedFileName(path);
        
        String baseDir = AppDevUtil.getAppDevBaseDirectory();
        String projectDirName = getAppGitDirectory(appDefinition);
        File projectDir = AppDevUtil.dirSetup(baseDir, projectDirName);
        Git git;
        try {
            git = AppDevUtil.gitInit(projectDir);
        } catch (IllegalStateException e) {
            // Refused on Joget Cloud: the app's folder resolves outside this profile's app_src
            // (e.g. a link to another volume). Treated as no Git for this app.
            LogUtil.debug(AppDevUtil.class.getName(), e.getMessage());
            return null;
        }
        try {
            String gitBranch = getGitBranchName(appDefinition);
            boolean checkedOut = true;
            try {
                AppDevUtil.gitCheckout(git, gitBranch);
            } catch(RefNotFoundException rnfe) {
                // set flag to checkout after pull for newly initialized repos "Ref HEAD cannot be resolved" error 
                checkedOut = false;
            }
            try {
                Properties gitProperties = getAppDevProperties(appDefinition);
                boolean alwaysPull = Boolean.parseBoolean(gitProperties.getProperty(PROPERTY_GIT_CONFIG_PULL));
                if (pull || alwaysPull) {
                    // ensure git pull only done once per request
                    String appId = appDefinition.getAppId();
                    HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
                    boolean gitPullRequestDone = request != null && "true".equals(request.getAttribute(ATTRIBUTE_GIT_PULL_REQUEST + appId));
                    if (!gitPullRequestDone) {
                        String pullKey = pullLockKey(projectDirName);
                        boolean withinCooldown = GIT_PULL_COOLDOWN_MS > 0
                                && (System.currentTimeMillis() - lastPullTimeMap.getOrDefault(pullKey, 0L)) < GIT_PULL_COOLDOWN_MS;
                        if (!withinCooldown) {
                            ReentrantReadWriteLock lock = getPullLock(projectDirName);
                            if (lock.writeLock().tryLock()) {
                                try {
                                    // re-check after acquiring lock (another thread may have just pulled)
                                    boolean stillNeeded = GIT_PULL_COOLDOWN_MS <= 0
                                            || (System.currentTimeMillis() - lastPullTimeMap.getOrDefault(pullKey, 0L)) >= GIT_PULL_COOLDOWN_MS;
                                    if (stillNeeded) {
                                        // perform git pull
                                        String gitUri = gitProperties.getProperty(PROPERTY_GIT_URI);
                                        String gitUsername = gitProperties.getProperty(PROPERTY_GIT_USERNAME);
                                        String gitPassword = gitProperties.getProperty(PROPERTY_GIT_PASSWORD);
                                        AppDevUtil.gitAddRemote(git, gitUri);
                                        AppDevUtil.gitPull(projectDir, git, gitBranch, gitUri, gitUsername, gitPassword, MergeStrategy.RECURSIVE, appDefinition);
                                        lastPullTimeMap.put(pullKey, System.currentTimeMillis());
                                    }
                                } finally {
                                    lock.writeLock().unlock();
                                }
                            } else {
                                // another pull in progress for the same repo; wait up to 2s for it to finish
                                try {
                                    if (lock.readLock().tryLock(2, TimeUnit.SECONDS)) {
                                        lock.readLock().unlock();
                                    } else {
                                        LogUtil.warn(AppDevUtil.class.getName(), "Timed out waiting for in-progress pull for " + projectDirName);
                                    }
                                } catch (InterruptedException ie) {
                                    Thread.currentThread().interrupt();
                                    LogUtil.warn(AppDevUtil.class.getName(), "Interrupted while waiting for in-progress pull for " + projectDirName);
                                }
                            }
                        }
                        // set flag to prevent further pulls in the same request
                        if (request != null) {
                            request.setAttribute(ATTRIBUTE_GIT_PULL_REQUEST + appId, "true");
                        }
                        // if checkout not successful earlier before pull, checkout now
                        if (!checkedOut) {
                            AppDevUtil.gitCheckout(git, gitBranch);
                        }
                    }
                }
            } catch(Exception re) {
                LogUtil.debug(AppDevUtil.class.getName(), "Fail to pull from Git remote repo " + appDefinition.getAppId() + ". Reason :" + re.getMessage());
            }
            File file = new File(projectDir, path);
            if (file.exists() && isFileInDirectory(projectDir, file)) {
                return file;
            } else {
                return null;
            }
        } finally {
            git.close();
        }
    }
    
    public static List<String> getAppGitBranches(AppDefinition appDef) throws GitAPIException, IOException {
        if (appDef == null || appDef.getVersion() == null) {
            return new ArrayList<String>();
        }
        LogUtil.debug(AppDevUtil.class.getName(), "List branches:");
        String baseDir = AppDevUtil.getAppDevBaseDirectory();
        String projectDirName = getAppGitDirectory(appDef);
        File projectDir = AppDevUtil.dirSetup(baseDir, projectDirName);
        try (Git git = AppDevUtil.gitInit(projectDir)) {
            return AppDevUtil.gitBranches(git);
        } catch (IllegalStateException e) {
            // refused on Joget Cloud, see fileGetFileObject
            LogUtil.debug(AppDevUtil.class.getName(), e.getMessage());
            return new ArrayList<String>();
        }
    }

    public static String getAppDefinitionXml(AppDefinition appDefinition) {
        String appDefinitionXml = null;

        AppDefinition appDef = appDefinition;
        if (appDef instanceof HibernateProxy) {
            appDef = (AppDefinition)((HibernateProxy)appDef).getHibernateLazyInitializer().getImplementation();
        }

        // written from copies: the app and its package may be shared with other threads, which
        // must not see them changed; the lists left out of the XML are not loaded
        AppDefinition copy = appDef.copyForXml();
        copy.setMessageList(appDef.getMessageList());
        copy.setResourceList(appDef.getResourceList());
        copy.setDateCreated(null);
        copy.setDateModified(null);
        PackageDefinition packageDef = appDef.getPackageDefinition();
        if (packageDef instanceof HibernateProxy) {
            packageDef = (PackageDefinition)((HibernateProxy)packageDef).getHibernateLazyInitializer().getImplementation();
        }
        PackageDefinition packageCopy = null;
        if (packageDef != null) {
            packageCopy = packageDef.copyForXml();
            packageCopy.setVersion(null);
            packageCopy.setDateCreated(null);
            packageCopy.setDateModified(null);
        }
        Collection<PackageDefinition> packageList = new ArrayList<>();
        packageList.add(packageCopy);
        copy.setPackageDefinitionList(packageList);

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Serializer serializer = new Persister();
            serializer.write(copy, baos);
            appDefinitionXml = baos.toString("UTF-8");
            appDefinitionXml = appDefinitionXml.replace("<version>"+copy.getVersion()+"</version>", "<version></version>");
        } catch (Exception ex) {
            LogUtil.error(AppDevUtil.class.getName(), ex, ex.getMessage());
        }
        return appDefinitionXml;
    }
    
    public static String getAppConfigXml(AppDefinition appDefinition) {
        String appDefinitionXml = null;

        AppDefinition appDef = appDefinition;
        if (appDef instanceof HibernateProxy) {
            appDef = (AppDefinition)((HibernateProxy)appDef).getHibernateLazyInitializer().getImplementation();
        }

        // written from a copy: the app may be shared with other threads, which must not see it
        // changed; the lists left out of the XML are not loaded
        AppDefinition copy = appDef.copyForXml();
        copy.setPluginDefaultPropertiesList(appDef.getPluginDefaultPropertiesList());
        copy.setEnvironmentVariableList(appDef.getEnvironmentVariableList());
        copy.setDateCreated(null);
        copy.setDateModified(null);

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            Serializer serializer = new Persister();
            serializer.write(copy, baos);
            appDefinitionXml = baos.toString("UTF-8");
            appDefinitionXml = appDefinitionXml.replace("<version>"+copy.getVersion()+"</version>", "<version></version>");
        } catch (Exception ex) {
            LogUtil.error(AppDevUtil.class.getName(), ex, ex.getMessage());
        }
        return appDefinitionXml;
    }
    
    public static String getPackageXpdl(AppDefinition appDef) {
        PackageDefinition packageDef = appDef.getPackageDefinition();
        if (packageDef != null) {
            return getPackageXpdl(packageDef);
        }
        return null;
    }
    
    public static String getPackageXpdl(PackageDefinition packageDef) {
        String xpdl = null;
        try {
            if (packageDef != null && packageDef.getId() != null && packageDef.getVersion() != null) {
                WorkflowManager workflowManager = (WorkflowManager)AppUtil.getApplicationContext().getBean("workflowManager");
                byte[] contents = workflowManager.getPackageContent(packageDef.getId(), packageDef.getVersion().toString());
                if (contents != null) {
                    xpdl = new String(contents, "UTF-8");
                }
            }
        } catch (UnsupportedEncodingException | BeansException ex) {
            LogUtil.error(AppDevUtil.class.getName(), ex, ex.getMessage());
        }
        return xpdl;
    }

    public static void dirCopy(AppDefinition appDef, String sourcePath, String targetDirName, String commitMessage) {
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request == null && getBackgroundSync() == null) {
            //do nothing
            return;
        }

        try {
            GitCommitHelper gitCommitHelper = getGitCommitHelper(appDef);
            if (gitCommitHelper != null) {
                if (sourcePath != null && !sourcePath.isEmpty()) {
                    File sourceDir = new File(sourcePath);
                    if (sourceDir.exists()) {
                        File targetDir = new File(gitCommitHelper.getWorkingDir(), targetDirName);

                        // remove existing directory
                        FileUtils.deleteDirectory(targetDir);
                        // copy directory
                        targetDir.mkdirs();
                        FileUtils.copyDirectory(sourceDir, targetDir, true); 
                    }
                }
                if (commitMessage != null) {
                    boolean diff = false;
                    List<DiffEntry> diffEntries = gitCommitHelper.getGit().diff().setPathFilter(PathFilter.create(targetDirName)).call();
                    for (DiffEntry diffEntry : diffEntries) {
                        String newPath = diffEntry.getPath(DiffEntry.Side.NEW);
                        if ("/dev/null".equals(newPath)) {
                            String oldPath = diffEntry.getOldPath();
                            if (oldPath.startsWith(targetDirName)) {
                                AppDevUtil.gitRemove(gitCommitHelper.getGit(), oldPath);
                                diff = true;
                            }
                        } else if (newPath.startsWith(targetDirName)) {
                            AppDevUtil.gitAdd(gitCommitHelper.getGit(), newPath);
                            diff = true;
                        }
                    }
                    if (diff) {
                        gitCommitHelper.addCommitMessage(commitMessage);
                    }
                }  
            }
        } catch (IOException | GitAPIException e) {
            LogUtil.error(AppDevUtil.class.getName(), e, "[appDef= "+appDef+", sourcePath="+sourcePath+", targetDirName="+targetDirName+", commitMessage="+commitMessage+"]");
        }
    }
    
    public static void dirDelete(AppDefinition appDef, String commitMessage) {
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request == null && getBackgroundSync() == null) {
            //do nothing
            return;
        }

        GitCommitHelper gitCommitHelper = getGitCommitHelper(appDef);
        if (gitCommitHelper != null) {
            gitCommitHelper.addPendingDirToDelete("*");
            if (commitMessage != null) {
                gitCommitHelper.addCommitMessage(commitMessage);
            }
        }
    }

    public static void dirSyncAppResources(AppDefinition appDef) {
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request == null) {
            //do nothing
            return;
        }
        
        GitCommitHelper gitCommitHelper = getGitCommitHelper(appDef);
        gitCommitHelper.setSyncResources(true);
    }
    
    public static void syncAppResources(AppDefinition appDef) {
        String commitMessage =  "Update app resources " + appDef.getId();
        String sourcePath = AppResourceUtil.getBaseDirectory() + File.separator + appDef.getAppId()  + File.separator + appDef.getVersion() + File.separator;
        String targetDirName =  "resources";
        AppDevUtil.dirCopy(appDef, sourcePath, targetDirName, commitMessage);
    }    

    public static void dirSyncAppPlugins(AppDefinition appDef) {
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request == null) {
            //do nothing
            return;
        }
        
        GitCommitHelper gitCommitHelper = getGitCommitHelper(appDef);
        gitCommitHelper.setSyncPlugins(true);
    }
    
    public static void syncAppPlugins(AppDefinition appDef) {
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request == null && getBackgroundSync() == null) {
            //do nothing
            return;
        }

        try {
            GitCommitHelper gitCommitHelper = getGitCommitHelper(appDef);

            String targetDirName = "plugins";
            File targetDir = new File(gitCommitHelper.getWorkingDir(), targetDirName);

            // Build fingerprint of matched plugins (path + lastModified + size) to detect changes
            // Including lastModified and size ensures we re-sync when a plugin JAR is updated in-place
            Set<String> matchedPluginFingerprints = new TreeSet<>();
            Set<String> matchedPluginPaths = getActivePluginPathsUsedByApp(appDef, gitCommitHelper.getWorkingDir());
            
            for (String path: matchedPluginPaths) {
                File pluginFile = new File(path);
                matchedPluginFingerprints.add(path + "|" + pluginFile.lastModified() + "|" + pluginFile.length());
            }

            // Also fingerprint staged plugins to bypass node-local caching. 
            // This ensures that if another node repairs the plugins, this node won't 
            // falsely skip the update, avoiding the need for cross-node messaging.
            File stagedDir = new File(AppDevUtil.getAppDevBaseDirectory()
                    + File.separator + getAppGitDirectory(appDef), "plugins");
            File[] stagedJars = stagedDir.listFiles((d, n) -> n.toLowerCase().endsWith(".jar"));
            if (stagedJars != null) {
                for (File staged : stagedJars) {
                    matchedPluginFingerprints.add("staged:" + staged.getName() + "|" + staged.length());
                }
            }

            // Skip expensive file copy and git diff if the matched plugins haven't changed
            String cacheKey = getAppCacheKey(appDef);
            Set<String> previousFingerprints = pluginFingerprintCache.get(cacheKey);
            if (previousFingerprints != null && previousFingerprints.equals(matchedPluginFingerprints)) {
                LogUtil.debug(AppDevUtil.class.getName(), "Skipping plugin sync for " + cacheKey + " - plugins unchanged");
                return;
            }

            // remove existing directory
            FileUtils.deleteDirectory(targetDir);

            // copy plugins
            targetDir.mkdirs();

            // copy matched plugin files
            for (String path : matchedPluginPaths) {
                try {
                    File src = new File(path);
                    File dest = new File(targetDir, src.getName());
                    FileUtils.copyFile(src, dest);
                } catch (SecurityException e) {
                    LogUtil.debug(AppDevUtil.class.getName(), "Fail to copy " + path + " due to cloud security manager");
                }
            }
            
            // commit
            String commitMessage =  "Update app plugins " + appDef.getId();
            AppDevUtil.dirCopy(appDef, null, targetDirName, commitMessage);

            // update cache after successful sync
            pluginFingerprintCache.put(cacheKey, matchedPluginFingerprints);

        } catch (IOException ex) {
            LogUtil.error(AppDevUtil.class.getName(), ex, ex.getMessage());
        }

    }
    
    public static AppDefinition dirSyncApp(String appId, Long appVersion) throws IOException, GitAPIException, URISyntaxException {
        if (appVersion == null) {
            return null;
        }
        
        // check if project dir exists
        AppDefinitionDao appDefinitionDao = (AppDefinitionDao)AppUtil.getApplicationContext().getBean("appDefinitionDao");
        AppDefinition appDef = appDefinitionDao.loadVersion(appId, appVersion);
        boolean isAppDefExist = true;
        if (appDef == null) {
            appDef = AppDevUtil.createDummyAppDefinition(appId, appVersion);
            isAppDefExist = false;
        }
        
        return dirSyncApp(appDef, isAppDefExist);
    }
    
    public static AppDefinition dirSyncApp(AppDefinition appDef) throws IOException, GitAPIException, URISyntaxException {
        return dirSyncApp(appDef, false);
    }
    
    public static AppDefinition dirSyncApp(AppDefinition appDef, boolean isAppDefExist) throws IOException, GitAPIException, URISyntaxException {
        AppDefinition updatedAppDef = null;
        AppDefinitionDao appDefinitionDao = (AppDefinitionDao)AppUtil.getApplicationContext().getBean("appDefinitionDao");
        
        File projectDir = null;
        if (appDef.getVersion() != null) {
            String baseDir = AppDevUtil.getAppDevBaseDirectory();
            String projectDirName = getAppGitDirectory(appDef);
            projectDir = new File(baseDir, projectDirName);
        }
        
        if (projectDir == null || !projectDir.exists()) {
            if (projectDir != null) {
                projectDir.mkdirs();
            }
            //if not new app or during setup & not current userview app id, run it in background
            HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
            if (isAppDefExist && !(request != null && 
                    (request.getRequestURI().contains("/userview/"+appDef.getAppId()+"/") || 
                     request.getRequestURI().contains("/setup/init") || 
                     request.getRequestURI().contains("/web/desktop")))) {
                // first time init project files in background
                final AppDefinition syncAppDef = appDef;
                Thread bgSync = new PluginThread(new Runnable() {
                    @Override
                    public void run() {
                        dirSyncAppInBackground(syncAppDef);
                    }
                });
                bgSync.setDaemon(true);
                bgSync.start();
            } else {
                // first time init project files
                LogUtil.info(AppDevUtil.class.getName(), "Git project not found, first time init for app " + appDef);
                appDefinitionDao.saveOrUpdate(appDef.getAppId(), appDef.getVersion(), true);
                LogUtil.info(AppDevUtil.class.getName(), "Git project init complete for app " + appDef);
            }
            return null;
        }
        
        Properties appProps = AppDevUtil.getAppDevProperties(appDef);
        String appAutoSync = appProps.getProperty(PROPERTY_GIT_CONFIG_AUTO_SYNC);
        if ("true".equals(appAutoSync)) {
            // compare from app last modified date
            Date latestDate = AppDevUtil.dirLastModified(appDef);

            Date appLastModifiedDate = appDef.getDateModified();
            boolean isAppModified = isAppModified(appDef);
            if (appLastModifiedDate != null) {
                Calendar lastModifiedCal = Calendar.getInstance();
                lastModifiedCal.setTime(appLastModifiedDate);
                lastModifiedCal.setTimeZone(TimeZone.getTimeZone("UTC"));
                appLastModifiedDate = lastModifiedCal.getTime();
            }
            //latestDate is null when git folder is empty, should not sync in that case.
            if (latestDate != null && (appLastModifiedDate == null || latestDate.after(appLastModifiedDate) || isAppModified)) {
                LogUtil.info(AppDevUtil.class.getName(), "Change detected (" + latestDate + " vs " + appLastModifiedDate + "), init sync for app " + appDef);

                // sync plugins
                syncLatestPlugins(appDef);
                
                // sync app
                updatedAppDef = appDefinitionDao.syncAppDefinition(appDef.getAppId(), appDef.getVersion());
                copyDirectory(appDef);
                LogUtil.info(AppDevUtil.class.getName(), "Sync complete for app " + appDef);
            }
        }
        return updatedAppDef;
    }
    
    private static final ConcurrentHashMap<String, Object> COPY_LOCKS = new ConcurrentHashMap<>();

    public static void copyDirectory(AppDefinition appDef) throws IOException {
        String appKey = getAppCacheKey(appDef);
        Object lock = COPY_LOCKS.computeIfAbsent(appKey, k -> new Object());
        synchronized (lock) {
            String sourcePath = SetupManager.getBaseDirectory() + File.separator + "app_src" + File.separator + appDef.getAppId() + File.separator + appDef.getAppId() + "_" + appDef.getVersion() + File.separator + "resources" + File.separator;
            String targetDirName = AppResourceUtil.getBaseDirectory() + appDef.getAppId() + File.separator + appDef.getVersion();

            File sourceDir = new File(sourcePath);
            if (sourceDir.exists()) {
                File targetDir = new File(targetDirName);
                // remove existing directory
                FileUtils.deleteDirectory(targetDir);
                // copy directory
                targetDir.mkdirs();
                // resources are served publicly, never copy what a symbolic link points to
                FileUtils.copyDirectory(sourceDir, targetDir, f -> !Files.isSymbolicLink(f.toPath()), true);
            }
        }
    }
    
    public static void dirSyncAppInBackground(AppDefinition appDef) {
        try {
            Map<String, GitCommitHelper> gitCommitMap = new LinkedHashMap<String, GitCommitHelper>();
            setBackgroundSync(gitCommitMap);

            AppDefinitionDao appDefinitionDao = (AppDefinitionDao)AppUtil.getApplicationContext().getBean("appDefinitionDao");
            LogUtil.info(AppDevUtil.class.getName(), "Git project not found, first time init for app " + appDef + " in background.");
            appDefinitionDao.saveOrUpdate(appDef.getAppId(), appDef.getVersion(), true);

            if (gitCommitMap != null && !gitCommitMap.isEmpty()) {
                for (String appId: gitCommitMap.keySet()) {
                    GitCommitHelper gitCommitHelper = gitCommitMap.get(appId);

                    if (gitCommitHelper != null) {
                        try {
                            gitCommitHelper.commit();
                        } finally {
                            try {
                                gitCommitHelper.clean();
                            } catch (Exception ex) {
                                LogUtil.warn(AppDevUtil.class.getName(), "Failed to clean git working directory for " + appDef.getAppId() + " - " + ex.getMessage());
                            }
                        }
                    }
                }
            }

            LogUtil.info(AppDevUtil.class.getName(), "Git project init complete for app " + appDef);
        } catch (Exception ex) {
            LogUtil.error(AppDevUtil.class.getName(), ex, "");
        } finally {
            setBackgroundSync(null);
        }
    }

    public static String getAppCacheKey(AppDefinition appDef) {
        String profile = HostManager.getCurrentProfile();
        return profile + "_" + appDef.getAppId() + "_" + appDef.getVersion();
    }

    public static boolean isAppModified(AppDefinition appDef) throws IOException, GitAPIException, URISyntaxException {
        String appKey = getAppCacheKey(appDef);
        Set<String> currentFileNames = computeAppFileFingerprint(appDef);
        if (currentFileNames != null) {
            Set<String> prevNames = prevFileNamesMap.get(appKey);

            // Check if file count or file names have changed
            if (!currentFileNames.equals(prevNames)) {
                prevFileNamesMap.put(appKey, currentFileNames);

                if (LogUtil.isDebugEnabled(AppDevUtil.class.getName())) {
                    LogUtil.debug(AppDevUtil.class.getName(), "appKey="+appKey+", prevNames="+prevNames+", currentFileNames="+currentFileNames+"]");
                }
                return true;
            }
        }
        return false;
     }

    /**
     * Computes the current fingerprint (absolute path and length per file) of an app's git-tracked
     * source files. Shared by {@link #isAppModified(AppDefinition)} and
     * {@link #snapshotAppFileState(AppDefinition)}.
     * @return the fingerprint set, or {@code null} if the project directory does not exist
     */
    private static Set<String> computeAppFileFingerprint(AppDefinition appDef) throws IOException, GitAPIException, URISyntaxException {
        File dir = AppDevUtil.fileGetFileObject(appDef, ".", false);
        if (dir == null || !dir.isDirectory()) {
            return null;
        }
        Collection<File> files = FileUtils.listFiles(dir, new String[]{"json", "xml", "xpdl", "jar"}, true);
        Set<String> fingerprint = new HashSet<>();
        for (File file : files) {
            fingerprint.add(file.getAbsolutePath() + "|" + file.length());
        }
        return fingerprint;
    }

    public static AppDefinition createDummyAppDefinition(String appId, Long appVersion) {
        // validate appId
        appId = SecurityUtil.validateStringInput(appId);
        
        // app version not in db, create dummy object
        AppDefinition appDef = new AppDefinition();
        appDef.setAppId(appId);
        appDef.setVersion(appVersion);
        appDef.setFormDefinitionList(new ArrayList());
        appDef.setDatalistDefinitionList(new ArrayList());
        appDef.setUserviewDefinitionList(new ArrayList());
        appDef.setBuilderDefinitionList(new ArrayList());
        appDef.setEnvironmentVariableList(new ArrayList());
        appDef.setPluginDefaultPropertiesList(new ArrayList());
        appDef.setMessageList(new ArrayList());
        appDef.setResourceList(new ArrayList());
        
        return appDef;
    }

    public static AppDefinition createAppDefinitionFromXml(byte[] appDefData) throws RuntimeException {
        AppDefinition newAppDef = null;
        Serializer serializer = new Persister();
        try {
            newAppDef = serializer.read(AppDefinition.class, new ByteArrayInputStream(appDefData), false);
            if (newAppDef.getFormDefinitionList() == null) {
                newAppDef.setFormDefinitionList(new ArrayList());
            }
            if (newAppDef.getDatalistDefinitionList()== null) {
                newAppDef.setDatalistDefinitionList(new ArrayList());
            }
            if (newAppDef.getUserviewDefinitionList()== null) {
                newAppDef.setUserviewDefinitionList(new ArrayList());
            }
            if (newAppDef.getBuilderDefinitionList()== null) {
                newAppDef.setBuilderDefinitionList(new ArrayList());
            }
            if (newAppDef.getEnvironmentVariableList()== null) {
                newAppDef.setEnvironmentVariableList(new ArrayList());
            }
            if (newAppDef.getPluginDefaultPropertiesList()== null) {
                newAppDef.setPluginDefaultPropertiesList(new ArrayList());
            }
            if (newAppDef.getMessageList()== null) {
                newAppDef.setMessageList(new ArrayList());
            }
            if (newAppDef.getResourceList()== null) {
                newAppDef.setResourceList(new ArrayList());
            }
        } catch(Exception e) {
            throw new RuntimeException(e.getMessage(), e);
        }
        return newAppDef;
    }
    
    public static Date dirLastModified(AppDefinition appDef) throws URISyntaxException, GitAPIException, IOException {
        Date latestDate = null;
        
        String profile = HostManager.getCurrentProfile();
        String cacheKey = profile + "_dirLastModified_" + appDef.toString();
        Cache cache = AppUtil.getCache("org.joget.cache.APP_CACHE");
        if (cache != null) {
            try {
                latestDate = (Date)cache.get(cacheKey);
            } catch (SecurityException e) {
                // a restricted caller whose key could not be scoped to its own profile: run uncached
                cache = null;
            }
        }
        if (latestDate == null && !AppDevUtil.isGitDisabled()) {
            File dir = AppDevUtil.fileGetFileObject(appDef, ".", false);
            if (dir != null && dir.isDirectory()) {
                // Use Files.walk with early termination for better performance
                try (Stream<Path> paths = Files.walk(dir.toPath())) {
                    latestDate = paths
                        .filter(Files::isRegularFile)
                        .filter(p -> {
                            String name = p.getFileName().toString().toLowerCase();
                            return name.endsWith(".json") || name.endsWith(".xml") || name.endsWith(".xpdl") || name.endsWith(".jar");
                        })
                        .map(p -> {
                            try {
                                return new Date(Files.getLastModifiedTime(p).toMillis());
                            } catch (IOException e) {
                                return null;
                            }
                        })
                        .filter(d -> d != null)
                        .max(Date::compareTo)
                        .orElse(null);
                }
                if (cache != null && latestDate != null) {
                    try {
                        cache.put(cacheKey, latestDate);
                    } catch (SecurityException e) {
                        // not cached for this caller
                    }
                }
            }
        }
        if (latestDate != null) {
            Calendar latestCal = Calendar.getInstance();
            latestCal.setTime(latestDate);
            latestCal.set(Calendar.MILLISECOND, 0);
            latestDate = latestCal.getTime();
        }
        
        return latestDate;
    }
    
    public static Collection<AbstractAppVersionedObject> fileFindAll(Class clazz, AppDefinition appDefinition, boolean includeDetails) {
        Collection<AbstractAppVersionedObject> results = new ArrayList<>();
        try {
            String type = clazz.getName();
            String path = null;
            boolean resursive = false;
            if (type.endsWith("FormDefinition")) {
                path = "forms";
            } else if (type.endsWith("DatalistDefinition")) {
                path = "lists";
            } else if (type.endsWith("UserviewDefinition")) {
                path = "userviews";
            } else if (type.endsWith("BuilderDefinition")) {
                path = "builder";
                resursive = true;
            }
            if (path != null) {
                try {
                    File dir = fileGetFileObject(appDefinition, path, false);
                    // the folder's real path once, not per file: a file inside it that is inside the
                    // base directory too needs no second resolution
                    java.nio.file.Path realDir = (dir != null && dir.isDirectory()) ? dir.toPath().toRealPath() : null;
                    if (realDir != null && realDir.startsWith(new File(getAppDevBaseDirectory()).toPath().toRealPath())) {
                        Collection<File> files = FileUtils.listFiles(dir, new String[]{ "json" }, resursive);
                        for (File file: files) {
                            if (!isFileInRealDirectory(realDir, file)) {
                                continue;
                            }
                            AbstractAppVersionedObject newObj = readObjectFromJsonFile(file, clazz, includeDetails, appDefinition);
                            results.add(newObj);
                        }
                    }
                } catch (NoSuchFileException ex) {
                    LogUtil.debug(AppDevUtil.class.getName(), "File " + path + " not found");
                }
            }
        } catch (IOException | IllegalAccessException | InstantiationException | URISyntaxException | GitAPIException | JSONException ex) {
            LogUtil.error(AppDevUtil.class.getName(), ex, ex.getMessage());
        }
        return results;
    }

    public static AbstractAppVersionedObject createObjectFromJsonFile(File file, Class clazz, boolean includeDetails, AppDefinition appDefinition) throws IllegalAccessException, IOException, JSONException, InstantiationException {
        if (!isFileInDirectory(new File(getAppDevBaseDirectory()), file)) {
            throw new IOException("Refused to read " + file + ": symbolic link or outside the app directory");
        }
        return readObjectFromJsonFile(file, clazz, includeDetails, appDefinition);
    }

    private static AbstractAppVersionedObject readObjectFromJsonFile(File file, Class clazz, boolean includeDetails, AppDefinition appDefinition) throws IllegalAccessException, IOException, JSONException, InstantiationException {
        AbstractAppVersionedObject newObj = null;
        String json = FileUtils.readFileToString(file, "UTF-8");
        if (json != null && !json.trim().isEmpty()) {
            JSONObject jsonObj = new JSONObject(json);
            newObj = (AbstractAppVersionedObject)clazz.newInstance();
            if (includeDetails) {
                Map<String, Object> propMap;
                try {
                    propMap = PropertyUtil.getProperties(jsonObj.getJSONObject("properties"));
                } catch(JSONException e) {
                    propMap = PropertyUtil.getProperties(jsonObj);
                }
                String id = (String)propMap.get("id");
                String name = (String)propMap.get("name");
                String description = (String)propMap.get("description");
                newObj.setId(id);
                newObj.setName(name);
                newObj.setDescription(description);
                BasicFileAttributes attr = Files.readAttributes(file.toPath(), BasicFileAttributes.class);
                newObj.setDateCreated(new Date(attr.creationTime().toMillis()));
                newObj.setDateModified(new Date(attr.lastModifiedTime().toMillis()));
                newObj.setAppDefinition(appDefinition);
                newObj.setJson(json);
                if (newObj instanceof FormDefinition) {
                    ((FormDefinition) newObj).setTableName((String)propMap.get("tableName"));
                } else if (newObj instanceof UserviewDefinition) {
                    ((UserviewDefinition) newObj).setThumbnail((String)propMap.get("thumbnail"));
                } else if (newObj instanceof BuilderDefinition) {
                    String type = file.getParentFile().getName();
                    if (id == null) {
                        id = file.getName().substring(0, file.getName().indexOf("."));
                        newObj.setId(id);
                    }
                    if (name == null) {
                        if (id.equalsIgnoreCase(TaggingUtil.ID)) {
                            name = "Tagging";
                        } else if (type.equals(CustomFormDataTableUtil.TYPE)) {
                            name = id.replaceAll(FormDataDaoImpl.FORM_PREFIX_TABLE_NAME, "");
                        } else {
                            name = id;
                        }
                        newObj.setName(name);
                    }
                    
                    ((BuilderDefinition) newObj).setType(type);
                }
            }
        }
        return newObj;
    }
    
    public static void addPluginsToZip(AppDefinition appDef, ZipOutputStream zip) {
        if (!AppDevUtil.isGitDisabled()) {
            String baseDir = AppDevUtil.getAppDevBaseDirectory();
            String projectDirName = getAppGitDirectory(appDef);
            try {
                File projectDir = AppDevUtil.dirSetup(baseDir, projectDirName);
                String targetDirName = "plugins";
                File targetDir = new File(projectDir, targetDirName);
                
                if (targetDir.exists()) {
                    File[] files = targetDir.listFiles();
                    if (files != null) {
                        for (File file : files)
                        {
                            writeZipEntry(zip, file);
                        }
                    }
                }
            } catch (Exception e) {
                LogUtil.error(AppDevUtil.class.getName(), e, "");
            }
        } else {
            Set<String> jars = new HashSet<String>();

            try {
                // look for plugins used in any definition file
                Set<String> activePluginPaths = getActivePluginPathsUsedByApp(appDef, null);
                for (String path : activePluginPaths) {
                    File file = new File(path);
                    if (!jars.contains(file.getName())) {
                        writeZipEntry(zip, file);
                        jars.add(file.getName());
                    }                                                 
                }
            } catch (Exception e) {
                LogUtil.error(AppDevUtil.class.getName(), e, "");
            }
        }
    }
    
    public static Collection<String> getPluginJarList(AppDefinition appDef) {
        if (appDef == null) {
            appDef = AppUtil.getCurrentAppDefinition();
        }

        Collection<String> plugins = new ArrayList<String>();
        if (!AppDevUtil.isGitDisabled()) {
            boolean requireUpdate = false;
            PluginManager pluginManager = (PluginManager)AppUtil.getApplicationContext().getBean("pluginManager");
            
            String baseDir = AppDevUtil.getAppDevBaseDirectory();
            String projectDirName = getAppGitDirectory(appDef);
            try {
                File projectDir = AppDevUtil.dirSetup(baseDir, projectDirName);
                String targetDirName = "plugins";
                File targetDir = new File(projectDir, targetDirName);
                
                if (targetDir.exists()) {
                    File[] files = targetDir.listFiles();
                    if (files != null) {
                        for (File file : files)
                        {
                            plugins.add(file.getName());

                            //check is it exist in wflow app_plugins folder, if not then newer version exist
                            if (!(new File(pluginManager.getBaseDirectory() + File.separator + file.getName()).exists())) {
                                requireUpdate = true;
                                break;
                            }
                        }
                    }
                } else {
                    // plugins may not be synced yet
                    requireUpdate = true;
                }
            } catch (Exception e) {
                LogUtil.error(AppDevUtil.class.getName(), e, "");
            }
            
            //when the plugins in src are not matching with platform plugin
            if (requireUpdate) {
                try {
                    //sync it and commit
                    GitCommitHelper gitCommitHelper = getGitCommitHelper(appDef);
                    if (gitCommitHelper != null) {
                        gitCommitHelper.init();
                        AppDevUtil.syncAppPlugins(appDef);
                        String msg = gitCommitHelper.getCommitMessage();
                        if (!(msg == null || msg.trim().isEmpty())) {
//                            msg = "Update app plugins " + appDef.getId();
                            AppDevUtil.gitPullAndCommit(appDef, gitCommitHelper.getGit(), gitCommitHelper.getWorkingDir(), msg);
                        }
                    }
                } catch (Exception e) {
                    LogUtil.error(AppDevUtil.class.getName(), e, "");
                }
                
                //retrieve new list
                plugins.clear();
                File projectDir = AppDevUtil.dirSetup(baseDir, projectDirName);
                String targetDirName = "plugins";
                File targetDir = new File(projectDir, targetDirName);
                // syncAppPlugins detects changes by diffing the temporary working repo (populated from
                // HEAD) against HEAD, so a plugins folder removed from the working tree by accident -
                // while still committed in Git history - produces no diff and is never rewritten. When the
                // folder is still missing (or empty) after the sync, restore it directly from HEAD so the
                // export picks it up. This is a no-op when HEAD has no plugins folder.
                File[] files = targetDir.exists() ? targetDir.listFiles() : null;
                if (files == null || files.length == 0) {
                    AppDevUtil.restoreWorkingDirPluginsFromHead(appDef);
                    files = targetDir.exists() ? targetDir.listFiles() : null;
                }
                if (files != null) {
                    for (File file : files)
                    {
                        plugins.add(file.getName());
                    }
                }
            }
        } else {
            // get osgi plugins
            Set<String> activePluginPaths = getActivePluginPathsUsedByApp(appDef, null);
            for (String path : activePluginPaths) {
                File src = new File(path);
                if (!plugins.contains(src.getName())) {
                    plugins.add(src.getName());
                }
            }
        }
        return plugins;
    }

    /**
     * Recovers the working-tree "plugins" folder of the local app repository from its committed HEAD
     * state. Plugin sync detects changes by diffing the temporary working repo (populated from HEAD)
     * against HEAD, so a plugins folder that was removed from the working tree by accident - while
     * still present in Git history - produces no diff and is never rewritten by syncAppPlugins. A
     * plain path checkout restores it without needing a commit. No-op when HEAD has no plugins folder.
     *
     * @return {@code true} if the checkout was attempted successfully
     */
    protected static boolean restoreWorkingDirPluginsFromHead(AppDefinition appDef) {
        try {
            GitCommitHelper gitCommitHelper = getGitCommitHelper(appDef);
            if (gitCommitHelper == null) {
                return false;
            }
            gitCommitHelper.init();
            Git localGit = gitCommitHelper.getLocalGit();
            if (localGit == null || localGit.getRepository().resolve("HEAD") == null) {
                return false;
            }
            localGit.checkout()
                    .setStartPoint("HEAD")
                    .addPath("plugins")
                    .call();
            LogUtil.debug(AppDevUtil.class.getName(), "Restored plugins folder from HEAD for " + appDef.getAppId());
            return true;
        } catch (Exception e) {
            LogUtil.debug(AppDevUtil.class.getName(), "Unable to restore plugins folder from HEAD for " + appDef.getAppId() + ": " + e.getMessage());
            return false;
        }
    }

    public static String cleanForCompare(String xpdl) {
        xpdl = xpdl.replace("\r", "").replace("\n", "");
        xpdl = xpdl.trim();
        
        return xpdl;
    } 
    
    public static String compatibleNewline(String content) {
        if (content == null || content.contains("\r\n")) {
            return content;
        }
        
        content = content.replace("\r", "");
        content = content.replace("\n", "\r\n");
        content = content.trim();
        
        return content;
    }
    
    public static void setImportApp(Boolean isImportApp) throws BeansException {
        importApp.set(isImportApp);
    }

    public static boolean isImportApp() throws BeansException {
        return importApp.get() != null;
    }
    
    public static void setBackgroundSync(Map<String, GitCommitHelper> gitCommitMapp) throws BeansException {
        backgroundSync.set(gitCommitMapp);
    }

    public static Map<String, GitCommitHelper> getBackgroundSync() throws BeansException {
        return backgroundSync.get();
    }
    
    public static String getConcatAppDef(AppDefinition appDef) {
        AppDefCache cache = (AppDefCache) AppUtil.getApplicationContext().getBean("appFluCache");
        
        String cacheKey = CONCAT_APP_DEF + ":" + appDef.getAppId() + ":" + appDef.getVersion().toString();
        
        String concatAppDefStr = (String) cache.getObject(cacheKey, appDef);
        if (concatAppDefStr == null) {
            // combine all definitions into a string for matching
            StringBuilder concatAppDef = new StringBuilder();
            if (appDef.getFormDefinitionList() != null) {
                for (FormDefinition o : appDef.getFormDefinitionList()) {
                    concatAppDef.append(o.getJson()).append("~~~");
                }
            }
            if (appDef.getDatalistDefinitionList() != null) {
                for (DatalistDefinition o : appDef.getDatalistDefinitionList()) {
                    concatAppDef.append(o.getJson()).append("~~~");
                }
            }
            if (appDef.getUserviewDefinitionList() != null) {
                for (UserviewDefinition o : appDef.getUserviewDefinitionList()) {
                    concatAppDef.append(o.getJson()).append("~~~");
                }
            }
            if (appDef.getBuilderDefinitionList() != null) {
                for (BuilderDefinition o : appDef.getBuilderDefinitionList()) {
                    concatAppDef.append(o.getJson()).append("~~~");
                }
            }
            PackageDefinition packageDef = appDef.getPackageDefinition();
            if (packageDef != null) {
                if (packageDef.getPackageActivityPluginMap() != null) {
                    for (PackageActivityPlugin o : packageDef.getPackageActivityPluginMap().values()) {
                        concatAppDef.append("\"className\":\"").append(o.getPluginName()).append("\"~~~");
                        concatAppDef.append(o.getPluginProperties()).append("~~~");
                    }
                }
                if (packageDef.getPackageParticipantMap() != null) {
                    for (PackageParticipant o : packageDef.getPackageParticipantMap().values()) {
                        if (o.getType() != null && PackageParticipant.TYPE_PLUGIN.equals(o.getType())) {
                            concatAppDef.append("\"className\":\"").append(o.getValue()).append("\"~~~");
                        } else {
                            concatAppDef.append(o.getValue()).append("~~~");
                        }
                        concatAppDef.append(o.getPluginProperties()).append("~~~");
                    }
                }
            }
            
            concatAppDefStr = concatAppDef.toString();
            
            cache.put(cacheKey, concatAppDefStr, appDef);
            
            return concatAppDefStr;
        } else {
            return concatAppDefStr;
        }
    }

    /**
     * Checks whether any definition in the app references the given plugin match string.
     * Searches each definition's JSON individually to avoid building one huge concatenated string,
     * which can consume hundreds of MB for large applications.
     */
    private static boolean appDefContainsPlugin(AppDefinition appDef, String pluginMatch) {
        if (appDef.getFormDefinitionList() != null) {
            for (FormDefinition o : appDef.getFormDefinitionList()) {
                if (o.getJson() != null && o.getJson().contains(pluginMatch)) return true;
            }
        }
        if (appDef.getDatalistDefinitionList() != null) {
            for (DatalistDefinition o : appDef.getDatalistDefinitionList()) {
                if (o.getJson() != null && o.getJson().contains(pluginMatch)) return true;
            }
        }
        if (appDef.getUserviewDefinitionList() != null) {
            for (UserviewDefinition o : appDef.getUserviewDefinitionList()) {
                if (o.getJson() != null && o.getJson().contains(pluginMatch)) return true;
            }
        }
        if (appDef.getBuilderDefinitionList() != null) {
            for (BuilderDefinition o : appDef.getBuilderDefinitionList()) {
                if (o.getJson() != null && o.getJson().contains(pluginMatch)) return true;
            }
        }
        PackageDefinition packageDef = appDef.getPackageDefinition();
        if (packageDef != null) {
            if (packageDef.getPackageActivityPluginMap() != null) {
                for (PackageActivityPlugin o : packageDef.getPackageActivityPluginMap().values()) {
                    if (o.getPluginName() != null && o.getPluginName().contains(pluginMatch)) return true;
                    if (o.getPluginProperties() != null && o.getPluginProperties().contains(pluginMatch)) return true;
                }
            }
            if (packageDef.getPackageParticipantMap() != null) {
                for (PackageParticipant o : packageDef.getPackageParticipantMap().values()) {
                    if (o.getValue() != null && o.getValue().contains(pluginMatch)) return true;
                    if (o.getPluginProperties() != null && o.getPluginProperties().contains(pluginMatch)) return true;
                }
            }
        }
        return false;
    }

    /**
     * Creates a detached copy of AppDefinition for plugin matching.
     * When a Hibernate collection is stale (ObjectNotFoundException), loads JSON
     * files from the working directory as fallback. The returned object is not
     * managed by Hibernate, so it is safe to modify without triggering DB writes.
     */
    private static AppDefinition copyAppDefForPluginMatch(AppDefinition appDef, File workingDir) {
        AppDefinition copy = new AppDefinition();
        copy.setAppId(appDef.getAppId());
        copy.setVersion(appDef.getVersion());

        // Each getter may return a Hibernate PersistentBag that is lazy-loaded.
        // The ObjectNotFoundException only occurs when the bag is iterated, not
        // when the getter is called. Force materialization with new ArrayList<>()
        // so staleness is detected here and not in the plugin-matching loop.
        try {
            Collection<FormDefinition> forms = appDef.getFormDefinitionList();
            copy.setFormDefinitionList(forms != null ? new ArrayList<>(forms) : null);
        } catch (org.hibernate.ObjectNotFoundException e) {
            LogUtil.debug(AppDevUtil.class.getName(), "Stale form cache, loading from files: " + e.getMessage());
            copy.setFormDefinitionList(workingDir != null ? loadJsonAsDefinitions(new File(workingDir, "forms"), FormDefinition.class) : null);
        }
        try {
            Collection<DatalistDefinition> lists = appDef.getDatalistDefinitionList();
            copy.setDatalistDefinitionList(lists != null ? new ArrayList<>(lists) : null);
        } catch (org.hibernate.ObjectNotFoundException e) {
            LogUtil.debug(AppDevUtil.class.getName(), "Stale datalist cache, loading from files: " + e.getMessage());
            copy.setDatalistDefinitionList(workingDir != null ? loadJsonAsDefinitions(new File(workingDir, "lists"), DatalistDefinition.class) : null);
        }
        try {
            Collection<UserviewDefinition> views = appDef.getUserviewDefinitionList();
            copy.setUserviewDefinitionList(views != null ? new ArrayList<>(views) : null);
        } catch (org.hibernate.ObjectNotFoundException e) {
            LogUtil.debug(AppDevUtil.class.getName(), "Stale userview cache, loading from files: " + e.getMessage());
            copy.setUserviewDefinitionList(workingDir != null ? loadJsonAsDefinitions(new File(workingDir, "userviews"), UserviewDefinition.class) : null);
        }
        try {
            Collection<BuilderDefinition> builders = appDef.getBuilderDefinitionList();
            copy.setBuilderDefinitionList(builders != null ? new ArrayList<>(builders) : null);
        } catch (org.hibernate.ObjectNotFoundException e) {
            LogUtil.debug(AppDevUtil.class.getName(), "Stale builder cache, loading from files: " + e.getMessage());
            copy.setBuilderDefinitionList(workingDir != null ? loadJsonAsDefinitions(new File(workingDir, "builder"), BuilderDefinition.class) : null);
        }
        try {
            Collection<PackageDefinition> pkgs = appDef.getPackageDefinitionList();
            copy.setPackageDefinitionList(pkgs != null ? new ArrayList<>(pkgs) : null);
        } catch (org.hibernate.ObjectNotFoundException e) {
            LogUtil.debug(AppDevUtil.class.getName(), "Stale package cache: " + e.getMessage());
            copy.setPackageDefinitionList(null);
        }

        return copy;
    }

    /**
     * Reads all .json files from a directory (and subdirectories) and returns
     * lightweight definition objects with only the json field populated.
     */
    private static <T> Collection<T> loadJsonAsDefinitions(File dir, Class<T> defClass) {
        if (dir == null || !dir.isDirectory()) return Collections.emptyList();
        List<T> result = new ArrayList<>();
        loadJsonAsDefinitionsRecursive(dir, defClass, result);
        return result;
    }

    private static <T> void loadJsonAsDefinitionsRecursive(File dir, Class<T> defClass, List<T> result) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (Files.isSymbolicLink(f.toPath())) {
                continue;
            } else if (f.isDirectory()) {
                loadJsonAsDefinitionsRecursive(f, defClass, result);
            } else if (f.getName().endsWith(".json")) {
                try {
                    String content = FileUtils.readFileToString(f, "UTF-8");
                    T def = defClass.getDeclaredConstructor().newInstance();
                    if (def instanceof FormDefinition) {
                        ((FormDefinition) def).setJson(content);
                    } else if (def instanceof DatalistDefinition) {
                        ((DatalistDefinition) def).setJson(content);
                    } else if (def instanceof UserviewDefinition) {
                        ((UserviewDefinition) def).setJson(content);
                    } else if (def instanceof BuilderDefinition) {
                        ((BuilderDefinition) def).setJson(content);
                    }
                    result.add(def);
                } catch (IOException ex) {
                    LogUtil.debug(AppDevUtil.class.getName(), "Error reading " + f.getAbsolutePath() + ": " + ex.getMessage());
                } catch (ReflectiveOperationException ex) {
                    LogUtil.debug(AppDevUtil.class.getName(), "Error creating " + defClass.getName() + ": " + ex.getMessage());
                }
            }
        }
    }

    /**
     * Gets the latest Git commit message of the directory with git
     * @param dir the directory of the git
     * @return the latest git commit message
     */
    public static String getLatestCommitMessage(File dir) {
        try (Git git = Git.open(dir)){
            Iterable<RevCommit> log = git.log().setMaxCount(1).call();
            RevCommit commit = log.iterator().next();
            return commit == null ? null : commit.getFullMessage();
        } catch (IOException | NoSuchElementException | GitAPIException e) {
            return null;
        }
    }

    /**
     * Determine whether the version is deleted via latest Git commit message.
     * @param dir the directory of the app version that contains git
     * @return {@code true} if the latest commit message shows deleted; {@code false} otherwise
     */
    public static boolean isGitVersionDeleted(File dir) {
        String message = getLatestCommitMessage(dir);
        if (message == null) {
            return false;
        }
        // Refer to AppDefinitionDaoImpl.delete(AppDefinition)
        return message.startsWith("Delete app version");
    }
    
    /**
     * Synchronizes local plugin directory with the active system plugins. 
     * * @param appDef The application definition used to resolve the project's working directory 
     * and identify which specific plugins are actively used by the app.
     */
    private static void syncLatestPlugins(AppDefinition appDef) {
        // Lock locally to prevent concurrent syncs of the same app on this node.
        // Cross-node safety for shared workflow home is handled by the ATOMIC_MOVE 
        // inside the internal sync routine.
        Object lock = COPY_LOCKS.computeIfAbsent(getAppCacheKey(appDef), k -> new Object());
        synchronized (lock) {
            syncLatestPluginsInternal(appDef);
        }
    }

    private static void syncLatestPluginsInternal(AppDefinition appDef) {
        boolean hasChanges = false;

        try {
            String baseDir = AppDevUtil.getAppDevBaseDirectory();
            String projectDirName = getAppGitDirectory(appDef);
            File targetDir = new File(baseDir + File.separator + projectDirName, "plugins");

            if (!targetDir.exists()) return;

            Set<String> activePluginPaths = getActivePluginPathsUsedByApp(appDef, null);
            File[] oldJars = targetDir.listFiles((dir, name) -> name.toLowerCase().endsWith(".jar"));

            // Index existing jars by Bundle-SymbolicName once so we don't re-read every manifest per active plugin
            Map<String, List<File>> oldJarsBySymbolicName = new HashMap<>();
            if (oldJars != null) {
                for (File oldJar : oldJars) {
                    String id = getPluginSymbolicName(oldJar);
                    if (id != null) {
                        oldJarsBySymbolicName.computeIfAbsent(id, k -> new ArrayList<>()).add(oldJar);
                    }
                }
            }

            for (String path : activePluginPaths) {
                // Try/catch is scoped per-plugin so a single failure (e.g., a concurrent write) 
                // doesn't abort the entire loop. This guarantees cache invalidation runs below, 
                // preventing syncAppPlugins() from falsely returning early and leaving stale jars (#1937).
                try {
                    File activeSysJar = new File(path);
                    File localJar = new File(targetDir, activeSysJar.getName());
                    String activeId = getPluginSymbolicName(activeSysJar);

                    // Remove outdated versions (same symbolic name, different filename) of this plugin
                    if (activeId != null) {
                        List<File> matchedOldJars = oldJarsBySymbolicName.get(activeId);
                        if (matchedOldJars != null) {
                            for (File oldJar : matchedOldJars) {
                                // skip current version and any already deleted
                                if (oldJar.getName().equals(activeSysJar.getName()) || !oldJar.exists()) continue;
                                Files.deleteIfExists(oldJar.toPath());
                                hasChanges = true;
                                LogUtil.info(AppDevUtil.class.getName(), "Cleaned outdated " + oldJar.getName() + " plugin");
                            }
                        }
                    }

                    // Copy if the active version is missing or its content differs (e.g. same-filename in-place update).
                    // Uses the same content check as AppDefinitionDaoImpl.syncPlugins so the sync won't re-upload a stale jar.
                    if (!localJar.exists() || !FileUtils.contentEquals(activeSysJar, localJar)) {
                        // Stage to a .tmp file to hide it from .jar filters and fingerprint checks.
                        // Then publish via atomic rename so concurrent readers (other nodes/threads) 
                        // never accidentally read or upload a partially written, truncated jar.
                        File tmpJar = new File(targetDir,
                                localJar.getName() + "." + UUID.randomUUID() + ".tmp");
                        try {
                            FileUtils.copyFile(activeSysJar, tmpJar);
                            Files.move(tmpJar.toPath(), localJar.toPath(),
                                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                            hasChanges = true;
                            LogUtil.info(AppDevUtil.class.getName(), "Synced " + activeSysJar.getName() + " plugin");
                        } finally {
                            Files.deleteIfExists(tmpJar.toPath());
                        }
                    }
                } catch (Exception e) {
                    LogUtil.warn(AppDevUtil.class.getName(),
                            "Failed to sync plugin " + path + " for " + appDef.getAppId()
                            + " - " + e.getMessage());
                }
            }

            // No git staging here: this method fixes the canonical project dir so the subsequent
            // syncAppDefinition() -> syncPlugins() won't re-upload a stale jar to the platform.
            // Committing is handled by the existing end-of-request pipeline: syncAppDefinition() ->
            // saveOrUpdate() -> dirSyncAppPlugins() flags the request-scoped GitCommitHelper, and
            // GitCommitHelper.commit() -> syncAppPlugins() rebuilds and commits the plugins folder
            // from the (now-correct) platform jars. Invalidate the fingerprint cache so that commit
            // is not skipped when the platform jars themselves are unchanged (e.g. stale jar arrived
            // via a remote git push).
            if (hasChanges) {
                pluginFingerprintCache.remove(getAppCacheKey(appDef));

                // Absorb the jar changes just written here into the isAppModified() snapshot so the
                // next sync pass does not misread them as an external change and trigger a redundant sync.
                snapshotAppFileState(appDef);
            }

        } catch (Exception e) {
            LogUtil.error(AppDevUtil.class.getName(), e, "Failed to sync latest plugins");
        }
    }

    private static String getPluginSymbolicName(File jarFile) {
        try (JarFile jar = new JarFile(jarFile)) {
            Manifest manifest = jar.getManifest();
            if (manifest != null) {
                Attributes attributes = manifest.getMainAttributes();
                return attributes.getValue("Bundle-SymbolicName");
            }
        } catch (Exception e) {
            // ignore
        }
        return null;
    }
    
    /**
     * Helper method to identify all active OSGi plugins utilized by a specific AppDefinition.
     * @return A Set of absolute file paths to the matched active plugin .jar files.
     */
    private static Set<String> getActivePluginPathsUsedByApp(AppDefinition appDef, File workingDir) {
        // Use TreeSet for deterministic iteration order. This ensures consistent 
        // resolution across JVM runs if multiple active plugins share the same filename.        
        Set<String> matchedPaths = new TreeSet<>();
        PluginManager pluginManager = (PluginManager) AppUtil.getApplicationContext().getBean("pluginManager");
        Collection<Plugin> pluginList = pluginManager.listOsgiPlugin(null);
        
        AppDefinition appDefCopy = copyAppDefForPluginMatch(appDef, workingDir);
        
        for (Plugin plugin : pluginList) {
            String pluginClassName = ClassUtils.getUserClass(plugin).getName();
            String pluginMatch = (plugin instanceof DefaultHashVariablePlugin) ? 
                "#" + ((HashVariablePlugin) plugin).getPrefix() + "." : pluginClassName;
                
            if (appDefContainsPlugin(appDefCopy, pluginMatch)) {
                String path = pluginManager.getOsgiPluginPath(pluginClassName);
                if (path != null) {
                    matchedPaths.add(path);
                }
            }
        }
        return matchedPaths;
    }

    
    /**
     * Helper method to read and write file into a ZipOutputStream.
     */
    private static void writeZipEntry(ZipOutputStream zip, File file) throws IOException {
        if (file.canRead()) {
            try (FileInputStream fis = new FileInputStream(file)) {
                zip.putNextEntry(new ZipEntry(file.getName()));
                byte[] buffer = new byte[4092];
                int byteCount;
                while ((byteCount = fis.read(buffer)) != -1) {
                    zip.write(buffer, 0, byteCount);
                }
                zip.closeEntry();
            }
        }
    }
}
