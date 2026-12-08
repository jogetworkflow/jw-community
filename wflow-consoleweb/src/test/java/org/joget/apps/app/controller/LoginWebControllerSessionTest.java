package org.joget.apps.app.controller;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;

/** How the login and index pages tell whether the request's session already holds a login. */
public class LoginWebControllerSessionTest {

    @Test
    public void noSessionIsNotAuthenticatedAndCreatesNone() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        assertFalse(LoginWebController.isAuthenticatedSession(request));
        assertNull(request.getSession(false));
    }

    @Test
    public void authenticatedUserIsAuthenticated() {
        UsernamePasswordAuthenticationToken token = new UsernamePasswordAuthenticationToken("admin", "secret",
                Collections.singletonList(new SimpleGrantedAuthority("ROLE_USER")));
        assertTrue(LoginWebController.isAuthenticatedSession(requestWith(token)));
    }

    @Test
    public void anonymousUserIsNotAuthenticated() {
        AnonymousAuthenticationToken token = new AnonymousAuthenticationToken("key", "anonymousUser",
                Collections.singletonList(new SimpleGrantedAuthority("ROLE_ANONYMOUS")));
        assertFalse(LoginWebController.isAuthenticatedSession(requestWith(token)));
    }

    @Test
    public void unauthenticatedTokenIsNotAuthenticated() {
        UsernamePasswordAuthenticationToken token = new UsernamePasswordAuthenticationToken("admin", "secret");
        assertFalse(LoginWebController.isAuthenticatedSession(requestWith(token)));
    }

    @Test
    public void otherSessionAttributeIsNotAuthenticated() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, "not a security context");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSession(session);
        assertFalse(LoginWebController.isAuthenticatedSession(request));
    }

    static MockHttpServletRequest requestWith(Authentication authentication) {
        SecurityContextImpl context = new SecurityContextImpl();
        context.setAuthentication(authentication);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSession(session);
        return request;
    }
}
