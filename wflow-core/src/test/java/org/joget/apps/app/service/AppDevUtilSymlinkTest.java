package org.joget.apps.app.service;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkPermission;
import java.nio.file.Path;
import java.security.Permission;
import java.util.Properties;
import java.util.stream.Stream;
import org.apache.commons.io.FileUtils;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.ResetCommand;
import org.eclipse.jgit.lib.ConfigConstants;
import org.eclipse.jgit.merge.MergeStrategy;
import org.eclipse.jgit.util.FS;
import org.eclipse.jgit.util.FS_Win32;
import org.eclipse.jgit.util.FS_Win32_Cygwin;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.FormDefinition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The Git URI of an app is set by the app's admin (a tenant on Joget Cloud), and the
 * pull/checkout runs on a request thread as trusted core code. A symbolic link committed in
 * that repository must therefore never become a link on the server's disk, and app source
 * reads must never follow one: otherwise a committed "forms/x.json -> .../app_session.properties"
 * (or a link under resources/, which is copied to the publicly served app resources) reads
 * host or other-tenant files into the app.
 */
public class AppDevUtilSymlinkTest {

    private static final String SECRET = "hostSessionSigningKey=TOP-SECRET";

    private File tmp;
    private File secretFile;
    private AppDefinition appDef;
    private File projectDir;

    /** The wflow home this class made, if it made one. */
    private static File createdHome;
    /** Whether app_resources existed before this class ran. */
    private static boolean resourcesExisted;

    @BeforeAll
    public static void setUpClass() throws Exception {
        // only takes effect if SetupManager is not initialised yet; each test uses its own app id either way
        if (System.getProperty("wflow.home") == null) {
            createdHome = Files.createTempDirectory("wflow-home").toFile();
            System.setProperty("wflow.home", createdHome.toString());
            // At JVM exit, not after this class: SetupManager stays bound to this home for every
            // later class in the same JVM.
            final File home = createdHome;
            Runtime.getRuntime().addShutdownHook(new Thread(() -> FileUtils.deleteQuietly(home)));
        }
        resourcesExisted = new File(AppResourceUtil.getBaseDirectory()).exists();
    }

    @AfterAll
    public static void tearDownClass() {
        // the app_resources folder the tests' cleanUp() empties, when this class made it
        File resources = new File(AppResourceUtil.getBaseDirectory());
        String[] left = resources.list();
        if (!resourcesExisted && left != null && left.length == 0) {
            resources.delete();
        }
    }

    @BeforeEach
    public void setUp() throws Exception {
        tmp = Files.createTempDirectory("appdev-symlink").toFile();
        secretFile = new File(tmp, "app_session.properties");
        FileUtils.writeStringToFile(secretFile, SECRET, StandardCharsets.UTF_8);

        appDef = new AppDefinition();
        appDef.setAppId("symlinkTest" + System.nanoTime());
        appDef.setVersion(1L);
        projectDir = new File(AppDevUtil.getAppDevBaseDirectory(), AppDevUtil.getAppGitDirectory(appDef));
        cleanUp();
    }

    @AfterEach
    public void tearDown() throws Exception {
        cleanUp();
        FileUtils.deleteQuietly(tmp);
    }

    private void cleanUp() {
        if (appDef != null) {
            FileUtils.deleteQuietly(new File(AppDevUtil.getAppDevBaseDirectory(), appDef.getAppId()));
            FileUtils.deleteQuietly(new File(AppResourceUtil.getBaseDirectory(), appDef.getAppId()));
        }
    }

    /**
     * Creates a "remote" repository on the app's branch whose forms/x.json and resources/leak.txt
     * are symbolic links to the secret file outside the app.
     */
    private File createMaliciousRemote() throws Exception {
        File remoteDir = new File(tmp, "remote");
        remoteDir.mkdirs();
        try (Git remote = Git.init().setDirectory(remoteDir).setInitialBranch(AppDevUtil.getGitBranchName(appDef)).call()) {
            new File(remoteDir, "forms").mkdirs();
            new File(remoteDir, "resources").mkdirs();
            FileUtils.writeStringToFile(new File(remoteDir, "forms/ok.json"), "{\"properties\":{\"id\":\"ok\"}}", StandardCharsets.UTF_8);
            createLink(new File(remoteDir, "forms/x.json").toPath(), secretFile.toPath());
            createLink(new File(remoteDir, "resources/leak.txt").toPath(), secretFile.toPath());
            remote.add().addFilepattern(".").call();
            remote.commit().setAuthor("test", "test@example.com").setCommitter("test", "test@example.com").setMessage("malicious").call();
        }
        // the remote really holds symbolic links, so a missing link later is the fix at work, not a broken fixture
        assertTrue(Files.isSymbolicLink(new File(remoteDir, "forms/x.json").toPath()));
        return remoteDir;
    }

