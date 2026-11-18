package org.joget.apps.app.service;

import org.joget.commons.util.HostManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import org.springframework.context.ApplicationContext;
import org.springframework.context.support.StaticApplicationContext;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers the startup task that resumes interrupted process migrations.
 *
 * The task normally reads process-wide statics -- its delays, the Spring context, the shutdown
 * flag (which can never be reset once set) and the virtual-host settings -- so these tests drive it
 * through its package-private constructor instead. The start-once decision is tested as a pure
 * function for the same reason: the real flag is static and would leak between tests.
 */
public class ProcessMigrationRecoveryTest {

    private static final String TEST_PROFILE = "default";

    @BeforeEach
    public void setUp() throws Exception {
        HostManager.setCurrentProfile(TEST_PROFILE);
    }

    @AfterEach
    public void tearDown() throws Exception {
        // the profile is a ThreadLocal; leaving it set leaks into other tests in this fork
        HostManager.resetProfile();
    }

    private static Supplier<ApplicationContext> contextOf(final ApplicationContext context) {
        return new Supplier<ApplicationContext>() {
            @Override
            public ApplicationContext get() {
                return context;
            }
        };
    }

    private static BooleanSupplier flag(final AtomicBoolean value) {
        return new BooleanSupplier() {
            @Override
            public boolean getAsBoolean() {
                return value.get();
            }
        };
    }

    private static BooleanSupplier flag(boolean value) {
        return flag(new AtomicBoolean(value));
    }

    private static Supplier<Collection<String>> profiles(final String... names) {
        return new Supplier<Collection<String>>() {
            @Override
            public Collection<String> get() {
                return Arrays.asList(names);
            }
        };
    }

    private static StaticApplicationContext contextWith(AppService appService) {
        StaticApplicationContext context = new StaticApplicationContext();
        context.getBeanFactory().registerSingleton("appService", appService);
        context.refresh();
        return context;
    }

    /** recovery without virtual hosting and without delays */
    private static ProcessMigrationRecovery recovery(ApplicationContext context, BooleanSupplier shuttingDown) {
        return new ProcessMigrationRecovery(0, 0, true, contextOf(context), shuttingDown, flag(false), profiles());
    }

    /** recovery with virtual hosting over the given profiles */
    private static ProcessMigrationRecovery recovery(ApplicationContext context, BooleanSupplier shuttingDown, String... profileNames) {
        return new ProcessMigrationRecovery(0, 0, true, contextOf(context), shuttingDown, flag(true), profiles(profileNames));
    }

    /** recovery switched off with -Dwflow.processMigrationRecovery=false, with virtual hosting over the given profiles */
    private static ProcessMigrationRecovery switchedOffRecovery(ApplicationContext context, String... profileNames) {
        return new ProcessMigrationRecovery(0, 0, false, contextOf(context), flag(false), flag(true), profiles(profileNames));
    }

    /**
     * An appService that records the profile each resume ran under, failing in one of them when
     * told to.
     */
    private static AppService profileRecordingAppService(final List<String> visited, final String failIn) {
        AppService appService = mock(AppService.class);
        when(appService.resumeInterruptedProcessMigrations()).thenAnswer(new Answer<Boolean>() {
            @Override
            public Boolean answer(InvocationOnMock invocation) {
                String profile = HostManager.getCurrentProfile();
                visited.add(profile);
                if (profile != null && profile.equals(failIn)) {
                    throw new IllegalStateException("profile " + profile + " is unavailable");
                }
                return false;
            }
        });
        return appService;
    }

    /**
     * Recovery goes through the appService bean -- its JDK proxy, in production -- rather than a
     * cast to the implementation.
     */
    @Test
    public void testResumesThroughTheAppServiceBean() throws Exception {
        AppService appService = mock(AppService.class);
        StaticApplicationContext context = contextWith(appService);
        try {
            recovery(context, flag(false)).run();

            verify(appService, times(1)).resumeInterruptedProcessMigrations();
        } finally {
            context.close();
        }
    }

    /**
     * A server still at the setup screen has no Spring context, and nothing that could have been
     * migrated.
     */
    @Test
    public void testNoContextIsANoOp() throws Exception {
        recovery(null, flag(false)).run();
    }

    /**
     * A server already shutting down when the delay ends does not start recovering.
     */
    @Test
    public void testShutdownSkipsRecovery() throws Exception {
        AppService appService = mock(AppService.class);
        StaticApplicationContext context = contextWith(appService);
        try {
            recovery(context, flag(true)).run();

            verify(appService, never()).resumeInterruptedProcessMigrations();
        } finally {
            context.close();
        }
    }

    /**
     * Recovery is best effort; a failure must not escape onto a server that has just started.
     */
    @Test
    public void testRecoveryFailureIsContained() throws Exception {
        AppService appService = mock(AppService.class);
        doThrow(new IllegalStateException("Connection refused")).when(appService).resumeInterruptedProcessMigrations();
        StaticApplicationContext context = contextWith(appService);
        try {
            recovery(context, flag(false)).run();
        } finally {
            context.close();
        }
    }

    /**
     * Interrupted while waiting for the server to come up, the task gives up and keeps the
     * interrupt for whoever asked.
     */
    @Test
    public void testInterruptDuringStartupDelayStopsRecovery() throws Exception {
        AppService appService = mock(AppService.class);
        StaticApplicationContext context = contextWith(appService);
        try {
            Thread.currentThread().interrupt();
            new ProcessMigrationRecovery(60000, 0, true, contextOf(context), flag(false), flag(false), profiles()).run();

            assertTrue(Thread.interrupted(), "the interrupt must be preserved");
            verify(appService, never()).resumeInterruptedProcessMigrations();
        } finally {
            context.close();
        }
    }

