package org.joget.commons.util;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FilenameFilter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;
import javax.cache.Cache;
import javax.cache.CacheManager;

public class DynamicDataSourceManager {

    public static final String DATASOURCE_FILE = "app_datasource.properties";
    public static final String FILE_PREFIX = "app_datasource-";
    public static final String FILE_EXTENSION = ".properties";
    public static final String FILE_PATH = SetupManager.getBaseSharedDirectory();
    public static final String CURRENT_PROFILE_KEY = "currentProfile";
    public static final String DEFAULT_PROFILE = "default";
    public static final String SECURE_VALUE = "****SECURE VALUE****";
    public static final String SECURE_FIELD = "workflowPassword";

    private static DatasourceProfilePropertyManager profilePropertyManager;
    private static Cache cache;

    // #2317: cacheManager.getCache(..) alone returns the raw JSR-107 provider object (e.g.
    // org.ehcache.jsr107.Eh107Cache), which is NOT an instance of net.sf.ehcache.Cache -- the
    // class MultiTenantPluginAspect's cache guards match by declaring type
    // (execution(* net.sf.ehcache.Cache.<method>(..))). Calling put/get/remove on the raw object
    // therefore never executes inside that guarded type at all, so isManagedCache(..) below is
    // never even reached: the whole tenant-isolation model for this cache (it holds every
    // tenant's live datasource Properties, credentials included) was silently unenforced on this
    // line. Wrapping in net.sf.ehcache.Cache -- Joget's own JSR-107 compatibility shim, the exact
    // same wrap org.joget.commons.util.EhCacheFactoryBean.getObject() already performs for every
    // other correctly-guarded platform cache -- makes the SAME field, with no other code change,
    // dispatch through that guarded type instead.
    public void setCacheManager(CacheManager cacheManager) {
        DynamicDataSourceManager.cache =
                new net.sf.ehcache.Cache(cacheManager.getCache("org.joget.cache.DATASOURCE_CACHE"));
    }

    /**
     * Lets multi-tenant security code (in the Cloud/Enterprise edition) recognize the live cache
     * backing this class without ever handing out a reference to it -- the cache is also reachable
     * as an ordinary Spring bean ({@code dynamicDataSourceManagerCache}), so mutating it directly
     * (e.g. {@code Cache.put(Element)}) achieves the same effect as calling {@link #setCacheManager}
     * without ever calling that guarded method at all. An identity check that never leaves this
     * class lets a guard recognize and block that direct mutation without exposing the cache
     * itself more broadly than it already is.
     * @param candidate the object to test
     * @return true if candidate is exactly this class's own managed cache
     */
    public static boolean isManagedCache(Object candidate) {
        return cache != null && cache == candidate;
    }

    /**
     * The property manager is initialized via spring injection.
     */
    public DynamicDataSourceManager(DatasourceProfilePropertyManager propertyManager) {
        DynamicDataSourceManager.profilePropertyManager = propertyManager;
    }
    
    public static boolean testConnection(String driver, String url, String user, String password) {
        Connection conn = null;
        try {
            Class.forName(driver);
            conn = DriverManager.getConnection(url, user, password);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try {
                if (conn != null) {
                    conn.close();
                }
            } catch (Exception e) {
                LogUtil.error(DynamicDataSourceManager.class.getName(), e, "");
            }
        }
    }
    
    public static String getCacheKey(String profile) {
        return "DATASOURCE-CACHE-" + profile;
    }

    public static Properties getProperties() {
        Properties properties = getPropertiesLive();
        // Defensive copy -- same reasoning as getProfileProperties() above: this method is also
        // on the security manager's restricted-class whitelist and returns the exact cached
        // instance, which would otherwise let any caller rewrite the current profile's own
        // datasource credentials/settings in place.
        Properties copy = new Properties();
        copy.putAll(properties);
        return copy;
    }

    // Package-private: the LIVE, cached Properties instance, with NO defensive copy, for internal
    // hot callers only (e.g. MultiTenantDataSource.findDataSource(), called on every JDBC
    // connection checkout). Callers MUST treat the returned instance as read-only (only ever call
    // getProperty(..) on it) -- it is the exact same object every future caller (including this
    // method's public, defensive-copying sibling) sees. Package visibility is a real trust
    // boundary here: JVM package-private access requires the SAME defining classloader, and an
    // OSGi-bundle-loaded class never shares a classloader with this class or its legitimate
    // internal callers (MultiTenantSecurityManager, MultiTenantDataSource), which all load under
    // the webapp's own classloader.
    static Properties getPropertiesLive() {
        return getPropertiesLive(getCurrentProfile());
    }

    // For a caller that has already resolved the profile (e.g. the Cloud datasource, which keys
    // its per-profile pools and locks on it), so it reads the properties of that exact profile:
    // resolving getCurrentProfile() again here could disagree with the caller and publish one
    // profile's properties under another profile's pool. A null profile reads
    // app_datasource-null.properties, the same as the no-arg overload.
    static Properties getPropertiesLive(String profile) {
        Properties properties = (Properties)cache.get(getCacheKey(profile));
        if (properties == null) {
            properties = profilePropertyManager.newInstance();
            FileInputStream fis = null;
            try {
                fis = new FileInputStream(new File(determineFilePath(profile)));
                properties.load(fis);

                cache.put(getCacheKey(profile), properties);
                LogUtil.debug(DynamicDataSourceManager.class.getName(), "Updated app_datasource-"+profile+".properties cache");
            } catch (FileNotFoundException e) {
            } catch (Exception e) {
                LogUtil.error(DynamicDataSourceManager.class.getName(), e, "");
            } finally {
                try {
                    if (fis != null) {
                        fis.close();
                    }
                } catch (Exception e) {
                    LogUtil.error(DynamicDataSourceManager.class.getName(), e, "");
                }
            }
        }
        return properties;
    }

