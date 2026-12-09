package org.joget.logs;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import javax.servlet.http.HttpSession;
import javax.websocket.Session;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.service.AppUtil;
import org.joget.commons.util.HostManager;
import org.joget.directory.dao.RoleDao;
import org.joget.directory.model.Role;
import org.joget.directory.model.service.DirectoryManager;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.context.ApplicationContext;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;

/**
 * The app log viewer socket (/web/applog/{appId}) is open to every designer role by URL, so the endpoint itself must
 * check the app: only a real system administrator, the or one of the app's
 * delegated designers may read its log. The per-request designer elevation must not count.
 */
public class LogViewerEndpointPermissionTest {

    private MockedStatic<AppUtil> appUtil;
    private DirectoryManager directoryManager;
    private AppService appService;
    private RoleDao roleDao;
    private final Map<String, Boolean> designerOf = new HashMap<String, Boolean>();
    private String previousProfile;

    @Before
    public void setUp() {
        previousProfile = HostManager.getCurrentProfile();
        directoryManager = mock(DirectoryManager.class);
        appService = mock(AppService.class);
        roleDao = mock(RoleDao.class);
        ApplicationContext ctx = mock(ApplicationContext.class);
        when(ctx.getBean("directoryManager")).thenReturn(directoryManager);
        when(ctx.getBean("appService")).thenReturn(appService);
        when(ctx.getBean("roleDao")).thenReturn(roleDao);
        appUtil = Mockito.mockStatic(AppUtil.class);
        appUtil.when(AppUtil::getApplicationContext).thenReturn(ctx);
        appUtil.when(() -> AppUtil.isAppDesignerAssignedTo(any(AppDefinition.class), anyString()))
                .thenAnswer(i -> Boolean.TRUE.equals(designerOf.get(((AppDefinition) i.getArgument(0)).getAppId() + ":" + i.getArgument(1))));
        app("crm", "creator1");
        app("hr", "someoneelse");
    }

    @After
    public void tearDown() {
        appUtil.close();
        HostManager.setCurrentProfile(previousProfile);
    }

    private void app(String appId, String createdBy) {
        AppDefinition appDef = new AppDefinition();
        appDef.setAppId(appId);
        when(appService.loadAppDefinition(appId, null)).thenReturn(appDef);
    }

    private void roles(String username, String... roleIds) {
        java.util.List<Role> roles = new java.util.ArrayList<Role>();
        for (String id : roleIds) {
            Role r = new Role();
            r.setId(id);
            roles.add(r);
        }
        when(directoryManager.getUserRoles(username)).thenReturn(roles);
    }

