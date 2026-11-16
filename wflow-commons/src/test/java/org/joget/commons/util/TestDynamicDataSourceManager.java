package org.joget.commons.util;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.attribute.UserPrincipalNotFoundException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import javax.cache.Cache;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import org.springframework.context.ApplicationContext;

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Covers encryptProfilePassword, the rewrite a datasource profile file goes through when its
 * password is encrypted on startup, by running that method itself rather than a stand-in for it:
 * the injected Properties implementation is asked to protect the password exactly once, the
 * profile still reads back as the profile it was, and a profile the implementation does not
 * protect, or that somebody else wrote to while it was being encrypted, is left exactly as it was.
 *
 * The method resolves the profile it rewrites through DynamicDataSourceManager.FILE_PATH, which
 * SetupManager resolves once at class load from the wflow.home system property and so cannot be
 * redirected per test without breaking the other tests in this module that depend on the real
 * shared directory. Each test therefore adds its own app_datasource-*.properties fixture to
 * whatever shared directory this machine already resolves to, and removes only the files it
 * created, the same way TestManagedCacheRegistryPlatformCacheScopes does. The startup sweep,
 * which deletes temporary files left behind in that directory, is only ever shown the files the
 * running test created (see encryptOnStartup), so a test never deletes a file it did not create,
 * e.g. the temporary file of a node starting up on the same machine.
 */
public class TestDynamicDataSourceManager {

    private static final String ENVELOPE = "%%%%";

    /**
     * Profile names are unique per test, as the fixtures are created in the real shared directory
     * and must never collide with a profile that is already there.
     */
    private static final AtomicInteger PROFILE_COUNTER = new AtomicInteger();

    /**
     * Hands back the Properties implementation the test wants encryptProfilePassword to use, in
     * place of the enterprise one Spring injects.
     */
    private interface PropertiesFactory {
        Properties newProperties();
    }

    private static PropertiesFactory propertiesFactory;

    /**
     * Runs while the injected implementation is storing a profile, so that a test can act in the
     * window between the profile being read and the rewrite being moved into place.
     */
    private static Runnable onStore;

    /**
     * Runs once, the first time the injected implementation loads a profile, so that a test can act
     * in the window between the profile being first read and the implementation reading it.
     */
    private static Runnable onLoad;

    private final List<File> fixtures = new ArrayList<File>();

    private Field profilePropertyManagerField;
    private Object originalProfilePropertyManager;
    private ApplicationContext originalApplicationContext;

    /**
     * Stands in for the enterprise SecureProperties, which decrypts only when it finds a marker of
     * its own in the file, adds that marker while storing, and encrypts the field it protects in
     * place, so storing the same profile twice encrypts it twice.
     */
    public static class FakeSecureProperties extends Properties {

        protected static final String MARKER = "encryption";

        @Override
        public synchronized void load(InputStream in) throws IOException {
            if (onLoad != null) {
                Runnable runnable = onLoad;
                onLoad = null;
                runnable.run();
            }
            super.load(in);

            String marker = getProperty(MARKER);
            String value = getProperty(DynamicDataSourceManager.SECURE_FIELD);
            if (marker != null && !marker.isEmpty() && value != null) {
                setProperty(DynamicDataSourceManager.SECURE_FIELD, decrypt(value));
            }
        }

        @Override
        public void store(OutputStream out, String comments) throws IOException {
            if (onStore != null) {
                onStore.run();
            }
            if (getProperty(MARKER) == null || getProperty(MARKER).isEmpty()) {
                setProperty(MARKER, "a salt of its own");
            }
            String value = getProperty(DynamicDataSourceManager.SECURE_FIELD);
            if (value != null) {
                setProperty(DynamicDataSourceManager.SECURE_FIELD, ENVELOPE + reverse(value) + ENVELOPE);
            }
            super.store(out, comments);
        }

        private String decrypt(String value) {
            if (!value.startsWith(ENVELOPE) || !value.endsWith(ENVELOPE)) {
                return value;
            }
            return reverse(value.substring(ENVELOPE.length(), value.length() - ENVELOPE.length()));
        }

        private String reverse(String value) {
            return new StringBuilder(value).reverse().toString();
        }
    }

    /**
     * Stands in for an implementation that protects nothing, which is the case encryptProfilePassword
     * has to bail out of without touching the profile.
     */
    public static class PlainProperties extends Properties {

        @Override
        public void store(OutputStream out, String comments) throws IOException {
            if (onStore != null) {
                onStore.run();
            }
            super.store(out, comments);
        }
    }

    /**
     * Stands in for the enterprise SecureProperties wired to a data encryption implementation that
     * has no key, which hands every value back as it was, so the field is stored as plain text
     * inside an envelope, and still reads back as the password it was.
     */
    public static class KeylessSecureProperties extends Properties {

        @Override
        public synchronized void load(InputStream in) throws IOException {
            super.load(in);

            //without a key decrypting only takes the envelope off
            String value = getProperty(DynamicDataSourceManager.SECURE_FIELD);
            if (getProperty(FakeSecureProperties.MARKER) != null && value != null
                    && value.startsWith(ENVELOPE) && value.endsWith(ENVELOPE)) {
                setProperty(DynamicDataSourceManager.SECURE_FIELD, value.substring(ENVELOPE.length(), value.length() - ENVELOPE.length()));
            }
        }

        @Override
        public void store(OutputStream out, String comments) throws IOException {
            setProperty(FakeSecureProperties.MARKER, "a salt of its own");
            String value = getProperty(DynamicDataSourceManager.SECURE_FIELD);
            if (value != null) {
                setProperty(DynamicDataSourceManager.SECURE_FIELD, ENVELOPE + value + ENVELOPE);
            }
            super.store(out, comments);
        }
    }

    /**
     * encryptProfilePassword reads the injected property manager and SecurityUtil's data encryption
     * implementation out of static state shared by the whole test fork, so both stand-ins are
     * captured and restored regardless of outcome, the way DynamicDataSourceManagerCacheGuardTest
     * captures and restores the same field.
     */
    @BeforeEach
    public void installStandIns() throws Exception {
        propertiesFactory = new PropertiesFactory() {
            public Properties newProperties() {
                return new FakeSecureProperties();
            }
        };
        onStore = null;
        onLoad = null;

        profilePropertyManagerField = DynamicDataSourceManager.class.getDeclaredField("profilePropertyManager");
        profilePropertyManagerField.setAccessible(true);
        originalProfilePropertyManager = profilePropertyManagerField.get(null);

        new DynamicDataSourceManager(new DatasourceProfilePropertyManager() {
            @Override
            public Properties newInstance() {
                return propertiesFactory.newProperties();
            }
        });

        //hasSecurityEnvelope only recognises an envelope while a data encryption implementation is
        //wired, and encryptProfilePasswords only runs at all while one is
        originalApplicationContext = SecurityUtil.getApplicationContext();
        ApplicationContext context = mock(ApplicationContext.class);
        when(context.getBean("dataEncryption")).thenReturn(mock(DataEncryption.class));
        new SecurityUtil().setApplicationContext(context);
    }

    @AfterEach
    public void removeStandIns() throws Exception {
        propertiesFactory = null;
        onStore = null;
        onLoad = null;

        new SecurityUtil().setApplicationContext(originalApplicationContext);
        profilePropertyManagerField.set(null, originalProfilePropertyManager);

        for (File fixture : fixtures) {
            for (File tempFile : leftOverTempFiles(fixture)) {
                tempFile.delete();
            }
            fixture.delete();
        }
        fixtures.clear();
    }