    public static String getProperty(String key) {
        return getProperties().getProperty(key);
    }

    // Cached list of profile names, refreshed from disk. The name set changes only when a profile file
    // is added/removed under FILE_PATH, which bumps that directory's mtime. The cache {stamp,list} is one
    // volatile object so a concurrent refresh can never pair a stale list with a current stamp, and it is
    // trusted only while the directory mtime is unchanged AND has been stable for RACY_PROFILE_DIR_SLACK_MS
    // -- the git "racy mtime" rule: File.lastModified() is millisecond-truncated (coarser on some
    // filesystems), so a directory touched within the last tick could have had a second change in the same
    // tick; it is re-listed (never cached) until it settles. In steady state this is a single stat instead
    // of a listFiles() on the ownership check's hot read path (ManagedCacheRegistry.crossCheckProfileList,
    // per restricted fluCache/userview/formOptions read); a newly provisioned or removed sibling profile is
    // visible immediately (its dir change bumps the stamp -> miss -> re-list). The stat and listFiles run
    // in this method's own frame, which carries the bare-class file-permission whitelist entry, so a
    // restricted (BeanShell/OSGi) caller reaches it as before. A fresh copy is returned each call (callers
    // may mutate it); a null (IO error) is not cached. As a backstop against filesystems where the
    // directory mtime does not track adds/removes reliably (object-store FUSE mounts with a constant dir
    // mtime; a file server whose clock trails this JVM; an mtime that recurs after a clock step or an
    // archive restore), a cached snapshot is also trusted only for MAX_PROFILE_SNAPSHOT_AGE_NANOS -- a
    // monotonic System.nanoTime() age, immune to wall-clock steps -- so any such stale snapshot is bounded
    // to that age (then re-listed), never served for the JVM's lifetime.
    private static final long RACY_PROFILE_DIR_SLACK_MS = 2500L;
    private static final long MAX_PROFILE_SNAPSHOT_AGE_NANOS = 30_000_000_000L; // 30s
    private static final class ProfileListSnapshot {
        private final long dirStamp;
        private final long cachedAtNanos;
        private final List<String> list;
        private ProfileListSnapshot(long dirStamp, long cachedAtNanos, List<String> list) {
            this.dirStamp = dirStamp;
            this.cachedAtNanos = cachedAtNanos;
            this.list = list;
        }
    }
    private static volatile ProfileListSnapshot cachedProfileListSnapshot;
    // Bumped by every in-JVM membership change; a listing that started before the change must not
    // publish its (now stale) result, even on a filesystem whose directory mtime did not move.
    private static final java.util.concurrent.atomic.AtomicLong profileListGeneration = new java.util.concurrent.atomic.AtomicLong();

    public static List<String> getProfileList() {
        try {
            long dirStamp = new File(FILE_PATH).lastModified();
            boolean dirSettled = dirStamp != 0L && (System.currentTimeMillis() - dirStamp) > RACY_PROFILE_DIR_SLACK_MS;
            long generation = profileListGeneration.get();
            ProfileListSnapshot snap = cachedProfileListSnapshot;
            if (snap != null && dirSettled && snap.dirStamp == dirStamp
                    && (System.nanoTime() - snap.cachedAtNanos) < MAX_PROFILE_SNAPSHOT_AGE_NANOS) {
                return new ArrayList<String>(snap.list);
            }
            File[] fileList = new File(FILE_PATH).listFiles(new FilenameFilter() {

                public boolean accept(File dir, String name) {
                    if (name.startsWith(FILE_PREFIX) && name.endsWith(FILE_EXTENSION) && name.length() > (FILE_PREFIX.length() + FILE_EXTENSION.length())) {
                        return true;
                    } else {
                        return false;
                    }
                }
            });

            List<String> profileList = new ArrayList<String>();
            for (File file : fileList) {
                String fileName = file.getName();
                String profileName = fileName.replace(FILE_PREFIX, "").replace(FILE_EXTENSION, "");
                profileList.add(profileName);
            }
            // Only cache once the directory has settled; a racy (recently-touched) directory is served
            // fresh and left uncached, so a second change in the same mtime tick is never frozen in.
            cachedProfileListSnapshot = (dirSettled && generation == profileListGeneration.get())
                    ? new ProfileListSnapshot(dirStamp, System.nanoTime(), java.util.Collections.unmodifiableList(new ArrayList<String>(profileList)))
                    : null;
            return profileList;
        } catch (Exception e) {
            LogUtil.error(DynamicDataSourceManager.class.getName(), e, "");
        }
        return null;
    }

    // Test hook: drops the cached snapshot so a unit test that adds/removes profile files between cases
    // is never served a stale list. Not needed in production (a dir change bumps the mtime stamp).
    static void invalidateProfileListCacheForTest() {
        profileListGeneration.incrementAndGet();
        cachedProfileListSnapshot = null;
    }

