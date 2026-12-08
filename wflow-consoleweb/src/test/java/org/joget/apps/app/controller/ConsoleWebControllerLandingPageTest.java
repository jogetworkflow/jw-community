package org.joget.apps.app.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import java.util.Collections;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;

/** Where the index page sends the browser for the configured Landing Page. */
public class ConsoleWebControllerLandingPageTest {

    private static final String HOME = LandingPageResolver.DEFAULT_LANDING_PAGE;

    private static ConsoleWebController controller(boolean anonymous) {
        ConsoleWebController controller = new ConsoleWebController();
        controller.workflowUserManager = Mockito.mock(WorkflowUserManager.class);
        Mockito.when(controller.workflowUserManager.isCurrentUserAnonymous()).thenReturn(anonymous);
        return controller;
    }

    private static MockHttpServletRequest request() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setContextPath("/jw");
        request.setServerName("h");
        return request;
    }

    private static MockHttpServletRequest authenticatedRequest() {
        SecurityContextImpl context = new SecurityContextImpl();
        context.setAuthentication(new UsernamePasswordAuthenticationToken("admin", "secret",
                Collections.singletonList(new SimpleGrantedAuthority("ROLE_USER"))));
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        MockHttpServletRequest request = request();
        request.setSession(session);
        return request;
    }

    @Test
    public void anonymousUser() {
        ConsoleWebController controller = controller(true);
        assertEquals("/web/login", controller.landingPageTarget("/web/login", request()));
        assertEquals(HOME, controller.landingPageTarget("/web/index", request()));
        assertEquals(HOME, controller.landingPageTarget("", request()));
        assertEquals("http://example.com/jw/", controller.landingPageTarget("http://example.com/jw/", request()));
        assertEquals("/web/userview/appcenter/home/_/home", controller.landingPageTarget("/web/userview/appcenter/home/_/home", request()));
    }

    @Test
    public void authenticatedSessionCountsAsLoggedIn() {
        assertEquals(HOME, controller(true).landingPageTarget("/web/login", authenticatedRequest()));
    }

    @Test
    public void currentUserCountsAsLoggedIn() {
        assertEquals(HOME, controller(false).landingPageTarget("/web/mobile", request()));
    }

    @Test
    public void loggedInUser() {
        ConsoleWebController controller = controller(false);
        assertEquals(HOME, controller.landingPageTarget("http://h/jw/web/login", authenticatedRequest()));
        assertEquals("http://example.com/jw/web/login", controller.landingPageTarget("http://example.com/jw/web/login", authenticatedRequest()));
    }
}