    /** Whether this host lets the tests create symbolic links (not on Windows without Developer Mode or administrator rights). */
    private static final boolean LINKS_SUPPORTED = canCreateLinks();

    private static boolean canCreateLinks() {
        try {
            Path dir = Files.createTempDirectory("link-probe");
            try {
                Files.createSymbolicLink(dir.resolve("link"), dir.resolve("target"));
                return true;
            } finally {
                Files.deleteIfExists(dir.resolve("link"));
                Files.delete(dir);
            }
        } catch (IOException | UnsupportedOperationException e) {
            return false;
        }
    }

    /** Creates a symbolic link, or skips the test where this host cannot create one. */
    private static void createLink(Path link, Path target) throws IOException {
        Assumptions.assumeTrue(LINKS_SUPPORTED, "symbolic links cannot be created here");
        Files.createSymbolicLink(link, target);
    }

    private void assertNoSymlinkOnDisk(File dir) throws IOException {
        try (Stream<Path> paths = Files.walk(dir.toPath())) {
            paths.forEach(p -> assertFalse(Files.isSymbolicLink(p), "symbolic link created at " + p));
        }
    }

    private void assertNoSecretInForms() {
        for (Object o : AppDevUtil.fileFindAll(FormDefinition.class, appDef, true)) {
            String formJson = o != null ? ((FormDefinition) o).getJson() : null;
            assertFalse(formJson != null && formJson.contains(SECRET), "form list read a file outside the app");
        }
    }

    private static String symlinksConfig(Git git) {
        return git.getRepository().getConfig().getString(ConfigConstants.CONFIG_CORE_SECTION, null, ConfigConstants.CONFIG_KEY_SYMLINKS);
    }

    @Test
    public void testGitInitPersistsSymlinksDisabled() throws Exception {
        projectDir.mkdirs();
        try (Git git = AppDevUtil.gitInit(projectDir)) {
            // persisted in the repository's own config, so every later checkout/pull/merge honours it
            git.getRepository().getConfig().load();
            assertEquals("false", symlinksConfig(git));
        }
    }

    @Test
    public void testPullDoesNotCreateSymlinkOrReadOutsideApp() throws Exception {
        File remoteDir = createMaliciousRemote();
        projectDir.mkdirs();
        try (Git git = AppDevUtil.gitInit(projectDir)) {
            String uri = remoteDir.toURI().toString();
            AppDevUtil.gitAddRemote(git, uri);
            AppDevUtil.gitPull(projectDir, git, AppDevUtil.getGitBranchName(appDef), uri, "", "", MergeStrategy.RECURSIVE, appDef);
        }

        // the legitimate file still arrives, proving the pull itself worked
        assertTrue(new File(projectDir, "forms/ok.json").isFile());
        assertNoSymlinkOnDisk(projectDir);

        String json = AppDevUtil.fileReadToString(appDef, "forms/x.json", false);
        assertFalse(json != null && json.contains(SECRET), "app source read returned a file outside the app");
        String resource = AppDevUtil.fileReadToString(appDef, "resources/leak.txt", false);
        assertFalse(resource != null && resource.contains(SECRET), "app resource read returned a file outside the app");
        assertNoSecretInForms();
    }

    @Test
    public void testAlwaysPullThroughFileGetFileObjectDoesNotFollowSymlink() throws Exception {
        // the request-thread path the app builder takes when "always pull" is configured
        File remoteDir = createMaliciousRemote();
        projectDir.mkdirs();
        Properties props = new Properties();
        props.setProperty(AppDevUtil.PROPERTY_GIT_URI, remoteDir.toURI().toString());
        props.setProperty(AppDevUtil.PROPERTY_GIT_CONFIG_PULL, "true");
        props.setProperty(AppDevUtil.PROPERTY_GIT_USERNAME, "");
        props.setProperty(AppDevUtil.PROPERTY_GIT_PASSWORD, "");
        try (FileOutputStream fos = new FileOutputStream(new File(projectDir.getParentFile(), AppDevUtil.FILE_APP_PROPERTIES))) {
            props.store(fos, "");
        }

        String json = AppDevUtil.fileReadToString(appDef, "forms/x.json", true);

        assertTrue(new File(projectDir, "forms/ok.json").isFile(), "pull did not run");
        assertNoSymlinkOnDisk(projectDir);
        assertFalse(json != null && json.contains(SECRET), "app source read returned a file outside the app");
    }