    public static Properties getProfileProperties() {
        Properties properties = getProfilePropertiesLive();
        // Defensive copy: the cache holds this exact Properties instance across every future
        // call, including from OSGI/BeanShell code (this method is on the security manager's
        // own restricted-class whitelist, so it is reachable by design). Handing out
        // the live instance would let any caller permanently rewrite adminProfile/currentProfile/
        // the hostname routing table for every tenant by calling setProperty() on it directly --
        // no SecurityManager hook exists for a plain Properties mutation. The sanctioned update
        // path (changeProfile()/createDefaultProfile()) always loads its own fresh instance,
        // writes it to disk, then evicts this cache entry, so callers never need the live
        // instance to see an update -- the next call after eviction reloads from the file.
        Properties copy = new Properties();
        copy.putAll(properties);
        return copy;
    }

    // Package-private: the LIVE, cached Properties instance, with NO defensive copy, for internal
    // hot callers only. isAdminProfile() (called on every checkRead/checkPermission/checkExec, and
    // via BshReflectionGuardAspect on every method call inside every BeanShell script) and
    // getCurrentProfile() below both only ever read a single value via getProperty(..) -- copying
    // the entire hostname-to-profile routing table (one entry per tenant) on every call would be
    // pure waste for those callers. Same read-only contract and classloader-based trust boundary
    // as getPropertiesLive() above.
    static Properties getProfilePropertiesLive() {
        String filename = DynamicDataSourceManager.DATASOURCE_FILE;
        Properties properties = (Properties)cache.get(getCacheKey(filename));
        if (properties == null) {
            // not in cache, load from file
            properties = loadProfileProperties();

            // add into cache
            cache.put(getCacheKey(filename), properties);
            LogUtil.debug(DynamicDataSourceManager.class.getName(), "Updated app_datasource.properties cache");
        }
        return properties;
    }

    public static Properties loadProfileProperties() {
        Properties properties = profilePropertyManager.newInstance();
        FileInputStream fis = null;
        String defaultDataSourceFilename = determineDefaultDataSourceFilename();
        try {
            fis = new FileInputStream(new File(defaultDataSourceFilename));
            properties.load(fis);
        } catch (Exception e) {
            LogUtil.error(DynamicDataSourceManager.class.getName(), e, "");
        } finally {
            try {
                if (fis != null) {
                    fis.close();
                }
            } catch (Exception e) {
                LogUtil.error(DynamicDataSourceManager.class.getName(), e, "");
            }
        }
        return properties;
    }
    
    public static String getCurrentProfile() {
        // look for profile or hostname set by HostManager in thread
        String currentProfile = HostManager.getCurrentProfile();
        
        if (currentProfile == null || currentProfile.trim().length() == 0) {
            // Only ever reads a single value below via getProperty(..) -- the live, uncopied
            // instance is safe here since this is the same class that owns the cache.
            Properties properties = getProfilePropertiesLive();

            if (properties != null) {
                
                String hostname = HostManager.getCurrentHost();
                if (hostname != null && hostname.trim().length() > 0) {
                    currentProfile = properties.getProperty(hostname);
                }
                if (currentProfile == null || currentProfile.trim().length() == 0) {
                    // look for matching context path
                    String contextPath = HostManager.getContextPath();
                    if (contextPath != null && contextPath.trim().length() > 0) {
                        currentProfile = properties.getProperty(contextPath);
                    }
                }

                if (currentProfile == null || currentProfile.trim().length() == 0) {
                    // default profile
                    currentProfile = properties.getProperty(CURRENT_PROFILE_KEY);
                }

                // Memoize the resolved profile for the rest of this thread's life -- not a
                // scoped override with a matching resetProfile() call, so it must not claim
                // HostManager's one-shot "value to restore" slot (see
                // setCurrentProfileWithoutTracking's javadoc for why that would be unsafe).
                HostManager.setCurrentProfileWithoutTracking(currentProfile);
                return currentProfile;
            }
        } else {
            return currentProfile;
        }
        
        return null;
    }

    public static void changeProfile(String profileName) {
        Properties properties = new Properties();
        FileInputStream fis = null;
        FileOutputStream fos = null;
        String defaultDataSourceFilename = determineDefaultDataSourceFilename();
        try {
            profileName = SecurityUtil.validateStringInput(profileName);
            File datasourceFile = new File(defaultDataSourceFilename);
            if (!datasourceFile.exists()) {
                new File(FILE_PATH).mkdirs();
                datasourceFile.createNewFile();
            }
            fis = new FileInputStream(datasourceFile);
            properties.load(fis);
            properties.setProperty(CURRENT_PROFILE_KEY, profileName);

            fos = new FileOutputStream(datasourceFile);
            properties.store(fos, "");
            // Permanently changes the platform's configured default profile -- no matching
            // resetProfile() call of its own, so this must not claim HostManager's one-shot
            // "value to restore" slot either -- see setCurrentProfileWithoutTracking's javadoc.
            HostManager.setCurrentProfileWithoutTracking(profileName);
            
            String filename = DynamicDataSourceManager.DATASOURCE_FILE;
            cache.remove(getCacheKey(filename));
            LogUtil.debug(DynamicDataSourceManager.class.getName(), "Removed app_datasource.properties cache");
        } catch (Exception e) {
            LogUtil.error(DynamicDataSourceManager.class.getName(), e, "");
        } finally {
            try {
                if (fis != null) {
                    fis.close();
                }
            } catch (Exception e) {
                LogUtil.error(DynamicDataSourceManager.class.getName(), e, "");
            }
            try {
                if (fos != null) {
                    fos.close();
                }
            } catch (Exception e) {
                LogUtil.error(DynamicDataSourceManager.class.getName(), e, "");
            }
        }
    }
    
    public static void removeProfilesCache() {
        String filename = DynamicDataSourceManager.DATASOURCE_FILE;
        cache.remove(getCacheKey(filename));
        LogUtil.debug(DynamicDataSourceManager.class.getName(), "Removed app_datasource.properties cache");
    }

