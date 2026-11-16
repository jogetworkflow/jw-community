package org.joget.apps.app.controller;

import java.util.Collections;
import org.joget.apps.app.service.AppUtil;
import org.joget.workflow.model.WorkflowProcess;
import org.joget.workflow.model.service.WorkflowManager;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.ui.ModelMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** How the process monitor graph reports an XPDL that is too deeply nested to convert. */
public class ConsoleWebControllerXpdlTooLargeTest {

    private static final String MESSAGE = "The XPDL is nested too deeply to be converted with the \"current\" JVM thread stack size.";

    private ConsoleWebController graphController() {
        ConsoleWebController controller = new ConsoleWebController();
        controller.workflowManager = Mockito.mock(WorkflowManager.class);
        WorkflowProcess process = Mockito.mock(WorkflowProcess.class);
        Mockito.when(process.getPackageId()).thenReturn("ses_new");
        Mockito.when(process.getVersion()).thenReturn("3");
        Mockito.when(controller.workflowManager.getRunningProcessById("p1")).thenReturn(process);
        Mockito.when(controller.workflowManager.getPackageContent("ses_new", "3")).thenReturn("<Package/>".getBytes());
        Mockito.when(controller.workflowManager.getActivityList("p1", 0, -1, "id", false)).thenReturn(Collections.emptyList());
        return controller;
    }

    @Test
    public void handlerGoesToTheStandardErrorPage() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/jw/web/console/monitor/process/graph/p1");
        MockHttpServletResponse response = new MockHttpServletResponse();

        new ConsoleWebController().handleXpdlTooLarge(new AppUtil.XpdlTooLargeException(MESSAGE, new StackOverflowError()), request, response);

        assertEquals(500, response.getStatus());
        assertTrue(response.isCommitted());
        assertEquals("", response.getContentAsString());
    }

    @Test
    public void graphRethrowsTheTooLargeException() {
        AppUtil.XpdlTooLargeException tooLarge = new AppUtil.XpdlTooLargeException(MESSAGE, new StackOverflowError());
        try (MockedStatic<AppUtil> appUtil = Mockito.mockStatic(AppUtil.class)) {
            appUtil.when(() -> AppUtil.xmlToJson(Mockito.anyString())).thenThrow(tooLarge);
            graphController().consoleMonitorProcessGraph(new ModelMap(), "p1", false);
            fail("Expected XpdlTooLargeException");
        } catch (AppUtil.XpdlTooLargeException e) {
            assertSame(tooLarge, e);
        }
    }

    @Test
    public void graphTurnsAnOverflowIntoTheTooLargeException() {
        StackOverflowError overflow = new StackOverflowError();
        try (MockedStatic<AppUtil> appUtil = Mockito.mockStatic(AppUtil.class)) {
            appUtil.when(() -> AppUtil.xmlToJson(Mockito.anyString())).thenThrow(overflow);
            appUtil.when(() -> AppUtil.xpdlTooLarge(Mockito.any(StackOverflowError.class)))
                    .thenAnswer(i -> new AppUtil.XpdlTooLargeException(MESSAGE, i.getArgument(0, StackOverflowError.class)));
            graphController().consoleMonitorProcessGraph(new ModelMap(), "p1", false);
            fail("Expected XpdlTooLargeException");
        } catch (AppUtil.XpdlTooLargeException e) {
            assertSame(overflow, e.getCause());
        }
    }
}
