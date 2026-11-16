package org.joget.apps.app.controller;

import java.io.InputStream;
import java.io.StringWriter;
import java.util.Properties;
import org.joget.apps.app.dao.PackageDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.PackageDefinition;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.ext.ConsoleWebPlugin;
import org.joget.commons.util.FileStore;
import org.joget.plugin.base.PluginManager;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** How the process builder reports an XPDL that is too deeply nested to convert. */
public class ProcessBuilderWebControllerXpdlTooLargeTest {

    private static final String MESSAGE = "The XPDL is nested too deeply to be converted with the \"current\" JVM thread stack size.";

    private static AppUtil.XpdlTooLargeException tooLarge() {
        return new AppUtil.XpdlTooLargeException(MESSAGE, new StackOverflowError());
    }

    @Test
    public void builderPageRequestIsRecognised() {
        assertTrue(ProcessBuilderWebController.isBuilderPageRequest("/jw/web/console/app/ses_new/2/process/builder"));
        assertFalse(ProcessBuilderWebController.isBuilderPageRequest("/jw/web/console/app/ses_new/2/process/builder/json"));
        assertFalse(ProcessBuilderWebController.isBuilderPageRequest("/jw/web/console/app/ses_new/2/process/builder/xpdlJson"));
        assertFalse(ProcessBuilderWebController.isBuilderPageRequest(null));
    }

    @Test
    public void jsonBodyCarriesTheMessageInError() {
        JSONObject body = new JSONObject(ProcessBuilderWebController.xpdlTooLargeJson(MESSAGE));
        assertEquals(MESSAGE, body.getString("error"));
    }

    @Test
    public void builderPageGoesToTheStandardErrorPage() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/jw/web/console/app/ses_new/2/process/builder");
        MockHttpServletResponse response = new MockHttpServletResponse();

        new ProcessBuilderWebController().handleXpdlTooLarge(tooLarge(), request, response);

