package org.joget.apps.app.service;

import org.joget.apps.app.model.AppDefinition;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.PluginThread;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Exercises the file-based lock protocol in isolation from AppServiceImpl. The
 * "should not release while process migration is running" guard is AppServiceImpl's own
 * responsibility (see AppServiceImplTest in wflow-consoleweb), not this class's — these tests
 * cover only the underlying claim/release/heartbeat/staleness mechanics themselves.
 */
public class ProcessUpdateLockManagerTest {

    private ProcessUpdateLockManager lockManager;
    private AppDefinition appDef;
    private Path baseDirectory;
    private String processMigrationPath;

    @TempDir
    public Path temporaryFolder;

    @BeforeEach
    public void setUp() throws Exception {
        baseDirectory = Files.createDirectories(temporaryFolder.resolve("wflow"));
        lockManager = new ProcessUpdateLockManager(baseDirectory);

        appDef = new AppDefinition();
        appDef.setAppId("testApp");
        appDef.setVersion(1L);

        processMigrationPath = baseDirectory.resolve("app_migration").toString() + File.separator;

        // Ensure directory exists
        File dir = new File(processMigrationPath);
        if (!dir.exists()) {
            dir.mkdirs();
        }
    }

    /**
     * Simulates a lock left behind by a node that crashed mid-migration: the lock file exists
     * but is far older than the expiry window and nothing is heartbeating it. A fresh save
     * request (possibly on a different cluster node) must be able to reclaim it instead of
     * being blocked forever.
     */
    @Test
    public void testStaleLock_isReclaimedByLockProcessUpdate() throws Exception {
        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        Files.createFile(lockPath);
        backdateLock(lockPath, 3);

        boolean reclaimed = lockManager.lockProcessUpdate(appDef);

        assertTrue(reclaimed, "A stale lock (no heartbeat, past expiry) should be reclaimable");
        assertTrue(Files.exists(lockPath), "Lock file should exist after being reclaimed");
    }

    /**
     * A lock that was only just acquired must not be reclaimed by a concurrent request —
     * otherwise two saves/migrations could run against the same app+version at once.
     */
    @Test
    public void testFreshLock_isNotReclaimed() throws Exception {
        assertTrue(lockManager.lockProcessUpdate(appDef), "First caller should acquire the lock");

        boolean secondAttempt = lockManager.lockProcessUpdate(appDef);

        assertFalse(secondAttempt, "A freshly held lock must not be reclaimed by another caller");
    }

    /**
     * hasProcessUpdate() must self-heal a stale lock rather than only relying on the next save
     * attempt to reclaim it — otherwise Process Builder JSON reads would keep getting HTTP 503
     * indefinitely after a node crash, even if no one ever tries to save again.
     */
    @Test
    public void testStaleLock_hasProcessUpdateSelfHeals() throws Exception {
        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        Files.createFile(lockPath);
        backdateLock(lockPath, 3);

        boolean hasUpdate = lockManager.hasProcessUpdate(appDef);

        assertFalse(hasUpdate, "A stale lock should be treated as no update in progress");
        assertFalse(Files.exists(lockPath), "hasProcessUpdate should clear the stale lock file");
    }

    /**
     * touchProcessUpdateLock() is the heartbeat a genuinely long-running migration relies on so
     * it is not mistaken for an abandoned lock while it is still actively making progress.
     */
    @Test
    public void testTouchProcessUpdateLock_preventsStaleReclaim() throws Exception {
        assertTrue(lockManager.lockProcessUpdate(appDef), "Lock should be acquired by this node first");

        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        backdateLock(lockPath, 3);

        lockManager.touchProcessUpdateLock(appDef);

        assertTrue(lockManager.hasProcessUpdate(appDef), "A freshly-touched lock should still be considered active");
    }

    @Test
    public void testHasProcessUpdate_doesNotClearStaleLockStillOwnedByThisManager() throws Exception {
        assertTrue(lockManager.lockProcessUpdate(appDef), "Lock should be acquired by this node first");

        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        backdateLock(lockPath, 3);

        assertTrue(lockManager.hasProcessUpdate(appDef), "A status check must not clear a stale-looking generation still owned locally");
        assertTrue(Files.exists(lockPath), "The locally owned main lock must remain in place");

        lockManager.tryReleaseProcessUpdate(appDef);
        awaitLockFileDeleted(lockPath);
    }

