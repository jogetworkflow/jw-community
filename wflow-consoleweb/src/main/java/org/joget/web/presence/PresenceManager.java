package org.joget.web.presence;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import de.bripkens.gravatar.DefaultImage;
import de.bripkens.gravatar.Gravatar;
import de.bripkens.gravatar.Rating;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiPredicate;
import java.util.regex.Pattern;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.apache.commons.io.FileUtils;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.dao.AppDefinitionDao;
import org.joget.apps.app.service.AppUtil;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.ServerUtil;
import org.joget.commons.util.SetupManager;
import org.joget.commons.util.StringUtil;
import org.joget.directory.model.User;

/**
 * Tracks which console users have a page open and streams each page's user list to the
 * browsers on that page.
 *
 * <p>The HTTP session id never leaves this class: it is reduced to a SHA-256 session key before
 * it is used as a map key, written to the shared presence file or logged. Each open stream
 * remembers the tenant profile and page path it was opened for, and only receives the list of
 * that page in that tenant. A page is only tracked for a user who can design the app the page
 * belongs to, since the path comes from the client's Referer header.
 */
public class PresenceManager {
    
    private final static long INACTIVE_THRESHOLD = 7200000; //2 hours
    private final static String PRESENCE_FILE = "app_presence.json";
    private final static Pattern SESSION_KEY_PATTERN = Pattern.compile("[0-9a-f]{64}");
        
    // Session attribute holding the profile the session joined with, read when the session is
    // destroyed by a container thread that has no tenant profile
    protected final static String SESSION_ATTRIBUTE_PROFILE = PresenceManager.class.getName() + ".profile";
    
    private static volatile boolean running;
        
    // Keeps all open connections from browsers, keyed by connectionKey(profile, sessionKey, path)
    private static final Map<String, Connection> connections = new ConcurrentHashMap<>();
    
    // Map of profile->{path->{sessionKey, User}}
    private static final Map<String, Map> profilePathMap = new ConcurrentHashMap<>();

    // Decides whether the current user may be tracked on a page, replaceable in tests
    static BiPredicate<HttpServletRequest, String> pathCheck = new BiPredicate<HttpServletRequest, String>() {
        @Override
        public boolean test(HttpServletRequest request, String path) {
            return isAppPageEditableByCurrentUser(request, path);
        }
    };
    
    // Blocking queue to wake notifier
    private static BlockingQueue waitQueue = new LinkedBlockingQueue();
    
    // Set by the shutdown clean-up: from then on the presence files are no longer written, so
    // sessions destroyed while the server stops cannot recreate the files just removed
    static volatile boolean cleaned = false;
    
    private static Runnable cleaning = new Runnable() {
        @Override
        public void run() {
            cleanUp();
        }
    };
            