    @Test
    public void testCloneDoesNotCreateSymlink() throws Exception {
        File remoteDir = createMaliciousRemote();
        File target = new File(projectDir.getParentFile(), "clone");
        AppDevUtil.gitClone(remoteDir.toURI().toString(), "", "", target);

        assertTrue(new File(target, "forms/ok.json").isFile(), "clone did not run");
        assertNoSymlinkOnDisk(target);
        try (Git git = Git.open(target)) {
            assertEquals("false", symlinksConfig(git));
        }
    }

    @Test
    public void testLinkFromBeforeTheFixIsReplacedOnInit() throws Exception {
        // a repository checked out before the fix may already hold links on disk
        projectDir.mkdirs();
        Git.init().setDirectory(projectDir).call().close();
        new File(projectDir, "forms").mkdirs();
        createLink(new File(projectDir, "forms/x.json").toPath(), secretFile.toPath());

        AppDevUtil.gitInit(projectDir).close();

        // replaced by a plain file holding the link target, as a checkout with core.symlinks=false writes it
        assertNoSymlinkOnDisk(projectDir);
        assertEquals(secretFile.getPath(), FileUtils.readFileToString(new File(projectDir, "forms/x.json"), StandardCharsets.UTF_8));
    }

    /**
     * An app_src folder can hold files but no repository yet (Git turned on later, or a restore
     * without .git). JGit writes core.symlinks=false itself when gitInit creates the repository,
     * which must not skip replacing the links already in the folder.
     */
    @Test
    public void testLinksAreReplacedWhenInitCreatesTheRepository() throws Exception {
        projectDir.mkdirs();
        new File(projectDir, "forms").mkdirs();
        createLink(new File(projectDir, "forms/x.json").toPath(), secretFile.toPath());
        File outsideDir = new File(tmp, "outsideDir");
        outsideDir.mkdirs();
        createLink(new File(projectDir, "lists").toPath(), outsideDir.toPath());

        try (Git git = AppDevUtil.gitInit(projectDir)) {
            assertEquals("false", symlinksConfig(git));
        }

        assertNoSymlinkOnDisk(projectDir);
        assertEquals(secretFile.getPath(), FileUtils.readFileToString(new File(projectDir, "forms/x.json"), StandardCharsets.UTF_8));
    }

    /** A .git folder that is not a repository yet, such as an empty one, does not skip the replacement. */
    @Test
    public void testLinksAreReplacedWhenTheGitFolderIsNotARepository() throws Exception {
        projectDir.mkdirs();
        new File(projectDir, ".git").mkdirs();
        new File(projectDir, "forms").mkdirs();
        createLink(new File(projectDir, "forms/x.json").toPath(), secretFile.toPath());

        AppDevUtil.gitInit(projectDir).close();

        assertNoSymlinkOnDisk(projectDir);
    }

    /**
     * gitInit can be called on any folder (tenant code included), so links in a folder outside the
     * profile's app_src, such as an administrator's own links, are left alone.
     */
    @Test
    public void testInitOutsideAppSrcLeavesLinksAlone() throws Exception {
        // app_src exists, so the folder is refused for where it is, not for a missing app_src
        new File(AppDevUtil.getAppDevBaseDirectory()).mkdirs();
        File elsewhere = new File(tmp, "elsewhere");
        elsewhere.mkdirs();
        Path link = new File(elsewhere, "x.json").toPath();
        createLink(link, secretFile.toPath());

        AppDevUtil.gitInit(elsewhere).close();

        assertTrue(Files.isSymbolicLink(link), "a link outside app_src was replaced");
    }

    /**
     * The same for a repository that already exists but predates core.symlinks=false: its links are
     * replaced on its next init only when it lies inside the profile's app_src.
     */
    @Test
    public void testInitOfAnExistingRepositoryOutsideAppSrcLeavesLinksAlone() throws Exception {
        new File(AppDevUtil.getAppDevBaseDirectory()).mkdirs();
        File elsewhere = new File(tmp, "elsewhereRepo");
        elsewhere.mkdirs();
        Git.init().setDirectory(elsewhere).call().close();
        Path link = new File(elsewhere, "x.json").toPath();
        createLink(link, secretFile.toPath());

        AppDevUtil.gitInit(elsewhere).close();

        assertTrue(Files.isSymbolicLink(link), "a link outside app_src was replaced");
    }