    /**
     * A node that never itself acquired the lock (no recorded owner token) must not be able to
     * heartbeat whatever happens to be sitting at the lock path — otherwise an unrelated caller,
     * or a node that lost the lock to a reclaim, could revive a lock generation it does not own.
     */
    @Test
    public void testTouchProcessUpdateLock_doesNothingWithoutRecordedOwnership() throws Exception {
        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        Files.createFile(lockPath);
        backdateLock(lockPath, 3);

        // This lockManager instance never called lockProcessUpdate, so it holds no owner token.
        lockManager.touchProcessUpdateLock(appDef);

        assertFalse(lockManager.hasProcessUpdate(appDef), "An untouched, unowned stale lock must still be reclaimable/self-heal as stale");
    }

    /**
     * The core race this fix closes: node A acquires the lock, then goes silent long enough to
     * be considered abandoned. Node B (modeled as a second ProcessUpdateLockManager instance)
     * reclaims the lock. Node A must not be able to refresh or release the lock generation B now
     * owns.
     */
    @Test
    public void testOldOwner_cannotReviveOrReleaseLockReclaimedByAnotherNode() throws Exception {
        ProcessUpdateLockManager nodeA = lockManager;
        ProcessUpdateLockManager nodeB = new ProcessUpdateLockManager(baseDirectory);

        assertTrue(nodeA.lockProcessUpdate(appDef), "Node A acquires the lock first");

        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        backdateLock(lockPath, 3);

        assertTrue(nodeB.lockProcessUpdate(appDef), "Node B reclaims the abandoned lock");

        // Node A, unaware it lost the lock, tries to heartbeat and then release it.
        nodeA.touchProcessUpdateLock(appDef);
        assertTrue(nodeB.hasProcessUpdate(appDef), "Node B's reclaimed lock must still be reported as active after node A's stale touch");

        nodeA.tryReleaseProcessUpdate(appDef);
        assertTrue(Files.exists(lockPath), "Node A's release must not delete node B's reclaimed lock");

        nodeB.tryReleaseProcessUpdate(appDef);
        assertFalse(Files.exists(lockPath), "Node B, the true owner, can still release the lock it reclaimed");
    }

    /**
     * Two nodes racing to reclaim the same stale lock at the same instant must not both succeed —
     * exactly one reclaim can win, matching the exclusivity that a single createFile() gave the
     * original (non-stale) acquisition path.
     */
    @Test
    public void testConcurrentReclaim_onlyOneNodeWins() throws Exception {
        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        Files.createFile(lockPath);
        backdateLock(lockPath, 3);

        int contenders = 8;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(contenders);
        java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(contenders);
        java.util.List<java.util.concurrent.Future<Boolean>> futures = new java.util.ArrayList<>();

        for (int i = 0; i < contenders; i++) {
            final ProcessUpdateLockManager node = new ProcessUpdateLockManager(baseDirectory);
            futures.add(pool.submit(() -> {
                barrier.await();
                return node.lockProcessUpdate(appDef);
            }));
        }

        int winners = 0;
        for (java.util.concurrent.Future<Boolean> f : futures) {
            if (f.get()) {
                winners++;
            }
        }
        pool.shutdown();

        assertEquals(1, winners, "Exactly one contender may reclaim a given stale lock generation");
        assertTrue(Files.exists(lockPath), "The lock file must exist after the race resolves");
    }

