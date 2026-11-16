package org.joget.apps.app.web;

import java.io.File;
import java.io.IOException;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Properties;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.annotation.WebFilter;
import java.util.concurrent.CountDownLatch;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.RefNotAdvertisedException;
import org.eclipse.jgit.merge.MergeStrategy;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.service.AppDevUtil;
import org.joget.apps.app.dao.GitCommitHelper;
import static org.joget.apps.app.service.AppDevUtil.ATTRIBUTE_GIT_COMMIT_REQUEST;
import static org.joget.apps.app.service.AppDevUtil.getGitBranchName;
import org.joget.commons.util.LogUtil;
import org.joget.workflow.util.WorkflowUtil;
import static org.joget.apps.app.service.AppDevUtil.getAppDevProperties;
import org.joget.apps.app.service.AppUtil;
import org.joget.commons.util.PluginThread;
import org.joget.workflow.model.service.WorkflowUserManager;

@WebFilter(urlPatterns="/web/*", asyncSupported=true)
public class GitRequestFilter implements Filter {

    /**
     * <p>Synchronous commit prevents the git commits from the Thread spawned by this filter to be interfered with.
     * <p>Other threads can enable synchronous commit by setting this request attribute value to a boolean value {@code true}. Defaults to {@code false} if not set.
     */
    public static final String REQUEST_ATTRIBUTE_ENABLE_SYNCHRONOUS_COMMIT = "REQUEST_ATTRIBUTE_ENABLE_SYNCHRONOUS_COMMIT";

    @Override
    public void init(FilterConfig filterConfig) throws ServletException {
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {

        chain.doFilter(request, response);

        if (!AppDevUtil.isGitDisabled()) {
            boolean enableSynchronousCommit = false;
            Object o = request.getAttribute(REQUEST_ATTRIBUTE_ENABLE_SYNCHRONOUS_COMMIT);
            if (o instanceof Boolean) {
                enableSynchronousCommit = (Boolean) o;
            } else if (o instanceof String) {
                enableSynchronousCommit = Boolean.parseBoolean((String) o);
            }

            CountDownLatch latch = null;
            if (enableSynchronousCommit) {
                latch = new CountDownLatch(1);
            }

            // commit
            final Map<String, GitCommitHelper> gitCommitMap = (Map<String, GitCommitHelper>)WorkflowUtil.getHttpServletRequest().getAttribute(ATTRIBUTE_GIT_COMMIT_REQUEST);
            WorkflowUserManager wum = (WorkflowUserManager)AppUtil.getApplicationContext().getBean("workflowUserManager");
            final String currentUser = wum.getCurrentUsername();
            if (gitCommitMap != null && !gitCommitMap.isEmpty()) {
                final boolean finalEnableSynchronousCommit = enableSynchronousCommit;
                final CountDownLatch finalLatch = latch;
                Thread gitThread = new PluginThread(new Runnable() {
                    
                    @Override
                    public void run() {
                        WorkflowUserManager wum = (WorkflowUserManager)AppUtil.getApplicationContext().getBean("workflowUserManager");
                        wum.setCurrentThreadUser(currentUser);
                        
                        Collection<AppDefinition> pushAppDefs = new LinkedHashSet<>();

                        try {
                            for (String appId : gitCommitMap.keySet()) {
                                GitCommitHelper gitCommitHelper = gitCommitMap.get(appId);

                                if (gitCommitHelper != null && !gitCommitHelper.isCommitted()) {
                                    try {
                                        AppDefinition appDef = gitCommitHelper.getAppDefinition();
                                        AppUtil.setCurrentAppDefinition(appDef); //to make sure log viewer able to capture the log to app log

                                        if (gitCommitHelper.commit()) {
                                            pushAppDefs.add(appDef);
                                        }
                                    } catch (Exception ex) {
                                        LogUtil.error(getClass().getName(), ex, ex.getMessage());
                                    } finally {
                                        try {
                                            gitCommitHelper.clean();
                                        } catch (Exception e) {
                                            LogUtil.warn(GitRequestFilter.class.getName(), "Failed to clean git working directory for " + appId + " - " + e.getMessage());
                                        }
                                        AppUtil.resetAppDefinition();
                                    }
                                }
                            }
                        } finally {
                            // release latch once commit is completed
                            if (finalEnableSynchronousCommit) {
                                finalLatch.countDown();
                            }
                        }

                        // push
                        if (pushAppDefs != null && !pushAppDefs.isEmpty()) {
                            for (AppDefinition appDef: pushAppDefs) {
                                String baseDir = AppDevUtil.getAppDevBaseDirectory();
                                String projectDirName = AppDevUtil.getAppGitDirectory(appDef);
                                File projectDir = AppDevUtil.dirSetup(baseDir, projectDirName);
                                String gitBranch = getGitBranchName(appDef);
                                Properties gitProperties = getAppDevProperties(appDef);
                                String gitUri = gitProperties.getProperty(AppDevUtil.PROPERTY_GIT_URI);
                                String gitUsername = gitProperties.getProperty(AppDevUtil.PROPERTY_GIT_USERNAME);
                                String gitPassword = gitProperties.getProperty(AppDevUtil.PROPERTY_GIT_PASSWORD);
                                try {
                                    AppUtil.setCurrentAppDefinition(appDef);
                                    
                                    Git git;
                                    try {
                                        git = AppDevUtil.gitInit(projectDir);
                                    } catch (IllegalStateException ex) {
                                        // refused on Joget Cloud: the app's folder resolves outside this profile's app_src
                                        LogUtil.debug(getClass().getName(), ex.getMessage());
                                        continue;
                                    }
                                    if (gitUri != null && !gitUri.trim().isEmpty()) {
                                        try (Git used = git) {
                                            try {
                                                AppDevUtil.gitAddRemote(git, gitUri);
                                            } catch(RefNotAdvertisedException re) {
                                                // ignore
                                            }
                                            AppDevUtil.gitPullAndPush(projectDir, git, gitBranch, gitUri, gitUsername, gitPassword, MergeStrategy.RECURSIVE, appDef);
                                        }
                                    } else {
                                        git.close();
                                    }
                                } catch (Exception ex) {
                                    LogUtil.error(getClass().getName(), ex, ex.getMessage());
                                } finally {
                                    AppUtil.resetAppDefinition();
                                }
                            }
                        }
                    }
                });
                gitThread.setDaemon(false);
                gitThread.start();

                // await for synchronous commit to complete before continuing
                if (enableSynchronousCommit) {
                    try {
                        latch.await();
                    } catch (InterruptedException e) {
                        LogUtil.error(getClass().getName(), e, "Failed to await for synchronous commit lock");
                    }
                }
            }
        }
    }

    @Override
    public void destroy() {
    }
    
}
