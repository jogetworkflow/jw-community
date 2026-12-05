package org.joget.web.presence;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import org.apache.commons.io.FileUtils;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.SetupManager;
import org.joget.directory.model.User;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

/**
 * Verifies that a presence stream only receives the list of its own page in its own profile,
 * that the notifier reaches every profile, that pages the user cannot design are not tracked,
 * and that session ids are never stored. Each test uses its own pages, since the presence
 * state is static.
 */
public class PresenceManagerIsolationTest {

    private static final String HASH = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static File home;
    private static ExecutorService originalExecutor;
    private static BiPredicate<HttpServletRequest, String> originalPathCheck;
    private static final Map<String, HttpSession> sessions = new HashMap<>();

    static {
        // set before SetupManager is first loaded, it reads wflow.home once
        try {
            home = Files.createTempDirectory("presence-test").toFile();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        System.setProperty(SetupManager.SYSTEM_PROPERTY_WFLOW_HOME, home.getAbsolutePath());
    }

    @BeforeAll
    public static void setUpClass() {
        originalExecutor = PresenceManager.executorService;
        PresenceManager.executorService = Executors.newSingleThreadExecutor();
        originalPathCheck = PresenceManager.pathCheck;
        // stands in for the app designer check, which needs the app service
        PresenceManager.pathCheck = (request, path) -> PresenceManager.getAppPage(request.getContextPath(), path) != null && !path.contains("/forbidden/");
    }

    @AfterAll
    public static void tearDownClass() {
        PresenceManager.executorService.shutdownNow();
        PresenceManager.executorService = originalExecutor;
        PresenceManager.pathCheck = originalPathCheck;
        FileUtils.deleteQuietly(home);
    }

    @BeforeEach
    public void setUp() {
        System.setProperty(HostManager.SYSTEM_PROPERTY_VIRTUALHOST, "true");
        sessions.clear();
    }

    @AfterEach
    public void tearDown() throws Exception {
        flush();
        PresenceManager.stopNotifier();
        // stopNotifier also stops the writer
        PresenceManager.executorService = Executors.newSingleThreadExecutor();
        System.clearProperty(HostManager.SYSTEM_PROPERTY_VIRTUALHOST);
        FileUtils.cleanDirectory(home);
    }

    private static void check(boolean condition, String message) {
        Assertions.assertTrue(condition, message);
    }

    private static void checkEquals(Object expected, Object actual) {
        Assertions.assertEquals(expected, actual);
    }

    private static void flush() throws Exception {
        PresenceManager.executorService.submit(() -> { }).get(10, TimeUnit.SECONDS);
    }

    private static void inProfile(String profile, Runnable runnable) {
        HostManager.setCurrentProfile(profile);
        try {
            runnable.run();
        } finally {
            HostManager.resetProfile();
        }
    }

    /** A session that keeps its attributes, one per session id. */
    private static HttpSession session(String sessionId) {
        HttpSession session = sessions.get(sessionId);
        if (session == null) {
            final Map<String, Object> attributes = new HashMap<>();
            session = Mockito.mock(HttpSession.class);
            Mockito.when(session.getId()).thenReturn(sessionId);
            Mockito.doAnswer(i -> attributes.put(i.getArgument(0), i.getArgument(1))).when(session).setAttribute(Mockito.anyString(), Mockito.any());
            Mockito.when(session.getAttribute(Mockito.anyString())).thenAnswer(i -> attributes.get(i.getArgument(0)));
            sessions.put(sessionId, session);
        }
        return session;
    }

    private static HttpServletRequest request(String sessionId, String path) {
        HttpServletRequest request = Mockito.mock(HttpServletRequest.class);
        HttpSession session = session(sessionId);
        Mockito.when(request.getSession()).thenReturn(session);
        Mockito.when(request.getSession(false)).thenReturn(session);
        Mockito.when(request.getContextPath()).thenReturn("/jw");
        Mockito.when(request.getHeader("referer")).thenReturn("http://localhost:8080" + path);
        Mockito.when(request.getRequestURI()).thenReturn("/jw/web/presence");
        return request;
    }

    private static AsyncContext asyncContext(PrintWriter writer) throws Exception {
        ServletResponse response = Mockito.mock(ServletResponse.class);
        Mockito.when(response.getWriter()).thenReturn(writer);
        AsyncContext ac = Mockito.mock(AsyncContext.class);
        Mockito.when(ac.getResponse()).thenReturn(response);
        return ac;
    }

    private static void register(String profile, String sessionId, String path, AsyncContext ac) {
        HttpServletRequest request = request(sessionId, path);
        Mockito.when(request.startAsync()).thenReturn(ac);
        inProfile(profile, () -> PresenceManager.registerRequest(request));
    }

    /** Opens a stream for the session on the page in the profile and returns what it receives. */
    private static StringWriter connect(String profile, String sessionId, String path) throws Exception {
        StringWriter out = new StringWriter();
        register(profile, sessionId, path, asyncContext(new PrintWriter(out)));
        return out;
    }

    private static void join(String profile, String sessionId, String path, String username) throws Exception {
        User user = new User();
        user.setUsername(username);
        HttpServletRequest request = request(sessionId, path);
        inProfile(profile, () -> PresenceManager.join(request, user));
        flush();
    }

    private static File presenceFile(String profile) {
        return new File(home, SetupManager.DIRECTORY_PROFILES + File.separator + profile + File.separator + "app_presence.json");
    }

    private static String readPresenceFile(String profile) throws Exception {
        File file = presenceFile(profile);
        check(file.isFile(), "missing " + file);
        return FileUtils.readFileToString(file, StandardCharsets.UTF_8);
    }

    private static PresenceManager.UserEntry user(String username) {
        PresenceManager.UserEntry entry = new PresenceManager.UserEntry();
        entry.setUsername(username);
        return entry;
    }

    @Test
    public void listGoesOnlyToConnectionsOnThatPageInThatProfile() throws Exception {
        String crm = "/jw/web/console/app/crm1/1/builders";
        String isr = "/jw/web/console/app/isr1/1/builders";
        StringWriter samePage = connect("t1", "S1", crm);
        StringWriter otherPage = connect("t1", "S2", isr);
        StringWriter otherTenant = connect("t2", "S3", crm);

        // the stream opened on a page only ever gets events named after that page
        check(!otherPage.toString().contains("crm1"), otherPage.toString());
        check(!samePage.toString().contains("isr1"), samePage.toString());
        check(!samePage.toString().contains("tester"), samePage.toString());

        PresenceManager.sendResponse("t1", crm, Collections.singletonList(user("tester")));

        check(samePage.toString().contains("<span class=\"username\">tester</span>"), samePage.toString());
        check(!otherPage.toString().contains("tester"), "other page received the list: " + otherPage);
        check(!otherTenant.toString().contains("tester"), "other tenant received the list: " + otherTenant);
    }

    @Test
    public void notifierSendsEachProfileItsOwnList() throws Exception {
        String path = "/jw/web/console/app/crm2/1/builders";
        StringWriter t1 = connect("t1", "S1", path);
        StringWriter t2 = connect("t2", "S2", path);
        join("t1", "S1", path, "alice");
        join("t2", "S2", path, "bob");

        checkEquals(2, PresenceManager.getConnectedProfiles().size());
        // the notifier thread runs with whatever profile it inherited, here t1
        inProfile("t1", () -> {
            for (String profile : PresenceManager.getConnectedProfiles()) {
                PresenceManager.sendResponses(profile);
            }
        });

        check(t1.toString().contains(">alice<"), t1.toString());
        check(!t1.toString().contains("bob"), "t1 received t2's user: " + t1);
        check(t2.toString().contains(">bob<"), "t2 got no live update: " + t2);
        check(!t2.toString().contains("alice"), "t2 received t1's user: " + t2);
    }

    @Test
    public void sessionIdIsNeverStored() throws Exception {
        String sessionId = "9CFA7C1D6D05E659BF22BA4BD8E3AA84";
        String path = "/jw/web/console/app/crm3/1/builders";
        StringWriter out = connect("t1", sessionId, path);
        join("t1", sessionId, path, "admin");

        String json = readPresenceFile("t1");
        check(json.contains(PresenceManager.sessionKey(sessionId)), json);
        check(!json.contains(sessionId), "session id stored: " + json);
        check(!out.toString().contains(sessionId), "session id sent: " + out);
        checkEquals(64, PresenceManager.sessionKey(sessionId).length());
    }

    @Test
    public void destroyedSessionLeavesTheProfileItJoined() throws Exception {
        join("t2", "S9", "/jw/web/console/app/crm4/1/builders", "dave");
        join("t2", "S9", "/jw/web/console/app/isr4/1/builders", "dave");
        check(readPresenceFile("t2").contains("dave"), readPresenceFile("t2"));

        // session expiry runs on a container thread, which resolves to the default profile
        inProfile("default", () -> PresenceManager.sessionDestroyed(session("S9")));
        flush();

        check(!readPresenceFile("t2").contains("dave"), readPresenceFile("t2"));
    }

    @Test
    public void destroyedSessionThatNeverJoinedTouchesNoFile() throws Exception {
        join("t2", "S8", "/jw/web/console/app/crm5/1/builders", "carol");
        String before = readPresenceFile("t2");

        inProfile("default", () -> PresenceManager.sessionDestroyed(session("S7")));
        flush();

        checkEquals(before, readPresenceFile("t2"));
        check(!presenceFile("default").exists(), "default profile's file was written");
    }

    @Test
    public void forgedProfileInTheSessionIsIgnored() throws Exception {
        join("t2", "S6", "/jw/web/console/app/crm14/1/builders", "hank");
        String before = readPresenceFile("t2");
        // each would be written inside the test's own home: app_profiles/../escaped is <home>/escaped
        for (String forged : new String[] {"../escaped", "unknown", "t2/../t1"}) {
            session("S6").setAttribute(PresenceManager.SESSION_ATTRIBUTE_PROFILE, forged);
            inProfile("default", () -> PresenceManager.sessionDestroyed(session("S6")));
            flush();
        }
        checkEquals(before, readPresenceFile("t2"));
        check(!new File(home, "escaped").exists(), "file written outside app_profiles");
        check(!presenceFile("unknown").exists(), "file written for a profile this node does not serve");
        check(!presenceFile("t1").exists(), "file written for another profile");
    }

    @Test
    public void acceptedReconnectAddsTheUserAgain() throws Exception {
        String path = "/jw/web/console/app/crm15/1/builders";
        join("t1", "S7", path, "ivan");
        inProfile("t1", () -> PresenceManager.leave(path, "S7"));
        flush();
        check(!readPresenceFile("t1").contains("ivan"), "leave failed");

        User user = new User();
        user.setUsername("ivan");
        AsyncContext ac = asyncContext(new PrintWriter(new StringWriter()));
        HttpServletRequest request = request("S7", path);
        Mockito.when(request.startAsync()).thenReturn(ac);
        inProfile("t1", () -> PresenceManager.registerRequest(request, Mockito.mock(HttpServletResponse.class), user));
        flush();

        check(readPresenceFile("t1").contains("ivan"), "reconnect did not add the user again");
        checkEquals("t1", session("S7").getAttribute(PresenceManager.SESSION_ATTRIBUTE_PROFILE));
    }

    @Test
    public void presenceFileIsPerProfile() {
        String shared = SetupManager.getBaseSharedDirectory();
        checkEquals(shared + "app_profiles" + File.separator + "t2" + File.separator + "app_presence.json",
                PresenceManager.getPresenceFilePath("t2"));
        checkEquals(shared + "app_profiles" + File.separator + "default" + File.separator + "app_presence.json",
                PresenceManager.getPresenceFilePath(null));
        // read, write and shutdown clean-up all use the same file as SetupManager.getBaseDirectory()
        inProfile("t2", () -> checkEquals(
                new File(SetupManager.getBaseDirectory(), "app_presence.json").getAbsolutePath(),
                new File(PresenceManager.getPresenceFilePath("t2")).getAbsolutePath()));

        System.clearProperty(HostManager.SYSTEM_PROPERTY_VIRTUALHOST);
        checkEquals(shared + "app_presence.json", PresenceManager.getPresenceFilePath("t2"));
    }

    @Test
    public void connectionsAreRemovedWhenWritingFails() throws Exception {
        String path = "/jw/web/console/app/crm6/1/builders";
        join("t1", "S5", path, "admin");
        check(PresenceManager.loadPathMap("t1").containsKey(path), "join failed");

        ServletResponse response = Mockito.mock(ServletResponse.class);
        Mockito.when(response.getWriter()).thenThrow(new java.io.IOException("closed"));
        AsyncContext ac = Mockito.mock(AsyncContext.class);
        Mockito.when(ac.getResponse()).thenReturn(response);
        register("t1", "S5", path, ac);
        flush();

        check(PresenceManager.getConnectedProfiles().isEmpty(), "connection kept");
        Map<String, Map<String, PresenceManager.UserEntry>> map = PresenceManager.loadPathMap("t1");
        check(!map.containsKey(path), map.toString());
    }

    @Test
    public void closedBrowserIsDetected() throws Exception {
        String path = "/jw/web/console/app/crm7/1/builders";
        join("t1", "S6", path, "admin");
        // the servlet writer does not throw once the browser has gone, it only sets its error flag
        PrintWriter closed = new PrintWriter(new StringWriter()) {
            @Override
            public boolean checkError() {
                return true;
            }
        };
        register("t1", "S6", path, asyncContext(closed));
        flush();

        check(PresenceManager.getConnectedProfiles().isEmpty(), "connection kept");
        check(!PresenceManager.loadPathMap("t1").containsKey(path), "user kept on the page");
    }

    @Test
    public void streamThatAlreadyTimedOutKeepsItsUser() throws Exception {
        String path = "/jw/web/console/app/crm11/1/builders";
        join("t1", "S4", path, "erin");
        // the notifier still holds the connection when its timeout completes it, so getting the
        // response then fails
        final AsyncListener[] listener = new AsyncListener[1];
        AsyncContext ac = Mockito.mock(AsyncContext.class);
        Mockito.doAnswer(i -> listener[0] = i.getArgument(0)).when(ac).addListener(Mockito.any(AsyncListener.class));
        AsyncEvent event = Mockito.mock(AsyncEvent.class);
        Mockito.when(event.getAsyncContext()).thenReturn(ac);
        Mockito.when(ac.getResponse()).thenAnswer(i -> {
            listener[0].onTimeout(event);
            throw new IllegalStateException("completed");
        });
        register("t1", "S4", path, ac);
        flush();

        check(readPresenceFile("t1").contains("erin"), "user removed by a stream that ended normally: " + readPresenceFile("t1"));
    }

    @Test
    public void timeoutWaitsForAnInFlightEventAndStopsFurtherWrites() throws Exception {
        checkTimeoutDuringWrite(false);
    }

    @Test
    public void timeoutPreservesPresenceWhenAnInFlightWriteFails() throws Exception {
        checkTimeoutDuringWrite(true);
    }

    private static void checkTimeoutDuringWrite(boolean failWrite) throws Exception {
        String path = "/jw/web/console/app/crm12/1/builders";
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch resumeWrite = new CountDownLatch(1);
        StringWriter output = new StringWriter();
        PrintWriter writer = new PrintWriter(output);
        AsyncContext ac = asyncContext(writer);
        join("t1", "S1", path, "erin");
        register("t1", "S1", path, ac);
        int initialLength = output.getBuffer().length();
        ServletResponse response = ac.getResponse();
        Mockito.when(response.getWriter()).thenAnswer(invocation -> {
            writing.countDown();
            check(resumeWrite.await(5, TimeUnit.SECONDS), "write was not released");
            if (failWrite) {
                throw new java.io.IOException("stream closed during write");
            }
            return writer;
        });

        ArgumentCaptor<AsyncListener> listener = ArgumentCaptor.forClass(AsyncListener.class);
        Mockito.verify(ac).addListener(listener.capture());
        AsyncEvent event = Mockito.mock(AsyncEvent.class);
        Mockito.when(event.getAsyncContext()).thenReturn(ac);
        FutureTask<Void> send = new FutureTask<>(() -> {
            PresenceManager.sendResponse("t1", path, Collections.singletonList(user("tester")));
            return null;
        });
        FutureTask<Void> timeout = new FutureTask<>(() -> {
            listener.getValue().onTimeout(event);
            return null;
        });
        Thread sender = new Thread(send);
        Thread timer = new Thread(timeout);
        sender.start();
        try {
            check(writing.await(5, TimeUnit.SECONDS), "broadcast never reached the writer");
            timer.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (timer.getState() != Thread.State.BLOCKED && !timeout.isDone()
                    && System.nanoTime() < deadline) {
                Thread.sleep(1);
            }
            check(timer.getState() == Thread.State.BLOCKED, "timeout did not wait for the writer");
            Mockito.verify(ac, Mockito.never()).complete();
        } finally {
            resumeWrite.countDown();
        }
        send.get(5, TimeUnit.SECONDS);
        timeout.get(5, TimeUnit.SECONDS);
        Mockito.verify(ac).complete();

        if (failWrite) {
            flush();
            check(readPresenceFile("t1").contains("erin"), "a normal timeout removed the user");
            check(initialLength == output.getBuffer().length(), "failed write appended an event");
        } else {
            String frame = output.toString().substring(initialLength);
            String data = PresenceManager.buildUserListHtml(Collections.singletonList(user("tester")));
            check(frame.equals("event: " + path + "\ndata: " + data + "\n\n"), frame);
        }
    }

    @Test
    public void senderHoldingAStaleConnectionCannotWrite() throws Exception {
        String path = "/jw/web/console/app/crm13/1/builders";
        String sessionKey = PresenceManager.sessionKey("S1");
        String key = PresenceManager.connectionKey("t1", sessionKey, path);
        AsyncContext ac = asyncContext(new PrintWriter(new StringWriter()));
        PresenceManager.Connection old = new PresenceManager.Connection(ac, "t1", path, sessionKey);
        check(old.register(key), "connection was not registered");
        Mockito.clearInvocations(ac);

        connect("t1", "S1", path);
        old.send(key, "stale event");
        Mockito.verifyNoInteractions(ac);

        old.retireOnTimeout(key);
        old.send(key, "retired event");
        Mockito.verifyNoInteractions(ac);
    }

    @Test
    public void reconnectIsNotRemovedByTheOldStreamTimingOut() throws Exception {
        String path = "/jw/web/console/app/crm8/1/builders";
        AsyncContext first = asyncContext(new PrintWriter(new StringWriter()));
        register("t1", "S1", path, first);
        StringWriter second = connect("t1", "S1", path);

        ArgumentCaptor<AsyncListener> listener = ArgumentCaptor.forClass(AsyncListener.class);
        Mockito.verify(first).addListener(listener.capture());
        AsyncEvent event = Mockito.mock(AsyncEvent.class);
        Mockito.when(event.getAsyncContext()).thenReturn(first);
        listener.getValue().onTimeout(event);

        PresenceManager.sendResponse("t1", path, Collections.singletonList(user("tester")));
        check(second.toString().contains(">tester<"), "reconnected stream was dropped: " + second);
    }

    @Test
    public void errorOfAReplacedStreamKeepsItsUser() throws Exception {
        String path = "/jw/web/console/app/crm13/1/builders";
        join("t1", "S2", path, "gina");
        AsyncContext first = asyncContext(new PrintWriter(new StringWriter()));
        register("t1", "S2", path, first);
        connect("t1", "S2", path);

        ArgumentCaptor<AsyncListener> listener = ArgumentCaptor.forClass(AsyncListener.class);
        Mockito.verify(first).addListener(listener.capture());
        listener.getValue().onError(Mockito.mock(AsyncEvent.class));
        flush();

        check(readPresenceFile("t1").contains("gina"), "user removed by the error of a replaced stream");
        checkEquals(1, PresenceManager.getConnectedPaths("t1").size());
    }

    @Test
    public void pageTheUserCannotDesignIsNotTracked() throws Exception {
        String forged = "/jw/web/console/app/forbidden/1/builders";
        HttpServletRequest request = request("S1", forged);
        StringWriter out = new StringWriter();
        HttpServletResponse response = Mockito.mock(HttpServletResponse.class);
        Mockito.when(response.getWriter()).thenReturn(new PrintWriter(out));
        inProfile("t1", () -> PresenceManager.registerRequest(request, response, null));
        join("t1", "S1", forged, "intruder");
        join("t1", "S2", "/jw/web/desktop", "intruder");

        check(PresenceManager.getConnectedProfiles().isEmpty(), "stream registered for a forged page");
        Mockito.verify(request, Mockito.never()).startAsync();
        checkEquals("retry: 60000\n\n", out.toString());
        check(!presenceFile("t1").exists(), "joined a forged page");
        check(session("S1").getAttribute(PresenceManager.SESSION_ATTRIBUTE_PROFILE) == null, "profile stored for a forged page");
    }

    @Test
    public void userWhoLostTheDesignRightIsRemovedAtTheNextConnect() throws Exception {
        String page = "/jw/web/console/app/crm/1/builders";
        connect("t1", "S1", page);
        join("t1", "S1", page, "cat");
        join("t1", "S2", page, "admin");
        check(readPresenceFile("t1").contains("\"cat\""), "cat not listed before the design right was removed");

        BiPredicate<HttpServletRequest, String> allowed = PresenceManager.pathCheck;
        PresenceManager.pathCheck = (request, path) -> !"S1".equals(request.getSession().getId()) && allowed.test(request, path);
        try {
            // the browser's next stream connect, and its join after a reload, are both refused now
            HttpServletRequest request = request("S1", page);
            HttpServletResponse response = Mockito.mock(HttpServletResponse.class);
            Mockito.when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));
            inProfile("t1", () -> PresenceManager.registerRequest(request, response, null));
            flush();
            String file = readPresenceFile("t1");
            check(!file.contains("\"cat\""), "cat is still listed after losing the design right");
            check(file.contains("\"admin\""), "another user of the page was removed");

            join("t1", "S1", page, "cat");
            check(!readPresenceFile("t1").contains("\"cat\""), "a refused join listed cat again");
        } finally {
            PresenceManager.pathCheck = allowed;
        }
    }

    @Test
    public void refusedSessionThatNeverJoinedWritesNothing() throws Exception {
        String forged = "/jw/web/console/app/forbidden/1/builders";
        join("t1", "S2", "/jw/web/console/app/crm/1/builders", "admin");
        long modified = presenceFile("t1").lastModified();
        Thread.sleep(1100);
        HttpServletRequest request = request("S1", forged);
        HttpServletResponse response = Mockito.mock(HttpServletResponse.class);
        Mockito.when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));
        inProfile("t1", () -> PresenceManager.registerRequest(request, response, null));
        join("t1", "S1", forged, "intruder");
        checkEquals(modified, presenceFile("t1").lastModified());
    }

    @Test
    public void legacyRawSessionIdsAreDropped() throws Exception {
        String path = "/jw/web/console/app/crm9/1/builders";
        File file = presenceFile("t1");
        FileUtils.writeStringToFile(file, "{\"" + path + "\":{\"9CFA7C1D6D05E659BF22BA4BD8E3AA84\":{\"username\":\"old\"},\""
                + HASH + "\":{\"username\":\"new\"},\"" + HASH.replace('0', 'f') + "\":null},\"/legacy\":{\"RAW\":{\"username\":\"old\"}}}", StandardCharsets.UTF_8);

        Map<String, Map<String, PresenceManager.UserEntry>> map = PresenceManager.loadPathMap("t1");
        checkEquals(Collections.singleton(path), map.keySet());
        checkEquals(Collections.singleton(HASH), map.get(path).keySet());

        join("t1", "S1", path, "admin");
        String json = readPresenceFile("t1");
        check(!json.contains("9CFA7C1D6D05E659BF22BA4BD8E3AA84") && !json.contains("RAW"), json);
    }

    @Test
    public void badFileEntryDoesNotDropTheStream() throws Exception {
        String path = "/jw/web/console/app/crm10/1/builders";
        StringWriter out = connect("t1", "S1", path);
        PresenceManager.sendResponse("t1", path, java.util.Arrays.asList(user("tester"), null));

        check(out.toString().contains(">tester<"), out.toString());
        checkEquals(1, PresenceManager.getConnectedPaths("t1").size());
    }

    @Test
    public void nothingIsWrittenAfterTheShutdownCleanUp() throws Exception {
        String path = "/jw/web/console/app/crm12/1/builders";
        join("t1", "S3", path, "frank");
        check(presenceFile("t1").exists(), "join failed");
        try {
            PresenceManager.cleanUp();
            check(!presenceFile("t1").exists(), "presence file kept at shutdown");
            // e.g. a session destroyed while the server stops
            PresenceManager.savePathMap("t1", PresenceManager.loadPathMap("t1"));
            check(!presenceFile("t1").exists(), "presence file written again after the clean-up");
        } finally {
            PresenceManager.cleaned = false;
            PresenceManager.executorService = Executors.newSingleThreadExecutor();
        }
    }

    @Test
    public void appPageOfPath() {
        checkEquals(java.util.Arrays.asList("crm", "1"), java.util.Arrays.asList(PresenceManager.getAppPage("/jw", "/jw/web/console/app/crm/1/builders")));
        checkEquals(java.util.Arrays.asList("crm", null), java.util.Arrays.asList(PresenceManager.getAppPage("/jw", "/jw/web/console/app/crm")));
        checkEquals(java.util.Arrays.asList("crm", null), java.util.Arrays.asList(PresenceManager.getAppPage("/jw", "/jw/web/console/app/crm/x/builders")));
        checkEquals(java.util.Arrays.asList("crm", "2"), java.util.Arrays.asList(PresenceManager.getAppPage("", "/web/console/app/crm/2/form/builder/f1")));
        List<String> none = java.util.Arrays.asList("/jw/web/console/app/", "/jw/web/desktop", "/jwx/web/console/app/crm/1", "/jw/web/presence", "/web/console/app/crm/1");
        for (String path : none) {
            checkEquals(null, PresenceManager.getAppPage("/jw", path));
        }
    }
}