    /**
     * hasProcessUpdate() must not report a false "all clear" when it could not confirm the stale
     * lock was actually removed — e.g. another node is concurrently reclaiming or clearing the
     * very same lock and is holding the OS-backed mutex. Otherwise a caller could start reading
     * package data just as that other node begins its own save.
     */
    @Test
    public void testHasProcessUpdate_reportsBusyWhenCleanupCannotBeConfirmed() throws Exception {
        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        Files.createFile(lockPath);
        backdateLock(lockPath, 3);

        // Simulate another node concurrently holding the OS mutex for this same lock.
        Path ticketPath = Paths.get(processMigrationPath + "testApp_1.lock.reclaiming");
        try (FileChannel channel = FileChannel.open(ticketPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock ignored = channel.lock()) {
            boolean hasUpdate = lockManager.hasProcessUpdate(appDef);

            assertTrue(hasUpdate, "Cleanup could not be confirmed (mutex held elsewhere); must report busy rather than a false all-clear");
            assertTrue(Files.exists(lockPath), "The lock file must be left alone since it could not be safely cleared");
        }
    }

    /**
     * A read must stay lock-free when no lock file exists: hasProcessUpdate must report "no update"
     * without touching the shared mutex, so a concurrent read can never make a save's
     * lockProcessUpdate fail (or a getJson read return a spurious 503). Modeled by holding the
     * mutex externally while no main lock file is present — the read must short-circuit to false
     * regardless, rather than reporting busy because it could not acquire the mutex.
     */
    @Test
    public void testHasProcessUpdate_withNoLockFileIsLockFreeAndNotBusy() throws Exception {
        Path ticketPath = Paths.get(processMigrationPath + "testApp_1.lock.reclaiming");
        try (FileChannel channel = FileChannel.open(ticketPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock ignored = channel.lock()) {
            assertFalse(lockManager.hasProcessUpdate(appDef), "A read with no lock file present must report no update without contending on the mutex");
        }
    }

    /**
     * A release that finds the mutex briefly busy must retry on the caller thread; otherwise the
     * main lock remains until the stale timeout even though this node still owns it.
     */
    @Test
    public void testTryReleaseProcessUpdate_retriesAfterMutexContention() throws Exception {
        assertTrue(lockManager.lockProcessUpdate(appDef), "Lock should be acquired");

        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        Path ticketPath = Paths.get(processMigrationPath + "testApp_1.lock.reclaiming");
        final FileChannel channel = FileChannel.open(ticketPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        final FileLock mutex = channel.lock();
        HostManager.setCurrentProfile("test-profile");
        Thread mutexReleaser;
        try {
            mutexReleaser = new PluginThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(100L);
                        mutex.release();
                        channel.close();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }
            });
        } finally {
            HostManager.setCurrentProfile(null);
        }
        mutexReleaser.start();

        lockManager.tryReleaseProcessUpdate(appDef);
        mutexReleaser.join(TimeUnit.SECONDS.toMillis(5));

        assertFalse(mutexReleaser.isAlive(), "Mutex release helper must finish");
        assertFalse(Files.exists(lockPath), "A synchronous retry should delete the lock after contention clears");
    }

