package org.joget.apps.app.controller;

import java.lang.reflect.Field;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.joget.apps.app.service.AppService;
import org.joget.commons.util.SecurityUtil;
import org.springframework.ui.ModelMap;
import static org.junit.jupiter.api.Assertions.assertNull;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;

/**
 * The builder preview/template render endpoints take a definition (binders, formatters, plugins,
 * elements) from the request and render/execute it as the caller. CSRFGuard leaves GET unprotected,
 * so without an explicit check a designer following a cross-site link would render an
 * attacker-supplied definition (reflected XSS, and script-capable binder execution) as themselves.
 *
 * These tests assert the wiring: each endpoint rejects a request whose CSRF token does not validate
 * (403, no app/definition work done), and lets a request through the CSRF gate when it does. The
 * token's own validation logic is covered by TestSecurityUtil in wflow-commons.
 */
public class BuilderPreviewCsrfTest {

    private static void setAppService(Object controller, AppService svc) throws Exception {
        Field f = controller.getClass().getDeclaredField("appService");
        f.setAccessible(true);
        f.set(controller, svc);
    }

    // ---- rejected when the CSRF token does not validate: 403 and no definition work ----

    @Test
    public void datalistPreview_noValidToken_forbiddenAndNoAppLookup() throws Exception {
        DatalistBuilderWebController c = new DatalistBuilderWebController();
        AppService svc = mock(AppService.class);
        setAppService(c, svc);
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse res = mock(HttpServletResponse.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(false);
            String view = c.preview(new ModelMap(), req, res, "app", "1", "dl", "{}");
            assertNull(view);
            verify(res).setStatus(HttpServletResponse.SC_FORBIDDEN);
            verify(svc, never()).getAppDefinition(anyString(), anyString());
        }
    }

    @Test
    public void datalistFilterTemplate_noValidToken_forbidden() throws Exception {
        DatalistBuilderWebController c = new DatalistBuilderWebController();
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse res = mock(HttpServletResponse.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(false);
            String view = c.getBuilderFilterTemplate(new ModelMap(), req, res, "{}");
            assertNull(view);
            verify(res).setStatus(HttpServletResponse.SC_FORBIDDEN);
        }
    }

    @Test
    public void formPreview_noValidToken_forbiddenAndNoAppLookup() throws Exception {
        FormBuilderWebController c = new FormBuilderWebController();
        AppService svc = mock(AppService.class);
        setAppService(c, svc);
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse res = mock(HttpServletResponse.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(false);
            String view = c.previewForm(new ModelMap(), req, res, "app", "1", "f", "{}");
            assertNull(view);
            verify(res).setStatus(HttpServletResponse.SC_FORBIDDEN);
            verify(svc, never()).getAppDefinition(anyString(), anyString());
        }
    }

    @Test
    public void formElementPreview_noValidToken_forbiddenAndNoAppLookup() throws Exception {
        FormBuilderWebController c = new FormBuilderWebController();
        AppService svc = mock(AppService.class);
        setAppService(c, svc);
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse res = mock(HttpServletResponse.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(false);
            String view = c.previewElement(new ModelMap(), req, res, "app", "1", "f", "{}");
            assertNull(view);
            verify(res).setStatus(HttpServletResponse.SC_FORBIDDEN);
            verify(svc, never()).getAppDefinition(anyString(), anyString());
        }
    }

    @Test
    public void userviewTemplates_noValidToken_forbiddenAndNoAppLookup() throws Exception {
        UserviewBuilderWebController c = new UserviewBuilderWebController();
        AppService svc = mock(AppService.class);
        setAppService(c, svc);
        HttpServletRequest req = mock(HttpServletRequest.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(false);
            for (int i = 0; i < 4; i++) {
                HttpServletResponse res = mock(HttpServletResponse.class);
                java.io.StringWriter w = new java.io.StringWriter();
                switch (i) {
                    case 0: c.menuPageTemplate(w, req, res, "app", "1", "uv", "{}"); break;
                    case 1: c.menuTemplate(w, req, res, "app", "1", "uv", "{}"); break;
                    case 2: c.componentTemplate(w, req, res, "app", "1", "uv", "{}"); break;
                    case 3: c.themeCss(w, req, res, "app", "1", "uv", "{}"); break;
                }
                verify(res).setStatus(HttpServletResponse.SC_FORBIDDEN);
            }
            verify(svc, never()).getAppDefinition(anyString(), anyString());
        }
    }

