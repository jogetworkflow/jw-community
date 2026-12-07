package org.joget.apps.app.controller;

import java.io.StringWriter;
import java.util.List;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.form.model.Element;
import org.joget.apps.form.model.FormBuilderPaletteElement;
import org.joget.apps.form.model.FormData;
import org.joget.apps.userview.model.PageComponent;
import org.joget.apps.userview.model.UserviewMenu;
import org.joget.apps.util.DefaultPropertyValuesCache;
import org.joget.plugin.base.Plugin;
import org.joget.plugin.base.PluginManager;
import org.joget.plugin.property.model.PropertyEditable;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.ui.ModelMap;

/**
 * The Form Builder and UI Builder palette reload endpoints, which the builders call after a plugin
 * is installed from the marketplace, must key each element by the plugin's {@code getClassName()},
 * the same key the palette rendered at page load uses. A plugin can reach these endpoints wrapped
 * in a CGLIB subclass proxy, whose runtime class name ends in $$SpringCGLIB$$0: keyed by that,
 * every element is added to the palette a second time, and a dragged element is saved under a
 * class name no plugin has.
 */
public class BuilderPaletteReloadClassNameTest {

    @AfterEach
    public void tearDown() {
        AppUtil.setCurrentAppDefinition(null);
    }

    @Test
    public void formBuilderPaletteReload_proxiedPlugin_usesRealClassName() throws Exception {
        Plugin proxy = proxy(new StubPaletteElement());

        FormBuilderWebController controller = new FormBuilderWebController();
        controller.appService = mock(AppService.class);
        controller.pluginManager = mock(PluginManager.class);
        when(controller.pluginManager.list(FormBuilderPaletteElement.class)).thenReturn(List.of(proxy));

        StringWriter writer = new StringWriter();
        controller.getPaletteReload(writer, new ModelMap(), mock(HttpServletResponse.class), "app", "1", "f1", null);

        assertClassName(writer, StubPaletteElement.class.getName());
    }

    @Test
    public void userviewBuilderPaletteReload_proxiedMenu_usesRealClassName() throws Exception {
        Plugin proxy = proxy(new StubMenu());

        UserviewBuilderWebController controller = new UserviewBuilderWebController();
        controller.appService = mock(AppService.class);
        controller.pluginManager = mock(PluginManager.class);
        when(controller.pluginManager.list(PageComponent.class)).thenReturn(List.of(proxy));

        StringWriter writer = new StringWriter();
        // the menu wrapper reads its default values and cache options through the application
        // context, which this test does not start
        try (MockedStatic<AppUtil> appUtil = mockStatic(AppUtil.class, Mockito.CALLS_REAL_METHODS);
                MockedStatic<DefaultPropertyValuesCache> defaults = mockStatic(DefaultPropertyValuesCache.class)) {
            appUtil.when(() -> AppUtil.readPluginResource(anyString(), anyString(), any(), anyBoolean(), anyString())).thenReturn(null);
            defaults.when(() -> DefaultPropertyValuesCache.getDefaultPropertyValues(any(PropertyEditable.class))).thenReturn("{}");

            controller.getPaletteReload(writer, new ModelMap(), mock(HttpServletRequest.class), mock(HttpServletResponse.class), "app", "1", "u1", null);
        }

        assertClassName(writer, StubMenu.class.getName());
    }

    @Test
    public void formBuilderPaletteReload_pluginOverridesClassName_usesGetClassName() throws Exception {
        Plugin proxy = proxy(new KeyedStubPaletteElement());

        FormBuilderWebController controller = new FormBuilderWebController();
        controller.appService = mock(AppService.class);
        controller.pluginManager = mock(PluginManager.class);
        when(controller.pluginManager.list(FormBuilderPaletteElement.class)).thenReturn(List.of(proxy));

        StringWriter writer = new StringWriter();
        controller.getPaletteReload(writer, new ModelMap(), mock(HttpServletResponse.class), "app", "1", "f1", null);

        // the palette rendered at page load keys elements by getClassName(), so the reload must too,
        // even when a plugin returns something other than its class name
        assertClassName(writer, KeyedStubPaletteElement.KEY);
    }

