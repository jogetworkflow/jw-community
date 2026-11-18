package org.joget.apps.app.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.StringWriter;
import java.lang.reflect.Method;
import org.joget.apps.workflow.controller.DirectoryJsonController;
import org.joget.commons.util.SecurityUtil;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.joget.workflow.util.WorkflowUtil;
import org.joget.apps.app.service.AppUtil;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;

/**
 * The session's CSRF token and the master-login hash must not be readable by a page on another site:
 * neither endpoint answers as JSONP, and the login hash is POST only (so CSRFGuard checks it and the
 * password is not put in URLs).
 */
public class TokenEndpointsNoJsonpTest {

    @Test
    public void csrfTokenIgnoresAJsonpCallback() throws Exception {
        StringWriter out = new StringWriter();
        try (MockedStatic<SecurityUtil> su = Mockito.mockStatic(SecurityUtil.class, Mockito.CALLS_REAL_METHODS)) {
            su.when(SecurityUtil::getCsrfTokenName).thenReturn("OWASP-CSRFTOKEN");
            su.when(() -> SecurityUtil.getCsrfTokenValue(any(HttpServletRequest.class))).thenReturn("secret-token");
            new DirectoryJsonController().csrfToken(out, mock(HttpServletRequest.class), mock(HttpServletResponse.class), "steal");
        }
        String body = out.toString();
        assertFalse(body.contains("steal"), body);
        assertTrue(body.startsWith("{"), body);
    }

    @Test
    public void loginHashIsPostOnly() throws Exception {
        Method m = ConsoleWebController.class.getMethod("loginHash", java.io.Writer.class, String.class, String.class, String.class);
        RequestMapping mapping = m.getAnnotation(RequestMapping.class);
        assertArrayEquals(new RequestMethod[]{RequestMethod.POST}, mapping.method());
    }

    @Test
    public void ssoDoesNotReturnTheCsrfTokenOverJsonp() throws Exception {
        StringWriter out = new StringWriter();
        try (MockedStatic<SecurityUtil> su = Mockito.mockStatic(SecurityUtil.class, Mockito.CALLS_REAL_METHODS);
                MockedStatic<WorkflowUtil> wu = Mockito.mockStatic(WorkflowUtil.class, Mockito.CALLS_REAL_METHODS);
                MockedStatic<AppUtil> au = Mockito.mockStatic(AppUtil.class, Mockito.CALLS_REAL_METHODS)) {
            su.when(SecurityUtil::getCsrfTokenName).thenReturn("OWASP-CSRFTOKEN");
            su.when(() -> SecurityUtil.getCsrfTokenValue(any(HttpServletRequest.class))).thenReturn("secret-token");
            wu.when(WorkflowUtil::isCurrentUserAnonymous).thenReturn(false);
            wu.when(WorkflowUtil::getCurrentUsername).thenReturn("joe");
            wu.when(() -> WorkflowUtil.isCurrentUserInRole(any(String.class))).thenReturn(false);
            au.when(() -> AppUtil.getClientIp(any(HttpServletRequest.class))).thenReturn("127.0.0.1");
            HttpServletRequest req = mock(HttpServletRequest.class);
            new DirectoryJsonController().singleSignOn(out, req, mock(HttpServletResponse.class), "steal", null, null, null);
        }
        String body = out.toString();
        assertFalse(body.contains("secret-token"), "CSRF token must not appear in a JSONP SSO response: " + body);
        assertTrue(body.contains("steal("), body);
    }

    @Test
    public void ssoReturnsTheTokenOnASameOriginCall() throws Exception {
        StringWriter out = new StringWriter();
        try (MockedStatic<SecurityUtil> su = Mockito.mockStatic(SecurityUtil.class, Mockito.CALLS_REAL_METHODS);
                MockedStatic<WorkflowUtil> wu = Mockito.mockStatic(WorkflowUtil.class, Mockito.CALLS_REAL_METHODS)) {
            su.when(SecurityUtil::getCsrfTokenName).thenReturn("OWASP-CSRFTOKEN");
            su.when(() -> SecurityUtil.getCsrfTokenValue(any(HttpServletRequest.class))).thenReturn("secret-token");
            wu.when(WorkflowUtil::isCurrentUserAnonymous).thenReturn(false);
            wu.when(WorkflowUtil::getCurrentUsername).thenReturn("joe");
            wu.when(() -> WorkflowUtil.isCurrentUserInRole(any(String.class))).thenReturn(false);
            new DirectoryJsonController().singleSignOn(out, mock(HttpServletRequest.class), mock(HttpServletResponse.class), null, null, null, null);
        }
        String body = out.toString();
        assertTrue(body.contains("secret-token"), "same-origin SSO still returns the token: " + body);
    }
}