    @Test
    public void binderColumns_noValidToken_forbiddenAndNoAppLookup() throws Exception {
        // POST-only, but under "/web/json/*" which CSRFGuard excludes
        DatalistBuilderWebController c = new DatalistBuilderWebController();
        AppService svc = mock(AppService.class);
        setAppService(c, svc);
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse res = mock(HttpServletResponse.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(false);
            c.getBuilderDataColumnList(new ModelMap(), new java.io.StringWriter(), "app", "1", "dl",
                    "org.joget.apps.datalist.lib.BeanShellDatalistBinder", "{}", req, null, res);
            verify(res).sendError(HttpServletResponse.SC_FORBIDDEN);
            verify(svc, never()).getAppDefinition(anyString(), anyString());
        }
    }

    @Test
    public void formBinderColumnsOptions_noValidToken_forbiddenAndNoAppLookup() throws Exception {
        // GET under "/web/json/*"; the database wizard binders' getEntity() opens a JDBC connection
        ConsoleWebController c = new ConsoleWebController();
        AppService svc = mock(AppService.class);
        setAppService(c, svc);
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse res = mock(HttpServletResponse.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(false);
            c.consoleFormBinderColumnsOptionsJson(new java.io.StringWriter(), req, res, "app", "1", null,
                    "{\"className\":\"org.joget.plugin.enterprise.DatabaseWizardLoadBinder\",\"properties\":{}}");
            verify(res).sendError(HttpServletResponse.SC_FORBIDDEN);
            verify(svc, never()).getAppDefinition(anyString(), anyString());
        }
    }

    // ---- a request whose token validates passes the CSRF gate (reaches the app lookup) ----

    private static void assertPassesGate(Runnable call, AppService svc, HttpServletResponse res) throws Exception {
        // no exception swallowing: past the gate the app lookup returns null, so each method then
        // stops at its own "app not editable" check
        call.run();
        verify(svc).getAppDefinition("app", "1");
        verify(res, never()).sendError(org.mockito.ArgumentMatchers.eq(HttpServletResponse.SC_FORBIDDEN), anyString());
    }

    @Test
    public void validToken_passesGate_formPreview() throws Exception {
        FormBuilderWebController c = new FormBuilderWebController();
        AppService svc = mock(AppService.class);
        setAppService(c, svc);
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse res = mock(HttpServletResponse.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(true);
            assertPassesGate(() -> c.previewForm(new ModelMap(), req, res, "app", "1", "f", "{}"), svc, res);
        }
    }

    @Test
    public void validToken_passesGate_formElementPreview() throws Exception {
        FormBuilderWebController c = new FormBuilderWebController();
        AppService svc = mock(AppService.class);
        setAppService(c, svc);
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse res = mock(HttpServletResponse.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(true);
            assertPassesGate(() -> c.previewElement(new ModelMap(), req, res, "app", "1", "f", "{}"), svc, res);
        }
    }

    @Test
    public void validToken_passesGate_userviewTemplates() throws Exception {
        HttpServletRequest req = mock(HttpServletRequest.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(true);
            for (int i = 0; i < 4; i++) {
                UserviewBuilderWebController c = new UserviewBuilderWebController();
                AppService svc = mock(AppService.class);
                setAppService(c, svc);
                HttpServletResponse res = mock(HttpServletResponse.class);
                java.io.StringWriter w = new java.io.StringWriter();
                final int k = i;
                assertPassesGate(() -> {
                    switch (k) {
                        case 0: c.menuPageTemplate(w, req, res, "app", "1", "uv", "{}"); break;
                        case 1: c.menuTemplate(w, req, res, "app", "1", "uv", "{}"); break;
                        case 2: c.componentTemplate(w, req, res, "app", "1", "uv", "{}"); break;
                        default: c.themeCss(w, req, res, "app", "1", "uv", "{}"); break;
                    }
                }, svc, res);
            }
        }
    }

