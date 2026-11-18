package org.joget.apps.workflow.controller;

import java.io.StringWriter;
import javax.servlet.http.HttpServletRequest;
import org.joget.commons.util.SecurityUtil;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The marketplace install endpoint (WorkflowJsonController /json/apps/install) lives under the
 * CSRFGuard-excluded "/web/json/*" path, so it must check the CSRF token itself before doing
 * anything else (in particular before any URL is validated or fetched).
 */
public class WorkflowJsonControllerInstallCsrfTest {

    /** Records whether the request got past the CSRF gate and reached URL validation. */
    static class RecordingController extends WorkflowJsonController {
        boolean reachedUrlValidation = false;

        @Override
        protected String getTrustedUrls() {
            reachedUrlValidation = true;
            // trust nothing, so a request past the gate stops at the URL check without any fetch
            return "https://trusted.invalid";
        }
    }

    @Test
    public void installWithoutCsrfTokenIsRejectedBeforeUrlValidation() throws Exception {
        RecordingController controller = new RecordingController();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/web/json/apps/install");
        MockHttpServletResponse response = new MockHttpServletResponse();

        controller.installMarketplaceApp(new StringWriter(), request, response, null, "https://marketplace.joget.org/x.jar");

        assertEquals(401, response.getStatus());
        assertFalse(controller.reachedUrlValidation);
    }

    @Test
    public void installWithValidCsrfTokenProceedsToUrlValidation() throws Exception {
        RecordingController controller = new RecordingController();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/web/json/apps/install");
        MockHttpServletResponse response = new MockHttpServletResponse();

        try (MockedStatic<SecurityUtil> su = Mockito.mockStatic(SecurityUtil.class, Mockito.CALLS_REAL_METHODS)) {
            su.when(() -> SecurityUtil.validateCsrfToken(Mockito.any(HttpServletRequest.class))).thenReturn(true);
            controller.installMarketplaceApp(new StringWriter(), request, response, null, "  https://marketplace.joget.org/x.jar ");
        }

        assertTrue(controller.reachedUrlValidation);
        assertEquals(403, response.getStatus());
    }

    // ---- no token: a same-origin POST (Origin, or Referer when Origin is absent) is accepted ----
    // Plugins such as the AI Agent Builder install with a bare same-origin $.post that has no token.

    private static MockHttpServletRequest installRequest(String origin, String referer) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/jw/web/json/apps/install");
        request.setScheme("http");
        request.setServerName("joget.example.com");
        request.setServerPort(8080);
        if (origin != null) {
            request.addHeader("Origin", origin);
        }
        if (referer != null) {
            request.addHeader("Referer", referer);
        }
        return request;
    }

    private static RecordingController install(MockHttpServletRequest request, MockHttpServletResponse response) throws Exception {
        RecordingController controller = new RecordingController();
        controller.installMarketplaceApp(new StringWriter(), request, response, null, "https://marketplace.joget.org/x.jar");
        return controller;
    }

    @Test
    public void installCrossOriginWithoutTokenIsRejected() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        RecordingController controller = install(installRequest("http://evil.example", null), response);
        assertEquals(401, response.getStatus());
        assertFalse(controller.reachedUrlValidation);
    }

    @Test
    public void installSameOriginWithoutTokenProceedsToUrlValidation() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        RecordingController controller = install(installRequest("http://joget.example.com:8080", null), response);
        assertTrue(controller.reachedUrlValidation);
        assertEquals(403, response.getStatus());
    }

    @Test
    public void installNoOriginSameOriginRefererProceedsToUrlValidation() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        RecordingController controller = install(installRequest(null, "http://joget.example.com:8080/jw/web/userview/app/uv/_/central"), response);
        assertTrue(controller.reachedUrlValidation);
        assertEquals(403, response.getStatus());
    }

    @Test
    public void installNoOriginNoRefererWithoutTokenIsRejected() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        RecordingController controller = install(installRequest(null, null), response);
        assertEquals(401, response.getStatus());
        assertFalse(controller.reachedUrlValidation);
    }

    @Test
    public void installLookalikeHostOriginIsRejected() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        RecordingController controller = install(installRequest("http://joget.example.com.evil:8080", null), response);
        assertEquals(401, response.getStatus());
        assertFalse(controller.reachedUrlValidation);

        MockHttpServletResponse response2 = new MockHttpServletResponse();
        MockHttpServletRequest req2 = installRequest("https://marketplace.joget.org.evil", null);
        req2.setScheme("https");
        req2.setServerName("marketplace.joget.org");
        req2.setServerPort(443);
        RecordingController controller2 = install(req2, response2);
        assertEquals(401, response2.getStatus());
        assertFalse(controller2.reachedUrlValidation);
    }

    @Test
    public void installPortMismatchOriginIsRejected() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        RecordingController controller = install(installRequest("http://joget.example.com:9090", null), response);
        assertEquals(401, response.getStatus());
        assertFalse(controller.reachedUrlValidation);
    }

    @Test
    public void installCrossOriginWithSameOriginRefererIsRejected() throws Exception {
        // the Referer is only a fallback when Origin is absent, never an override
        MockHttpServletResponse response = new MockHttpServletResponse();
        RecordingController controller = install(installRequest("null", "http://joget.example.com:8080/jw/web/x"), response);
        assertEquals(401, response.getStatus());
        assertFalse(controller.reachedUrlValidation);
    }

    // ---- trusted URL: strict scheme/host/port/path match, not a string prefix ----

    @Test
    public void validateTrustedUrlUsesStrictHostMatch() {
        WorkflowJsonController controller = new WorkflowJsonController() {
            @Override
            protected String getTrustedUrls() {
                return "https://marketplace.joget.org";
            }
        };
        assertTrue(controller.validateTrustedUrl("https://marketplace.joget.org/x.jar"));
        assertFalse(controller.validateTrustedUrl("https://marketplace.joget.org.evil.example/x.jar"));
        assertFalse(controller.validateTrustedUrl("https://marketplace.joget.org@evil.example/x.jar"));
        assertFalse(controller.validateTrustedUrl("https://marketplace.joget.org:8443/x.jar"));
        assertFalse(controller.validateTrustedUrl("http://marketplace.joget.org/x.jar"));
    }
}