    /**
     * Writes a profile fixture into the shared directory encryptProfilePassword resolves, under a
     * profile name no other profile there is using.
     *
     * @return the profile name, as encryptProfilePassword takes it
     */
    private String createProfile(String content) throws Exception {
        String profileName = "junit-encrypt-" + PROFILE_COUNTER.incrementAndGet();
        new File(DynamicDataSourceManager.FILE_PATH).mkdirs();

        File file = new File(DynamicDataSourceManager.determineFilePath(profileName));
        fixtures.add(file);
        Files.write(file.toPath(), content.getBytes(StandardCharsets.ISO_8859_1));
        return profileName;
    }

    private File profileFile(String profileName) {
        return new File(DynamicDataSourceManager.determineFilePath(profileName));
    }

    /**
     * The temporary files still sitting beside a profile, which a rewrite must never leave behind
     * whichever way it ended.
     */
    private List<File> leftOverTempFiles(File profile) {
        List<File> found = new ArrayList<File>();
        File[] siblings = profile.getParentFile().listFiles();
        if (siblings != null) {
            for (File sibling : siblings) {
                if (sibling.getName().startsWith(profile.getName()) && sibling.getName().endsWith(".tmp")) {
                    found.add(sibling);
                }
            }
        }
        return found;
    }

    /**
     * Records every warning logged while it is open, in place of logging it, so that a test can tell
     * which reason a profile was left alone for.
     */
    private MockedStatic<LogUtil> recordWarnings(final List<String> warnings) {
        return Mockito.mockStatic(LogUtil.class, new Answer<Object>() {
            public Object answer(InvocationOnMock invocation) throws Throwable {
                if ("warn".equals(invocation.getMethod().getName())) {
                    warnings.add((String) invocation.getArguments()[1]);
                    return null;
                }
                return invocation.callRealMethod();
            }
        });
    }

    /**
     * Runs encryptProfilePasswords, as startup does, over the given profiles only, as the shared
     * directory the fixtures are created in is the real one, whose own profiles a test must never
     * rewrite.
     */
    private void encryptOnStartup(final String... profileNames) {
        encryptOnStartup(null, profileNames);
    }

    /**
     * Runs encryptProfilePasswords over the given profiles only. The folders the sweep lists are
     * the real ones, so every listing hands it only the entries named after a file this test
     * created, after its own filter has looked at them, and a file anybody else left there is never
     * deleted.
     *
     * @param filesAnswer when given, answers every call to Files first, in place of the real method
     */
    private void encryptOnStartup(final Answer<Object> filesAnswer, final String... profileNames) {
        Answer<Object> onlyFixturesListed = new Answer<Object>() {
            @SuppressWarnings("unchecked")
            public Object answer(InvocationOnMock invocation) throws Throwable {
                Object result = filesAnswer != null ? filesAnswer.answer(invocation) : invocation.callRealMethod();
                if (result instanceof DirectoryStream) {
                    return createdByThisTest((DirectoryStream<Path>) result);
                }
                return result;
            }
        };
        try (MockedStatic<Files> files = Mockito.mockStatic(Files.class, onlyFixturesListed);
                MockedStatic<DynamicDataSourceManager> manager = Mockito.mockStatic(DynamicDataSourceManager.class, new Answer<Object>() {
            public Object answer(InvocationOnMock invocation) throws Throwable {
                if ("getProfileList".equals(invocation.getMethod().getName())) {
                    return new ArrayList<String>(Arrays.asList(profileNames));
                }
                return invocation.callRealMethod();
            }
        })) {
            DynamicDataSourceManager.encryptProfilePasswords();
        }
    }

    /**
     * Leaves out of a listing every entry not named after one of this test's fixtures, i.e. that is
     * neither a fixture nor a file named after one, the way a temporary file is named after its profile.
     */
    private DirectoryStream<Path> createdByThisTest(final DirectoryStream<Path> listing) {
        return new DirectoryStream<Path>() {
            public Iterator<Path> iterator() {
                List<Path> entries = new ArrayList<Path>();
                for (Path entry : listing) {
                    String name = entry.getFileName().toString();
                    for (File fixture : fixtures) {
                        if (name.startsWith(fixture.getName())) {
                            entries.add(entry);
                            break;
                        }
                    }
                }
                return entries.iterator();
            }

            public void close() throws IOException {
                listing.close();
            }
        };
    }

    /**
     * Names the account running this the way the file system names the owner of a file it creates.
     */
    private String accountRunningThis(Path directory) throws Exception {
        Path probe = Files.createTempFile(directory, "junit-account", ".probe");
        try {
            return Files.getOwner(probe).getName();
        } finally {
            Files.delete(probe);
        }
    }

    private File writeProfile(String content) throws Exception {
        File file = File.createTempFile("app_datasource-test", ".properties");
        file.deleteOnExit();
        Files.write(file.toPath(), content.getBytes(StandardCharsets.ISO_8859_1));
        return file;
    }