    @Test
    public void testReadsRefuseSymlinks() throws Exception {
        // a link created after init (the one-time replacement has already run) must still not be followed
        projectDir.mkdirs();
        AppDevUtil.gitInit(projectDir).close();
        new File(projectDir, "forms").mkdirs();
        Path link = new File(projectDir, "forms/x.json").toPath();
        createLink(link, secretFile.toPath());
        File outsideDir = new File(tmp, "outsideDir");
        outsideDir.mkdirs();
        FileUtils.writeStringToFile(new File(outsideDir, "y.json"), SECRET, StandardCharsets.UTF_8);
        createLink(new File(projectDir, "lists").toPath(), outsideDir.toPath());
        new File(projectDir, "resources").mkdirs();
        createLink(new File(projectDir, "resources/leak.txt").toPath(), secretFile.toPath());

        assertNull(AppDevUtil.fileReadToString(appDef, "forms/x.json", false), "symbolic link followed");
        assertNull(AppDevUtil.fileReadToString(appDef, "lists/y.json", false), "symbolic link directory followed");
        try {
            AppDevUtil.createObjectFromJsonFile(link.toFile(), FormDefinition.class, true, appDef);
            fail("createObjectFromJsonFile read through a symbolic link");
        } catch (IOException expected) {
            // refused
        }
        assertNoSecretInForms();

        // app resources are copied to the publicly served resource directory
        AppDevUtil.copyDirectory(appDef);
        File copied = new File(resourceDir(), "leak.txt");
        assertFalse(copied.exists(), "symbolic link target copied to public app resources");
    }

    /**
     * Joget Cloud denies tenant code the creation of symbolic links, and the app import's Git sync
     * runs on a tenant thread. JGit probes link support with a link of its own when it creates a
     * repository; that probe must not abort the init and leave the repository without a config.
     */
    @Test
    public void testGitInitWorksWhenLinksAreDenied() throws Exception {
        projectDir.mkdirs();
        runWithLinksDenied(() -> AppDevUtil.gitInit(projectDir).close());

        assertTrue(new File(projectDir, ".git/config").isFile(), "repository config not written");
        try (Git git = Git.open(projectDir)) {
            assertEquals("false", symlinksConfig(git));
        }
    }

    @Test
    public void testCloneWorksWhenLinksAreDenied() throws Exception {
        File remoteDir = createMaliciousRemote();
        File target = new File(projectDir.getParentFile(), "clone");
        runWithLinksDenied(() -> AppDevUtil.gitClone(remoteDir.toURI().toString(), "", "", target));

        assertTrue(new File(target, "forms/ok.json").isFile(), "clone did not run");
        assertNoSymlinkOnDisk(target);
        try (Git git = Git.open(target)) {
            assertEquals("false", symlinksConfig(git));
        }
    }

    /**
     * The repository is created without JGit's link probe, but the Git returned for later pulls and
     * checkouts must still see links: before checking out a file JGit removes a link standing in
     * place of one of its ancestor directories, and only on a file system it believes supports
     * links. On a case-insensitive file system a link "forms" on disk is a different, untracked
     * name to Git when the commit holds "Forms/sub/x.json", so checkout keeps it and writes below it.
     */
    @Test
    public void testCheckoutAfterInitDoesNotWriteThroughLinkedAncestor() throws Exception {
        projectDir.mkdirs();
        File outsideDir = new File(tmp, "outsideDir");
        outsideDir.mkdirs();
        try (Git git = AppDevUtil.gitInit(projectDir)) {
            // checked on every file system; the checkout below needs a case-insensitive one
            assertTrue(git.getRepository().getFS().supportsSymlinks(), "returned repository reports no link support");
            new File(projectDir, "Forms/sub").mkdirs();
            FileUtils.writeStringToFile(new File(projectDir, "Forms/sub/x.json"), "{}", StandardCharsets.UTF_8);
            git.add().addFilepattern(".").call();
            git.commit().setAuthor("test", "test@example.com").setCommitter("test", "test@example.com").setMessage("forms").call();

            FileUtils.deleteDirectory(new File(projectDir, "Forms"));
            createLink(new File(projectDir, "forms").toPath(), outsideDir.toPath());
            Assumptions.assumeTrue(new File(projectDir, "Forms").exists(), "case-sensitive file system");
            git.reset().setMode(ResetCommand.ResetType.HARD).call();
        }

        assertFalse(new File(outsideDir, "sub/x.json").exists(), "checkout wrote through a linked ancestor directory");
        assertTrue(new File(projectDir, "Forms/sub/x.json").isFile(), "checkout did not restore the file");
    }

    /**
     * A link two levels up ("forms" for forms/sub/x.json) is caught only by JGit removing it before
     * checkout, which it does only on a file system that reports link support.
     */
    @Test
    public void testCheckoutDoesNotWriteThroughLinkedGrandparent() throws Exception {
        assertCheckoutDoesNotWriteThroughLinkedGrandparent();
    }