    static void cleanUp() {
        cleaned = true;
        if (executorService != null) {
            LogUtil.info(PresenceManager.class.getName(), "Shutdown PresenceManager...");
            executorService.shutdown();
            try {
                if (!executorService.awaitTermination(5, TimeUnit.SECONDS)) {
                    executorService.shutdownNow();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (HostManager.isVirtualHostEnabled()) {
            //remove presence files
            for (String profile : PresenceManager.profilePathMap.keySet()) {
                FileUtils.deleteQuietly(new File(getPresenceFilePath(profile)));
            }
        } else {
            FileUtils.deleteQuietly(new File(getPresenceFilePath(null)));
        }
    }
    
    static {
        ServerUtil.addServerShutdownCleaningTask("cleanAppPresence", cleaning);
    }

    // Thread that waits for new message and then redistribute it
    private static final Thread notifier = new Thread(new Runnable() {
        @Override
        public void run() {
            try {
                while (running) {
                    // Waits until a message arrives
                    Object msg = waitQueue.poll(30, TimeUnit.SECONDS);
                    LogUtil.debug(PresenceManager.class.getName(), (msg != null) ? "Notifier message received" : "Notifier poll timeout");
                
                    // Sends each open connection the list of its own page in its own profile. The
                    // profile is passed explicitly: this thread's own profile is whichever one it
                    // inherited when it was created.
                    for (String profile : getConnectedProfiles()) {
                        try {
                            sendResponses(profile);
                        } catch (RuntimeException e) {
                            // one profile's failure must not stop the updates of every profile
                            LogUtil.error(PresenceManager.class.getName(), e, "Error sending presence of profile " + profile);
                        }
                    }
                }
            } catch (InterruptedException e) {
                LogUtil.error(PresenceManager.class.getName(), e, e.getMessage());
            }
        }

    }, "PresenceManager-Notifier-1");   

    // Runs the shared presence file updates one at a time, off the request thread. A thread of its
    // own rather than the shared plugin executor: tasks there run under the submitting thread's
    // profile and security context, and the multi-tenant security manager refused the presence
    // file of another tenant from it, e.g. for a session expired by a container thread.
    static ExecutorService executorService = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "PresenceManager-Writer-1");
            thread.setDaemon(true);
            return thread;
        }
    });
        
    /**
     * An open event stream: the browser connection plus the profile, page path and session key
     * it was opened for.
     */
    static class Connection {
        final AsyncContext asyncContext;
        final String profile;
        final String path;
        final String sessionKey;

        private final AtomicBoolean retired = new AtomicBoolean();

        Connection(AsyncContext asyncContext, String profile, String path, String sessionKey) {
            this.asyncContext = asyncContext;
            this.profile = profile;
            this.path = path;
            this.sessionKey = sessionKey;
        }

        synchronized boolean retire(String key) {
            return retired.compareAndSet(false, true) && connections.remove(key, this);
        }

        void retireOnTimeout(String key) {
            // Claim normal retirement before waiting for a write that may fail.
            retired.set(true);
            synchronized (this) {
                connections.remove(key, this);
            }
        }

        synchronized boolean send(String key, String frame) {
            // A broadcast can still hold a reference after timeout or reconnect.
            if (retired.get() || connections.get(key) != this) {
                return false;
            }
            try {
                PrintWriter writer = asyncContext.getResponse().getWriter();
                writer.print(frame);
                writer.flush();
                // The servlet writer can report disconnects through its error flag.
                if (!writer.checkError()) {
                    return false;
                }
            } catch (Exception e) {
                // A closed servlet response can also fail before returning a writer.
            }
            return retire(key);
        }

        synchronized boolean register(String key) {
            if (retired.get()) {
                return false;
            }
            try {
                // Reset the retry interval from a previously refused connection.
                PrintWriter writer = asyncContext.getResponse().getWriter();
                writer.print("retry: 3000\n\n");
                writer.flush();
            } catch (Exception e) {
                // The first event handles a failed write.
            }
            if (retired.get()) {
                return false;
            }
            connections.put(key, this);
            return true;
        }

    }

    /**
     * Sends the list of every page of a profile that has an open connection on this node, only to
     * the connections on that page.
     */
    static void sendResponses(String profile) {
        Map<String, Map<String, UserEntry>> pathMap = loadPathMap(profile);
        for (String path : getConnectedPaths(profile)) {
            Map<String, UserEntry> userMap = pathMap.get(path);
            sendResponse(profile, path, userMap != null ? userMap.values() : new ArrayList<UserEntry>());
        }
    }

    /**
     * Sends the list of a page to the connections opened for that page in that profile.
     */
    static void sendResponse(String profile, String path) {
        sendResponse(profile, path, getUsers(profile, path).values());
    }

    static void sendResponse(String profile, String path, Collection<UserEntry> users) {
        if (!isValidEventName(path)) {
            // a path that could break out of the SSE "event:" line is never sent
            return;
        }
        String data;
        try {
            data = buildUserListHtml(users);
        } catch (Exception e) {
            // bad data from the shared file is not a reason to drop the connections of the page
            LogUtil.error(PresenceManager.class.getName(), e, "Error building presence list of " + path);
            return;
        }
        String frame = "event: " + path + "\ndata: " + data + "\n\n";
        for (Map.Entry<String, Connection> entry : connections.entrySet()) {
            Connection connection = entry.getValue();
            if (!connection.profile.equals(profile) || !connection.path.equals(path)) {
                continue;
            }
            if (connection.send(entry.getKey(), frame)) {
                try {
                    leaveSession(connection.profile, connection.path, connection.sessionKey);
                } catch (Exception e) {
                    LogUtil.error(PresenceManager.class.getName(), e, e.getMessage());
                }
            }
        }
    }
    
    static Set<String> getConnectedProfiles() {
        Set<String> profiles = new HashSet<>();
        for (Connection connection : connections.values()) {
            profiles.add(connection.profile);
        }
        return profiles;
    }

    static Set<String> getConnectedPaths(String profile) {
        Set<String> paths = new HashSet<>();
        for (Connection connection : connections.values()) {
            if (connection.profile.equals(profile)) {
                paths.add(connection.path);
            }
        }
        return paths;
    }
    
    /**
     * Runs a presence file update on the writer thread; nothing once the shutdown clean-up ran.
     */
    static void submit(Runnable task) {
        if (cleaned) {
            return;
        }
        try {
            executorService.submit(task);
        } catch (RejectedExecutionException e) {
            // shutting down
        }
    }
    
    public static void startNotifier() {
        // create the writer thread now, at start-up, so it does not inherit the tenant context of
        // the first request that uses it (the notifier thread is created with this class)
        submit(new Runnable() {
            @Override
            public void run() {
            }
        });

        // Start thread
        running = true;
        notifier.setDaemon(true);
        notifier.start();        
    }

    public static void stopNotifier() {
        running = false;
        // wake the notifier so it ends now rather than at its next 30 second poll, after the
        // webapp has stopped
        waitQueue.offer("stop");
        connections.clear();
        if (executorService != null) {
            executorService.shutdown();
            try {
                executorService.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
    
    public static void resumeNotifier() {
        try {
            if (waitQueue.isEmpty()) {
                waitQueue.put("resume");
            }
        } catch (InterruptedException ex) {
            LogUtil.error(PresenceManager.class.getName(), ex, ex.getMessage());
        }
    }
        
    /**
     * Reduces a session id to the key presence uses for it everywhere: in memory, in the shared
     * presence file and (shortened) in logs. It cannot be turned back into the session id.
     */
    static String sessionKey(String sessionId) {
        if (sessionId == null) {
            return null;
        }
        return StringUtil.sha256Base16Utf8(sessionId);
    }

    /**
     * Short, non-reversible reference to a session id for debug logs, so log readers cannot
     * reuse the session.
     */
    protected static String sessionRef(String sessionId) {
        return sessionKeyRef(sessionKey(sessionId));
    }

    static String sessionKeyRef(String sessionKey) {
        if (sessionKey == null) {
            return "null";
        }
        return (sessionKey.length() > 8) ? sessionKey.substring(0, 8) : sessionKey;
    }

    static String connectionKey(String profile, String sessionKey, String path) {
        return profile + "\n" + sessionKey + "\n" + path;
    }

    /**
     * The profile presence data of the current thread belongs to. Never null, so it can be used
     * as a map key; a blank profile is "default", as in {@link SetupManager#getBaseDirectory()}.
     */
    static String getCurrentPresenceProfile() {
        return normalizeProfile(DynamicDataSourceManager.getCurrentProfile());
    }

    static String normalizeProfile(String profile) {
        return (profile == null || profile.trim().isEmpty()) ? "default" : profile;
    }

    /**
     * The shared presence file of a profile. Resolved from the profile itself rather than from
     * the current thread, so the notifier and the shutdown clean-up reach every tenant's file.
     */
    static String getPresenceFilePath(String profile) {
        if (HostManager.isVirtualHostEnabled()) {
            return SetupManager.getBaseSharedDirectory() + SetupManager.DIRECTORY_PROFILES + File.separator + normalizeProfile(profile) + File.separator + PRESENCE_FILE;
        } else {
            return SetupManager.getBaseSharedDirectory() + PRESENCE_FILE;
        }
    }

    public static String getPath(HttpServletRequest request) {
        String path = null;
        String referer = request.getHeader("referer");
        if (referer != null) {
            try {
                // the raw (still percent-encoded) path matches window.location.pathname in the
                // browser and, unlike the decoded path, cannot contain line breaks
                path = new URI(referer).getRawPath();
            } catch (URISyntaxException ex) {
                // malformed referer, fall back to the request URI
            }
        }
        if (!isValidEventName(path)) {
            path = request.getRequestURI();
        }
        return path;
    }

    /**
     * The app id and version of a console app page path
     * (&lt;context&gt;/web/console/app/&lt;appId&gt;/&lt;version&gt;/...), the only pages the presence
     * indicator is shown on. The version is null when the path has none or it is not a number.
     * @return {appId, version}, or null when the path is not a console app page
     */
    static String[] getAppPage(String contextPath, String path) {
        String prefix = (contextPath != null ? contextPath : "") + "/web/console/app/";
        if (path == null || !path.startsWith(prefix)) {
            return null;
        }
        String[] segments = path.substring(prefix.length()).split("/", -1);
        if (segments[0].isEmpty()) {
            return null;
        }
        String version = (segments.length > 1 && segments[1].matches("\\d+")) ? segments[1] : null;
        return new String[] {segments[0], version};
    }

    /**
     * Whether the current user may be tracked on, and see who else is on, a page. The page path is
     * taken from the client's Referer header, so it is only trusted for a console app page of an
     * app the current user can design, the same check the app's builders use.
     */
    static boolean isPathAllowed(HttpServletRequest request, String path) {
        try {
            return pathCheck.test(request, path);
        } catch (Exception e) {
            LogUtil.debug(PresenceManager.class.getName(), "Presence not allowed on " + path + ": " + e.getMessage());
            return false;
        }
    }

    static boolean isAppPageEditableByCurrentUser(HttpServletRequest request, String path) {
        String[] appPage = getAppPage(request.getContextPath(), path);
        if (appPage == null) {
            return false;
        }
        // a plain load: AppService.getAppDefinition also syncs the app's source folder, which must
        // not run for a page the user has not been checked for yet
        AppDefinitionDao appDefinitionDao = (AppDefinitionDao) AppUtil.getApplicationContext().getBean("appDefinitionDao");
        AppDefinition appDef = appDefinitionDao.loadVersion(appPage[0], (appPage[1] != null) ? Long.valueOf(appPage[1]) : null);
        return appDef != null && AppUtil.isAppEditableByCurrentUser(appDef);
    }

    /**
     * Checks that a presence path can be written as an SSE "event:" field: it must be non-empty
     * and contain no control characters, which would end the field and let the rest of the value
     * inject further SSE fields or events.
     */
    protected static boolean isValidEventName(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c < 0x20 || c == 0x7f || c == 0x85 || c == 0x2028 || c == 0x2029) {
                return false;
            }
        }
        return true;
    }

    /**
     * Builds the presence list HTML sent to the subscribers of a page. Usernames are HTML escaped
     * and no session id is included.
     */
    protected static String buildUserListHtml(Collection<UserEntry> users) {
        StringBuilder output = new StringBuilder();
        for (UserEntry userEntry : users) {
            if (userEntry == null) {
                continue;
            }
            String url = (userEntry.getEmail() != null && !userEntry.getEmail().isEmpty()) ?
                new Gravatar()
                    .setSize(20)
                    .setHttps(true)
                    .setRating(Rating.PARENTAL_GUIDANCE_SUGGESTED)
                    .setStandardDefaultImage(DefaultImage.IDENTICON)
                    .getUrl(userEntry.getEmail())
                : "//www.gravatar.com/avatar/default?d=identicon";
            String username = userEntry.getUsername() != null ? userEntry.getUsername() : "";
            // strip line breaks so the value stays on the single SSE "data:" line
            username = StringUtil.escapeString(username.replaceAll("[\\r\\n\\u0085\\u2028\\u2029]", " "), StringUtil.TYPE_HTML, null);
            output.append("<li class=\"user\"><img class=\"gravatar\" alt=\"gravatar\" data-lazysrc=\"").append(url)
                  .append("\" onError=\"this.onerror = '';this.style.visibility='hidden';\" title=\"").append(username)
                  .append("\" /><span class=\"username\">").append(username).append("</span></li>");
        }
        return output.toString();
    }

    /**
     * 
     * @return Map of path->{sessionKey, User} of the current profile
     */
    public static Map<String, Map<String, UserEntry>> loadPathMap() {
        return loadPathMap(getCurrentPresenceProfile());
    }

    /**
     *
     * @return Map of path->{sessionKey, User} of the profile
     */
    static Map<String, Map<String, UserEntry>> loadPathMap(String profile) {
        profile = normalizeProfile(profile);
        Map<String, Map<String, UserEntry>> pathMap = profilePathMap.get(profile);
        if (pathMap == null) {
            pathMap = new ConcurrentHashMap<>();
            profilePathMap.put(profile, pathMap);
        }        
        // read from shared presence file
        String presenceFilePath = getPresenceFilePath(profile);
        try {
            String presenceJson = FileUtils.readFileToString(new File(presenceFilePath));
            Gson gson = new Gson();
            Map<String, Map<String, UserEntry>> pathMapFromJson = gson.fromJson(presenceJson, new TypeToken<Map<String, Map<String, UserEntry>>>(){}.getType());
            if (pathMapFromJson != null) {
                removeInvalidEntries(pathMapFromJson);
                pathMap = pathMapFromJson;
                profilePathMap.put(profile, pathMapFromJson);
            }
        } catch (Exception e) {
            LogUtil.debug(PresenceManager.class.getName(), "Error reading presence file: " + e.getMessage());
        }
        return pathMap;
    }
    
    /**
     * Drops entries that are not keyed by a session key, e.g. raw session ids written by an older
     * version to a file shared with it, so they are never written back.
     */
    static void removeInvalidEntries(Map<String, Map<String, UserEntry>> pathMap) {
        Iterator<Map.Entry<String, Map<String, UserEntry>>> paths = pathMap.entrySet().iterator();
        while (paths.hasNext()) {
            Map<String, UserEntry> sessionMap = paths.next().getValue();
            if (sessionMap != null) {
                Iterator<Map.Entry<String, UserEntry>> sessions = sessionMap.entrySet().iterator();
                while (sessions.hasNext()) {
                    Map.Entry<String, UserEntry> session = sessions.next();
                    if (session.getKey() == null || session.getValue() == null || !SESSION_KEY_PATTERN.matcher(session.getKey()).matches()) {
                        sessions.remove();
                    }
                }
            }
            if (sessionMap == null || sessionMap.isEmpty()) {
                paths.remove();
            }
        }
    }

    public static void savePathMap(Map<String, Map<String, UserEntry>> pathMap) {
        savePathMap(getCurrentPresenceProfile(), pathMap);
    }

    static void savePathMap(String profile, Map<String, Map<String, UserEntry>> pathMap) {
        if (cleaned) {
            return;
        }
        // write to shared presence file
        String presenceFilePath = getPresenceFilePath(profile);
        try {
            Gson gson = new Gson();
            String pathMapJson = gson.toJson(pathMap);
            FileUtils.writeStringToFile(new File(presenceFilePath), pathMapJson, "UTF-8");
        } catch (Exception e) {
            LogUtil.debug(PresenceManager.class.getName(), "Error writing to presence file: " + e.getMessage());
        }        
    }
    
    public static Collection<String> getPaths() {
        Map<String, Map<String, UserEntry>> pathMap = loadPathMap();
        return pathMap.keySet();
    }
        
    public static void registerRequest(HttpServletRequest request) {
        registerRequest(request, null, null);
    }

    /**
     * Opens the event stream of the page the request comes from. For a page the user may not be
     * tracked on, nothing is sent and the browser is asked to retry in a minute, without holding
     * the request open.
     */
    public static void registerRequest(HttpServletRequest request, HttpServletResponse response, User user) {
        final String profile = getCurrentPresenceProfile();
        final String path = getPath(request);
        if (!isPathAllowed(request, path)) {
            removeRefusedSession(profile, path, request);
            if (response != null) {
                try {
                    PrintWriter writer = response.getWriter();
                    writer.print("retry: 60000\n\n");
                    writer.flush();
                } catch (IOException e) {
                    // browser gone
                }
            }
            return;
        }
        // Start asynchronous context and add listeners to remove it in case of errors
        final AsyncContext ac = request.startAsync();
        final String sessionKey = sessionKey(request.getSession().getId());
        final String key = connectionKey(profile, sessionKey, path);
        final Connection connection = new Connection(ac, profile, path, sessionKey);
        ac.addListener(new AsyncListener() {
            @Override
            public void onComplete(AsyncEvent event) throws IOException {
                connection.retire(key);
            }
            @Override
            public void onError(AsyncEvent event) throws IOException {
                // a stream already replaced by a reconnect leaves its user on the page
                if (connection.retire(key)) {
                    PresenceManager.leaveSession(profile, path, sessionKey);
                }
            }
            @Override
            public void onStartAsync(AsyncEvent event) throws IOException {
                // Do nothing
            }
            @Override
            public void onTimeout(AsyncEvent event) throws IOException {
                connection.retireOnTimeout(key);
                // close the request and the context gracefully to avoid net:ERR_INCOMPLETE_CHUNKED_ENCODING
                event.getAsyncContext().complete();
            }
        });

        if (!connection.register(key)) {
            return;
        }
        if (user != null) {
            // every accepted (re)connect re-adds the user, as the browser only posts its join once
            // per page load and a dropped stream removes the user from the page
            request.getSession().setAttribute(SESSION_ATTRIBUTE_PROFILE, profile);
            join(path, request.getSession().getId(), user);
        }
        sendResponse(profile, path);
    }
    
    /**
     * Adds the current user to the page the request comes from, when the user may be tracked on
     * that page.
     */
    public static void join(HttpServletRequest request, User user) {
        String path = getPath(request);
        if (!isPathAllowed(request, path)) {
            removeRefusedSession(getCurrentPresenceProfile(), path, request);
            return;
        }
        HttpSession session = request.getSession();
        session.setAttribute(SESSION_ATTRIBUTE_PROFILE, getCurrentPresenceProfile());
        join(path, session.getId(), user);
    }

    /**
     * Takes a session off a page it may no longer be tracked on, e.g. when the user's design right
     * on the app was removed while the page was open. Only a session the page lists is written, so
     * a refused request from a session that never joined the page costs no file write.
     */
    static void removeRefusedSession(String profile, String path, HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || !isValidEventName(path)) {
            return;
        }
        String sessionKey = sessionKey(session.getId());
        if (getUsers(profile, path).containsKey(sessionKey)) {
            leaveSession(profile, path, sessionKey);
        }
    }
    
    public static void join(String path, String sessionId, User user) {
        final String profile = getCurrentPresenceProfile();
        final String sessionKey = sessionKey(sessionId);
        if (sessionKey == null) {
            return;
        }
        final String username = (user != null) ? user.getUsername() : null;
        final String email = (user != null) ? user.getEmail() : null;
        submit(new Runnable() {
            @Override
            public void run() {        
                Map<String, Map<String, UserEntry>> pathMap = loadPathMap(profile);
                Map<String, UserEntry> sessionMap = pathMap.get(path);
                if (sessionMap == null) {
                    sessionMap = new HashMap<>();
                    pathMap.put(path, sessionMap);
                }

                removeInactive(profile, sessionMap, path);

                if (username != null) {
                    UserEntry userEntry = new UserEntry();
                    userEntry.setUsername(username);
                    userEntry.setEmail(email);
                    userEntry.setLastAccess(new Date());
                    sessionMap.put(sessionKey, userEntry);
                    LogUtil.debug(PresenceManager.class.getName(), "join:" + path + ":" + sessionKeyRef(sessionKey));
                } else {
                    sessionMap.remove(sessionKey);
                    LogUtil.debug(PresenceManager.class.getName(), "remove:" + path + ":" + sessionKeyRef(sessionKey));
                }
                savePathMap(profile, pathMap);
                resumeNotifier();
            }
        });
    }

    /**
     * Removes a session from a page of the current profile, or from every page when path is null.
     */
    public static void leave(String path, String sessionId) {
        String sessionKey = sessionKey(sessionId);
        if (sessionKey == null) {
            return;
        }
        leaveSession(getCurrentPresenceProfile(), path, sessionKey);
    }

    /**
     * Removes a destroyed session from every page. The session is usually expired by a container
     * thread that has no tenant profile, so the profile the session joined with is used; a
     * session that never joined has nothing to remove.
     */
    public static void sessionDestroyed(HttpSession session) {
        String sessionKey = sessionKey(session.getId());
        Object profile = session.getAttribute(SESSION_ATTRIBUTE_PROFILE);
        if (sessionKey == null || !(profile instanceof String) || !isKnownProfile((String) profile)) {
            return;
        }
        leaveSession((String) profile, null, sessionKey);
    }

    /**
     * Whether a profile is one this node has tracked presence for. The session attribute can be
     * set by other code, so the value is only used to pick a profile this class created itself,
     * never to build a path on its own.
     */
    static boolean isKnownProfile(String profile) {
        return profilePathMap.containsKey(profile) && !profile.contains("/") && !profile.contains("\\") && !profile.contains("..");
    }

    static void leaveSession(final String profile, final String path, final String sessionKey) {
        submit(new Runnable() {
            @Override
            public void run() {        
                Map<String, Map<String, UserEntry>> pathMap = loadPathMap(profile);
                if (path != null) {
                    Map<String, UserEntry> sessionMap = pathMap.get(path);

                    removeInactive(profile, sessionMap, path);

                    if (sessionMap != null) {
                        sessionMap.remove(sessionKey);
                        if (sessionMap.isEmpty()) {
                            pathMap.remove(path);
                        }
                    }
                } else {
                    for (String tempPath : new ArrayList<String>(pathMap.keySet())) {
                        Map<String, UserEntry> sessionMap = pathMap.get(tempPath);

                        removeInactive(profile, sessionMap, tempPath);

                        if (sessionMap == null) {
                            continue;
                        }
                        sessionMap.remove(sessionKey);
                        if (sessionMap.isEmpty()) {
                            pathMap.remove(tempPath);
                        }
                    }
                }
                savePathMap(profile, pathMap);
                resumeNotifier();
                LogUtil.debug(PresenceManager.class.getName(), "leave:" + path + ":" + sessionKeyRef(sessionKey));
            }
        });
    }
    
    static void removeInactive(String profile, Map<String, UserEntry> sessionMap, String path) {
        if (sessionMap == null || sessionMap.isEmpty() || path == null) {
            return;
        }
        Set<String> remove = new HashSet<String>();
        for (String sessionKey : sessionMap.keySet()) {
            UserEntry ue = sessionMap.get(sessionKey);
            if (connections.containsKey(connectionKey(profile, sessionKey, path))) {
                ue.setLastAccess(new Date());
            } else {
                if (ue.lastAccess != null) {
                    Date now = new Date();
                    if (now.getTime() - ue.lastAccess.getTime() >= INACTIVE_THRESHOLD) {
                        remove.add(sessionKey);
                    }
                } else {
                    ue.setLastAccess(new Date());
                }
            }
        }
        for (String s : remove) {
            sessionMap.remove(s);
        }
    }
    
    public static Map<String, UserEntry> getUsers(String path) {
        return getUsers(getCurrentPresenceProfile(), path);
    }

    static Map<String, UserEntry> getUsers(String profile, String path) {
        Map<String, Map<String, UserEntry>> pathMap = loadPathMap(profile);
        Map<String, UserEntry> sessionMap = pathMap.get(path);
        if (sessionMap == null) {
            sessionMap = new HashMap<>();
        }
        if (!sessionMap.isEmpty()) {
            LogUtil.debug(PresenceManager.class.getName(), "users:" + path + ":" + sessionMap.size());
        }
        return sessionMap;
    }
    
    public static class UserEntry {
        String username;
        String email;
        Date lastAccess;

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getEmail() {
            return email;
        }

        public void setEmail(String email) {
            this.email = email;
        }

        public Date getLastAccess() {
            return lastAccess;
        }

        public void setLastAccess(Date lastAccess) {
            this.lastAccess = lastAccess;
        }

        @Override
        public String toString() {
            return "{\"username:\"" + this.username + "\",\"email\":" + this.email + "\",\"lastAccess\":" + this.lastAccess + "\"}";
        }
        
    }
}