    /**
     * Line endings follow the platform, the same way they do for every other write to a profile
     * file, so they are normalised here rather than asserted on.
     */
    private String read(File file) throws Exception {
        String content = new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1);
        return content.replace("\r\n", "\n");
    }

    private Properties load(File file) throws Exception {
        Properties properties = new FakeSecureProperties();
        try (InputStream is = Files.newInputStream(file.toPath())) {
            properties.load(is);
        }
        return properties;
    }

    /**
     * Reads a profile file exactly as it is stored, without decrypting anything.
     */
    private Properties loadAsStored(File file) throws Exception {
        Properties properties = new Properties();
        try (InputStream is = Files.newInputStream(file.toPath())) {
            properties.load(is);
        }
        return properties;
    }

    /**
     * Runs the rewrite under test over a profile of the given content, and asserts it reported the
     * profile as rewritten.
     *
     * @return the rewritten profile file
     */
    private File rewrite(String content) throws Exception {
        String profileName = createProfile(content);
        File file = profileFile(profileName);

        Assertions.assertTrue(DynamicDataSourceManager.encryptProfilePassword(profileName),
                "the profile holds a plain text password, so it has to be rewritten");
        Assertions.assertEquals(0,
                leftOverTempFiles(file).size(), "a rewrite must not leave a temporary profile behind");
        return file;
    }

    @Test
    public void testDropsTheCommentsSavingTheProfileAlsoDrops() throws Exception {
        String rewritten = read(rewrite("# staging DB, rotate quarterly\n"
                + "workflowDriver=com.mysql.jdbc.Driver\n"
                + "\n"
                + "! the password below was keyed in by hand\n"
                + "workflowPassword=plaintext\n"
                + "workflowUser=root\n"));

        //a profile saved from the UI has always come back without the comments and the key order
        //keyed in by hand, so encrypting one on startup is held to the same expectation
        Assertions.assertFalse(rewritten.contains("staging DB"));
        Assertions.assertFalse(rewritten.contains("keyed in by hand"));

        Assertions.assertTrue(rewritten.contains("workflowPassword=" + ENVELOPE + "txetnialp" + ENVELOPE + "\n"));
        Assertions.assertTrue(rewritten.contains("workflowDriver=com.mysql.jdbc.Driver\n"));
        Assertions.assertTrue(rewritten.contains("workflowUser=root\n"));
    }

    @Test
    public void testKeepsTheMarkerTheImplementationNeeds() throws Exception {
        //without the marker the password is never decrypted again, and the datasource breaks
        File file = rewrite("# a comment\nworkflowUser=root\nworkflowPassword=plaintext\n");

        Assertions.assertTrue(read(file).contains("encryption="));
        Assertions.assertEquals("plaintext", load(file).getProperty(DynamicDataSourceManager.SECURE_FIELD));
    }

    @Test
    public void testKeepsAMarkerAlreadyInTheFile() throws Exception {
        //a hand keyed plain text password in a file that was encrypted before must not lose it
        File file = rewrite("encryption=an older salt\n"
                + "workflowUser=root\n"
                + "workflowPassword=plaintext\n");

        Assertions.assertEquals("an older salt", loadAsStored(file).getProperty("encryption"));
        Assertions.assertEquals("plaintext", load(file).getProperty(DynamicDataSourceManager.SECURE_FIELD));
    }

    @Test
    public void testProtectsThePasswordExactlyOnce() throws Exception {
        //the implementation encrypts the field in place while storing it, so a profile stored more
        //than once is encrypted more than once and never decrypts to what was keyed in
        File file = rewrite("workflowUser=root\nworkflowPassword=plaintext\n");

        Assertions.assertEquals(ENVELOPE + "txetnialp" + ENVELOPE,
                loadAsStored(file).getProperty(DynamicDataSourceManager.SECURE_FIELD));
    }

    @Test
    public void testNeverWritesThePasswordOutWhileItIsStillPlainText() throws Exception {
        //the password is only plain text up to the moment the implementation stores it, so no
        //second copy of the profile may exist under any other name before then
        final List<File> duringStore = new ArrayList<File>();
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        final File file = profileFile(profileName);

        onStore = new Runnable() {
            public void run() {
                duringStore.addAll(leftOverTempFiles(file));
            }
        };
        Assertions.assertTrue(DynamicDataSourceManager.encryptProfilePassword(profileName));

        Assertions.assertEquals(0, duringStore.size(), "the profile must not be copied anywhere while its password is still "
                + "plain text, " + duringStore + " was");
    }

    @Test
    public void testLeavesTheProfileAloneWhenTheImplementationProtectsNothing() throws Exception {
        propertiesFactory = new PropertiesFactory() {
            public Properties newProperties() {
                return new PlainProperties();
            }
        };

        final List<File> duringStore = new ArrayList<File>();
        String profileName = createProfile("# a comment\nworkflowUser=root\nworkflowPassword=plaintext\n");
        final File file = profileFile(profileName);
        byte[] original = Files.readAllBytes(file.toPath());

        onStore = new Runnable() {
            public void run() {
                duringStore.addAll(leftOverTempFiles(file));
            }
        };

        Assertions.assertFalse(DynamicDataSourceManager.encryptProfilePassword(profileName),
                "nothing was protected, so nothing may be reported as rewritten");
        Assertions.assertArrayEquals(original,
                Files.readAllBytes(file.toPath()), "the profile has to be left exactly as it was");
        Assertions.assertEquals(0, duringStore.size(), "a profile nothing protects must not be written out in plain text under "
                + "another name, " + duringStore + " was");
        Assertions.assertEquals(0, leftOverTempFiles(file).size());
    }

    @Test
    public void testAbandonsTheRewriteWhenSomebodyElseWroteToTheProfile() throws Exception {
        //the profile is shared with every other node and is saved without a lock, so a save landing
        //while the password is being encrypted has to win over the encryption nobody asked for
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        final File file = profileFile(profileName);
        final byte[] theirs = "workflowUser=root\nworkflowPassword=keyed in meanwhile\n".getBytes(StandardCharsets.ISO_8859_1);

        onStore = new Runnable() {
            public void run() {
                try {
                    Files.write(file.toPath(), theirs);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }
        };

        Assertions.assertFalse(DynamicDataSourceManager.encryptProfilePassword(profileName),
                "a profile somebody else wrote to must not be reported as rewritten");
        Assertions.assertArrayEquals(theirs, Files.readAllBytes(file.toPath()), "the save that was asked for has to survive the encryption that "
                + "was not");
        Assertions.assertEquals(0, leftOverTempFiles(file).size());
    }

    @Test
    public void testLeavesAnAlreadyEncryptedProfileAlone() throws Exception {
        //a second startup must not encrypt the password a first startup already encrypted
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        File file = profileFile(profileName);
        Assertions.assertTrue(DynamicDataSourceManager.encryptProfilePassword(profileName));
        byte[] encrypted = Files.readAllBytes(file.toPath());

        Assertions.assertFalse(DynamicDataSourceManager.encryptProfilePassword(profileName));
        Assertions.assertArrayEquals(encrypted, Files.readAllBytes(file.toPath()));
        Assertions.assertEquals("plaintext", load(file).getProperty(DynamicDataSourceManager.SECURE_FIELD));
    }

    @Test
    public void testLeavesAProfileWithNoPasswordAlone() throws Exception {
        String profileName = createProfile("workflowUser=root\nworkflowPassword=\n");
        File file = profileFile(profileName);
        byte[] original = Files.readAllBytes(file.toPath());

        Assertions.assertFalse(DynamicDataSourceManager.encryptProfilePassword(profileName));
        Assertions.assertArrayEquals(original, Files.readAllBytes(file.toPath()));
        Assertions.assertEquals(0, leftOverTempFiles(file).size());
    }

    @Test
    public void testLeavesAPasswordTheImplementationLeftAsPlainTextAlone() throws Exception {
        //without a key the implementation stores the password as plain text inside an envelope,
        //which every later startup then takes to be encrypted already
        propertiesFactory = new PropertiesFactory() {
            public Properties newProperties() {
                return new KeylessSecureProperties();
            }
        };
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        File file = profileFile(profileName);
        byte[] original = Files.readAllBytes(file.toPath());

        Assertions.assertFalse(DynamicDataSourceManager.encryptProfilePassword(profileName));
        Assertions.assertArrayEquals(original, Files.readAllBytes(file.toPath()));
        Assertions.assertEquals(0, leftOverTempFiles(file).size());
    }

    @Test
    public void testBuildsTheRewriteFromTheProfileAsFirstRead() throws Exception {
        //a profile written to and then written back to the very same bytes passes the check that it
        //is unchanged, so the rewrite must not have been built from what it held in between
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        final File file = profileFile(profileName);
        final byte[] original = Files.readAllBytes(file.toPath());

        onLoad = new Runnable() {
            public void run() {
                try {
                    Files.write(file.toPath(), "workflowUser=in between\nworkflowPassword=plaintext\n".getBytes(StandardCharsets.ISO_8859_1));
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }
        };
        onStore = new Runnable() {
            public void run() {
                try {
                    Files.write(file.toPath(), original);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }
        };

        Assertions.assertTrue(DynamicDataSourceManager.encryptProfilePassword(profileName));
        Assertions.assertEquals("root", load(file).getProperty("workflowUser"));
        Assertions.assertEquals("plaintext", load(file).getProperty(DynamicDataSourceManager.SECURE_FIELD));
    }

    @Test
    public void testRewritesTheFileASymbolicLinkPointsTo() throws Exception {
        //a profile kept elsewhere, e.g. by configuration management, and linked into the shared
        //directory has to stay linked, or a password rotated there is never seen again
        Path target = Files.createTempFile("app_datasource-target", ".properties");
        fixtures.add(target.toFile());
        Files.write(target, "workflowUser=root\nworkflowPassword=plaintext\n".getBytes(StandardCharsets.ISO_8859_1));

        String profileName = "junit-encrypt-" + PROFILE_COUNTER.incrementAndGet();
        File link = profileFile(profileName);
        try {
            Files.createSymbolicLink(link.toPath(), target);
        } catch (IOException | UnsupportedOperationException e) {
            Assumptions.abort("this file system or user cannot create a symbolic link" + ": " + e);
        }
        fixtures.add(link);

        Assertions.assertTrue(DynamicDataSourceManager.encryptProfilePassword(profileName));
        Assertions.assertTrue(Files.isSymbolicLink(link.toPath()), "the profile has to stay a link");
        Assertions.assertEquals(ENVELOPE + "txetnialp" + ENVELOPE,
                loadAsStored(target.toFile()).getProperty(DynamicDataSourceManager.SECURE_FIELD));
        Assertions.assertEquals(0, leftOverTempFiles(target.toFile()).size());
    }

    @Test
    public void testLeavesAProfileWithASecondHardLinkAlone() throws Exception {
        //replacing the profile would leave the second link holding the plain text password, and
        //every later change to the profile would no longer reach it
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        File file = profileFile(profileName);
        Assumptions.assumeTrue((Files.getFileAttributeView(file.toPath(), PosixFileAttributeView.class)) != null);
        File secondLink = new File(file.getParentFile(), file.getName() + ".link");
        Files.createLink(secondLink.toPath(), file.toPath());
        fixtures.add(secondLink);
        byte[] original = Files.readAllBytes(file.toPath());

        Assertions.assertFalse(DynamicDataSourceManager.encryptProfilePassword(profileName));
        Assertions.assertArrayEquals(original, Files.readAllBytes(file.toPath()));
        Assertions.assertEquals(0, leftOverTempFiles(file).size());
    }

    @Test
    public void testLeavesAReadOnlyProfileAloneWithoutCopyingIt() throws Exception {
        //a copy of a read-only profile is read-only too, so it can neither be overwritten nor, on
        //Windows, deleted again, which would leave the plain text password behind under a second
        //name on every startup
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        File file = profileFile(profileName);
        Path path = file.toPath();
        boolean posix = Files.getFileAttributeView(path, PosixFileAttributeView.class) != null;
        if (posix) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("r--------"));
        } else {
            Files.setAttribute(path, "dos:readonly", true);
        }
        try {
            Assumptions.assumeFalse(Files.isWritable(path), "root can write to a read-only file");
            byte[] original = Files.readAllBytes(path);
            String account = accountRunningThis(path.getParent());

            List<String> warnings = new ArrayList<String>();
            try (MockedStatic<LogUtil> log = recordWarnings(warnings)) {
                Assertions.assertFalse(DynamicDataSourceManager.encryptProfilePassword(profileName));
            }
            Assertions.assertArrayEquals(original, Files.readAllBytes(path));
            Assertions.assertEquals(0,
                    leftOverTempFiles(file).size(), "a read-only profile must not be copied at all");
            //the name the process was started under is a bare user name on Windows, or ? for an
            //account missing from the system's list of users, unlike the name every other reason uses
            Assertions.assertEquals(1, warnings.size());
            Assertions.assertTrue(warnings.get(0).contains(": it is read-only for " + account + ", which runs this,")
                    && warnings.get(0).contains("Make it writable for " + account + " to have it encrypted"), warnings.get(0));
        } finally {
            //Windows refuses to delete a read-only file, so it is made writable again for cleanup
            if (posix) {
                Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
            } else {
                Files.setAttribute(path, "dos:readonly", false);
            }
        }
    }

    @Test
    public void testNamesTheOwnerOfAReadOnlyProfileOwnedBySomebodyElse() throws Exception {
        //a profile installed by root is read-only for any other account Tomcat runs as, and making it
        //writable for that account, e.g. for every account, widens who can change the plain text
        //profile only to have it refused for its owner on the next startup, so the owner is named.
        //Only root can hand a file to another owner, and root can write to any file, so the profile
        //is made to read as one owned by somebody else and read-only instead.
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        File file = profileFile(profileName);
        final Path path = file.toPath().toRealPath();
        Assumptions.assumeTrue((Files.getFileAttributeView(path, PosixFileAttributeView.class)) != null);
        String account = accountRunningThis(path.getParent());
        byte[] original = Files.readAllBytes(path);

        final UserPrincipal somebodyElse = mock(UserPrincipal.class);
        when(somebodyElse.getName()).thenReturn("somebody-else");
        Answer<Object> ownedBySomebodyElse = new Answer<Object>() {
            public Object answer(InvocationOnMock invocation) throws Throwable {
                String method = invocation.getMethod().getName();
                if (path.equals(invocation.getArguments().length > 0 ? invocation.getArguments()[0] : null)) {
                    if ("isWritable".equals(method)) {
                        return false;
                    }
                    if ("getOwner".equals(method)) {
                        return somebodyElse;
                    }
                }
                return invocation.callRealMethod();
            }
        };

        List<String> warnings = new ArrayList<String>();
        try (MockedStatic<LogUtil> log = recordWarnings(warnings);
                MockedStatic<Files> files = Mockito.mockStatic(Files.class, ownedBySomebodyElse)) {
            Assertions.assertFalse(DynamicDataSourceManager.encryptProfilePassword(profileName));
        }

        Assertions.assertArrayEquals(original, Files.readAllBytes(path));
        Assertions.assertEquals(0, leftOverTempFiles(file).size());
        Assertions.assertEquals(1, warnings.size());
        Assertions.assertTrue(warnings.get(0).contains(": it is owned by somebody-else rather than by " + account + ", which runs this,")
                && warnings.get(0).contains("Make " + account + " its owner, give it a group " + account + " is a member of, and make it writable for " + account + " to have it encrypted"), warnings.get(0));
    }

    /**
     * Gives a file an access control entry it would not get from its directory, the way an
     * administrator granting a service account access to the profile would, so that a rewrite
     * dropping it can be told apart from one keeping it.
     */
    private void grantExtraAccess(Path file) throws Exception {
        AclFileAttributeView view = Files.getFileAttributeView(file, AclFileAttributeView.class);
        List<AclEntry> acl = new ArrayList<AclEntry>(view.getAcl());
        acl.add(0, AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(view.getOwner())
                .setPermissions(AclEntryPermission.READ_NAMED_ATTRS)
                .build());
        view.setAcl(acl);
    }

    @Test
    public void testKeepsWhoCanReachTheProfile() throws Exception {
        //the profile is replaced rather than written to in place, so whatever decides who can reach
        //it has to be carried over to its replacement, or an account it was shared with is locked out
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        File file = profileFile(profileName);
        Path path = file.toPath();

        PosixFileAttributeView posixView = Files.getFileAttributeView(path, PosixFileAttributeView.class);
        AclFileAttributeView aclView = Files.getFileAttributeView(path, AclFileAttributeView.class);
        Assumptions.assumeTrue(posixView != null || aclView != null,
                "this file system has neither posix ownership nor access control lists");

        PosixFileAttributes posixBefore = null;
        if (posixView != null) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-r-----"));
            posixBefore = posixView.readAttributes();
        }
        List<AclEntry> aclBefore = null;
        if (aclView != null) {
            grantExtraAccess(path);
            aclBefore = aclView.getAcl();
        }

        Assertions.assertTrue(DynamicDataSourceManager.encryptProfilePassword(profileName));
        Assertions.assertEquals(ENVELOPE + "txetnialp" + ENVELOPE,
                loadAsStored(file).getProperty(DynamicDataSourceManager.SECURE_FIELD));

        if (posixBefore != null) {
            PosixFileAttributes after = Files.readAttributes(path, PosixFileAttributes.class);
            Assertions.assertEquals(posixBefore.owner(), after.owner());
            Assertions.assertEquals(posixBefore.group(), after.group());
            Assertions.assertEquals(PosixFilePermissions.toString(posixBefore.permissions()),
                    PosixFilePermissions.toString(after.permissions()));
        }
        if (aclBefore != null) {
            Assertions.assertEquals(aclBefore,
                    Files.getFileAttributeView(path, AclFileAttributeView.class).getAcl(), "the access control list has to be carried over, entries granted on "
                    + "the profile itself included");
        }
    }

    @Test
    public void testGetReasonNotReplaceableRejectsAccessThatWasNotCarriedOver() throws Exception {
        //a copy carries over only what this process is allowed to carry over, without failing, so
        //what it left out has to be caught before the copy takes the place of the profile
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        File file = profileFile(profileName);
        Path path = file.toPath();
        Path tempFile = DynamicDataSourceManager.createProfileTempFile(file);
        Assertions.assertNull(DynamicDataSourceManager.getReasonNotReplaceable(path, tempFile),
                "a copy carrying everything over can replace the profile");

        if (Files.getFileAttributeView(path, PosixFileAttributeView.class) != null) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-r-----"));
            Files.setPosixFilePermissions(tempFile, PosixFilePermissions.fromString("rw-------"));
            String reason = DynamicDataSourceManager.getReasonNotReplaceable(path, tempFile);
            Assertions.assertNotNull(reason, "permissions that were not carried over have to be caught");
            Assertions.assertTrue(reason.contains("permissions"), reason);
            Assertions.assertTrue(reason.endsWith("to have it encrypted"),
                    "the reason has to say what would let the profile be encrypted");
        } else if (Files.getFileAttributeView(path, AclFileAttributeView.class) != null) {
            grantExtraAccess(path);
            String reason = DynamicDataSourceManager.getReasonNotReplaceable(path, tempFile);
            Assertions.assertNotNull(reason, "an access control list that was not carried over has to be caught");
            Assertions.assertTrue(reason.contains("access control list"), reason);
            Assertions.assertTrue(reason.contains("Full control of the folder it is in, inheritable to files")
                    && reason.contains("icacls /setowner") && reason.endsWith("to have it encrypted"),
                    "the reason has to say what would let the profile be encrypted");
        } else {
            Assumptions.assumeTrue(false, "this file system has neither posix ownership nor access control lists");
        }
    }

    /**
     * Looks up the first of the given groups that exists here and is not the given group, as the
     * names of the groups every Linux has differ between distributions.
     */
    private GroupPrincipal anotherGroup(UserPrincipalLookupService lookup, GroupPrincipal not, String... names) {
        for (String name : names) {
            try {
                GroupPrincipal group = lookup.lookupPrincipalByGroupName(name);
                if (!group.equals(not)) {
                    return group;
                }
            } catch (IOException e) {
                //no such group here
            }
        }
        return null;
    }

    @Test
    public void testGetReasonNotReplaceableRejectsAnOwnerOrGroupThatWasNotCarriedOver() throws Exception {
        //a copy made by anybody but root keeps the owner and the group of whoever made it whenever it
        //is not allowed to carry over those of the profile, and replacing the profile with it would
        //then lock the owner of the profile, or the accounts sharing it through its group, out of it.
        //Only root can hand the copy to another owner or group, so only root can set this up.
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        File file = profileFile(profileName);
        Path path = file.toPath();
        PosixFileAttributeView view = Files.getFileAttributeView(path, PosixFileAttributeView.class);
        Assumptions.assumeTrue(view != null, "this file system has no posix ownership");
        Assumptions.assumeTrue("root".equals(view.getOwner().getName()),
                "only root can change the owner or the group of a file to set this up");

        UserPrincipalLookupService lookup = path.getFileSystem().getUserPrincipalLookupService();
        UserPrincipal anotherOwner;
        try {
            anotherOwner = lookup.lookupPrincipalByName("nobody");
        } catch (UserPrincipalNotFoundException e) {
            anotherOwner = null;
        }
        GroupPrincipal anotherGroup = anotherGroup(lookup, view.readAttributes().group(), "nogroup", "nobody", "daemon", "bin");
        Assumptions.assumeTrue(anotherOwner != null && anotherGroup != null,
                "this system has no other user or group to hand the copy to");

        Path tempFile = DynamicDataSourceManager.createProfileTempFile(file);
        PosixFileAttributeView tempView = Files.getFileAttributeView(tempFile, PosixFileAttributeView.class);
        Assertions.assertNull(DynamicDataSourceManager.getReasonNotReplaceable(path, tempFile),
                "a copy carrying everything over can replace the profile");

        tempView.setOwner(anotherOwner);
        String reason = DynamicDataSourceManager.getReasonNotReplaceable(path, tempFile);
        Assertions.assertNotNull(reason, "an owner that was not carried over has to be caught");
        Assertions.assertTrue(reason.contains("owned by") && reason.endsWith("to have it encrypted"), reason);

        tempView.setOwner(view.getOwner());
        tempView.setGroup(anotherGroup);
        reason = DynamicDataSourceManager.getReasonNotReplaceable(path, tempFile);
        Assertions.assertNotNull(reason, "a group that was not carried over has to be caught");
        Assertions.assertTrue(reason.contains("its group") && reason.endsWith("to have it encrypted"), reason);
    }

    @Test
    public void testForcesTheRewriteToDiskBeforeMovingItIntoPlace() throws Exception {
        //on a file system that does not order a write and a move, a crash right after the move can
        //leave the profile empty unless the rewrite already reached the disk
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        final File file = profileFile(profileName);
        final List<String> forced = new ArrayList<String>();

        Answer<Object> forceRecorder = new Answer<Object>() {
            public Object answer(InvocationOnMock invocation) throws Throwable {
                Object[] arguments = invocation.getArguments();
                Path opened = arguments.length > 0 && arguments[0] instanceof Path ? (Path) arguments[0] : null;
                if (!"open".equals(invocation.getMethod().getName()) || opened == null
                        || !opened.getFileName().toString().endsWith(".tmp")) {
                    return invocation.callRealMethod();
                }

                //what the rewrite and the profile hold at the moment the rewrite is forced to disk
                final Path tempFile = opened;
                FileChannel channel = mock(FileChannel.class);
                doAnswer(new Answer<Object>() {
                    public Object answer(InvocationOnMock force) throws Throwable {
                        forced.add("metadata=" + force.getArgument(0)
                                + " rewrite=" + loadAsStored(tempFile.toFile()).getProperty(DynamicDataSourceManager.SECURE_FIELD)
                                + " profile=" + loadAsStored(file).getProperty(DynamicDataSourceManager.SECURE_FIELD));
                        return null;
                    }
                }).when(channel).force(anyBoolean());
                return channel;
            }
        };

        try (MockedStatic<FileChannel> channels = Mockito.mockStatic(FileChannel.class, forceRecorder)) {
            Assertions.assertTrue(DynamicDataSourceManager.encryptProfilePassword(profileName));
        }

        Assertions.assertEquals("[metadata=true rewrite=" + ENVELOPE + "txetnialp" + ENVELOPE + " profile=plaintext]",
                forced.toString(),
                "the rewrite has to be forced to disk, length included, once it holds the "
                + "encrypted profile and before it replaces the profile");
    }

    @Test
    public void testRejectsAProfileNameOutsideTheSharedDirectory() throws Exception {
        try {
            DynamicDataSourceManager.encryptProfilePassword("/../../junit-encrypt-outside");
            Assertions.fail("a profile name has to be validated the way every other profile method validates it");
        } catch (IllegalArgumentException e) {
            //expected
        }
    }

    @Test
    public void testRewrittenFileStillLoads() throws Exception {
        File file = rewrite("# a comment\n"
                + "workflowUser=root\n"
                + "workflowUrl=jdbc:mysql://localhost/jwdb?useSSL=false\n"
                + "workflowPassword=plain text with spaces\n");

        Properties properties = load(file);
        Assertions.assertEquals("plain text with spaces", properties.getProperty(DynamicDataSourceManager.SECURE_FIELD));
        Assertions.assertEquals("root", properties.getProperty("workflowUser"));
        Assertions.assertEquals("jdbc:mysql://localhost/jwdb?useSSL=false", properties.getProperty("workflowUrl"));
    }

    @Test
    public void testKeepsAValueNeedingEscapes() throws Exception {
        //Properties#store escapes these on the way out, and the profile still has to read back
        //as the profile it was
        String awkward = " lead=ing:and\\back \té中";
        File file = rewrite("workflowUser=root\n"
                + "workflowPassword=\\ lead\\=ing\\:and\\\\back \\t\\u00e9\\u4e2d\n");

        Assertions.assertEquals(awkward, load(file).getProperty(DynamicDataSourceManager.SECURE_FIELD));
    }

    @Test
    public void testVerifyProfileRejectsALostKey() throws Exception {
        Properties expected = new Properties();
        expected.setProperty("workflowUser", "root");
        Properties rewritten = new Properties();

        try {
            DynamicDataSourceManager.verifyProfile(expected, rewritten);
            Assertions.fail("a profile that lost a key has to be rejected");
        } catch (IOException e) {
            Assertions.assertTrue(e.getMessage().contains("workflowUser"));
        }
    }

    @Test
    public void testIsProfileUnchangedOnAProfileNobodyWroteTo() throws Exception {
        File file = writeProfile("# staging DB, rotate quarterly\nworkflowUser=root\n");
        byte[] original = Files.readAllBytes(file.toPath());

        Assertions.assertTrue(DynamicDataSourceManager.isProfileUnchanged(file, original));
    }

    @Test
    public void testIsProfileUnchangedRejectsASaveThatChangedNoValue() throws Exception {
        File file = writeProfile("workflowUser=root\n");
        byte[] original = Files.readAllBytes(file.toPath());

        //writeProperty saves the profile through Properties#store, which stores a timestamp of its
        //own, so even a save leaving every value as it was has to be seen
        Properties properties = new Properties();
        try (InputStream is = Files.newInputStream(file.toPath())) {
            properties.load(is);
        }
        try (OutputStream os = Files.newOutputStream(file.toPath())) {
            properties.store(os, "");
        }

        Assertions.assertFalse(DynamicDataSourceManager.isProfileUnchanged(file, original));
    }

    @Test
    public void testIsProfileUnchangedRejectsAHalfWrittenProfile() throws Exception {
        File file = writeProfile("workflowUser=root\nworkflowPassword=secret\n");
        byte[] original = Files.readAllBytes(file.toPath());

        //a profile caught halfway through a write reads back as a valid profile of its own, which
        //Properties#load accepts without complaint, so only the bytes tell the two apart
        Files.write(file.toPath(), "workflowUser=root\n".getBytes(StandardCharsets.ISO_8859_1));

        Assertions.assertFalse(DynamicDataSourceManager.isProfileUnchanged(file, original));
    }

    @Test
    public void testIsProfileUnchangedRejectsAProfileItCannotRead() throws Exception {
        File file = writeProfile("workflowUser=root\n");
        byte[] original = Files.readAllBytes(file.toPath());
        Assertions.assertTrue(file.delete());

        Assertions.assertFalse(DynamicDataSourceManager.isProfileUnchanged(file, original));
    }

    @Test
    public void testOnStartupReportsTheProfileAsEncryptedEvenWhenTheCacheIsClosed() throws Exception {
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        File file = profileFile(profileName);

        //a wrong password fails the application context on startup, which closes the cache before
        //the profile is encrypted, so evicting the profile from it throws only after the rewrite
        Cache closedCache = mock(Cache.class);
        doThrow(new IllegalStateException("Cache[org.joget.cache.DATASOURCE_CACHE] is closed"))
                .when(closedCache).remove(anyString());

        Field cacheField = DynamicDataSourceManager.class.getDeclaredField("cache");
        cacheField.setAccessible(true);
        Object originalCache = cacheField.get(null);
        cacheField.set(null, closedCache);
        try {
            Assertions.assertTrue(DynamicDataSourceManager.encryptProfilePasswordOnStartup(profileName),
                    "the profile was rewritten, so it must not be reported as unable to be encrypted");
        } finally {
            cacheField.set(null, originalCache);
        }

        Assertions.assertEquals(ENVELOPE + "txetnialp" + ENVELOPE,
                loadAsStored(file).getProperty(DynamicDataSourceManager.SECURE_FIELD));
    }

    @Test
    public void testOnStartupLeavesTheProfileAloneWhenEncryptingItThrowsAnError() throws Exception {
        //an error, e.g. a class of the implementation that cannot be loaded, must neither fail the
        //deployment nor stop the profiles after this one from being encrypted
        propertiesFactory = new PropertiesFactory() {
            public Properties newProperties() {
                return new FakeSecureProperties() {
                    @Override
                    public void store(OutputStream out, String comments) throws IOException {
                        throw new NoClassDefFoundError("org/joget/SomeEncryptionDependency");
                    }
                };
            }
        };
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        File file = profileFile(profileName);
        byte[] original = Files.readAllBytes(file.toPath());

        Assertions.assertFalse(DynamicDataSourceManager.encryptProfilePasswordOnStartup(profileName),
                "a profile that could not be encrypted must not be reported as encrypted");
        Assertions.assertArrayEquals(original, Files.readAllBytes(file.toPath()));
        Assertions.assertEquals(0, leftOverTempFiles(file).size());
    }

    @Test
    public void testDeletesTheTempFilesARewriteCutShortLeftBehind() throws Exception {
        //a rewrite killed between copying the profile and overwriting the copy leaves the plain text
        //password behind under a second name, and the next startup finds the profile encrypted
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        File file = profileFile(profileName);
        Assertions.assertTrue(DynamicDataSourceManager.encryptProfilePassword(profileName));
        byte[] encrypted = Files.readAllBytes(file.toPath());

        byte[] plainText = "workflowUser=root\nworkflowPassword=plaintext\n".getBytes(StandardCharsets.ISO_8859_1);
        File leftOver = new File(file.getParentFile(), file.getName() + "1234567890.tmp");
        Files.write(leftOver.toPath(), plainText);
        //named like one, but not the way createProfileTempFile() names it
        File notLeftOver = new File(file.getParentFile(), file.getName() + ".backup.tmp");
        fixtures.add(notLeftOver);
        Files.write(notLeftOver.toPath(), plainText);
        //a profile whose file name starts with the whole file name of this one, which is not one
        File otherProfile = profileFile(profileName + DynamicDataSourceManager.FILE_EXTENSION + "5");
        fixtures.add(otherProfile);
        Files.write(otherProfile.toPath(), plainText);
        //left behind by a profile deleted before this startup, e.g. through another node, which no
        //profile on this startup would ever be looked at for
        File orphan = profileFile(profileName + "-deleted");
        fixtures.add(orphan);
        File orphanLeftOver = new File(file.getParentFile(), orphan.getName() + "1234567890.tmp");
        Files.write(orphanLeftOver.toPath(), plainText);
        //named like one, but a folder, which a rewrite never leaves behind
        File folder = new File(file.getParentFile(), file.getName() + "987654321.tmp");
        Assertions.assertTrue(folder.mkdir());

        encryptOnStartup(profileName);
        Assertions.assertArrayEquals(encrypted, Files.readAllBytes(file.toPath()));
        Assertions.assertFalse(leftOver.exists(),
                "a temporary file left behind has to be deleted, the profile already encrypted or not");
        Assertions.assertFalse(orphanLeftOver.exists(),
                "a temporary file left behind has to be deleted, its profile still there or not");
        Assertions.assertTrue(notLeftOver.exists(),
                "only a file named the way createProfileTempFile() names one may be deleted");
        Assertions.assertTrue(folder.isDirectory(), "only a regular file may be deleted");
        Assertions.assertArrayEquals(plainText, Files.readAllBytes(otherProfile.toPath()));
    }

    @Test
    public void testListsTheSharedDirectoryOnceHoweverManyProfilesItHolds() throws Exception {
        //the shared directory can hold a profile for every tenant, so listing it once per profile
        //grows with the square of the number of tenants
        String[] profileNames = new String[3];
        for (int i = 0; i < profileNames.length; i++) {
            profileNames[i] = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        }

        final AtomicInteger listings = new AtomicInteger();
        Answer<Object> countListings = new Answer<Object>() {
            public Object answer(InvocationOnMock invocation) throws Throwable {
                if ("newDirectoryStream".equals(invocation.getMethod().getName())) {
                    listings.incrementAndGet();
                }
                return invocation.callRealMethod();
            }
        };
        encryptOnStartup(countListings, profileNames);

        Assertions.assertEquals(1, listings.get());
        for (String profileName : profileNames) {
            Assertions.assertEquals(ENVELOPE + "txetnialp" + ENVELOPE,
                    loadAsStored(profileFile(profileName)).getProperty(DynamicDataSourceManager.SECURE_FIELD));
        }
    }

    @Test
    public void testDeletesTheTempFilesLeftBesideAFileAProfileLinksTo() throws Exception {
        //a profile linked to a file kept elsewhere has that file rewritten, so a rewrite of it cut
        //short leaves its temporary file beside that file, named after it. That file can itself be
        //named like a temporary file, which must not stop the profile from being encrypted.
        Path target = Files.createTempFile("app_datasource-target", ".tmp");
        fixtures.add(target.toFile());
        Files.write(target, "workflowUser=root\nworkflowPassword=plaintext\n".getBytes(StandardCharsets.ISO_8859_1));
        File leftOver = new File(target.getParent().toFile(), target.getFileName() + "1234567890.tmp");
        Files.write(leftOver.toPath(), "workflowUser=root\nworkflowPassword=plaintext\n".getBytes(StandardCharsets.ISO_8859_1));
        //named after that file and ending in .tmp, but not the way createProfileTempFile() names one
        File notLeftOver = new File(target.getParent().toFile(), target.getFileName() + ".backup.tmp");
        fixtures.add(notLeftOver);
        Files.write(notLeftOver.toPath(), "workflowUser=root\nworkflowPassword=plaintext\n".getBytes(StandardCharsets.ISO_8859_1));

        String profileName = "junit-encrypt-" + PROFILE_COUNTER.incrementAndGet();
        File link = profileFile(profileName);
        try {
            Files.createSymbolicLink(link.toPath(), target);
        } catch (IOException | UnsupportedOperationException e) {
            Assumptions.abort("this file system or user cannot create a symbolic link" + ": " + e);
        }
        fixtures.add(link);

        List<String> warnings = new ArrayList<String>();
        try (MockedStatic<LogUtil> log = recordWarnings(warnings)) {
            encryptOnStartup(profileName);
        }

        Assertions.assertEquals(new ArrayList<String>(), warnings);
        Assertions.assertFalse(leftOver.exists(),
                "a temporary file left behind has to be deleted beside the file the profile links to");
        Assertions.assertTrue(notLeftOver.exists(),
                "only a file named the way createProfileTempFile() names one may be deleted");
        Assertions.assertEquals(ENVELOPE + "txetnialp" + ENVELOPE,
                loadAsStored(target.toFile()).getProperty(DynamicDataSourceManager.SECURE_FIELD));
    }

    @Test
    public void testLeavesTheProfileAloneWhenItsTempFileIsDeletedFromUnderIt() throws Exception {
        //another node starting up at the same moment deletes the temporary files it finds beside the
        //profile, and a temporary file created again in its place would not carry over the access
        //rights copied from the profile, so the rewrite has to give up instead
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        File file = profileFile(profileName);
        byte[] original = Files.readAllBytes(file.toPath());

        Answer<Object> deleteAfterCopy = new Answer<Object>() {
            public Object answer(InvocationOnMock invocation) throws Throwable {
                Object result = invocation.callRealMethod();
                Object[] arguments = invocation.getArguments();
                if ("copy".equals(invocation.getMethod().getName()) && arguments.length > 1
                        && arguments[1] instanceof Path && ((Path) arguments[1]).getFileName().toString().endsWith(".tmp")) {
                    ((Path) arguments[1]).toFile().delete();
                }
                return result;
            }
        };

        try (MockedStatic<Files> files = Mockito.mockStatic(Files.class, deleteAfterCopy)) {
            Assertions.assertFalse(DynamicDataSourceManager.encryptProfilePasswordOnStartup(profileName),
                    "a rewrite whose temporary file is gone must not be reported as encrypted");
        }

        Assertions.assertArrayEquals(original, Files.readAllBytes(file.toPath()));
        Assertions.assertEquals(0, leftOverTempFiles(file).size());
    }

    @Test
    public void testDeletesTheTempFilesLeftBehindBeforeEncryptingAnyProfile() throws Exception {
        //a startup killed while it encrypts a profile, e.g. one stuck on a slow share, must already
        //have deleted the plain text copies an earlier startup left behind
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        File file = profileFile(profileName);
        final String leftOverName = file.getName() + "1234567890.tmp";
        Files.write(new File(file.getParentFile(), leftOverName).toPath(),
                "workflowUser=root\nworkflowPassword=plaintext\n".getBytes(StandardCharsets.ISO_8859_1));

        final List<String> steps = new ArrayList<String>();
        Answer<Object> recordSteps = new Answer<Object>() {
            public Object answer(InvocationOnMock invocation) throws Throwable {
                String method = invocation.getMethod().getName();
                Object[] arguments = invocation.getArguments();
                if ("deleteIfExists".equals(method) && ((Path) arguments[0]).getFileName().toString().equals(leftOverName)) {
                    steps.add("sweep");
                } else if ("copy".equals(method)) {
                    steps.add("encrypt");
                }
                return invocation.callRealMethod();
            }
        };
        encryptOnStartup(recordSteps, profileName);

        Assertions.assertEquals(Arrays.asList("sweep", "encrypt"), steps);
    }

    @Test
    public void testStillEncryptsTheProfilesWhenLookingForTempFilesThrows() throws Exception {
        //a folder can refuse to be listed with an unchecked exception too, e.g. a SecurityException
        //or a DirectoryIteratorException, which must not keep any profile from being encrypted
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        Answer<Object> refuseListing = new Answer<Object>() {
            public Object answer(InvocationOnMock invocation) throws Throwable {
                if ("newDirectoryStream".equals(invocation.getMethod().getName())) {
                    throw new SecurityException("listing refused");
                }
                return invocation.callRealMethod();
            }
        };

        List<String> warnings = new ArrayList<String>();
        try (MockedStatic<LogUtil> log = recordWarnings(warnings)) {
            encryptOnStartup(refuseListing, profileName);
        }

        Assertions.assertEquals(1, warnings.size());
        Assertions.assertTrue(warnings.get(0).startsWith("Unable to look for temporary files left behind in ")
                && warnings.get(0).endsWith("listing refused"), warnings.get(0));
        Assertions.assertEquals(ENVELOPE + "txetnialp" + ENVELOPE,
                loadAsStored(profileFile(profileName)).getProperty(DynamicDataSourceManager.SECURE_FIELD));
    }

    @Test
    public void testKeepsAProfileWhoseFileIsNamedLikeATempFileOfAnother() throws Exception {
        //a profile can link to a file named like a temporary file of another profile, e.g. one kept
        //as app_datasource-a.properties5.tmp, which is the profile itself and must never be deleted
        String otherProfileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        File otherProfile = profileFile(otherProfileName);
        File target = new File(otherProfile.getParentFile(), otherProfile.getName() + "5.tmp");
        fixtures.add(target);
        Files.write(target.toPath(), "workflowUser=root\nworkflowPassword=plaintext\n".getBytes(StandardCharsets.ISO_8859_1));

        String profileName = "junit-encrypt-" + PROFILE_COUNTER.incrementAndGet();
        File link = profileFile(profileName);
        try {
            Files.createSymbolicLink(link.toPath(), target.toPath());
        } catch (IOException | UnsupportedOperationException e) {
            Assumptions.abort("this file system or user cannot create a symbolic link" + ": " + e);
        }
        fixtures.add(link);

        List<String> warnings = new ArrayList<String>();
        try (MockedStatic<LogUtil> log = recordWarnings(warnings)) {
            encryptOnStartup(profileName, otherProfileName);
        }

        Assertions.assertEquals(new ArrayList<String>(), warnings);
        Assertions.assertTrue(target.isFile(), "the file a profile links to must never be deleted as a temporary file");
        Assertions.assertEquals(ENVELOPE + "txetnialp" + ENVELOPE,
                loadAsStored(target).getProperty(DynamicDataSourceManager.SECURE_FIELD));
        Assertions.assertEquals(ENVELOPE + "txetnialp" + ENVELOPE,
                loadAsStored(otherProfile).getProperty(DynamicDataSourceManager.SECURE_FIELD));
    }

    @Test
    public void testSaysWhenTheFolderOfAReadOnlyProfileCannotBeWrittenTo() throws Exception {
        //the copy that would replace the profile is created in the profile's own folder, so a folder
        //this process cannot create a file in has to be named too, or making the profile writable,
        //as asked, only has it refused there on the next startup. The account is still named the
        //way the file system names it where that can be found without writing anything.
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        File file = profileFile(profileName);
        final Path path = file.toPath().toRealPath();
        String account = accountRunningThis(path.getParent());
        byte[] original = Files.readAllBytes(path);

        Answer<Object> folderNotWritable = new Answer<Object>() {
            public Object answer(InvocationOnMock invocation) throws Throwable {
                String method = invocation.getMethod().getName();
                Object[] arguments = invocation.getArguments();
                if ("isWritable".equals(method) && path.equals(arguments[0])) {
                    return false;
                }
                if ("createTempFile".equals(method) && path.getParent().equals(arguments[0])) {
                    throw new AccessDeniedException(String.valueOf(arguments[0]));
                }
                return invocation.callRealMethod();
            }
        };

        List<String> warnings = new ArrayList<String>();
        try (MockedStatic<LogUtil> log = recordWarnings(warnings);
                MockedStatic<Files> files = Mockito.mockStatic(Files.class, folderNotWritable)) {
            Assertions.assertFalse(DynamicDataSourceManager.encryptProfilePassword(profileName));
        }

        Assertions.assertArrayEquals(original, Files.readAllBytes(path));
        Assertions.assertEquals(0, leftOverTempFiles(file).size());
        Assertions.assertEquals(1, warnings.size());
        Assertions.assertTrue(warnings.get(0).contains(" cannot create files in the folder it is in, leaving it as it is.")
                && warnings.get(0).contains(" create files in " + path.getParent() + " to have it encrypted"), warnings.get(0));
        if (Files.isDirectory(Paths.get("/proc/self"))) {
            Assertions.assertTrue(warnings.get(0).contains(": it is read-only for " + account + ", which runs this, and " + account + " cannot create files"), warnings.get(0));
        }
    }

    @Test
    public void testNamesNoChangeForAProfileOnAReadOnlyFileSystem() throws Exception {
        //nothing can be made writable, or handed to another owner, on a read-only file system, e.g.
        //a read-only volume, so no such change is asked for
        String profileName = createProfile("workflowUser=root\nworkflowPassword=plaintext\n");
        File file = profileFile(profileName);
        final Path path = file.toPath().toRealPath();
        byte[] original = Files.readAllBytes(path);
        final FileStore readOnly = mock(FileStore.class);
        when(readOnly.isReadOnly()).thenReturn(true);

        Answer<Object> onAReadOnlyFileSystem = new Answer<Object>() {
            public Object answer(InvocationOnMock invocation) throws Throwable {
                String method = invocation.getMethod().getName();
                Object[] arguments = invocation.getArguments();
                if ("isWritable".equals(method) && path.equals(arguments[0])) {
                    return false;
                }
                if ("getFileStore".equals(method) && path.equals(arguments[0])) {
                    return readOnly;
                }
                return invocation.callRealMethod();
            }
        };

        List<String> warnings = new ArrayList<String>();
        try (MockedStatic<LogUtil> log = recordWarnings(warnings);
                MockedStatic<Files> files = Mockito.mockStatic(Files.class, onAReadOnlyFileSystem)) {
            Assertions.assertFalse(DynamicDataSourceManager.encryptProfilePassword(profileName));
        }

        Assertions.assertArrayEquals(original, Files.readAllBytes(path));
        Assertions.assertEquals(1, warnings.size());
        Assertions.assertTrue(warnings.get(0).contains(": it is on a read-only file system, leaving it as it is. Keep it on a file system ")
                && !warnings.get(0).contains("Make "), warnings.get(0));
    }
}
