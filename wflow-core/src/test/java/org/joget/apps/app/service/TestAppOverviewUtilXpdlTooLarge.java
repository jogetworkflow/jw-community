package org.joget.apps.app.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.AppOverviewData;
import org.joget.apps.app.model.AppOverviewTool;
import org.joget.apps.app.model.PackageDefinition;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.stubbing.Answer;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** An XPDL that cannot be converted only skips the process scan of the app overview. */
public class TestAppOverviewUtilXpdlTooLarge {

    @Test
    public void scanProcessSkipsProcessesWhenXpdlIsTooLarge() {
        Answer<Object> answer = invocation -> {
            if ("getXpdlAndMappingJsonObj".equals(invocation.getMethod().getName())) {
                throw new AppUtil.XpdlTooLargeException("too large", new StackOverflowError());
            }
            return invocation.callRealMethod();
        };
        Set<String> checkedKeys = new HashSet<String>();
        AppOverviewData data = new AppOverviewData();

        try (MockedStatic<AppUtil> appUtilMock = Mockito.mockStatic(AppUtil.class, answer)) {
            AppOverviewUtil.scanProcess(Mockito.mock(AppDefinition.class), Mockito.mock(PackageDefinition.class),
                    data, new ArrayList<AppOverviewTool>(), checkedKeys);
        }

        assertTrue(checkedKeys.isEmpty());
        assertTrue(data.isEmpty());
    }
}