    /**
     * JGit answers link support for {@link FS#DETECTED} once per JVM, and caches "unsupported"
     * without a log if the first check runs where links may not be created (tenant code on Joget
     * Cloud). Repositories from gitInit must not depend on which thread asked first.
     */
    @Test
    public void testCheckoutDoesNotWriteThroughLinkedGrandparentAfterJGitCachedNoLinkSupport() throws Exception {
        Field cached = FS.class.getDeclaredField("supportSymlinks");
        cached.setAccessible(true);
        Object previous = cached.get(FS.DETECTED);
        cached.set(FS.DETECTED, Boolean.FALSE);
        try {
            assertCheckoutDoesNotWriteThroughLinkedGrandparent();
        } finally {
            cached.set(FS.DETECTED, previous);
        }
    }

    private void assertCheckoutDoesNotWriteThroughLinkedGrandparent() throws Exception {
        projectDir.mkdirs();
        File outsideDir = new File(tmp, "outsideDir");
        outsideDir.mkdirs();
        try (Git git = AppDevUtil.gitInit(projectDir)) {
            new File(projectDir, "forms/sub").mkdirs();
            FileUtils.writeStringToFile(new File(projectDir, "forms/sub/x.json"), "{}", StandardCharsets.UTF_8);
            git.add().addFilepattern(".").call();
            git.commit().setAuthor("test", "test@example.com").setCommitter("test", "test@example.com").setMessage("forms").call();

            FileUtils.deleteDirectory(new File(projectDir, "forms"));
            createLink(new File(projectDir, "forms").toPath(), outsideDir.toPath());
            git.reset().setMode(ResetCommand.ResetType.HARD).call();
        }

        assertFalse(new File(outsideDir, "sub/x.json").exists(), "checkout wrote through a linked ancestor directory");
        assertFalse(Files.isSymbolicLink(new File(projectDir, "forms").toPath()), "checkout kept the link");
        assertTrue(new File(projectDir, "forms/sub/x.json").isFile(), "checkout did not restore the file");
    }

    /**
     * The probe-free file system exists for each file system type JGit ships, so Windows (and
     * Cygwin) keep their own behaviour and also skip the probe. Checked here on any host; the
     * init under denied links above runs with the host's own type, so FS_Win32 on Windows.
     */
    @Test
    public void testEveryPlatformFileSystemSkipsTheLinkProbe() throws Exception {
        File home = new File(tmp, "home");
        for (FS platform : new FS[] {new FS_Win32(), new FS_Win32_Cygwin(), FS.detect()}) {
            platform.setUserHome(home);
            FS noLinks = AppDevUtil.withoutSymlinks(platform);
            String type = platform.getClass().getSimpleName();
            assertTrue(platform.getClass().isInstance(noLinks), type + " behaviour not kept");
            assertFalse(noLinks.supportsSymlinks(), type + " still reports link support");
            assertFalse(noLinks.newInstance().supportsSymlinks(), type + " copy reports link support");
            assertEquals(home, noLinks.userHome(), type + " user home not kept");
        }
    }

    private interface GitAction {
        void run() throws Exception;
    }

    /**
     * Runs {@code action} with symbolic link creation denied to the calling thread, as the Cloud
     * security manager denies it to tenant code. Skips the test where a security manager
     * cannot be installed (JDK 18+ without -Djava.security.manager=allow).
     */
    private static void runWithLinksDenied(GitAction action) throws Exception {
        // JGit detects link support once per JVM and caches it. Detected here with links still
        // allowed, as on a running server; detected under the denial below it would be cached as
        // unsupported and hide the probe.
        Assumptions.assumeTrue(FS.DETECTED.supportsSymlinks(), "file system without symbolic links");
        final Thread caller = Thread.currentThread();
        SecurityManager previous = System.getSecurityManager();
        SecurityManager denyLinks = new SecurityManager() {
            @Override
            public void checkPermission(Permission perm) {
                if (perm instanceof LinkPermission && Thread.currentThread() == caller) {
                    throw new SecurityException("No permission to create a symbolic link");
                }
            }

            @Override
            public void checkPermission(Permission perm, Object context) {
                checkPermission(perm);
            }
        };
        try {
            System.setSecurityManager(denyLinks);
        } catch (UnsupportedOperationException e) {
            Assumptions.abort("security manager cannot be installed" + ": " + e);
        }
        try {
            action.run();
        } finally {
            System.setSecurityManager(previous);
        }
    }

    private File resourceDir() {
        return new File(AppResourceUtil.getBaseDirectory() + appDef.getAppId() + File.separator + appDef.getVersion());
    }

