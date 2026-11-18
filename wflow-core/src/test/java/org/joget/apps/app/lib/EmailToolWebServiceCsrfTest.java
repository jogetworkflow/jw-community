package org.joget.apps.app.lib;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.joget.commons.util.SecurityUtil;
import org.joget.workflow.util.WorkflowUtil;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * EmailTool's "testmail" service sends mail through a request-supplied SMTP server with resolved hash
 * variables and a decrypted password, and is served from "/web/json/*", which CSRFGuard excludes. A
 * request without a valid CSRF token must be refused before any parameter is read.
 */
public class EmailToolWebServiceCsrfTest {

    private static HttpServletResponse call(boolean admin, boolean csrfValid, HttpServletRequest req) throws Exception {
        HttpServletResponse res = mock(HttpServletResponse.class);
        try (MockedStatic<WorkflowUtil> wu = mockStatic(WorkflowUtil.class, Mockito.CALLS_REAL_METHODS);
                MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class, Mockito.CALLS_REAL_METHODS)) {
            wu.when(() -> WorkflowUtil.isCurrentUserInRole(anyString())).thenReturn(admin);
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(csrfValid);
            new EmailTool().webService(req, res);
        }
        return res;
    }

    private static HttpServletRequest request(String action) {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getMethod()).thenReturn("GET");
        when(req.getParameter("action")).thenReturn(action);
        return req;
    }

    @Test
    public void testmailWithoutCsrfTokenIsRefusedBeforeReadingParameters() throws Exception {
        HttpServletRequest req = request("testmail");
        HttpServletResponse res = call(true, false, req);
        verify(res).sendError(HttpServletResponse.SC_FORBIDDEN);
        verify(req, never()).getParameter(anyString());
    }

    @Test
    public void nonAdminIsStillRefused() throws Exception {
        HttpServletResponse res = call(false, true, request("testmail"));
        verify(res).sendError(HttpServletResponse.SC_UNAUTHORIZED);
    }

    @Test
    public void adminWithCsrfTokenReachesTheService() throws Exception {
        HttpServletRequest req = request("noSuchAction");
        HttpServletResponse res = call(true, true, req);
        verify(res, never()).sendError(anyInt());
        verify(req).getParameter("action");
    }
}
