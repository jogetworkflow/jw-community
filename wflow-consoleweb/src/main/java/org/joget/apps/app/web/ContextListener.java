package org.joget.apps.app.web;

import javax.servlet.ServletContextEvent;
import javax.servlet.ServletContextListener;
import org.joget.apps.app.service.AppDevUtil;
import org.joget.apps.app.service.ProcessMigrationRecovery;
import org.joget.commons.util.FileManager;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.ServerUtil;

public class ContextListener implements ServletContextListener {

    public void contextInitialized(ServletContextEvent event) {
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
            // First, before anything else here or in any listener that follows: contextDestroyed
            // runs in REVERSE declaration order, so this fires while Spring and the datasource are
            // still alive. Background work such as a process instance migration reads this flag and
            // stops at its next safe point, instead of failing against a closing datasource and, in
            // the case of migration, aborting healthy process instances on the way out.
            ServerUtil.markShuttingDown();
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