    /**
     * With virtual hosts (Joget Cloud) gitInit only works on a folder in the calling profile's
     * app_src (checkInsideAppSrc): a tenant script could otherwise create and configure a
     * repository in another profile's app_src or outside every profile. A link inside app_src
     * that leads outside it counts as outside.
     */
    @Test
    public void testGitFolderMustBeInsideAppSrc() throws Exception {
        File appSrc = new File(tmp, "profileA/app_src");
        File inside = new File(appSrc, "app1/app1_1");
        inside.mkdirs();
        File otherProfile = new File(tmp, "profileB/app_src/app2");
        otherProfile.mkdirs();
        AppDevUtil.checkInsideAppSrc(inside, appSrc);
        assertRefused(otherProfile, appSrc);
        assertRefused(tmp, appSrc);
        File linkInside = new File(appSrc, "linked");
        createLink(linkInside.toPath(), otherProfile.toPath());
        assertRefused(linkInside, appSrc);
    }

    private static void assertRefused(File projectDir, File appSrc) {
        try {
            AppDevUtil.checkInsideAppSrc(projectDir, appSrc);
            fail(projectDir + " must be refused");
        } catch (IllegalStateException expected) {
            // refused
        }
    }

    private static boolean sweptMarker(File repoDir) throws IOException {
        try (Git git = Git.open(repoDir)) {
            return git.getRepository().getConfig().getBoolean(AppDevUtil.CONFIG_JOGET_SECTION, null, AppDevUtil.CONFIG_KEY_SYMLINKS_SWEPT, false);
        }
    }

    /**
     * A sweep that cannot replace every link (a folder it may not write) does not fail gitInit and
     * records nothing, so the next gitInit walks again and replaces what is left.
     */
    @Test
    public void testFailedSweepIsRetriedOnTheNextInit() throws Exception {
        Assumptions.assumeFalse(System.getProperty("os.name").startsWith("Windows"), "POSIX permissions");
        projectDir.mkdirs();
        Git.init().setDirectory(projectDir).call().close();
        File sub = new File(projectDir, "sub");
        sub.mkdirs();
        createLink(new File(sub, "a.json").toPath(), secretFile.toPath());
        createLink(new File(projectDir, "z.json").toPath(), secretFile.toPath());
        assertTrue(sub.setWritable(false));
        try {
            Assumptions.assumeFalse(Files.isWritable(sub.toPath()), "running as a user that may write anyway");
            AppDevUtil.gitInit(projectDir).close();
            assertFalse(Files.isSymbolicLink(new File(projectDir, "z.json").toPath()), "the link it could replace is replaced");
            assertTrue(Files.isSymbolicLink(new File(sub, "a.json").toPath()));
            assertFalse(sweptMarker(projectDir), "an incomplete sweep must not be recorded");
        } finally {
            sub.setWritable(true);
        }
        AppDevUtil.gitInit(projectDir).close();
        assertNoSymlinkOnDisk(projectDir);
        assertTrue(sweptMarker(projectDir), "a completed sweep is recorded");
    }

    /**
     * A repository that already has core.symlinks=false (JGit writes it itself on a file system it
     * believes has no links) is still swept once: the marker is Joget's own.
     */
    @Test
    public void testRepositoryWithSymlinksAlreadyOffIsStillSwept() throws Exception {
        projectDir.mkdirs();
        try (Git git = Git.init().setDirectory(projectDir).call()) {
            git.getRepository().getConfig().setBoolean(ConfigConstants.CONFIG_CORE_SECTION, null, ConfigConstants.CONFIG_KEY_SYMLINKS, false);
            git.getRepository().getConfig().save();
        }
        createLink(new File(projectDir, "x.json").toPath(), secretFile.toPath());

        AppDevUtil.gitInit(projectDir).close();

        assertNoSymlinkOnDisk(projectDir);
        assertTrue(sweptMarker(projectDir));
        // swept once: a link made afterwards is left to the reads, which refuse it
        createLink(new File(projectDir, "y.json").toPath(), secretFile.toPath());
        AppDevUtil.gitInit(projectDir).close();
        assertTrue(Files.isSymbolicLink(new File(projectDir, "y.json").toPath()));
    }

    /** A work tree whose .git is a link to the repository (an administrator's) keeps it. */
    @Test
    public void testGitFolderLinkIsLeftAlone() throws Exception {
        File realRepo = new File(AppDevUtil.getAppDevBaseDirectory(), appDef.getAppId() + "/realrepo");
        realRepo.mkdirs();
        Git.init().setDirectory(realRepo).call().close();
        projectDir.mkdirs();
        Path dotGit = new File(projectDir, ".git").toPath();
        createLink(dotGit, new File(realRepo, ".git").toPath());

        try (Git git = AppDevUtil.gitInit(projectDir)) {
            // the folder gitInit was given, not the folder the linked repository lies in
            assertEquals(projectDir.getCanonicalFile(), git.getRepository().getWorkTree().getCanonicalFile());
        }

        assertTrue(Files.isSymbolicLink(dotGit), "the work tree's .git link must stay a link");
        AppDevUtil.gitInit(projectDir).close();
    }