    @Test
    public void userviewBuilderPaletteReload_menuOverridesClassName_usesGetClassName() throws Exception {
        Plugin proxy = proxy(new KeyedStubMenu());

        UserviewBuilderWebController controller = new UserviewBuilderWebController();
        controller.appService = mock(AppService.class);
        controller.pluginManager = mock(PluginManager.class);
        when(controller.pluginManager.list(PageComponent.class)).thenReturn(List.of(proxy));

        StringWriter writer = new StringWriter();
        try (MockedStatic<AppUtil> appUtil = mockStatic(AppUtil.class, Mockito.CALLS_REAL_METHODS);
                MockedStatic<DefaultPropertyValuesCache> defaults = mockStatic(DefaultPropertyValuesCache.class)) {
            appUtil.when(() -> AppUtil.readPluginResource(anyString(), anyString(), any(), anyBoolean(), anyString())).thenReturn(null);
            defaults.when(() -> DefaultPropertyValuesCache.getDefaultPropertyValues(any(PropertyEditable.class))).thenReturn("{}");

            controller.getPaletteReload(writer, new ModelMap(), mock(HttpServletRequest.class), mock(HttpServletResponse.class), "app", "1", "u1", null);
        }

        assertClassName(writer, KeyedStubMenu.KEY);
    }

    /**
     * Wraps the plugin in a CGLIB subclass proxy, as a plugin manager that weaves aspects into
     * plugins does.
     */
    private static Plugin proxy(Plugin target) {
        ProxyFactory pf = new ProxyFactory(target);
        pf.setProxyTargetClass(true);
        Plugin proxy = (Plugin) pf.getProxy();
        assertTrue(proxy.getClass().getName().contains("$$"),
                "precondition: the plugin is a CGLIB proxy, got " + proxy.getClass().getName());
        return proxy;
    }

    private static void assertClassName(StringWriter writer, String expected) {
        JSONArray elements = new JSONObject(writer.toString()).getJSONObject("success").getJSONArray("elements");
        assertEquals(1, elements.length(), "palette elements in " + writer);
        String className = elements.getJSONObject(0).getString("className");
        assertEquals(expected, className);
        assertFalse(className.contains("$$"), className);
    }

    public static class StubPaletteElement extends Element implements FormBuilderPaletteElement {

        @Override
        public String getName() {
            return "Stub Palette Element";
        }

        @Override
        public String getVersion() {
            return "1.0";
        }

        @Override
        public String getDescription() {
            return "";
        }

        @Override
        public String getLabel() {
            return "Stub Palette Element";
        }

        @Override
        public String getI18nLabel() {
            return "Stub Palette Element";
        }

        @Override
        public String getHelpLink() {
            return null;
        }

        @Override
        public String getPropertyOptions() {
            return "[]";
        }

        @Override
        public String renderTemplate(FormData formData, Map dataModel) {
            return "";
        }

        @Override
        public String getFormBuilderCategory() {
            return "Basic";
        }

        @Override
        public int getFormBuilderPosition() {
            return 100;
        }

        @Override
        public String getFormBuilderIcon() {
            return "";
        }

        @Override
        public String getDefaultPropertyValues() {
            return "{}";
        }

        @Override
        public String getFormBuilderTemplate() {
            return "<label></label>";
        }
    }

    public static class StubMenu extends UserviewMenu {

        @Override
        public String getName() {
            return "Stub Menu";
        }

        @Override
        public String getVersion() {
            return "1.0";
        }

        @Override
        public String getDescription() {
            return "";
        }

        @Override
        public String getLabel() {
            return "Stub Menu";
        }

        @Override
        public String getI18nLabel() {
            return "Stub Menu";
        }

        @Override
        public String getHelpLink() {
            return null;
        }

        @Override
        public String getPropertyOptions() {
            return "[]";
        }

        @Override
        public String getCategory() {
            return "Basic";
        }

        @Override
        public String getIcon() {
            return "";
        }

        @Override
        public String getRenderPage() {
            return "";
        }

        @Override
        public boolean isHomePageSupported() {
            return false;
        }

        @Override
        public String getDecoratedMenu() {
            return "";
        }
    }

    /**
     * Returns a key that differs from its class name, so only getClassName() yields it.
     */
    public static class KeyedStubPaletteElement extends StubPaletteElement {

        static final String KEY = KeyedStubPaletteElement.class.getName() + "Key";

        @Override
        public String getClassName() {
            return KEY;
        }
    }

    /**
     * Returns a key that differs from its class name, so only getClassName() yields it.
     */
    public static class KeyedStubMenu extends StubMenu {

        static final String KEY = KeyedStubMenu.class.getName() + "Key";

        @Override
        public String getClassName() {
            return KEY;
        }
    }
}