    @Test
    public void validToken_passesGate_binderColumns() throws Exception {
        DatalistBuilderWebController c = new DatalistBuilderWebController();
        AppService svc = mock(AppService.class);
        setAppService(c, svc);
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse res = mock(HttpServletResponse.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(true);
            assertPassesGate(() -> {
                try {
                    c.getBuilderDataColumnList(new ModelMap(), new java.io.StringWriter(), "app", "1", "dl", "x", "{}", req, null, res);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }, svc, res);
        }
    }

    @Test
    public void validToken_passesGate_formBinderColumnsOptions() throws Exception {
        ConsoleWebController c = new ConsoleWebController();
        AppService svc = mock(AppService.class);
        setAppService(c, svc);
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse res = mock(HttpServletResponse.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(true);
            assertPassesGate(() -> {
                try {
                    c.consoleFormBinderColumnsOptionsJson(new java.io.StringWriter(), req, res, "app", "1", null, "{}");
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }, svc, res);
            verify(res, never()).sendError(HttpServletResponse.SC_FORBIDDEN);
        }
    }

    @Test
    public void validToken_passesGate_filterTemplate() throws Exception {
        // no app lookup here: passing the gate means it went on to parse the filter (and never 403)
        DatalistBuilderWebController c = new DatalistBuilderWebController();
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse res = mock(HttpServletResponse.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(true);
            boolean reachedBody = false;
            try {
                c.getBuilderFilterTemplate(new ModelMap(), req, res, "{}");
            } catch (Exception e) {
                reachedBody = true;   // "{}" has no label: the body ran past the gate and failed parsing
            }
            org.junit.jupiter.api.Assertions.assertTrue(reachedBody);
            verify(res, never()).setStatus(HttpServletResponse.SC_FORBIDDEN);
        }
    }

    @Test
    public void datalistPreview_validToken_passesGateToAppLookup() throws Exception {
        DatalistBuilderWebController c = new DatalistBuilderWebController();
        AppService svc = mock(AppService.class);
        when(svc.getAppDefinition(anyString(), any())).thenReturn(null); // null -> later forbidden, but gate passed
        setAppService(c, svc);
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse res = mock(HttpServletResponse.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(true);
            c.preview(new ModelMap(), req, res, "app", "1", "dl", "{}");
            verify(svc).getAppDefinition("app", "1");
        }
    }

    // ---- datalist preview: the token is required only for a request-supplied definition ----
    // The builder's first preview is a token-carrying form POST of "json"; the paging, sort, filter
    // and export links inside the preview iframe are plain GETs with neither token nor definition.

    private static DatalistBuilderWebController datalistController(AppService svc) throws Exception {
        DatalistBuilderWebController c = new DatalistBuilderWebController();
        setAppService(c, svc);
        Field f = DatalistBuilderWebController.class.getDeclaredField("dataListService");
        f.setAccessible(true);
        org.joget.apps.datalist.service.DataListService dls = mock(org.joget.apps.datalist.service.DataListService.class);
        when(dls.fromJson(anyString())).thenReturn(mock(org.joget.apps.datalist.model.DataList.class));
        f.set(c, dls);
        return c;
    }

    private static AppService designerApp() {
        AppService svc = mock(AppService.class);
        org.joget.apps.app.model.AppDefinition appDef = mock(org.joget.apps.app.model.AppDefinition.class);
        when(appDef.getAppId()).thenReturn("app");
        when(svc.getAppDefinition("app", "1")).thenReturn(appDef);
        return svc;
    }

    @Test
    public void datalistPreview_getWithoutTokenOrJson_rendersForDesigner() throws Exception {
        // a paging/sort/filter/export link inside the preview: GET, no token, no definition
        AppService svc = designerApp();
        DatalistBuilderWebController c = datalistController(svc);
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getMethod()).thenReturn("GET");
        HttpServletResponse res = mock(HttpServletResponse.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class);
                MockedStatic<org.joget.apps.app.service.AppUtil> au = mockStatic(org.joget.apps.app.service.AppUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(false);
            au.when(() -> org.joget.apps.app.service.AppUtil.isAppEditableByCurrentUser(any())).thenReturn(true);
            String view = c.preview(new ModelMap(), req, res, "app", "1", "dl", null);
            org.junit.jupiter.api.Assertions.assertEquals("dbuilder/view", view);
            verify(res, never()).setStatus(HttpServletResponse.SC_FORBIDDEN);
        }
    }

    @Test
    public void datalistPreview_getWithoutTokenOrJson_nonDesignerStillForbidden() throws Exception {
        AppService svc = designerApp();
        DatalistBuilderWebController c = datalistController(svc);
        HttpServletRequest req = mock(HttpServletRequest.class);
        HttpServletResponse res = mock(HttpServletResponse.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class);
                MockedStatic<org.joget.apps.app.service.AppUtil> au = mockStatic(org.joget.apps.app.service.AppUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(false);
            au.when(() -> org.joget.apps.app.service.AppUtil.isAppEditableByCurrentUser(any())).thenReturn(false);
            assertNull(c.preview(new ModelMap(), req, res, "app", "1", "dl", null));
            verify(res).setStatus(HttpServletResponse.SC_FORBIDDEN);
        }
    }

    @Test
    public void datalistPreview_getWithJsonWithoutToken_forbidden() throws Exception {
        AppService svc = designerApp();
        DatalistBuilderWebController c = datalistController(svc);
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getMethod()).thenReturn("GET");
        HttpServletResponse res = mock(HttpServletResponse.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class);
                MockedStatic<org.joget.apps.app.service.AppUtil> au = mockStatic(org.joget.apps.app.service.AppUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(false);
            au.when(() -> org.joget.apps.app.service.AppUtil.isAppEditableByCurrentUser(any())).thenReturn(true);
            assertNull(c.preview(new ModelMap(), req, res, "app", "1", "dl", "{\"binder\":{}}"));
            verify(res).setStatus(HttpServletResponse.SC_FORBIDDEN);
            verify(svc, never()).getAppDefinition(anyString(), anyString());
        }
    }