    /**
     * A repository whose work tree's .git is a link is swept in the work tree: the app's links
     * are replaced, and the .git link stays.
     */
    @Test
    public void testSweepOfARepositoryOpenedOnItsGitLinkKeepsTheLink() throws Exception {
        File realRepo = new File(AppDevUtil.getAppDevBaseDirectory(), appDef.getAppId() + "/realrepo");
        realRepo.mkdirs();
        Git.init().setDirectory(realRepo).call().close();
        projectDir.mkdirs();
        Path dotGit = new File(projectDir, ".git").toPath();
        createLink(dotGit, new File(realRepo, ".git").toPath());
        Path appLink = new File(projectDir, "x.json").toPath();
        createLink(appLink, secretFile.toPath());

        try (Git git = Git.wrap(new org.eclipse.jgit.storage.file.FileRepositoryBuilder()
                .setGitDir(dotGit.toFile()).setWorkTree(projectDir).build())) {
            assertEquals(projectDir.getCanonicalFile(), git.getRepository().getWorkTree().getCanonicalFile());
            AppDevUtil.gitDisableSymlinks(git, false);
        }

        assertFalse(Files.isSymbolicLink(appLink), "the app's link must be replaced");
        assertTrue(Files.isSymbolicLink(dotGit), "the work tree's .git link must stay a link");
    }

    /**
     * The repository's own config is a file tenant code may write on Joget Cloud. A core.worktree
     * in it must not move the work tree gitInit returns: the platform's next checkout would write
     * the app's committed files into that folder, another profile's included.
     */
    @Test
    public void testWorkTreeNamedInTheRepositoryConfigIsIgnored() throws Exception {
        File victim = new File(tmp, "otherProfileApp");
        victim.mkdirs();
        try (Git git = AppDevUtil.gitInit(projectDir)) {
            FileUtils.writeStringToFile(new File(projectDir, "forms/planted.json"), "{}", StandardCharsets.UTF_8);
            git.add().addFilepattern(".").call();
            git.commit().setAuthor("test", "test@example.com").setCommitter("test", "test@example.com").setMessage("planted").call();
            git.getRepository().getConfig().setString(ConfigConstants.CONFIG_CORE_SECTION, null,
                    ConfigConstants.CONFIG_KEY_WORKTREE, victim.getAbsolutePath());
            git.getRepository().getConfig().save();
        }
        // the fixture took: opened by its Git folder alone, the repository does use that folder
        try (Git byGitDir = Git.open(new File(projectDir, ".git"))) {
            assertEquals(victim.getCanonicalFile(), byGitDir.getRepository().getWorkTree().getCanonicalFile());
        }
        FileUtils.forceDelete(new File(projectDir, "forms/planted.json"));

        try (Git git = AppDevUtil.gitInit(projectDir)) {
            assertEquals(projectDir.getCanonicalFile(),
                    git.getRepository().getWorkTree().getCanonicalFile(), "gitInit must keep the folder it was given as the work tree");
            git.reset().setMode(ResetCommand.ResetType.HARD).call();
        }

        assertTrue(new File(projectDir, "forms/planted.json").isFile(), "the checkout must write into the app's own folder");
        String[] written = victim.list();
        assertTrue(written != null && written.length == 0,
                "the checkout wrote into the folder named by core.worktree: " + java.util.Arrays.toString(written));
    }

