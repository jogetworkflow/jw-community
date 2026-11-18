package org.joget.apps.app.controller;

import java.io.StringWriter;
import org.joget.governance.service.GovHealthCheckManager;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.fail;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.ui.ModelMap;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;

/**
 * The "/web/governance/*" handlers fall under the generic "/web/**" rule, which admits app
 * designers and app creators, so each one must require a real system administrator before it
 * reads or changes any governance data; the console pages check it too.
 */
public class GovernanceControllerAdminGateTest {

    interface Call {
        void run() throws Exception;
    }

    private static GovernanceController controller(final boolean systemAdmin, GovHealthCheckManager manager) {
        GovernanceController c = new GovernanceController() {
            @Override
            protected boolean isCurrentUserSystemAdmin() {
                return systemAdmin;
            }
        };
        c.govHealthCheckManager = manager;
        return c;
    }

    private static void denied(Call call) throws Exception {
        try {
            call.run();
            fail("expected AccessDeniedException");
        } catch (AccessDeniedException e) {
            // expected
        }
    }

    @Test
    public void nonAdminIsDeniedOnEveryHandler() throws Exception {
        GovHealthCheckManager m = mock(GovHealthCheckManager.class);
        final GovernanceController c = controller(false, m);
        denied(() -> c.updateInterval(new StringWriter(), "60"));
        denied(() -> c.activate(new StringWriter(), "p"));
        denied(() -> c.deactivate(new StringWriter(), "p"));
        denied(() -> c.suppress(new StringWriter(), "p", "d"));
        denied(() -> c.performAction(new StringWriter(), new MockHttpServletRequest(), new MockHttpServletResponse(), "p", "d", "a"));
        denied(() -> c.deleteData(new StringWriter()));
        denied(() -> c.checkNow(new StringWriter()));
        denied(() -> c.lastResult(new StringWriter(), null));
        denied(() -> c.governance(new ModelMap()));
        denied(() -> c.governanceAlertConfig(new ModelMap()));
        denied(() -> c.governanceAlertConfigSubmit(new ModelMap(), "{}", new MockHttpServletRequest()));
        denied(() -> c.governancePluginConfig(new ModelMap(), "p", new MockHttpServletRequest()));
        denied(() -> c.governancePluginConfigSubmit(new ModelMap(), "p", "{}", new MockHttpServletRequest()));
        verifyNoInteractions(m);
    }

    @Test
    public void adminReachesEveryHandler() throws Exception {
        GovHealthCheckManager m = mock(GovHealthCheckManager.class);
        when(m.suppress(any(), any())).thenReturn("{}");
        when(m.getLastResultsJson()).thenReturn("{}");
        GovernanceController c = controller(true, m);
        c.updateInterval(new StringWriter(), "60");
        verify(m).updateCheckInterval("60");
        c.activate(new StringWriter(), "p");
        verify(m).activate("p");
        c.deactivate(new StringWriter(), "p");
        verify(m).deactivate("p");
        c.suppress(new StringWriter(), "p", "d");
        verify(m).suppress("p", "d");
        c.performAction(new StringWriter(), new MockHttpServletRequest(), new MockHttpServletResponse(), "p", "d", "a");
        verify(m).performAction(eq("p"), eq("d"), eq("a"), any(), any());
        c.deleteData(new StringWriter());
        verify(m).cleanData();
        c.checkNow(new StringWriter());
        verify(m).runCheck();
        c.lastResult(new StringWriter(), null);
    }

    @Test
    public void systemAdminCheckFailsClosedWithoutDirectory() {
        // no workflow user manager or directory manager wired: the shared check must deny, not throw
        assertFalse(new GovernanceController().isCurrentUserSystemAdmin());
    }
}
