package org.joget.governance.service;

import java.util.concurrent.ScheduledFuture;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.SetupManager;
import org.joget.governance.model.GovHealthCheckTask;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Stopping or rescheduling the governance checker must not interrupt a check that is already running:
 * an interrupt during its database I/O closes that database (e.g. Glowroot's H2 store) for good.
 */
public class GovHealthCheckManagerStopTest {

    @Test
    public void stoppingTheCheckerDoesNotInterruptARunningCheck() {
        try (MockedStatic<DynamicDataSourceManager> ds = Mockito.mockStatic(DynamicDataSourceManager.class, Mockito.CALLS_REAL_METHODS)) {
            ds.when(DynamicDataSourceManager::getCurrentProfile).thenReturn("default");
            GovHealthCheckManager manager = new GovHealthCheckManager(mock(ThreadPoolTaskScheduler.class), mock(SetupManager.class)) {
                @Override
                protected String getProfile() {
                    return "default";
                }
            };
            GovHealthCheckTask task = new GovHealthCheckTask(60000);
            ScheduledFuture future = mock(ScheduledFuture.class);
            task.setScheduledFuture(future);
            manager.tasks.put("default", task);

            manager.stopChecker();

            verify(future).cancel(false);
            verify(future, never()).cancel(true);
        }
    }
}