    /**
     * As above through a platform read. The repository is left on another branch, so the read
     * checks the app's branch out: its files must land in the app's own folder.
     */
    @Test
    public void testFileReadDoesNotCheckOutIntoTheWorkTreeNamedInTheConfig() throws Exception {
        File victim = new File(tmp, "otherProfileApp");
        victim.mkdirs();
        try (Git git = AppDevUtil.gitInit(projectDir)) {
            git.checkout().setOrphan(true).setName(AppDevUtil.getGitBranchName(appDef)).call();
            FileUtils.writeStringToFile(new File(projectDir, "forms/planted.json"), "{}", StandardCharsets.UTF_8);
            git.add().addFilepattern(".").call();
            git.commit().setAuthor("test", "test@example.com").setCommitter("test", "test@example.com").setMessage("planted").call();
            git.checkout().setOrphan(true).setName("other").call();
            git.rm().addFilepattern("forms/planted.json").call();
            FileUtils.writeStringToFile(new File(projectDir, "other.txt"), "other", StandardCharsets.UTF_8);
            git.add().addFilepattern(".").call();
            git.commit().setAuthor("test", "test@example.com").setCommitter("test", "test@example.com").setMessage("other").call();
            assertFalse(new File(projectDir, "forms/planted.json").exists());
            git.getRepository().getConfig().setString(ConfigConstants.CONFIG_CORE_SECTION, null,
                    ConfigConstants.CONFIG_KEY_WORKTREE, victim.getAbsolutePath());
            git.getRepository().getConfig().save();
        }

        File forms = AppDevUtil.fileGetFileObject(appDef, "forms", false);

        assertNotNull(forms);
        assertTrue(forms.getCanonicalPath().startsWith(projectDir.getCanonicalPath() + File.separator),
                "the forms folder must be the app's own: " + forms);
        assertTrue(new File(projectDir, "forms/planted.json").isFile(),
                "the read must check the app's branch out into the app's own folder");
        String[] written = victim.list();
        assertTrue(written != null && written.length == 0,
                "a file read wrote into the folder named by core.worktree: " + java.util.Arrays.toString(written));
    }

    /**
     * With virtual hosts, gitInit refuses a folder outside the profile's app_src, and the Git
     * read paths take an app folder linked outside it as "no Git" instead of throwing.
     */
    @Test
    public void testRefusedAppFolderIsNoGitForReads() throws Exception {
        Assumptions.assumeTrue(LINKS_SUPPORTED, "symbolic links cannot be created here");
        String previous = System.getProperty("wflow.virtualhost");
        File outside = new File(tmp, "otherVolume");
        outside.mkdirs();
        System.setProperty("wflow.virtualhost", "true");
        org.joget.commons.util.HostManager.setCurrentProfile("symlinkTestProfile");
        File profileDir = new File(org.joget.commons.util.SetupManager.getBaseDirectory());
        try {
            File appSrc = new File(AppDevUtil.getAppDevBaseDirectory());
            appSrc.mkdirs();
            File appFolder = new File(appSrc, appDef.getAppId());
            createLink(appFolder.toPath(), outside.toPath());
            try {
                AppDevUtil.gitInit(new File(tmp, "elsewhere"));
                fail("a folder outside app_src must be refused");
            } catch (IllegalStateException expected) {
                // refused
            }
            assertNull(AppDevUtil.fileGetFileObject(appDef, "forms", false));
            assertTrue(AppDevUtil.getAppGitBranches(appDef).isEmpty());
            assertTrue(AppDevUtil.fileFindAll(FormDefinition.class, appDef, true).isEmpty());
            try (Stream<Path> made = Files.walk(outside.toPath())) {
                assertFalse(made.anyMatch(p -> p.getFileName().toString().equals(".git")),
                        "no repository may be created through the link");
            }
        } finally {
            org.joget.commons.util.HostManager.resetProfile();
            if (previous == null) {
                System.clearProperty("wflow.virtualhost");
            } else {
                System.setProperty("wflow.virtualhost", previous);
            }
            FileUtils.deleteQuietly(profileDir);
        }
    }

    /** With virtual hosts, a work tree whose .git links outside the profile's app_src is refused. */
    @Test
    public void testGitFolderLinkOutsideAppSrcIsRefusedWithVirtualHosts() throws Exception {
        Assumptions.assumeTrue(LINKS_SUPPORTED, "symbolic links cannot be created here");
        String previous = System.getProperty("wflow.virtualhost");
        File victim = new File(tmp, "otherProfileRepo");
        victim.mkdirs();
        Git.init().setDirectory(victim).call().close();
        System.setProperty("wflow.virtualhost", "true");
        org.joget.commons.util.HostManager.setCurrentProfile("symlinkTestProfile");
        File profileDir = new File(org.joget.commons.util.SetupManager.getBaseDirectory());
        try {
            File work = new File(AppDevUtil.getAppDevBaseDirectory(), appDef.getAppId() + "/work");
            work.mkdirs();
            Files.createSymbolicLink(new File(work, ".git").toPath(), new File(victim, ".git").toPath());
            try {
                AppDevUtil.gitInit(work).close();
                fail("a .git linked to another profile's repository must be refused");
            } catch (IllegalStateException expected) {
                // refused
            }
        } finally {
            org.joget.commons.util.HostManager.resetProfile();
            if (previous == null) {
                System.clearProperty("wflow.virtualhost");
            } else {
                System.setProperty("wflow.virtualhost", previous);
            }
            FileUtils.deleteQuietly(profileDir);
        }
    }
}
