package org.joget.logs;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import jakarta.servlet.http.HttpSession;
import jakarta.websocket.CloseReason;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.OnClose;
import jakarta.websocket.OnError;
import jakarta.websocket.OnOpen;
import jakarta.websocket.Session;
import jakarta.websocket.server.PathParam;
import jakarta.websocket.server.ServerEndpoint;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.workflow.security.EnhancedWorkflowUserManager;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.PluginThread;
import org.joget.commons.util.SecurityUtil;
import org.joget.commons.util.ServerUtil;
import org.joget.directory.model.Role;
import org.joget.directory.model.service.DirectoryManager;
import org.joget.directory.model.service.DirectoryManagerProxyImpl;
import org.joget.workflow.util.WorkflowUtil;
import org.springframework.context.ApplicationContext;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;

@ServerEndpoint(value = "/web/applog/{appId}", configurator = ServletAwareConfigurator.class)
public class LogViewerEndpoint {
    
    protected Session session;
    protected LogViewerThread logViewer;
    // the tenant of the handshake: the endpoint is created on the handshake thread, after the configurator set it
    private final String handshakeProfile = HostManager.getCurrentProfile();
    
    @OnOpen
    public void onOpen(Session session, @PathParam("appId") String appId, EndpointConfig config) throws IOException {
        Map<String, List<String>> params = session.getRequestParameterMap();
        String node = ServerUtil.getServerName();
        
        List<String> nodes = params.get("node");
        //verify the node value
        List nodeList = Arrays.asList(ServerUtil.getServerList());
        if (nodes != null && nodeList.size() > 0) {
            if (nodeList.contains(nodes.get(0))) {
                node = nodes.get(0);
            }
        }
        appId = SecurityUtil.validateStringInput(appId);
        if (!isAllowed(session, appId)) {
            LogUtil.warn(LogViewerEndpoint.class.getName(), "Refused the log viewer of app " + appId
                    + ": the user is not an administrator or a designer of this app");
            session.close(new CloseReason(CloseReason.CloseCodes.VIOLATED_POLICY, "Not allowed"));
            return;
        }
        this.session = session;
        this.logViewer = new LogViewerThread(HostManager.getCurrentProfile(), appId, this, node);
        Thread thread = new PluginThread(this.logViewer);
        thread.setDaemon(true);
        thread.start();
    }
 
