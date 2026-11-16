package org.joget.apps.app.controller;

import java.io.StringWriter;
import java.io.Writer;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.ImportAppException;
import org.joget.apps.app.service.AppService;
import org.json.JSONObject;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

/**
 * New Version (POST /console/app/(appId)/version/new): a failed import is reported as an error
 * in the JSON response, instead of the NullPointerException (HTTP 500) that followed the null
 * the service used to return. AppService is stubbed with a dynamic proxy because this module has
 * no mocking library in its test scope.
 */
public class ConsoleWebControllerNewVersionTest {

    private static ConsoleWebController controller(InvocationHandler createNewAppDefinitionVersion) {
        ConsoleWebController controller = new ConsoleWebController();
        controller.appService = (AppService) Proxy.newProxyInstance(AppService.class.getClassLoader(), new Class<?>[]{AppService.class}, (proxy, method, args) -> {
            if (method.getName().equals("createNewAppDefinitionVersion")) {
                return createNewAppDefinitionVersion.invoke(proxy, method, args);
            }
            throw new UnsupportedOperationException(method.getName());
        });
        return controller;
    }

    private static JSONObject newVersion(ConsoleWebController controller) throws Exception {
        Writer writer = new StringWriter();
        controller.consoleAppCreate(writer, "testApp", 1L);
        return new JSONObject(writer.toString());
    }

    @Test
    public void testTheNewVersionIsReturned() throws Exception {
        AppDefinition newVersion = new AppDefinition();
        newVersion.setAppId("testApp");
        newVersion.setVersion(2L);

        JSONObject json = newVersion(controller((proxy, method, args) -> newVersion));

        assertEquals("testApp", json.getString("appId"));
        assertEquals("2", json.getString("appVersion"));
        assertFalse(json.has("error"), json.toString());
    }

    @Test
    public void testAFailedImportIsReportedAsAnError() throws Exception {
        JSONObject json = newVersion(controller((proxy, method, args) -> {
            throw new ImportAppException("Failed to import the api builder definition API-1");
        }));

        assertEquals("Failed to import the api builder definition API-1", json.getString("error"));
        assertFalse(json.has("appVersion"), json.toString());
    }

    @Test
    public void testAFailureWithoutANewVersionIsNotAnError500() throws Exception {
        // the service still returns null for failures other than ImportAppException; without a
        // Spring context the generic message is null, so only the absence of a version is pinned
        JSONObject json = newVersion(controller((proxy, method, args) -> null));

        assertFalse(json.has("appVersion"), json.toString());
        assertFalse(json.has("appId"), json.toString());
    }

    /**
     * The service is the transaction boundary. With the controller @Transactional as well, a
     * rolled-back import was followed by the controller's own commit, which failed with
     * UnexpectedRollbackException (HTTP 500) whenever a builder callback had marked the
     * transaction rollback-only.
     */
    @Test
    public void testTheControllerIsNotTheTransactionBoundary() throws Exception {
        assertNull(ConsoleWebController.class.getMethod("consoleAppCreate", Writer.class, String.class, Long.class).getAnnotation(Transactional.class));
    }
}