        assertEquals(500, response.getStatus());
        assertTrue(response.isCommitted());
        assertEquals("", response.getContentAsString());
    }

    @Test
    public void ajaxEndpointsGetAJsonBodyWithTheMessage() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/jw/web/console/app/ses_new/2/process/builder/xpdlJson");
        MockHttpServletResponse response = new MockHttpServletResponse();

        new ProcessBuilderWebController().handleXpdlTooLarge(tooLarge(), request, response);

        assertEquals(500, response.getStatus());
        assertTrue(response.getContentType().startsWith("application/json"));
        assertEquals(MESSAGE, new JSONObject(response.getContentAsString()).getString("error"));
    }

    private static final String SUBMITTED = "{\"xpdl\":{\"Package\":{}},\"activityForms\":{}}";

    private ProcessBuilderWebController controller;
    private AppService appService;
    private AppDefinition appDef;

    private void setUpController() {
        controller = new ProcessBuilderWebController();
        appService = Mockito.mock(AppService.class);
        appDef = Mockito.mock(AppDefinition.class);
        PackageDefinition packageDef = Mockito.mock(PackageDefinition.class);
        Mockito.when(packageDef.getVersion()).thenReturn(3L);
        Mockito.when(appDef.getPackageDefinition()).thenReturn(packageDef);
        Mockito.when(appService.getAppDefinition("ses_new", "2")).thenReturn(appDef);
        Mockito.when(appService.lockProcessUpdate(appDef)).thenReturn(true);

        PluginManager pluginManager = Mockito.mock(PluginManager.class);
        Mockito.when(pluginManager.getPlugin(ConsoleWebPlugin.class.getName())).thenReturn(Mockito.mock(ConsoleWebPlugin.class));
        PackageDefinitionDao packageDefinitionDao = Mockito.mock(PackageDefinitionDao.class);
        Mockito.when(packageDefinitionDao.loadAppPackageDefinition("ses_new", appDef.getVersion())).thenReturn(packageDef);

        controller.appService = appService;
        controller.pluginManager = pluginManager;
        controller.packageDefinitionDao = packageDefinitionDao;
    }

    private JSONObject save(String oriJsonBehaviour, boolean convertedXpdlReloads, boolean reloadAfterDeploys) throws Exception {
        setUpController();
        final int[] reads = {0};
        try (MockedStatic<AppUtil> appUtil = Mockito.mockStatic(AppUtil.class);
                MockedStatic<FileStore> fileStore = Mockito.mockStatic(FileStore.class)) {
            appUtil.when(() -> AppUtil.getSubmittedJsonDefinition(Mockito.anyString())).thenAnswer(i -> i.getArgument(0));
            appUtil.when(() -> AppUtil.jsonToXml(Mockito.any(JSONObject.class))).thenReturn("<Package/>");
            if (convertedXpdlReloads) {
                appUtil.when(() -> AppUtil.xmlToJson(Mockito.anyString())).thenReturn("{}");
            } else {
                appUtil.when(() -> AppUtil.xmlToJson(Mockito.anyString())).thenThrow(tooLarge());
            }
            appUtil.when(() -> AppUtil.getXpdlAndMappingJson(appDef)).thenAnswer(i -> {
                reads[0]++;
                if (("oriJson".equals(oriJsonBehaviour) && reads[0] == 1) || (reads[0] > 1 && !reloadAfterDeploys)) {
                    throw tooLarge();
                }
                return "{}";
            });
            fileStore.when(() -> FileStore.getFile("diffFile")).thenReturn(new MockMultipartFile("diffFile", "{\"xpdl\":{}}".getBytes("UTF-8")));

            StringWriter writer = new StringWriter();
            controller.save(writer, new MockHttpServletRequest(), "ses_new", "2", SUBMITTED);
            return new JSONObject(writer.toString());
        }
    }

    @Test
    public void saveIsRejectedWhenTheConvertedXpdlCouldNotBeReopened() throws Exception {
        JSONObject result = save("", false, true);

        assertEquals(MESSAGE, result.getString("error"));
        assertFalse(result.has("success"));
        Mockito.verify(appService, Mockito.never()).deployWorkflowPackage(Mockito.anyString(), Mockito.anyString(), Mockito.any(byte[].class), Mockito.anyBoolean());
        Mockito.verify(appService).tryReleaseProcessUpdate(appDef);
    }

    @Test
    public void saveReturnsTheSubmittedDefinitionWhenTheReloadAfterDeployFails() throws Exception {
        JSONObject result = save("", true, false);

        assertTrue(result.getBoolean("success"));
        assertEquals(SUBMITTED, result.getString("data"));
        assertEquals(3, result.getJSONObject("properties").getInt("packageVersion"));
        Mockito.verify(appService).deployWorkflowPackage(Mockito.anyString(), Mockito.anyString(), Mockito.any(byte[].class), Mockito.anyBoolean());
    }

    @Test
    public void saveReturnsTheReloadedDefinitionWhenTheReloadSucceeds() throws Exception {
        JSONObject result = save("", true, true);

        assertTrue(result.getBoolean("success"));
        assertEquals("{}", result.getString("data"));
    }

    @Test
    public void saveReportsAnOverflowOfTheStoredDefinitionAsAnErrorInsteadOfFailing() throws Exception {
        JSONObject result = save("oriJson", true, true);

        assertEquals(MESSAGE, result.getString("error"));
        assertFalse(result.has("success"));
        assertNull(result.optString("data", null));
        Mockito.verify(appService).tryReleaseProcessUpdate(appDef);
    }

    @Test
    public void userMessageKeyExistsInThePbuilderBundle() throws Exception {
        Properties bundle = new Properties();
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("pbuilder.properties")) {
            bundle.load(in);
        }

        assertFalse(bundle.getProperty("pbuilder.xpdlTooComplex", "").isEmpty());
    }
}