    /**
     * Whether the user of the handshake's HTTP session may read this log. The URL only requires one of the designer
     * roles, which a designer of any one app has, so the endpoint decides by the user's directory roles (not the
     * per-request designer elevation): an administrator (a system administrator, or a directory ROLE_ADMIN) may read any
     * log; the system log ({@link LogViewerAppender#CONSOLE_LOG}) is for administrators only; an app's log is also open
     * to the app's creator holding the App Creator role and to the app's delegated designers. Fails closed: no session,
     * no login, another tenant or an error refuses.
     */
    protected boolean isAllowed(Session session, String appId) {
        HttpSession httpSession = (HttpSession) session.getUserProperties().get(HttpSession.class.getName());
        if (httpSession == null || appId == null || appId.isEmpty()) {
            return false;
        }
        String profile = HostManager.getCurrentProfile();
        Object handshakeTenant = session.getUserProperties().get(ServletAwareConfigurator.HANDSHAKE_PROFILE);
        if (!java.util.Objects.equals(handshakeProfile, profile) || !java.util.Objects.equals(handshakeTenant, profile)) {
            // the user's roles and the app would be read from another tenant's database
            return false;
        }
        try {
            Object context = httpSession.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
            if (!(context instanceof SecurityContext)) {
                return false;
            }
            Authentication auth = ((SecurityContext) context).getAuthentication();
            if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken
                    || auth.getName() == null || auth.getName().isEmpty()) {
                return false;
            }
            String username = auth.getName();
            ApplicationContext ac = AppUtil.getApplicationContext();
            DirectoryManager dm = (DirectoryManager) ac.getBean("directoryManager");
            if (dm instanceof DirectoryManagerProxyImpl) {
                dm = ((DirectoryManagerProxyImpl) dm).getDirectoryManagerImpl();
            }
            Collection<Role> roles = (dm != null) ? dm.getUserRoles(username) : null;
            if (isAdministrator(roles)) {
                return true;
            }
            if (LogViewerAppender.CONSOLE_LOG.equalsIgnoreCase(appId)) {
                // the system log, never an app's, even for an app given that id
                return false;
            }
            AppService appService = (AppService) ac.getBean("appService");
            AppDefinition appDef;
            AppDefinition published;
            AppDefinition current = AppUtil.getCurrentAppDefinition();
            boolean currentReset = AppUtil.isAppDefinitionReset();
            try {
                appDef = appService.loadAppDefinition(appId, null);
                // the log belongs to the app, not a version: the designer of the published version keeps access when
                // an administrator creates or imports a newer one
                published = publishedVersion(appService, appId);
            } finally {
                // the lookup ties the app to this container thread; later log lines must not go to its log
                AppUtil.setCurrentAppDefinition(current);
                if (currentReset) {
                    AppUtil.resetAppDefinition();
                }
            }
            // exactly this app: the id also names the log file, and a variant the database matches (letter case, or a
            // trailing dot on Windows) could name another file, such as the system log
            if (appDef == null || !appId.equals(appDef.getAppId())) {
                return false;
            }
            if (isDesignerOf(appDef, username, roles)) {
                return true;
            }
            return published != null && appId.equals(published.getAppId()) && isDesignerOf(published, username, roles);
        } catch (Exception e) {
            LogUtil.warn(LogViewerEndpoint.class.getName(), "Unable to check the log viewer permission for app " + appId
                    + ": " + e.getMessage());
            return false;
        }
    }

    /** The app's published version, or null when there is none or it cannot be read (the latest version still counts). */
    private static AppDefinition publishedVersion(AppService appService, String appId) {
        try {
            return appService.getPublishedAppDefinition(appId);
        } catch (Exception e) {
            LogUtil.debug(LogViewerEndpoint.class.getName(), "Unable to read the published version of app " + appId
                    + ": " + e.getMessage());
            return null;
        }
    }

    /** The version's creator holding the App Creator role, or one of its delegated designers. */
    private static boolean isDesignerOf(AppDefinition appDef, String username, Collection<Role> roles) {
        if (roles != null && username.equals(appDef.getCreatedBy())) {
            for (Role r : roles) {
                if (r != null && WorkflowUtil.ROLE_APP_CREATOR.equals(r.getId())) {
                    return true;
                }
            }
        }
        return AppUtil.isAppDesignerAssignedTo(appDef, username);
    }

    /** A system administrator, or a user holding ROLE_ADMIN in the directory itself. */
    private static boolean isAdministrator(Collection<Role> roles) {
        if (roles == null) {
            return false;
        }
        if (EnhancedWorkflowUserManager.hasSystemAdminRole(roles, EnhancedWorkflowUserManager.isSysAdminRoleAvailable())) {
            return true;
        }
        for (Role r : roles) {
            if (r != null && WorkflowUtil.ROLE_ADMIN.equals(r.getId())) {
                return true;
            }
        }
        return false;
    }

    @OnClose
    public void onClose(Session session) throws IOException {
        try {
            if (this.logViewer != null) {
                this.logViewer.close();
            }
        } finally {
            HostManager.resetProfile();
        }
    }
    
    @OnError
    public void onError(Throwable thr) {
        if (LogUtil.isDebugEnabled(LogViewerEndpoint.class.getName())) {
            LogUtil.error(LogViewerEndpoint.class.getName(), thr, "");
        }
        try {
            if (this.logViewer != null) {
                this.logViewer.close();
            }
        } finally {
            HostManager.resetProfile();
        }
    }
}
