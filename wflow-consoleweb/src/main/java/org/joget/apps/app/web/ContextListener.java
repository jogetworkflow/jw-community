package org.joget.apps.app.web;

import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import org.joget.apps.app.service.AppDevUtil;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.apps.app.service.ProcessMigrationRecovery;
import org.joget.commons.util.FileManager;
import org.joget.commons.util.LogUtil;
import org.joget.workflow.util.WorkflowActivityHeartbeatManager;
import org.joget.commons.util.ServerUtil;

public class ContextListener implements ServletContextListener {

    public void contextInitialized(ServletContextEvent event) {
        try {
            //protect a datasource password that was keyed in manually as plain text
            DynamicDataSourceManager.encryptProfilePasswords();
        } catch (Throwable ex) {
            //an error, e.g. a class that cannot be loaded, must not fail the deployment either, as the
            //plain text password is still usable
            LogUtil.error(ContextListener.class.getName(), ex, "");
        }
        try {
            // web.xml declares CustomContextLoaderListener before this listener, and
            // contextInitialized runs in declaration order, so the Spring context is already up.
            // Recovery also waits a little and tolerates there being no context at all, which is
            // the case on a server still sitting at the setup screen.
            ProcessMigrationRecovery.start();
        } catch (Exception ex) {
            LogUtil.error(ContextListener.class.getName(), ex, "");
        }
    }

    public void contextDestroyed(ServletContextEvent event) {
        try {
            // Also set by ServerUtil.unregisterServer(), but set here too because the order
            // between that annotation-registered listener and this web.xml one is not something
            // to depend on, and the flag is idempotent. Background work such as a process instance
            // migration reads it and stops at its next safe point instead of failing against a
            // closing datasource and aborting healthy process instances on the way out.
            ServerUtil.markShuttingDown();
        } catch (Exception ex) {
            LogUtil.error(ContextListener.class.getName(), ex, "");
        }

        try {
            WorkflowActivityHeartbeatManager.shutdown();
        } catch (Exception ex) {
            LogUtil.error(ContextListener.class.getName(), ex, "");
        }
        try {
            ThreadCleaner cleaner = new ThreadCleaner();
            cleaner.cleanThreadLocals();
            cleaner.cleanThreads();
            FileManager.shutdown();
            AppDevUtil.shutdownGitTempCleaner();
            AppDevUtil.shutdownGitGcExecutor();
        } catch (Exception ex) {
            LogUtil.error(ContextListener.class.getName(), ex, "");
        }
    }
}
