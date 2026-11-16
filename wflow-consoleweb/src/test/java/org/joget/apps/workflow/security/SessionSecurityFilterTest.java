package org.joget.apps.workflow.security;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.apache.commons.logging.impl.NoOpLog;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.SecurityUtil;
import org.joget.directory.dao.UserMetaDataDao;
import org.joget.directory.model.UserMetaData;
import org.joget.directory.model.service.DirectoryManager;
import org.joget.directory.model.service.DirectoryManagerImpl;
import org.joget.directory.model.service.DirectoryManagerProxyImpl;
import org.joget.directory.model.service.DirectoryUtil;
import org.joget.directory.model.service.SessionInvalidationService;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import org.springframework.context.ApplicationContext;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

/** Exercises the real validation service with a directory manager without UserSecurity. */
public class SessionSecurityFilterTest {
    private static final String VERSION_KEY = SessionInvalidationService.KEY_USER_SECURITY_VERSION;
    private ApplicationContext originalDirectoryContext;
    private ApplicationContext originalSecurityContext;
    private SecurityContext originalAuthenticationContext;
    private String originalLogger;
    private StaticApplicationContext context;
    private UserMetaDataDao metadata;
    private SessionInvalidationService service;
    private SessionSecurityFilter filter;

    @BeforeEach
    public void setUp() {
        originalDirectoryContext = DirectoryUtil.getApplicationContext();
        originalSecurityContext = SecurityUtil.getApplicationContext();
        originalAuthenticationContext = SecurityContextHolder.getContext();
        originalLogger = System.getProperty(LogUtil.SYSTEM_PROPERTY_LOGGER);
        SecurityContextHolder.clearContext();
        new SecurityUtil().setApplicationContext(null);
        System.setProperty(LogUtil.SYSTEM_PROPERTY_LOGGER, RecordingLog.class.getName());
        RecordingLog.errors.clear();

        context = new StaticApplicationContext();
        context.getDefaultListableBeanFactory().registerSingleton("directoryManager",
                new DirectoryManagerProxyImpl() {
                    private final DirectoryManager delegate = new DirectoryManagerImpl();

                    @Override
                    public DirectoryManager getDirectoryManagerImpl() {
                        return delegate;
                    }
                });
        context.refresh();
        new DirectoryUtil().setApplicationContext(context);
        assertNull(DirectoryUtil.getUserSecurity());

        metadata = mock(UserMetaDataDao.class);
        UserMetaData version = new UserMetaData();
        version.setUsername("cat");
        version.setKey(VERSION_KEY);
        version.setValue("5");
        when(metadata.getUserMetaData("cat", VERSION_KEY)).thenReturn(version);
        service = new SessionInvalidationService();
        service.setUserMetaDataDao(metadata);
        filter = new SessionSecurityFilter();
        filter.setSessionInvalidationService(service);
    }

    @AfterEach
    public void tearDown() {
        new DirectoryUtil().setApplicationContext(originalDirectoryContext);
        new SecurityUtil().setApplicationContext(originalSecurityContext);
        SecurityContextHolder.setContext(originalAuthenticationContext);
        if (context != null) {
            context.close();
        }
        if (originalLogger == null) {
            System.clearProperty(LogUtil.SYSTEM_PROPERTY_LOGGER);
        } else {
            System.setProperty(LogUtil.SYSTEM_PROPERTY_LOGGER, originalLogger);
        }
        RecordingLog.errors.clear();
    }

    @Test
    public void validatesMatchingVersionWithoutUserSecurityOrErrors() {
        assertTrue(service.validateUserSession("cat", requestWithVersion("5")));
        assertNoErrors();
    }

    @Test
    public void rejectsMismatchedVersionWithoutUserSecurityOrErrors() {
        assertFalse(service.validateUserSession("cat", requestWithVersion("4")));
        assertNoErrors();
    }

    @Test
    public void acceptsUnstampedSessionWithoutUserSecurityOrErrors() {
        MockHttpServletRequest request = requestWithVersion(null);
        assertTrue(service.validateUserSession("cat", request));
        assertNull(request.getSession(false).getAttribute(VERSION_KEY));
        assertNoErrors();
    }

    @Test
    public void allowsMatchingSessionThroughFilter() throws Exception {
        assertAllowed("5");
    }

    @Test
    public void allowsUnstampedSessionThroughFilter() throws Exception {
        assertAllowed(null);
    }

    @Test
    public void invalidatesMismatchedSessionWithoutUserSecurity() throws Exception {
        authenticateAsCat();
        MockHttpServletRequest request = requestWithVersion("4");
        request.setContextPath("/jw");
        MockHttpSession oldSession = (MockHttpSession) request.getSession(false);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertTrue(oldSession.isInvalid());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
        assertNull(chain.getRequest(), "a rejected request must not reach the application");
        assertEquals(302, response.getStatus());
        assertEquals("/jw/web/login?login_error=1", response.getRedirectedUrl());
        assertNotSame(oldSession, request.getSession(false));
        assertTrue(request.getSession(false).getAttribute("SPRING_SECURITY_LAST_EXCEPTION") instanceof RuntimeException);
        assertNoErrors();
    }

    @Test
    public void skipsValidationForAnonymousUserEvenWithStaleSession() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken("key", "anonymousUser", Collections.singletonList(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));
        MockHttpServletRequest request = requestWithVersion("4");
        MockHttpSession session = (MockHttpSession) request.getSession(false);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertSame(request, chain.getRequest());
        assertFalse(session.isInvalid());
        assertEquals(200, response.getStatus());
        verifyNoInteractions(metadata);
        assertNoErrors();
    }

    @Test
    public void errorCaptureObservesRealLogUtilErrors() {
        LogUtil.error(SessionInvalidationService.class.getName(), new IllegalStateException("probe"), "probe");
        assertEquals(1, RecordingLog.errors.size(), "guard against silently falling back to an uncaptured logger");
    }

    private void assertAllowed(String version) throws Exception {
        authenticateAsCat();
        MockHttpServletRequest request = requestWithVersion(version);
        MockHttpSession session = (MockHttpSession) request.getSession(false);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        assertSame(request, chain.getRequest());
        assertSame(session, request.getSession(false));
        assertFalse(session.isInvalid());
        assertEquals(version, session.getAttribute(VERSION_KEY));
        assertEquals("cat", SecurityContextHolder.getContext().getAuthentication().getName());
        assertEquals(200, response.getStatus());
        assertNull(response.getRedirectedUrl());
        verify(metadata).getUserMetaData("cat", VERSION_KEY);
        assertNoErrors();
    }

    private MockHttpServletRequest requestWithVersion(String version) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.getSession().setAttribute(VERSION_KEY, version);
        return request;
    }

    private void authenticateAsCat() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("cat", "password", Collections.singletonList(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    private void assertNoErrors() {
        assertTrue(RecordingLog.errors.isEmpty(), "unexpected validation errors: " + RecordingLog.errors);
    }

    public static class RecordingLog extends NoOpLog {
        private static final List<String> errors = new ArrayList<>();
        private final String loggerName;

        public RecordingLog(String name) {
            loggerName = name;
        }

        @Override
        public void error(Object message) {
            if (SessionInvalidationService.class.getName().equals(loggerName)) {
                errors.add(String.valueOf(message));
            }
        }

        @Override
        public void error(Object message, Throwable throwable) {
            error(message + " : " + throwable);
        }
    }
}