    public static boolean createProfile(String profileName) {
        try {
            profileName = SecurityUtil.validateStringInput(profileName);
            File file = new File(determineFilePath(profileName));
            if (file.exists()) {
                return false;
            }

            file.createNewFile();
            // This JVM just changed the membership: do not let a settled, still-fresh snapshot keep
            // answering with the old list (the directory mtime check covers other nodes).
            profileListGeneration.incrementAndGet();
            cachedProfileListSnapshot = null;
            return true;
        } catch (Exception e) {
            LogUtil.error(DynamicDataSourceManager.class.getName(), e, "");
        }
        return false;
    }

    public static boolean deleteProfile(String profileName) {
        try {
            profileName = SecurityUtil.validateStringInput(profileName);
            File file = new File(determineFilePath(profileName));
            file.delete();
            profileListGeneration.incrementAndGet();
            cachedProfileListSnapshot = null;
        } catch (Exception e) {
            LogUtil.error(DynamicDataSourceManager.class.getName(), e, "");
        }
        return false;
    }

    public static void writeProperty(String key, String value) {
        Properties properties = profilePropertyManager.newInstance();
        FileInputStream fis = null;
        FileOutputStream fos = null;
        try {
            String currentProfile = getCurrentProfile();
            fis = new FileInputStream(new File(determineFilePath(currentProfile)));
            properties.load(fis);
            properties.setProperty(key, value);

            fos = new FileOutputStream(new File(determineFilePath(currentProfile)));
            properties.store(fos, "");
            
            cache.remove(getCacheKey(currentProfile));
            LogUtil.debug(DynamicDataSourceManager.class.getName(), "Removed app_datasource-"+currentProfile+".properties cache");
        } catch (Exception e) {
            LogUtil.error(DynamicDataSourceManager.class.getName(), e, "");
        } finally {
            try {
                if (fis != null) {
                    fis.close();
                }
            } catch (Exception e) {
                LogUtil.error(DynamicDataSourceManager.class.getName(), e, "");
            }
            try {
                if (fos != null) {
                    fos.close();
                }
            } catch (Exception e) {
                LogUtil.error(DynamicDataSourceManager.class.getName(), e, "");
            }
        }
    }

    public static Set getPropertyKeySet() {
        Properties properties = getProperties();
        if (properties != null) {
            return properties.keySet();
        }
        return null;
    }

    /**
     * Encrypts the secure field of every datasource profile which is still stored as
     * plain text. Meant to be called once on system startup, so that a password which
     * was keyed in manually into app_datasource-&lt;profile&gt;.properties does not stay
     * as plain text on disk.
     *
     * Nothing is done when there is no data encryption implementation available, or when
     * the injected profile Properties implementation does not protect the field on write.
     */
    public static void encryptProfilePasswords() {
        if (SecurityUtil.getDataEncryption() == null) {
            //no data encryption implementation available
            return;
        }

        List<String> profileList = getProfileList();
        if (profileList == null) {
            return;
        }

        //a rewrite cut short, e.g. by the process being killed, leaves its temporary file behind
        //holding the profile as it was read, plain text password included, and nothing else ever
        //deletes it, so the ones left behind are deleted before any profile is encrypted, whether it
        //still needs encrypting or not. Each folder is listed once rather than once per profile, as
        //the shared directory can hold a profile for every tenant. Every one in the shared directory
        //is deleted, whether its profile is still there or not, as a profile can be deleted, e.g.
        //through another node, before the next startup. createProfileTempFile() names one after the
        //real file of its profile, with only digits before .tmp, so a profile linked to a file kept
        //elsewhere has the ones beside that file deleted too. The real file of a profile can itself
        //be named like one left behind, e.g. a profile linked to db7.tmp beside another linked to
        //db, so the real file of every profile is kept, as is anything that is not a regular file.
        Path sharedDirectory = new File(FILE_PATH).toPath();
        try {
            sharedDirectory = sharedDirectory.toRealPath();
        } catch (IOException e) {
            //listing it below reports the same failure
        }
        final Map<Path, List<String>> tempFilePrefixes = new LinkedHashMap<Path, List<String>>();
        tempFilePrefixes.put(sharedDirectory, new ArrayList<String>());
        final Set<Path> profileFiles = new HashSet<Path>();
        for (String profileName : profileList) {
            try {
                Path path = new File(determineFilePath(SecurityUtil.validateStringInput(profileName))).toPath().toRealPath();
                profileFiles.add(path);
                String name = path.getFileName().toString();
                if (!path.getParent().equals(sharedDirectory) || !name.startsWith(FILE_PREFIX) || !name.endsWith(FILE_EXTENSION)) {
                    List<String> prefixes = tempFilePrefixes.get(path.getParent());
                    if (prefixes == null) {
                        prefixes = new ArrayList<String>();
                        tempFilePrefixes.put(path.getParent(), prefixes);
                    }
                    prefixes.add(name);
                }
            } catch (Exception e) {
                //encrypting the profile below reports why it cannot be reached
            }
        }
        final Path sharedTempFileDirectory = sharedDirectory;
        final Pattern sharedTempFileName = Pattern.compile(Pattern.quote(FILE_PREFIX) + ".+" + Pattern.quote(FILE_EXTENSION) + "\\d+\\.tmp");
        final Pattern tempFileSuffix = Pattern.compile("\\d+\\.tmp");
        for (final Map.Entry<Path, List<String>> directory : tempFilePrefixes.entrySet()) {
            DirectoryStream.Filter<Path> leftOverFilter = new DirectoryStream.Filter<Path>() {
                public boolean accept(Path entry) {
                    String name = entry.getFileName().toString();
                    boolean leftOver = directory.getKey().equals(sharedTempFileDirectory) && sharedTempFileName.matcher(name).matches();
                    for (String prefix : directory.getValue()) {
                        //the profile's own file can end in .tmp too, so only what comes after the
                        //whole of its name is looked at
                        if (!leftOver && name.startsWith(prefix) && tempFileSuffix.matcher(name.substring(prefix.length())).matches()) {
                            leftOver = true;
                        }
                    }
                    return leftOver && !profileFiles.contains(entry) && Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS);
                }
            };
            try (DirectoryStream<Path> leftOvers = Files.newDirectoryStream(directory.getKey(), leftOverFilter)) {
                for (Path leftOver : leftOvers) {
                    try {
                        if (Files.deleteIfExists(leftOver)) {
                            LogUtil.info(DynamicDataSourceManager.class.getName(), "Deleted " + leftOver + ", a temporary file left behind by an earlier startup that was cut short");
                        }
                    } catch (IOException e) {
                        LogUtil.warn(DynamicDataSourceManager.class.getName(), "Unable to delete " + leftOver + ", which can still hold a plain text " + SECURE_FIELD + ", delete it: " + e.toString());
                    }
                }
            } catch (IOException | RuntimeException e) {
                //the profiles can still be encrypted without knowing what else is beside them
                LogUtil.warn(DynamicDataSourceManager.class.getName(), "Unable to look for temporary files left behind in " + directory.getKey() + ", which can still hold a plain text " + SECURE_FIELD + ": " + e.toString());
            }
        }