    private static Session socket(Authentication auth) {
        HttpSession httpSession = mock(HttpSession.class);
        when(httpSession.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY))
                .thenReturn(auth == null ? null : new SecurityContextImpl(auth));
        Map<String, Object> props = new HashMap<String, Object>();
        props.put(HttpSession.class.getName(), httpSession);
        props.put(ServletAwareConfigurator.HANDSHAKE_PROFILE, HostManager.getCurrentProfile());
        Session session = mock(Session.class);
        when(session.getUserProperties()).thenReturn(props);
        return session;
    }

    private static Authentication user(String username) {
        return new UsernamePasswordAuthenticationToken(username, "x",
                Collections.singletonList(new SimpleGrantedAuthority("ROLE_ADMIN")));
    }

    private static boolean allowed(Session session, String appId) {
        return new LogViewerEndpoint().isAllowed(session, appId);
    }

    @Test
    public void realAdministratorReadsAnyAppLog() {
        roles("admin", "ROLE_ADMIN");
        assertTrue(allowed(socket(user("admin")), "crm"));
        roles("sysadmin", "ROLE_SYSADMIN");
        assertTrue(allowed(socket(user("sysadmin")), "hr"));
    }

    @Test
    public void directoryAdminReadsAppLogsWhenASysadminRoleExists() {
        Role sysadmin = new Role();
        sysadmin.setId("ROLE_SYSADMIN");
        when(roleDao.getRole("ROLE_SYSADMIN")).thenReturn(sysadmin);
        roles("admin2", "ROLE_ADMIN");
        assertTrue(allowed(socket(user("admin2")), "hr"));
        assertTrue(allowed(socket(user("admin2")), "CONSOLE_LOG"));
    }

    @Test
    public void systemLogIsForAdministratorsOnlyEvenWithAnAppOfThatId() {
        app("CONSOLE_LOG", "creator1");
        roles("creator1", "ROLE_USER", "ROLE_APP_CREATOR");
        designerOf.put("CONSOLE_LOG:creator1", true);
        assertFalse("creator and designer of an app named CONSOLE_LOG", allowed(socket(user("creator1")), "CONSOLE_LOG"));
        assertFalse("case variant", allowed(socket(user("creator1")), "console_log"));
        roles("admin", "ROLE_ADMIN");
        assertTrue(allowed(socket(user("admin")), "CONSOLE_LOG"));
    }

    @Test
    public void onlyTheExactAppIdIsAccepted() {
        roles("cat", "ROLE_USER");
        designerOf.put("crm:cat", true);
        // a database that matches ids case-insensitively, or a trailing dot that Windows drops from a file name
        AppDefinition crm = new AppDefinition();
        crm.setAppId("crm");
        when(appService.loadAppDefinition("CRM", null)).thenReturn(crm);
        when(appService.loadAppDefinition("crm.", null)).thenReturn(crm);
        assertFalse("case variant of the id", allowed(socket(user("cat")), "CRM"));
        assertFalse("trailing dot", allowed(socket(user("cat")), "crm."));
        assertTrue(allowed(socket(user("cat")), "crm"));
    }

    @Test
    public void theThreadsResetFlagIsKept() {
        roles("cat", "ROLE_USER");
        designerOf.put("crm:cat", true);
        appUtil.when(AppUtil::isAppDefinitionReset).thenReturn(true);
        assertTrue(allowed(socket(user("cat")), "crm"));
        appUtil.verify(AppUtil::resetAppDefinition);
    }

    @Test
    public void theThreadsCurrentAppIsRestoredAfterTheCheck() {
        roles("cat", "ROLE_USER");
        designerOf.put("crm:cat", true);
        AppDefinition before = new AppDefinition();
        before.setAppId("before");
        appUtil.when(AppUtil::getCurrentAppDefinition).thenReturn(before);
        assertTrue(allowed(socket(user("cat")), "crm"));
        appUtil.verify(() -> AppUtil.setCurrentAppDefinition(before));
    }

    @Test
    public void delegatedDesignerReadsOnlyTheirApp() {
        // cat's session carries the elevated ROLE_ADMIN authority, but cat's directory roles are only ROLE_USER
        roles("cat", "ROLE_USER");
        designerOf.put("crm:cat", true);
        assertTrue(allowed(socket(user("cat")), "crm"));
        assertFalse("a designer of another app must not read this app's log", allowed(socket(user("cat")), "hr"));
    }

    @Test
    public void failsClosed() {
        roles("cat", "ROLE_USER");
        designerOf.put("crm:cat", true);
        // the anonymous name is given designer rights, so only the login check can refuse it
        roles("roleAnonymous", "ROLE_ADMIN");
        designerOf.put("crm:roleAnonymous", true);
        Session noHttpSession = mock(Session.class);
        when(noHttpSession.getUserProperties()).thenReturn(new HashMap<String, Object>());
        assertFalse("no HTTP session", allowed(noHttpSession, "crm"));
        assertFalse("not logged in", allowed(socket(null), "crm"));
        assertFalse("anonymous", allowed(socket(new AnonymousAuthenticationToken("k", "roleAnonymous",
                Arrays.asList(new SimpleGrantedAuthority("ROLE_ANONYMOUS")))), "crm"));
        assertFalse("unknown app", allowed(socket(user("cat")), "nosuchapp"));
        assertFalse("empty app id", allowed(socket(user("cat")), ""));
        when(directoryManager.getUserRoles("cat")).thenThrow(new RuntimeException("directory down"));
        assertFalse("directory error", allowed(socket(user("cat")), "crm"));
    }

    @Test
    public void openingTheSocketWithoutPermissionClosesItAndStartsNoReader() throws Exception {
        roles("cat", "ROLE_USER");
        designerOf.put("crm:cat", true);
        Session session = socket(user("cat"));
        when(session.getRequestParameterMap()).thenReturn(new HashMap<String, java.util.List<String>>());
        LogViewerEndpoint endpoint = new LogViewerEndpoint();
        endpoint.onOpen(session, "hr", null);
        Mockito.verify(session).close(Mockito.argThat((javax.websocket.CloseReason r) ->
                r.getCloseCode() == javax.websocket.CloseReason.CloseCodes.VIOLATED_POLICY));
        assertTrue("no log reader is started", endpoint.logViewer == null);
    }

    @Test
    public void refusedWhenTheProfileChangedAfterTheHandshake() {
        roles("admin", "ROLE_ADMIN");
        HostManager.setCurrentProfile("tenantA");
        LogViewerEndpoint endpoint = new LogViewerEndpoint();
        Session handshakeA = socket(user("admin"));
        HostManager.setCurrentProfile("tenantB");
        assertFalse("endpoint and handshake from tenantA, callback on tenantB", endpoint.isAllowed(handshakeA, "crm"));
        assertFalse("handshake from tenantA, callback on tenantB", new LogViewerEndpoint().isAllowed(handshakeA, "crm"));
        HostManager.setCurrentProfile("tenantA");
        assertTrue(endpoint.isAllowed(handshakeA, "crm"));
    }
}