    /**
     * A transient failure while deleting the lock file during release must not make this node give
     * up prematurely: the on-thread retry loop keeps this node's ownership across the failing
     * attempts and completes the release within the same call once the transient condition clears,
     * rather than deferring the unlink to a later status check.
     */
    @Test
    public void testTryReleaseProcessUpdate_retriesUntilTransientDeleteFailureClears() throws Exception {
        // A privileged test runner (e.g. root in a CI container) or a filesystem that ignores
        // POSIX permission bits would let the delete below succeed anyway, turning this into a
        // false failure unrelated to the behavior under test — skip rather than fail there.
        Assumptions.assumeTrue(directoryWritePermissionIsEnforced(),
                "This runner does not enforce directory write permissions (e.g. running "
                + "as root, or a filesystem ignoring POSIX permission bits); the transient delete "
                + "failure below cannot be simulated by revoking permissions here.");

        assertTrue(lockManager.lockProcessUpdate(appDef), "Lock should be acquired");

        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        // Deletion needs write access to the containing directory; revoke it so the first release
        // attempts fail while the lock token itself stays readable (read only needs directory read
        // access, which is unaffected).
        final File dir = new File(processMigrationPath);
        assertTrue(dir.setWritable(false), "Test setup: must be able to revoke write permission on the lock directory");

        HostManager.setCurrentProfile("test-profile");
        Thread permissionRestorer;
        try {
            permissionRestorer = new PluginThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        // Restore write access partway through the retry window so a later attempt
                        // in the same tryReleaseProcessUpdate call can finally unlink the file.
                        Thread.sleep(100L);
                        dir.setWritable(true);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }
            });
        } finally {
            HostManager.setCurrentProfile(null);
        }
        permissionRestorer.start();

        try {
            lockManager.tryReleaseProcessUpdate(appDef);
        } finally {
            permissionRestorer.join(TimeUnit.SECONDS.toMillis(5));
            dir.setWritable(true);
        }

        assertFalse(permissionRestorer.isAlive(), "The permission-restore helper must finish");
        assertFalse(Files.exists(lockPath), "The retry loop should delete the lock once the transient failure clears");
    }

    /**
     * A release that fails every retry (e.g. a persistent delete failure) must not strand the lock
     * forever on a single node. The operation is over, so a later status check has to clear the
     * leftover file rather than keep reporting a phantom in-progress update — even before the stale
     * timeout, since the same node's still-present owner token would otherwise suppress stale-lock
     * recovery indefinitely.
     */
    @Test
    public void testExhaustedRelease_hasProcessUpdateSelfHealsSameNode() throws Exception {
        Assumptions.assumeTrue(directoryWritePermissionIsEnforced(),
                "This runner does not enforce directory write permissions; the persistent "
                + "delete failure below cannot be simulated by revoking permissions here.");

        assertTrue(lockManager.lockProcessUpdate(appDef), "Lock should be acquired");

        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        File dir = new File(processMigrationPath);
        assertTrue(dir.setWritable(false), "Test setup: must be able to revoke write permission on the lock directory");
        try {
            // All release attempts fail to unlink the file while the directory is unwritable.
            lockManager.tryReleaseProcessUpdate(appDef);
            assertTrue(Files.exists(lockPath), "The lock file must remain since every deletion attempt failed");
        } finally {
            dir.setWritable(true);
        }

        // The lock is fresh (not stale) yet its owning operation has ended; recovery must not wait
        // for the expiry window nor be blocked by this node's leftover ownership record.
        assertFalse(lockManager.hasProcessUpdate(appDef), "A finished-but-unreleased lock must not report an in-progress update");
        assertFalse(Files.exists(lockPath), "The finished-but-unreleased lock file must be cleared");
    }

    /**
     * After a release that fails every retry, the same node must still be able to start a new
     * save/migration for that app version, rather than being permanently refused because it still
     * believes it owns the (now defunct) lock generation.
     */
    @Test
    public void testExhaustedRelease_sameNodeCanReclaim() throws Exception {
        Assumptions.assumeTrue(directoryWritePermissionIsEnforced(),
                "This runner does not enforce directory write permissions; the persistent "
                + "delete failure below cannot be simulated by revoking permissions here.");

        assertTrue(lockManager.lockProcessUpdate(appDef), "Lock should be acquired");

        Path lockPath = Paths.get(processMigrationPath + "testApp_1.lock");
        File dir = new File(processMigrationPath);
        assertTrue(dir.setWritable(false), "Test setup: must be able to revoke write permission on the lock directory");
        try {
            lockManager.tryReleaseProcessUpdate(appDef);
            assertTrue(Files.exists(lockPath), "The lock file must remain since every deletion attempt failed");
        } finally {
            dir.setWritable(true);
        }

        assertTrue(lockManager.lockProcessUpdate(appDef), "The same node must be able to claim again after a release that could not complete");
        assertTrue(Files.exists(lockPath), "The freshly reclaimed lock file must exist");

        lockManager.tryReleaseProcessUpdate(appDef);
        awaitLockFileDeleted(lockPath);
    }

    /**
     * Probes whether this runner actually honors POSIX directory write permissions. Returns false
     * for a root test runner or a filesystem that ignores the bit, in which case revoking write
     * permission cannot be used to simulate a delete failure.
     */
    private boolean directoryWritePermissionIsEnforced() throws Exception {
        File dir = new File(processMigrationPath);
        Path probe = Paths.get(processMigrationPath + "permission-probe.tmp");
        Files.write(probe, "probe".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        try {
            if (!dir.setWritable(false)) {
                // This runner cannot revoke directory write permission at all (e.g. Windows, where
                // the read-only attribute is not enforced for directories) — nothing to restore.
                return false;
            }
            try {
                Files.delete(probe);
                // Deletion succeeded despite the revoked permission; this runner does not enforce it.
                return false;
            } catch (IOException e) {
                return true;
            }
        } finally {
            dir.setWritable(true);
            Files.deleteIfExists(probe);
        }
    }

    /**
     * A claim records who made it after the token, so a later run can tell its own leftovers from
     * a cluster peer's live lock.
     */
    @Test
    public void testClaimRecordsItsOwnerAfterTheToken() throws Exception {
        ProcessUpdateLockManager onNodeA = lockManagerOn("node-a", false);

        assertTrue(onNodeA.lockProcessUpdate(appDef));

        String[] lines = new String(Files.readAllBytes(lockFile()), StandardCharsets.UTF_8).split("\n");
        assertEquals(2, lines.length);
        assertFalse(lines[0].isEmpty(), "the token is the first line");
        String[] owner = lines[1].split("\t", -1);
        assertEquals(4, owner.length);
        assertEquals("node-a", owner[0]);
        assertEquals(CONTEXT, owner[1], "where the process id was issued");
        assertEquals(Long.toString(ProcessHandle.current().pid()), owner[2]);
        assertTrue(ProcessUpdateLockManager.isProcessAlive(Long.valueOf(owner[2]), Long.valueOf(owner[3])), "the recorded process is this one");
    }

    /**
     * Release compares tokens, so the owner line must not be read as part of one, and a lock
     * without an owner line, as an older version writes it, still matches.
     */
    @Test
    public void testTokenMatchesWithOrWithoutTheOwnerLine() throws Exception {
        assertTrue(lockManager.lockProcessUpdate(appDef));
        lockManager.tryReleaseProcessUpdate(appDef);
        assertFalse(Files.exists(lockFile()), "released with the owner line present");

        assertTrue(lockManager.lockProcessUpdate(appDef));
        String token = new String(Files.readAllBytes(lockFile()), StandardCharsets.UTF_8).split("\n")[0];
        Files.write(lockFile(), token.getBytes(StandardCharsets.UTF_8));
        lockManager.tryReleaseProcessUpdate(appDef);
        assertFalse(Files.exists(lockFile()), "released with the token alone");
    }

    /**
     * A lock left by a previous run of this node whose process is gone is cleared, with or without
     * a migration intent beside it, so saves are not refused until the expiry.
     */
    @Test
    public void testOwnPreviousRunsLock_isCleared() throws Exception {
        Path lockPath = leftoverLock("previous-run-token\nnode-a\t" + CONTEXT + "\t123\t456");
        ProcessUpdateLockManager onNodeA = lockManagerOn("node-a", false);

        assertEquals(1, onNodeA.clearAbandonedProcessUpdateLocks());

        assertFalse(Files.exists(lockPath));
        assertTrue(onNodeA.lockProcessUpdate(appDef), "the app can be locked again straight away");
    }

    /**
     * Another node's lock is never cleared, whatever the intent beside it says: a peer may have
     * reclaimed it after this node's run died, and be migrating right now.
     */
    @Test
    public void testAnotherNodesLock_isKept() throws Exception {
        Path lockPath = leftoverLock("live-token\nnode-b\t" + CONTEXT + "\t123\t456");

        assertEquals(0, lockManagerOn("node-a", false).clearAbandonedProcessUpdateLocks());
        assertTrue(Files.exists(lockPath));
    }

    /**
     * A second server on this host with the same node name keeps its lock while its process runs.
     */
    @Test
    public void testLiveProcessOfThisNode_isKept() throws Exception {
        Path lockPath = leftoverLock("live-token\nnode-a\t" + CONTEXT + "\t123\t456");

        assertEquals(0, lockManagerOn("node-a", true).clearAbandonedProcessUpdateLocks());
        assertTrue(Files.exists(lockPath));
    }

    /**
     * Without a readable owner nothing is known about the lock, so it waits out the expiry. That
     * includes a lock written by an older version, which records only its token, and one whose owner
     * line does not say where its process id was issued.
     */
    @Test
    public void testLockWithoutAReadableOwner_isKept() throws Exception {
        for (String content : new String[] {"legacy-token", "token\nnode-a", "token\nnode-a\t" + CONTEXT + "\tnot-a-pid\t456",
                "token\nnode-a\t" + CONTEXT + "\t123\tnot-a-time", "", "token\nnode-a\t123\t456"}) {
            Path lockPath = leftoverLock(content);

            assertEquals(0, lockManagerOn("node-a", false).clearAbandonedProcessUpdateLocks(), content);
            assertTrue(Files.exists(lockPath), content);
        }
    }

    /**
     * A node without an identity matches no one, not even a lock written by another node without
     * one: an empty name would otherwise match everywhere.
     */
    @Test
    public void testEmptyNodeIdentityNeverMatches() throws Exception {
        Path lockPath = leftoverLock("token\n\t" + CONTEXT + "\t123\t456");

        assertEquals(0, lockManagerOn("", false).clearAbandonedProcessUpdateLocks());
        assertTrue(Files.exists(lockPath));
    }

    /**
     * A lock touched since this JVM started may belong to a live migration and is never cleared
     * as abandoned, even when everything else says it could be.
     */
    @Test
    public void testLockTouchedSinceThisJvmStarted_isKept() throws Exception {
        Path lockPath = leftoverLock("token\nnode-a\t" + CONTEXT + "\t123\t456");
        Files.setLastModifiedTime(lockPath, FileTime.fromMillis(System.currentTimeMillis()));

        assertEquals(0, lockManagerOn("node-a", false).clearAbandonedProcessUpdateLocks());
        assertTrue(Files.exists(lockPath));
    }

    /**
     * A lock this instance holds is a live operation, whatever its timestamp says.
     */
    @Test
    public void testLockOwnedHere_isKept_evenWhenOld() throws Exception {
        ProcessUpdateLockManager onNodeA = lockManagerOn("node-a", false);
        assertTrue(onNodeA.lockProcessUpdate(appDef));
        Files.setLastModifiedTime(lockFile(), FileTime.fromMillis(beforeThisJvmStarted()));

        assertEquals(0, onNodeA.clearAbandonedProcessUpdateLocks());
        assertTrue(Files.exists(lockFile()));
    }

    /**
     * Every lock in the directory is judged on its own, and nothing but locks is touched.
     */
    @Test
    public void testSweepJudgesEachLockAndTouchesNothingElse() throws Exception {
        Path own = leftoverLock("token\nnode-a\t" + CONTEXT + "\t123\t456");
        Path peers = Paths.get(processMigrationPath + "otherApp_1.lock");
        Files.write(peers, ("token\nnode-b\t" + CONTEXT + "\t123\t456").getBytes(StandardCharsets.UTF_8));
        Files.setLastModifiedTime(peers, FileTime.fromMillis(beforeThisJvmStarted()));
        Path intent = Paths.get(processMigrationPath + "testApp_1_1.migration");
        Files.write(intent, "{}".getBytes(StandardCharsets.UTF_8));

        assertEquals(1, lockManagerOn("node-a", false).clearAbandonedProcessUpdateLocks());

        assertFalse(Files.exists(own));
        assertTrue(Files.exists(peers));
        assertTrue(Files.exists(intent));
    }

    @Test
    public void testNoLock_nothingToClear() throws Exception {
        assertEquals(0, lockManagerOn("node-a", false).clearAbandonedProcessUpdateLocks());
    }

    /**
     * A process id only means something where it was issued. Two containers that share a host name
     * are both pid 1: each would see the other's live lock as "pid 1 with another start time", gone.
     */
    @Test
    public void testLockFromAnotherProcessContext_isKept() throws Exception {
        Path lockPath = leftoverLock("token\nnode-a\tboot-1/pid:[2]\t123\t456");

        assertEquals(0, lockManagerOn("node-a", false, "boot-1/pid:[1]", false).clearAbandonedProcessUpdateLocks());
        assertTrue(Files.exists(lockPath));
    }

    /**
     * Likewise across a reboot, or between cloned machines: without a name given to this node, the
     * lock waits for its expiry.
     */
    @Test
    public void testLockFromAnotherBoot_isKeptWithoutAConfiguredName() throws Exception {
        Path lockPath = leftoverLock("token\nnode-a\tboot-0/pid:[1]\t123\t456");

        assertEquals(0, lockManagerOn("node-a", false, "boot-1/pid:[1]", false).clearAbandonedProcessUpdateLocks());
        assertTrue(Files.exists(lockPath));
    }

    /**
     * A name given to this node (wflow.name) says that the name is this node's alone, so a lock it
     * wrote elsewhere, before a reboot or a container restart, is its own earlier run's.
     */
    @Test
    public void testLockFromAnotherProcessContext_isClearedForAConfiguredName() throws Exception {
        Path lockPath = leftoverLock("token\nnode-a\tboot-1/pid:[2]\t123\t456");

        assertEquals(1, lockManagerOn("node-a", false, "boot-1/pid:[1]", true).clearAbandonedProcessUpdateLocks());
        assertFalse(Files.exists(lockPath));
    }

    /**
     * Where the process id can be looked up, a live process keeps its lock, given name or not.
     */
    @Test
    public void testLiveProcessInTheSameContext_isKeptEvenForAConfiguredName() throws Exception {
        Path lockPath = leftoverLock("token\nnode-a\tboot-1/pid:[1]\t123\t456");

        assertEquals(0, lockManagerOn("node-a", true, "boot-1/pid:[1]", true).clearAbandonedProcessUpdateLocks());
        assertTrue(Files.exists(lockPath));
    }

    /**
     * Where neither side can say where its process ids are issued (not Linux, or unreadable), the
     * process check decides, as it did before the context was recorded.
     */
    @Test
    public void testUnknownContextOnBothSides_usesTheProcessCheck() throws Exception {
        Path lockPath = leftoverLock("token\nnode-a\t\t123\t456");
        assertEquals(0, lockManagerOn("node-a", true, "", false).clearAbandonedProcessUpdateLocks());
        assertTrue(Files.exists(lockPath));

        assertEquals(1, lockManagerOn("node-a", false, "", false).clearAbandonedProcessUpdateLocks());
        assertFalse(Files.exists(lockPath));
    }

    /**
     * An owner line that cannot be read is never cleared, not even for a node with a given name.
     */
    @Test
    public void testUnparsableOwnerIsKeptEvenForAConfiguredName() throws Exception {
        Path lockPath = leftoverLock("token\nnode-a\tboot-1/pid:[2]\tnot-a-pid\t456");

        assertEquals(0, lockManagerOn("node-a", false, "boot-1/pid:[1]", true).clearAbandonedProcessUpdateLocks());
        assertTrue(Files.exists(lockPath));
    }

    /**
     * The real reader: it never fails, never breaks the owner line, and reads the same each time. On
     * Linux it names the boot and the PID namespace.
     */
    @Test
    public void testCurrentProcessContext() throws Exception {
        String context = ProcessUpdateLockManager.currentProcessContext();

        assertNotNull(context);
        assertFalse(context.contains("\t"), context);
        assertFalse(context.contains("\n"), context);
        assertEquals(context, ProcessUpdateLockManager.currentProcessContext());

        Assumptions.assumeTrue(Files.exists(Paths.get("/proc/self/ns/pid")));
        assertFalse(context.isEmpty());
        assertTrue(context.contains("/"), context);
    }

    /**
     * The real liveness check: a running process with the recorded start time is alive, and a
     * process that has exited is not.
     */
    @Test
    public void testProcessLiveness() throws Exception {
        ProcessHandle self = ProcessHandle.current();
        Assumptions.assumeTrue(self.info().startInstant().isPresent());
        long started = self.info().startInstant().get().toEpochMilli();

        assertTrue(ProcessUpdateLockManager.isProcessAlive(self.pid(), started));
        assertTrue(ProcessUpdateLockManager.isProcessAlive(self.pid(), -1L), "no recorded start time cannot show it is gone");
        assertFalse(ProcessUpdateLockManager.isProcessAlive(self.pid(), started - TimeUnit.HOURS.toMillis(1)), "a different start time means the id was reused");
        assertTrue(ProcessUpdateLockManager.isProcessAlive(null, started), "what cannot be determined counts as alive");

        Process exited = new ProcessBuilder(Paths.get(System.getProperty("java.home"), "bin", "java").toString(), "-version")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertTrue(exited.waitFor(60, TimeUnit.SECONDS));
        assertFalse(ProcessUpdateLockManager.isProcessAlive(exited.pid(), started));
    }

    /** where the process ids of these managers are issued, unless a test says otherwise */
    private static final String CONTEXT = "boot-1/pid:[1]";

    /** a node without a given name (wflow.name), its process ids issued in CONTEXT */
    private ProcessUpdateLockManager lockManagerOn(String node, boolean ownerAlive) {
        return lockManagerOn(node, ownerAlive, CONTEXT, false);
    }

    private ProcessUpdateLockManager lockManagerOn(String node, boolean ownerAlive, String context, boolean named) {
        return new ProcessUpdateLockManager(baseDirectory, () -> node, (pid, startTime) -> ownerAlive, () -> context, () -> named);
    }

    private Path lockFile() {
        return Paths.get(processMigrationPath + "testApp_1.lock");
    }

    /** a lock last touched before this JVM started, as a killed run leaves it */
    private Path leftoverLock(String content) throws Exception {
        Path lockPath = lockFile();
        Files.write(lockPath, content.getBytes(StandardCharsets.UTF_8));
        Files.setLastModifiedTime(lockPath, FileTime.fromMillis(beforeThisJvmStarted()));
        return lockPath;
    }

    /**
     * Intents are written through a uniquely named staging file that never outlives the write, so
     * concurrent writers cannot truncate each other and nothing is left behind to accumulate.
     */
    @Test
    public void testIntentWrite_leavesNoStagingFile() throws Exception {
        lockManager.writeProcessMigrationIntent(appDef, "1", "{\"appId\":\"testApp\"}");
        lockManager.writeProcessMigrationIntent(appDef, "1", "{\"appId\":\"testApp\",\"attempt\":1}");

        List<String> names = new ArrayList<String>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(Paths.get(processMigrationPath))) {
            for (Path p : files) {
                names.add(p.getFileName().toString());
            }
        }
        assertEquals(1, names.size(), "only the intent itself may remain: " + names);
        assertEquals("testApp_1_1.migration", names.get(0));
        assertEquals("{\"appId\":\"testApp\",\"attempt\":1}",
                new String(Files.readAllBytes(Paths.get(processMigrationPath + "testApp_1_1.migration")), StandardCharsets.UTF_8));
    }

    /**
     * An intent recovery gives up on is set aside rather than deleted: renamed so the listing no
     * longer picks it up, its content intact for an operator, and listed again once renamed back.
     */
    @Test
    public void testIntentSetAside_isKeptButNoLongerListed() throws Exception {
        lockManager.writeProcessMigrationIntent(appDef, "1", "{\"appId\":\"testApp\"}");
        Path intent = Paths.get(processMigrationPath + "testApp_1_1.migration");

        Path failed = lockManager.markProcessMigrationIntentFailed(intent);

        assertEquals(Paths.get(processMigrationPath + "testApp_1_1.migration.failed"), failed);
        assertFalse(Files.exists(intent));
        assertEquals("{\"appId\":\"testApp\"}", new String(Files.readAllBytes(failed), StandardCharsets.UTF_8));
        assertTrue(lockManager.listProcessMigrationIntents().isEmpty());

        Files.move(failed, intent);
        assertEquals(1, lockManager.listProcessMigrationIntents().size());
    }

    /**
     * Only intent sidecars are listed: not the lock beside them, its mutex, or a staging file.
     */
    @Test
    public void testIntentListing_ignoresLocksAndStagingFiles() throws Exception {
        Files.createFile(Paths.get(processMigrationPath + "testApp_1.lock"));
        Files.createFile(Paths.get(processMigrationPath + "testApp_1.lock.reclaiming"));
        Files.createFile(Paths.get(processMigrationPath + "testApp_1_1.migration.tmp-abc"));
        Files.createFile(Paths.get(processMigrationPath + "testApp_1_1.migration"));

        Collection<Path> intents = lockManager.listProcessMigrationIntents();

        assertEquals(1, intents.size());
        assertEquals("testApp_1_1.migration", intents.iterator().next().getFileName().toString());
    }

    @Test
    public void testTellsATimeBeforeThisJvmStarted() {
        assertTrue(lockManager.isBeforeThisJvmStarted(beforeThisJvmStarted()));
        assertFalse(lockManager.isBeforeThisJvmStarted(System.currentTimeMillis()));
    }

    private static long beforeThisJvmStarted() {
        return ManagementFactory.getRuntimeMXBean().getStartTime() - TimeUnit.HOURS.toMillis(1);
    }

    private void backdateLock(Path lockPath, int hoursAgo) throws Exception {
        long pastMillis = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(hoursAgo);
        Files.setLastModifiedTime(lockPath, FileTime.fromMillis(pastMillis));
    }

    private void awaitLockFileDeleted(Path lockPath) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (Files.exists(lockPath) && System.nanoTime() < deadline) {
            Thread.sleep(25L);
        }
        assertFalse(Files.exists(lockPath), "The asynchronously retried release must delete the lock");
    }
}
