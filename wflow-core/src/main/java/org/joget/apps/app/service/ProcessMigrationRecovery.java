package org.joget.apps.app.service;

import java.util.Collection;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.ServerUtil;
import org.springframework.context.ApplicationContext;

/**
 * Startup task that finishes process instance migrations a previous run left unfinished, and
 * clears the process update locks that run left behind.
 * <p>
 * A migration moves every running process instance of a package onto a newly saved process
 * version, and on a large installation that takes far longer than any shutdown is willing to wait
 * for. A migration stopped part way through leaves the remaining instances on the old version and
 * its migration intent sidecar in place (see ProcessUpdateLockManager), so this runs shortly after
 * startup and resumes it through {@link AppService#resumeInterruptedProcessMigrations()}.
 * </p>
 * <p>
 * With virtual hosting, each profile keeps its own migrations, so this visits every profile in
 * turn. A migration that cannot be resumed yet, because another node or migration holds its
 * process update lock or the database is not reachable, is retried every minute until it can be,
 * rather than waiting for the next restart.
 * </p>
 * <p>
 * Deliberately a separate named class rather than another anonymous {@code Runnable} in
 * AppServiceImpl: anonymous classes are identified by ordinal ({@code AppServiceImpl$2}), and the
 * multitenant security manager's whitelist refers to some of those names, so stable names are
 * worth more here than brevity.
 * </p>
 */
public class ProcessMigrationRecovery implements Runnable {

    public final static String THREAD_NAME = "JogetProcessMigrationRecovery";

    /**
     * Let the server finish coming up before competing with it for the database. Recovery has no
     * deadline: the work is equally correct a minute later.
     */
    private final static long STARTUP_DELAY_MS = Math.max(0L, Long.getLong("wflow.processMigrationRecoveryDelayMs", 15000L));

    /**
     * How long to wait before retrying migrations that could not be resumed yet.
     */
    private final static long RETRY_DELAY_MS = Math.max(1000L, Long.getLong("wflow.processMigrationRecoveryRetryMs", 60000L));

    /**
     * Escape hatch for an administrator who would rather resume a migration by hand, e.g. while
     * investigating why one stopped. It stops resuming only: the locks this node's previous run left
     * behind are still cleared, since each of them refuses its app's process saves until it expires.
     */
    private final static boolean RESUME_ENABLED = !"false".equalsIgnoreCase(System.getProperty("wflow.processMigrationRecovery", "true"));

    private static boolean started = false;

    private final long startupDelayMs;
    private final long retryDelayMs;
    private final boolean resumeEnabled;
    private final Supplier<ApplicationContext> contextSupplier;
    private final BooleanSupplier shuttingDown;
    private final BooleanSupplier virtualHostEnabled;
    private final Supplier<Collection<String>> profiles;

    public ProcessMigrationRecovery() {
        this(STARTUP_DELAY_MS, RETRY_DELAY_MS, RESUME_ENABLED, new Supplier<ApplicationContext>() {
            @Override
            public ApplicationContext get() {
                return AppUtil.getApplicationContext();
            }
        }, new BooleanSupplier() {
            @Override
            public boolean getAsBoolean() {
                return ServerUtil.isShuttingDown();
            }
        }, new BooleanSupplier() {
            @Override
            public boolean getAsBoolean() {
                return HostManager.isVirtualHostEnabled();
            }
        }, new Supplier<Collection<String>>() {
            @Override
            public Collection<String> get() {
                return DynamicDataSourceManager.getProfileList();
            }
        });
    }

    /**
     * For tests: the delays, the switch, the Spring context, the shutdown flag and the profile
     * settings are all process-wide statics otherwise, and the shutdown flag in particular can
     * never be reset once set.
     */
    ProcessMigrationRecovery(long startupDelayMs, long retryDelayMs, boolean resumeEnabled, Supplier<ApplicationContext> contextSupplier, BooleanSupplier shuttingDown, BooleanSupplier virtualHostEnabled, Supplier<Collection<String>> profiles) {
        this.startupDelayMs = startupDelayMs;
        this.retryDelayMs = retryDelayMs;
        this.resumeEnabled = resumeEnabled;
        this.contextSupplier = contextSupplier;
        this.shuttingDown = shuttingDown;
        this.virtualHostEnabled = virtualHostEnabled;
        this.profiles = profiles;
    }

    /**
     * Start recovery on a background daemon thread. Safe to call more than once; only the first
     * call starts anything.
     * <p>
     * Daemon on purpose: the record of what to resume lives in a file, so losing this thread at
     * shutdown costs nothing, whereas a non-daemon thread would hold up the server's shutdown.
     * </p>
     */
    public static synchronized void start() {
        if (started) {
            return;
        }
        started = true;

        Thread thread = new Thread(new ProcessMigrationRecovery(), THREAD_NAME);
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    public void run() {
        if (!sleep(startupDelayMs)) {
            return;
        }

        while (!shuttingDown.getAsBoolean()) {
            boolean deferred;
            try {
                ApplicationContext context = contextSupplier.get();
                if (context == null) {
                    //no Spring context, e.g. the server is still at the setup screen with no
                    //database configured yet. There is nothing that could have been migrated.
                    return;
                }

                AppService appService = (AppService) context.getBean("appService");
                deferred = resumeAllProfiles(appService);
            } catch (Exception e) {
                //recovery is best effort and must never destabilise a server that has just started
                LogUtil.error(ProcessMigrationRecovery.class.getName(), e, "Error resuming interrupted process migrations");
                return;
            }

            if (!deferred || !sleep(retryDelayMs)) {
                return;
            }
        }
    }

    /**
     * Clear the abandoned locks of every profile, or of the current one when virtual hosting is
     * off, and resume its interrupted migrations unless resuming is switched off.
     * <p>
     * The profile switching lives here, on this platform thread, rather than in AppService: that
     * keeps {@link AppService#resumeInterruptedProcessMigrations()} to the caller's own profile,
     * whoever the caller is.
     * </p>
     *
     * @param appService
     * @return true when any profile has a migration that should be retried shortly
     */
    boolean resumeAllProfiles(AppService appService) {
        if (!virtualHostEnabled.getAsBoolean()) {
            return recoverCurrentProfile(appService);
        }

        boolean deferred = false;
        for (String profile : profiles.get()) {
            if (shuttingDown.getAsBoolean()) {
                return false;
            }
            try {
                HostManager.setCurrentProfile(profile);
                if (recoverCurrentProfile(appService)) {
                    deferred = true;
                }
            } catch (Exception e) {
                LogUtil.error(ProcessMigrationRecovery.class.getName(), e, "Error resuming interrupted process migrations for profile " + profile);
            } finally {
                //paired with the setCurrentProfile above; without it this thread leaks an entry
                //on HostManager's previousProfileStack for every profile visited
                HostManager.resetProfile();
            }
        }
        return deferred;
    }

    /**
     * @param appService
     * @return true when the current profile has a migration that should be retried shortly
     */
    private boolean recoverCurrentProfile(AppService appService) {
        appService.clearAbandonedProcessUpdateLocks();
        return resumeEnabled && appService.resumeInterruptedProcessMigrations();
    }

    /**
     * @param ms how long to sleep
     * @return false when interrupted, meaning recovery should stop
     */
    private static boolean sleep(long ms) {
        if (ms <= 0) {
            return true;
        }
        try {
            Thread.sleep(ms);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