        for (String profileName : profileList) {
            encryptProfilePasswordOnStartup(profileName);
        }
    }

    /**
     * Encrypts the secure field of a single datasource profile on startup, and reports the outcome.
     *
     * The profile cached for it is evicted only after the file is already rewritten, so a cache
     * that cannot be evicted, e.g. one that is already closed because the application context
     * failed to start on a wrong password, is never reported as the encryption having failed.
     *
     * @param profileName
     * @return true when the file was rewritten
     */
    static boolean encryptProfilePasswordOnStartup(String profileName) {
        try {
            if (!encryptProfilePassword(profileName)) {
                return false;
            }
        } catch (Throwable e) {
            //the plain text value is still usable, so never stop the system from starting up, nor the
            //profiles after this one from being encrypted, whatever went wrong, an error included
            LogUtil.warn(DynamicDataSourceManager.class.getName(), "Unable to encrypt " + SECURE_FIELD + " in " + FILE_PREFIX + profileName + FILE_EXTENSION + ": " + e.toString());
            return false;
        }

        LogUtil.info(DynamicDataSourceManager.class.getName(), "Encrypted " + SECURE_FIELD + " in " + FILE_PREFIX + profileName + FILE_EXTENSION);

        try {
            if (cache != null) {
                cache.remove(getCacheKey(profileName));
            }
        } catch (Throwable e) {
            //a cache that cannot be used holds nothing to read the profile back from either, and the
            //profile it would hold still reads back as the same password
            LogUtil.debug(DynamicDataSourceManager.class.getName(), "Unable to evict " + FILE_PREFIX + profileName + FILE_EXTENSION + " from the cache: " + e.toString());
        }
        return true;
    }

    /**
     * Rewrites a datasource profile file with its secure field encrypted, when that field
     * is currently stored as plain text. The file is replaced only after the new content is
     * verified to be both encrypted and readable, so a failure never leaves an unusable
     * profile behind.
     *
     * The file is rewritten through the same single Properties#store every other write to a
     * profile goes through, so the comments and the key order in it are lost exactly the way
     * they are lost when the profile is saved from the UI.
     *
     * The profile is shared with every other node, and is written to without a lock by
     * writeProperty(), so it can be written to while it is being encrypted here. The rewrite is
     * therefore abandoned unless the file still holds the bytes it was first read as, so that
     * encrypting a password on startup, which nobody asked for, does not undo a write somebody did
     * ask for. The next startup encrypts the profile instead. Without a lock this narrows the
     * window rather than closing it: a write landing between that check and the move is still lost.
     *
     * A profile that is a symbolic link is rewritten where it links to. A profile that has a second
     * hard link, or that would change who can reach it on being replaced, is left as it is, as
     * replacing it would leave the other link holding on to the plain text profile, or lock
     * somebody who could reach the profile out of it. So is a profile this process is not allowed
     * to write to, which somebody made read-only on purpose.
     *
     * A rewrite cut short, e.g. by the process being killed, leaves its temporary file behind
     * holding the profile as it was read, plain text password included, which
     * encryptProfilePasswords() deletes on the next startup, before any profile is encrypted.
     * A node starting up at the same moment as another can delete the temporary file of a rewrite
     * still running there. Deleted before the profile is copied into it, it is simply created again
     * by the copy, access rights and all. Deleted after that, it is not created again, so the rewrite
     * fails without touching the profile, with a NoSuchFileException, or an AccessDeniedException
     * where a deleted file lingers until every handle to it is closed, e.g. on a Windows share, and
     * the profile is encrypted on the next startup instead.
     *
     * Package private, like the helpers below it, as this class is trusted to read and write files
     * on behalf of its callers, and none of these are meant to be reached from a subclass.
     *
     * @param profileName
     * @return true when the file was rewritten
     */
    static boolean encryptProfilePassword(String profileName) throws IOException {
        profileName = SecurityUtil.validateStringInput(profileName);

        //a profile can be a link to a file kept elsewhere, e.g. by configuration management, so the
        //file it links to is the one rewritten, rather than the link being replaced by a copy of it
        Path path = new File(determineFilePath(profileName)).toPath().toRealPath();
        File file = path.toFile();

        //the profile as it is read here is the only profile this rewrite is valid for, so everything
        //below is built from these bytes rather than from the file read again
        byte[] original = Files.readAllBytes(path);
        Properties storedAsIs = new Properties();
        try (InputStream is = new ByteArrayInputStream(original)) {
            storedAsIs.load(is);
        }
        String storedValue = storedAsIs.getProperty(SECURE_FIELD);

        if (storedValue == null || storedValue.isEmpty() || SecurityUtil.hasSecurityEnvelope(storedValue)) {
            //nothing to protect, or already encrypted
            return false;
        }

        //the injected Properties implementation is the one that decides how the field is protected
        Properties properties = profilePropertyManager.newInstance();
        try (InputStream is = new ByteArrayInputStream(original)) {
            properties.load(is);
        }

        //storing a profile is allowed to change it in place, so hold on to what it read back as
        //before that happens, as that is what the rewritten file has to read back as too
        Properties expected = new Properties();
        expected.putAll(properties);

        //the injected implementation protects the field while storing it, so it is stored exactly
        //once, the same way saving the profile stores it, and the bytes it stored are the bytes
        //the rewrite is built from. Storing it here rather than straight to the temporary file
        //keeps a profile this implementation does not protect from ever reaching the disk as
        //plain text under a second name.
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        properties.store(buffer, "");
        byte[] stored = buffer.toByteArray();

        Properties storedProfile = new Properties();
        try (InputStream is = new ByteArrayInputStream(stored)) {
            storedProfile.load(is);
        }
        String protectedValue = storedProfile.getProperty(SECURE_FIELD);
        if (!SecurityUtil.hasSecurityEnvelope(protectedValue)) {
            //implementation does not protect this field, leave the file untouched
            return false;
        }
        if (protectedValue.equals(SecurityUtil.ENVELOPE + storedValue + SecurityUtil.ENVELOPE)) {
            //a data encryption implementation without a key hands the value back as it was, which
            //would then be stored as plain text inside an envelope and never be encrypted again
            LogUtil.warn(DynamicDataSourceManager.class.getName(), "Unable to encrypt " + SECURE_FIELD + " in " + FILE_PREFIX + profileName + FILE_EXTENSION + ": the data encryption implementation left it as plain text, check that it is configured with a key");
            return false;
        }

        //a profile made read-only is left alone before it is ever copied, as its copy would be
        //read-only too, could not be overwritten, and on Windows could not even be deleted again,
        //leaving the plain text profile on disk under a second name
        if (!Files.isWritable(path)) {
            //the account is named the way the file system names the owner of a file it creates, as
            //every other reason names it, since the name this process was started under can be a
            //bare user name, or ? for an account missing from the system's list of users. An empty
            //file is created for that, as one created by this process is the only file known to be
            //owned by it, and it is deleted again straight away. Where that cannot be done, e.g. in
            //a folder this process cannot write to, Linux still shows the account through the
            //owner of the folder it keeps for this process, without anything having to be written.
            String account = System.getProperty("user.name");
            UserPrincipal self = null;
            boolean folderWritable = false;
            try {
                Path probe = Files.createTempFile(path.getParent(), file.getName(), ".tmp");
                folderWritable = true;
                try {
                    self = Files.getOwner(probe);
                } finally {
                    Files.deleteIfExists(probe);
                }
            } catch (IOException | RuntimeException e) {
                //a folder this process cannot create a file in, which is reported below
            }
            if (self == null) {
                try {
                    Path process = Paths.get("/proc/self");
                    if (Files.isDirectory(process)) {
                        self = Files.getOwner(process);
                    }
                } catch (IOException | RuntimeException e) {
                    //not Linux, so the name it was started under is all there is
                }
            }
            if (self != null) {
                account = self.getName();
            }

            //read whether or not the account could be, as it decides what has to change
            boolean posix = Files.getFileAttributeView(path, PosixFileAttributeView.class) != null;
            UserPrincipal owner = null;
            boolean readOnlyFileSystem = false;
            try {
                if (posix) {
                    owner = Files.getOwner(path);
                }
            } catch (IOException | RuntimeException e) {
                //named as read-only below
            }
            try {
                readOnlyFileSystem = Files.getFileStore(path).isReadOnly();
            } catch (IOException | RuntimeException e) {
                //named as read-only below
            }

            String reason;
            if (readOnlyFileSystem) {
                //no owner or permission can be changed there, so none is named
                reason = "it is on a read-only file system, leaving it as it is. Keep it on a file system " + account + " can write to, to have it encrypted";
            } else {
                String remedy;
                if (owner != null && self != null && !owner.equals(self)) {
                    //making it writable for an account that does not own it, e.g. for every account,
                    //would still leave it to be refused for its owner below, after widening who can
                    //change the plain text profile, so the owner is named as what to change, and the
                    //group with it, as the group is refused next for the same reason
                    reason = "it is owned by " + owner.getName() + " rather than by " + account + ", which runs this";
                    remedy = "Make " + account + " its owner, give it a group " + account + " is a member of, and make it writable for " + account;
                } else {
                    reason = "it is read-only for " + account + ", which runs this";
                    remedy = "Make it writable for " + account;
                }
                if (!folderWritable) {
                    //the copy that replaces it is created in the same folder, so making the profile
                    //writable alone would only have it refused there on the next startup
                    reason += ", and " + account + " cannot create files in the folder it is in";
                    remedy += ", and let " + account + " create files in " + path.getParent();
                }
                reason += ", leaving it as it is. " + remedy + " to have it encrypted";
                if (posix) {
                    //a single file mounted read-only, or one marked immutable, reads as read-only
                    //without its file system reading as read-only
                    reason += ". A profile mounted read-only, or marked immutable, cannot be encrypted where it is";
                }
            }
            LogUtil.warn(DynamicDataSourceManager.class.getName(), "Unable to encrypt " + SECURE_FIELD + " in " + FILE_PREFIX + profileName + FILE_EXTENSION + ": " + reason);
            return false;
        }

        Path tempFile = createProfileTempFile(file);
        try {
            //the temporary file starts out as a copy of the profile, so it is overwritten before
            //anything else is done with it. It is not created again here, as one deleted after the
            //copy, e.g. by another node deleting the ones left behind, would come back without the
            //access rights copied over from the profile
            Files.write(tempFile, stored, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);

            String notReplaceable = getReasonNotReplaceable(path, tempFile);
            if (notReplaceable != null) {
                LogUtil.warn(DynamicDataSourceManager.class.getName(), "Unable to encrypt " + SECURE_FIELD + " in " + FILE_PREFIX + profileName + FILE_EXTENSION + ": " + notReplaceable);
                return false;
            }

            //forced to disk before the move, as on a file system that does not order the two a crash
            //right after the move can otherwise leave the profile empty
            try (FileChannel channel = FileChannel.open(tempFile, StandardOpenOption.WRITE)) {
                channel.force(true);
            }

            Properties verification = profilePropertyManager.newInstance();
            try (InputStream is = Files.newInputStream(tempFile)) {
                verification.load(is);
            }
            verifyProfile(expected, verification);

            if (!isProfileUnchanged(file, original)) {
                LogUtil.warn(DynamicDataSourceManager.class.getName(), FILE_PREFIX + profileName + FILE_EXTENSION + " was written to while its " + SECURE_FIELD + " was being encrypted, leaving it as it was written");
                return false;
            }

            //only an atomic move replaces the profile without a reader ever seeing it missing or
            //half written, so a file system unable to do one is left to the next startup rather
            //than replaced through a move that is not one
            Files.move(tempFile, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } finally {
            try {
                Files.deleteIfExists(tempFile);
            } catch (Exception e) {
                //the temp file is already unused at this point and must never mask the outcome of
                //the encryption itself, but it can still hold the profile as it was read, plain
                //text password included, so whoever looks after the profile has to be told
                LogUtil.warn(DynamicDataSourceManager.class.getName(), "Unable to delete " + tempFile + ", which can still hold the plain text " + SECURE_FIELD + " of " + FILE_PREFIX + profileName + FILE_EXTENSION + ", delete it: " + e.toString());
            }
        }
    }

    /**
     * Checks that a rewritten profile still reads back as the profile it was built from, so that
     * the encryption can never replace a usable file with a damaged one. The rewritten profile is
     * allowed to hold keys of its own on top of those, as an implementation may need them in
     * order to read the profile back.
     *
     * @param expected the profile as it read back before it was stored
     * @param rewritten the profile as it reads back from the rewritten file
     */
    static void verifyProfile(Properties expected, Properties rewritten) throws IOException {
        for (String key : expected.stringPropertyNames()) {
            if (!expected.getProperty(key).equals(rewritten.getProperty(key))) {
                throw new IOException("rewritten profile does not read back as the original profile at " + key);
            }
        }
    }

    /**
     * Checks that a profile file still holds exactly the bytes it was first read as, so that a
     * rewrite built from those bytes is only moved into place while it is still the profile being
     * rewritten. A write that leaves the file holding those same bytes leaves nothing for the
     * rewrite to undo, as the rewrite is built from the bytes themselves.
     *
     * A profile that cannot be read is never reported as unchanged, as a rewrite must only be
     * moved into place on what this was able to confirm.
     *
     * @param file
     * @param original the bytes the file was first read as
     * @return
     */
    static boolean isProfileUnchanged(File file, byte[] original) {
        try {
            return Arrays.equals(original, Files.readAllBytes(file.toPath()));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Gives the reason a profile cannot be replaced by the temporary file beside it without
     * somebody losing track of the profile, or null when it can be. Saving a profile from the UI
     * writes to the file in place, which keeps all of these. The temporary file is a copy of the
     * profile, which carries over only what the platform lets this process carry over, so the copy
     * is checked against the profile here:
     *
     * - a second hard link to the profile goes on holding the plain text profile
     * - on a file system with posix ownership, the owner is only carried over when this process
     *   is allowed to change it, and the group only when this process is a member of it, so the
     *   owner of the profile, or a second service account sharing it through its group, could
     *   lose access to it
     * - on a file system with access control lists, the list is only carried over when this
     *   process is allowed to set the owner as well, so an account it grants access to could lose
     *   access to the profile. The owner itself is not compared there, as it is the list that
     *   decides who can reach the profile. The list read back has no flag telling an inherited
     *   entry from one of its own, nor whether the profile blocks inheritance, so a profile that
     *   blocks inheritance while holding exactly the entries it would inherit is replaced by one
     *   that inherits them. Who can reach it stays the same, but a later change to the folder
     *   reaches it too.
     *
     * The reason ends with what would let the profile be replaced, as nothing else tells whoever
     * looks after the profile why it stays as plain text on every startup.
     *
     * @param path the profile, with any symbolic link already resolved
     * @param tempFile the temporary file that would replace it
     * @return
     */
    static String getReasonNotReplaceable(Path path, Path tempFile) throws IOException {
        try {
            Object links = Files.getAttribute(path, "unix:nlink");
            if (links instanceof Integer && (Integer) links > 1) {
                return "it has another hard link, which would go on holding the plain text password, leaving it as it is. Remove the other link to it to have it encrypted";
            }
        } catch (UnsupportedOperationException | IllegalArgumentException e) {
            //file system does not report the number of links
        }

        PosixFileAttributeView posixView = Files.getFileAttributeView(path, PosixFileAttributeView.class);
        if (posixView != null) {
            PosixFileAttributes profile = posixView.readAttributes();
            PosixFileAttributes replacement = Files.readAttributes(tempFile, PosixFileAttributes.class);
            String account = replacement.owner().getName();
            if (!profile.owner().equals(replacement.owner())) {
                return "it is owned by " + profile.owner().getName() + " rather than by " + account + ", which runs this, leaving it as it is. Make " + account + " its owner, and give it a group " + account + " is a member of, to have it encrypted";
            }
            if (!profile.group().equals(replacement.group())) {
                return "its group " + profile.group().getName() + " cannot be carried over by " + account + ", which runs this, leaving it as it is. Make " + account + " a member of " + profile.group().getName() + ", or change its group to one " + account + " is a member of, to have it encrypted";
            }
            if (!profile.permissions().equals(replacement.permissions())) {
                return "its permissions " + PosixFilePermissions.toString(profile.permissions()) + " cannot be carried over by " + account + ", which runs this, leaving it as it is. Keep it on a file system that lets " + account + " set the permissions of a file it owns to have it encrypted";
            }
        }

        AclFileAttributeView aclView = Files.getFileAttributeView(path, AclFileAttributeView.class);
        if (aclView != null) {
            AclFileAttributeView replacement = Files.getFileAttributeView(tempFile, AclFileAttributeView.class);
            if (!aclView.getAcl().equals(replacement.getAcl())) {
                //the platform sets the owner and the list together, so the list is only carried
                //over when this process is allowed to set the owner of the copy to that of the profile
                String account = replacement.getOwner().getName();
                return "its access control list cannot be carried over by " + account + ", which runs this, leaving it as it is. Give " + account + " Full control of the folder it is in, inheritable to files, and, unless " + account + " already owns it, make " + account + " its owner (icacls /setowner, as an administrator), to have it encrypted";
            }
        }
        return null;
    }

    /**
     * Creates a temporary file beside a profile file as a copy of it, so that it starts out with
     * whatever decides who can reach the profile: its owner and group, its file permissions and
     * its access control list, each carried over by the platform the way the platform keeps them.
     * Whatever this process is not allowed to carry over is left out of the copy without failing
     * it, which is what getReasonNotReplaceable() is there to catch.
     *
     * The copy holds the profile as it was read, still in plain text, so it has to be overwritten
     * straight away. Until it is, it can be reached by exactly whoever can reach the profile.
     *
     * The .tmp suffix keeps the temporary file out of getProfileList(), and the digits before it
     * are what encryptProfilePasswords() tells one left behind apart from any other file by.
     *
     * @param file
     * @return
     */
    static Path createProfileTempFile(File file) throws IOException {
        Path path = file.toPath();
        Path tempFile = Files.createTempFile(path.getParent(), file.getName(), ".tmp");
        try {
            Files.copy(path, tempFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(tempFile);
            throw e;
        }
        return tempFile;
    }

    protected static String determineFilePath(String currentProfile) {
        if (!FILE_PATH.endsWith(File.separator)) {
            return FILE_PATH + File.separator + FILE_PREFIX + currentProfile + FILE_EXTENSION;
        } else {
            return FILE_PATH + FILE_PREFIX + currentProfile + FILE_EXTENSION;
        }
    }

    protected static String determineDefaultDataSourceFilename() {
        if (!FILE_PATH.endsWith(File.separator)) {
            return FILE_PATH + File.separator + DATASOURCE_FILE;
        } else {
            return FILE_PATH + DATASOURCE_FILE;
        }
    }

    protected static void createDefaultProfile() {
        Properties properties = new Properties();
        FileOutputStream fos = null;
        String defaultDataSourceFilename = determineDefaultDataSourceFilename();
        try {
            //create datasource properties file
            File file = new File(defaultDataSourceFilename);
            new File(FILE_PATH).mkdirs();
            file.createNewFile();

            fos = new FileOutputStream(file);
            properties.setProperty(CURRENT_PROFILE_KEY, DEFAULT_PROFILE);
            properties.store(fos, "");

            //create default datasource properties file
            createProfile(DEFAULT_PROFILE);
            changeProfile(DEFAULT_PROFILE);

            writeProperty("workflowUser", "root");
            writeProperty("workflowPassword", "");
            writeProperty("workflowDriver", "com.mysql.jdbc.Driver");
            writeProperty("workflowUrl", "jdbc:mysql://localhost:3306/jwdb?characterEncoding=UTF-8&useSSL=false&allowPublicKeyRetrieval=true");
            writeProperty("profileName", "");
        } catch (Exception e) {
            LogUtil.error(DynamicDataSourceManager.class.getName(), e, "Error creating default profile");
        } finally {
            try {
                if (fos != null) {
                    fos.close();
                }
            } catch (Exception e) {
                LogUtil.error(DynamicDataSourceManager.class.getName(), e, "");
            }
        }
    }    
}