    @Test
    public void datalistPreview_getWithEncodedJsonParamWithoutToken_forbidden() throws Exception {
        // the no-"json" path also reads a definition from the list's encoded json parameter
        AppService svc = designerApp();
        DatalistBuilderWebController c = datalistController(svc);
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getMethod()).thenReturn("GET");
        String encoded = new org.joget.apps.datalist.table.DataListParamEncoder("dl").encodeParameterName("json");
        when(req.getParameter(encoded)).thenReturn("{\"binder\":{}}");
        HttpServletResponse res = mock(HttpServletResponse.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class);
                MockedStatic<org.joget.apps.app.service.AppUtil> au = mockStatic(org.joget.apps.app.service.AppUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(false);
            au.when(() -> org.joget.apps.app.service.AppUtil.isAppEditableByCurrentUser(any())).thenReturn(true);
            assertNull(c.preview(new ModelMap(), req, res, "app", "1", "dl", null));
            verify(res).setStatus(HttpServletResponse.SC_FORBIDDEN);
            verify(svc, never()).getAppDefinition(anyString(), anyString());
        }
    }

    @Test
    public void datalistPreview_postWithTokenAndJson_rendersForDesigner() throws Exception {
        AppService svc = designerApp();
        DatalistBuilderWebController c = datalistController(svc);
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getMethod()).thenReturn("POST");
        HttpServletResponse res = mock(HttpServletResponse.class);
        try (MockedStatic<SecurityUtil> su = mockStatic(SecurityUtil.class);
                MockedStatic<org.joget.apps.app.service.AppUtil> au = mockStatic(org.joget.apps.app.service.AppUtil.class)) {
            su.when(() -> SecurityUtil.validateCsrfToken(any(HttpServletRequest.class))).thenReturn(true);
            au.when(() -> org.joget.apps.app.service.AppUtil.isAppEditableByCurrentUser(any())).thenReturn(true);
            String view = c.preview(new ModelMap(), req, res, "app", "1", "dl", "{\"binder\":{}}");
            org.junit.jupiter.api.Assertions.assertEquals("dbuilder/view", view);
            verify(res, never()).setStatus(HttpServletResponse.SC_FORBIDDEN);
        }
    }
}
