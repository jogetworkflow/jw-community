package org.joget.apps.app.web;

import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import org.joget.apps.app.service.AppDevUtil;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.FileManager;
import org.joget.commons.util.LogUtil;
import org.joget.workflow.util.WorkflowActivityHeartbeatManager;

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
    }

    public void contextDestroyed(ServletContextEvent event) {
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