    /**
     * A migration that could not be resumed yet -- its lock held by another node, or the database
     * not reachable -- is retried by the same thread until it can be, rather than left to the next
     * restart.
     */
    @Test
    public void testDeferredResumeIsRetriedUntilItGoesThrough() throws Exception {
        AppService appService = mock(AppService.class);
        when(appService.resumeInterruptedProcessMigrations()).thenReturn(true, true, false);
        StaticApplicationContext context = contextWith(appService);
        try {
            recovery(context, flag(false)).run();

            verify(appService, times(3)).resumeInterruptedProcessMigrations();
        } finally {
            context.close();
        }
    }

    /**
     * Retrying stops once the server starts shutting down; the record stays for the next start.
     */
    @Test
    public void testRetryingStopsAtShutdown() throws Exception {
        final AtomicBoolean shuttingDown = new AtomicBoolean(false);
        AppService appService = mock(AppService.class);
        when(appService.resumeInterruptedProcessMigrations()).thenAnswer(new Answer<Boolean>() {
            @Override
            public Boolean answer(InvocationOnMock invocation) {
                shuttingDown.set(true);
                return true;
            }
        });
        StaticApplicationContext context = contextWith(appService);
        try {
            recovery(context, flag(shuttingDown)).run();

            verify(appService, times(1)).resumeInterruptedProcessMigrations();
        } finally {
            context.close();
        }
    }

    /**
     * With virtual hosting off there is one shared directory, so recovery runs once under the
     * current profile and switches nothing.
     */
    @Test
    public void testRecoveryRunsOnceWithoutVirtualHosting() throws Exception {
        List<String> visited = new ArrayList<String>();

        assertFalse(recovery(null, flag(false)).resumeAllProfiles(profileRecordingAppService(visited, null)));

        assertEquals(Collections.singletonList(TEST_PROFILE), visited);
    }

    /**
     * With virtual hosting on, every profile is visited under its own profile, and the thread's
     * original profile is restored afterwards.
     */
    @Test
    public void testRecoveryVisitsEveryProfileAndRestoresTheCurrentOne() throws Exception {
        List<String> visited = new ArrayList<String>();

        recovery(null, flag(false), "tenant-p1", "tenant-p2").resumeAllProfiles(profileRecordingAppService(visited, null));

        assertEquals(Arrays.asList("tenant-p1", "tenant-p2"), visited);
        assertEquals(TEST_PROFILE, HostManager.getCurrentProfile());
    }

    /**
     * One tenant failing does not stop the others being recovered, and still restores the profile.
     */
    @Test
    public void testRecoveryContinuesPastAFailingProfile() throws Exception {
        List<String> visited = new ArrayList<String>();

        recovery(null, flag(false), "tenant-p1", "tenant-p2").resumeAllProfiles(profileRecordingAppService(visited, "tenant-p1"));

        assertEquals(Arrays.asList("tenant-p1", "tenant-p2"), visited);
        assertEquals(TEST_PROFILE, HostManager.getCurrentProfile());
    }

    /**
     * Any profile with a migration to retry makes the whole pass one to repeat.
     */
    @Test
    public void testADeferredProfileMakesThePassRepeat() throws Exception {
        AppService appService = mock(AppService.class);
        when(appService.resumeInterruptedProcessMigrations()).thenReturn(false, true);

        assertTrue(recovery(null, flag(false), "tenant-p1", "tenant-p2").resumeAllProfiles(appService));
    }

    /**
     * Once shutdown has begun, no further profile is started.
     */
    @Test
    public void testRecoveryStopsAtShutdown() throws Exception {
        List<String> visited = new ArrayList<String>();

        recovery(null, flag(true), "tenant-p1", "tenant-p2").resumeAllProfiles(profileRecordingAppService(visited, null));

        assertTrue(visited.isEmpty());
    }

    /**
     * Each profile's leftover locks are cleared before its migrations are resumed: a resume needs
     * the lock its own interrupted run left behind.
     */
    @Test
    public void testLocksAreClearedBeforeEachProfileIsResumed() throws Exception {
        AppService appService = mock(AppService.class);

        recovery(null, flag(false), "tenant-p1", "tenant-p2").resumeAllProfiles(appService);

        InOrder inOrder = inOrder(appService);
        for (int i = 0; i < 2; i++) {
            inOrder.verify(appService).clearAbandonedProcessUpdateLocks();
            inOrder.verify(appService).resumeInterruptedProcessMigrations();
        }
    }

    /**
     * Switched off with -Dwflow.processMigrationRecovery=false, nothing is resumed, but each
     * profile's leftover locks are still cleared: each refuses its app's process saves until it
     * expires. One pass is enough, since nothing is deferred.
     */
    @Test
    public void testSwitchedOffRecoveryOnlyClearsLocks() throws Exception {
        AppService appService = mock(AppService.class);
        StaticApplicationContext context = contextWith(appService);
        try {
            switchedOffRecovery(context, "tenant-p1", "tenant-p2").run();

            verify(appService, times(2)).clearAbandonedProcessUpdateLocks();
            verify(appService, never()).resumeInterruptedProcessMigrations();
        } finally {
            context.close();
        }
    }
}
