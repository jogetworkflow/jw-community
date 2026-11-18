package org.joget.apps.app.service;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.joget.apps.app.model.AppDefinition;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.SecurityUtil;
import org.joget.commons.util.ServerUtil;
import org.joget.commons.util.SetupManager;
import org.joget.commons.util.UuidGenerator;

/**
 * File-based mutual-exclusion lock guarding a single app version's process update/instance
 * migration across an entire cluster (the lock file lives on shared storage, not just in this
 * JVM's memory).
 * <p>
 * A lock file's mere presence is the cross-node signal; this JVM additionally tracks, per lock
 * path, the owner token it last wrote there ({@link #processUpdateLockOwners}), so a heartbeat or
 * release only ever acts on a lock generation this instance actually created or reclaimed, never
 * one a different node (or a different claim on the same node) has since reclaimed out from under
 * it. Access to the lock file is arbitrated through an operating-system file lock held on a
 * separately named mutex file, so a paused claimant cannot have its arbitration generation
 * deleted and replaced underneath it. The operating system releases that mutex automatically if
 * its process dies; see {@link #claimProcessUpdateLock(Path)} for the full reasoning.
 * </p>
 * <p>
 * One instance of this class represents one JVM's view of these locks; {@code AppServiceImpl},
 * a singleton, owns a single instance and delegates its public locking API to it.
 * </p>
 */
public class ProcessUpdateLockManager {

    private final static String PROCESS_MIGRATION_PATH = "app_migration";
    // Lives on shared cluster storage; a node that dies mid-migration cannot delete it itself,
    // so other nodes reclaim it once it goes this long without a heartbeat touch. Overridable
    // for deployments with unusually long-running migrations.
    private final static long PROCESS_UPDATE_LOCK_EXPIRY_MS = Long.getLong("wflow.processUpdateLockExpiryMs", 60 * 60 * 1000L);
    // Suffix for the persistent file whose OS-level lock serializes all access to one main lock.
    private final static String PROCESS_UPDATE_LOCK_TICKET_SUFFIX = ".reclaiming";
    // Separates the fields of the second line of a lock file: node, process context (where the process
    // id was issued: boot and PID namespace), process id, process start time. The first line is the
    // owner token that claim, heartbeat and release compare against.
    private final static String PROCESS_UPDATE_LOCK_OWNER_SEPARATOR = "\t";
    // How far apart two readings of one process's start time may be. Some platforms derive it from
    // a boot time that can shift slightly between readings; no restart reuses a process id this fast.
    private final static long PROCESS_START_TIME_TOLERANCE_MS = 2000L;
    // Sidecar recording what a migration was doing, so one interrupted by a shutdown can be
    // resumed on the next startup. Deliberately NOT stored inside the lock file: it has to outlive
    // the lock, which is released or reclaimed while the migration it describes may be unfinished.
    private final static String PROCESS_MIGRATION_INTENT_SUFFIX = ".migration";
    // Appended to an intent recovery has given up on; the listing no longer matches it, and an
    // operator can rename it back to have it retried.
    private final static String PROCESS_MIGRATION_INTENT_FAILED_SUFFIX = ".failed";
    // When this JVM started. A lock file last touched before this cannot have been written by
    // this JVM instance, which is how startup recovery tells a lock abandoned by a previous run
    // from one a live migration is still holding.
    private final static long JVM_START_TIME = ManagementFactory.getRuntimeMXBean().getStartTime();
    // Release is normally called only once. Retry brief mutex/filesystem contention on the
    // caller thread so the tenant/profile context remains intact and no application-lifetime
    // executor is needed. The retry window is deliberately bounded; persistent failures retain
    // the ownership record and are ultimately covered by stale-lock recovery.
    private final static int PROCESS_UPDATE_LOCK_RELEASE_ATTEMPTS = Math.max(1, Integer.getInteger("wflow.processUpdateLockReleaseAttempts", 5));
    private final static long PROCESS_UPDATE_LOCK_RELEASE_RETRY_DELAY_MS = Math.max(0L, Long.getLong("wflow.processUpdateLockReleaseRetryDelayMs", 50L));
    // Owner token this JVM believes it holds for each process update lock key, so a heartbeat or
    // release only ever acts on a lock generation this node actually created or reclaimed, never
    // one a different node has since reclaimed out from under it.
    private final Map<String, String> processUpdateLockOwners = new ConcurrentHashMap<String, String>();
    // Tokens for locks whose owning operation has already finished but whose release could not be
    // completed (e.g. it exhausted its retries on transient contention). Unlike
    // processUpdateLockOwners, these must NOT keep the lock alive: the operation is over, so a
    // status check or a reclaim is free to clear the file. The token is kept only so that cleanup,
    // under the mutex, can confirm the on-disk generation is still the one this node abandoned
    // before deleting it. Without this separation an exhausted release on a single-node deployment
    // would leave a token in processUpdateLockOwners that both blocks stale-lock recovery (it looks
    // locally owned and live) and blocks re-claiming (claim refuses to clobber its own record),
    // stranding that app version's Process Builder indefinitely.
    private final Map<String, String> processUpdateLockReleasePending = new ConcurrentHashMap<String, String>();
    private final Supplier<Path> baseDirectorySupplier;
    private final Supplier<String> nodeIdSupplier;
    private final BiPredicate<Long, Long> processAliveCheck;
    private final Supplier<String> processContextSupplier;
    private final BooleanSupplier nodeNameConfigured;
    // This host's name, looked up once; see currentNodeId.
    private static volatile String localHostName;
    // Where this JVM's process ids are issued, read once; see currentProcessContext.
    private static volatile String localProcessContext;

    public ProcessUpdateLockManager() {
        this(new Supplier<Path>() {
            @Override
            public Path get() {
                return Paths.get(SetupManager.getBaseDirectory());
            }
        }, ProcessUpdateLockManager::currentNodeId, ProcessUpdateLockManager::isProcessAlive, ProcessUpdateLockManager::currentProcessContext, ProcessUpdateLockManager::isNodeNameConfigured);
    }

    ProcessUpdateLockManager(final Path baseDirectory) {
        this(baseDirectory, ProcessUpdateLockManager::currentNodeId, ProcessUpdateLockManager::isProcessAlive);
    }

    /**
     * For tests: a lock's owner is otherwise always this JVM on this host, and the process it
     * names can only be judged by the operating system.
     */
    ProcessUpdateLockManager(final Path baseDirectory, Supplier<String> nodeIdSupplier, BiPredicate<Long, Long> processAliveCheck) {
        this(baseDirectory, nodeIdSupplier, processAliveCheck, ProcessUpdateLockManager::currentProcessContext, ProcessUpdateLockManager::isNodeNameConfigured);
    }

    /**
     * For tests: also where this JVM's process ids are issued, and whether this node's name was given
     * to it, which are otherwise read from the operating system and the configuration.
     */
    ProcessUpdateLockManager(final Path baseDirectory, Supplier<String> nodeIdSupplier, BiPredicate<Long, Long> processAliveCheck, Supplier<String> processContextSupplier, BooleanSupplier nodeNameConfigured) {
        this(new Supplier<Path>() {
            @Override
            public Path get() {
                return baseDirectory;
            }
        }, nodeIdSupplier, processAliveCheck, processContextSupplier, nodeNameConfigured);
    }

    private ProcessUpdateLockManager(Supplier<Path> baseDirectorySupplier, Supplier<String> nodeIdSupplier, BiPredicate<Long, Long> processAliveCheck, Supplier<String> processContextSupplier, BooleanSupplier nodeNameConfigured) {
        this.baseDirectorySupplier = baseDirectorySupplier;
        this.nodeIdSupplier = nodeIdSupplier;
        this.processAliveCheck = processAliveCheck;
        this.processContextSupplier = processContextSupplier;
        this.nodeNameConfigured = nodeNameConfigured;
    }

    /**
     * Lock and processing process update & process instance migration
     * @param appDef
     * @return
     */
    public boolean lockProcessUpdate(AppDefinition appDef) {
        try {
            Path path = processUpdateLockPath(appDef);
            Files.createDirectories(path.getParent());
            return claimProcessUpdateLock(path);
        } catch (Exception e) {
            LogUtil.warn(ProcessUpdateLockManager.class.getName(), "Fail to acquire lock for " + appDef.getAppId() + "_" + appDef.getVersion().toString() + ". Will retry again.");
        }
        return false;
    }

    /**
     * Release the lock after done process update and process instance migration
     * <p>
     * Gated behind the same OS-backed mutex as claims, heartbeats, and stale cleanup so the owner
     * check and delete happen as one step with respect to a concurrent reclaim. Without that
     * mutex, a reclaimer could replace the lock file between this method reading the current token
     * and acting on it, making it delete the reclaimer's fresh lock instead of the caller's own.
     * </p>
     * @param appDef
     */
    public void tryReleaseProcessUpdate(AppDefinition appDef) {
        Path path = processUpdateLockPath(appDef);
        String ownerMapKey = path.toString();
        String ownedToken = processUpdateLockOwners.get(ownerMapKey);
        if (ownedToken == null) {
            // This node never recorded owning the lock (e.g. process restarted); nothing safe to release.
            return;
        }

        String lockLabel = appDef.getAppId() + "_" + appDef.getVersion();
        for (int attempt = 1; attempt <= PROCESS_UPDATE_LOCK_RELEASE_ATTEMPTS; attempt++) {
            if (attemptReleaseProcessUpdate(path, lockLabel, ownedToken)) {
                return;
            }

            if (attempt < PROCESS_UPDATE_LOCK_RELEASE_ATTEMPTS && PROCESS_UPDATE_LOCK_RELEASE_RETRY_DELAY_MS > 0L) {
                try {
                    Thread.sleep(PROCESS_UPDATE_LOCK_RELEASE_RETRY_DELAY_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        // Retries exhausted. The operation is finished, so stop treating this as a live-owned lock:
        // hand the token to the release-pending map so a subsequent status check or claim can clear
        // the file (see hasProcessUpdate/claimProcessUpdateLock), and drop it from the live-owner
        // map so it no longer looks like an in-progress migration that blocks recovery. On a
        // single-node deployment this is what prevents the lock from being stranded forever; on a
        // cluster, another node's stale-lock recovery would also eventually clear it.
        processUpdateLockReleasePending.put(ownerMapKey, ownedToken);
        processUpdateLockOwners.remove(ownerMapKey, ownedToken);
        LogUtil.warn(ProcessUpdateLockManager.class.getName(), "Unable to release process update lock for " + lockLabel + " after " + PROCESS_UPDATE_LOCK_RELEASE_ATTEMPTS + " attempts. The lock will be cleared by the next status check or claim, or by stale-lock recovery.");
    }

    /**
     * Attempts one generation-safe release while preserving the caller's profile context.
     *
     * @return true when no further attempt is required; false for transient contention/failure
     */
    private boolean attemptReleaseProcessUpdate(Path path, String lockLabel, String ownedToken) {
        String ownerMapKey = path.toString();
        if (!ownedToken.equals(processUpdateLockOwners.get(ownerMapKey))) {
            return true;
        }

        Path ticket = processUpdateLockTicketPath(path);
        ProcessUpdateLockTicket ticketLock = acquireProcessUpdateLockTicket(ticket);
        if (ticketLock == null) {
            return false;
        }

        try {
            String currentToken = readLockOwnerToken(path);
            if (ownedToken.equals(currentToken)) {
                Files.deleteIfExists(path);
                // Only forget our ownership once the file is actually gone; if deletion had
                // thrown instead, keeping the record lets a later retry still release the lock
                // we genuinely hold, rather than stranding the file until the stale timeout.
                processUpdateLockOwners.remove(ownerMapKey, ownedToken);
            } else {
                // Another node already reclaimed this lock as stale; deleting now would release
                // their lock generation instead of ours. Our record is stale too, so drop it.
                processUpdateLockOwners.remove(ownerMapKey, ownedToken);
                LogUtil.warn(ProcessUpdateLockManager.class.getName(), "Skipped releasing process update lock for " + lockLabel + " because it is no longer owned by this node.");
            }
            return true;
        } catch (Exception e) {
            // Leave the ownership record in place; a transient failure here should not make a
            // later retry believe it has nothing to release.
            LogUtil.info(ProcessUpdateLockManager.class.getName(), e.getMessage());
            return false;
        } finally {
            ticketLock.close();
        }
    }

    /**
     * Check there is process update & process instance migration.
     * <p>
     * A lock left behind by a node that crashed mid-migration (no heartbeat, no owner still
     * running to release it) is treated as stale and cleared here so reads are not blocked
     * forever, instead of only when the next save attempt happens to reclaim it.
     * </p>
     * @param appDef
     */
    public boolean hasProcessUpdate(AppDefinition appDef) {
        Path path = processUpdateLockPath(appDef);

        // Fast path: keep plain reads lock-free (as they were before this mutex existed) so a
        // concurrent hasProcessUpdate can never contend on the shared mutex file and thereby make
        // a save's lockProcessUpdate spuriously fail, or a getJson read return a spurious 503. A
        // claim only becomes effective once its atomic move publishes the main lock file, so an
        // absent file unambiguously means no lock is held; only when a file is actually present do
        // we take the mutex to distinguish a live lock from a stale one.
        if (!Files.exists(path)) {
            // The file is gone (released, or reclaimed and released elsewhere); drop any leftover
            // release-pending record so it cannot linger.
            processUpdateLockReleasePending.remove(path.toString());
            return false;
        }

        try {
            Files.createDirectories(path.getParent());
        } catch (IOException e) {
            // Unknown filesystem state is not evidence that no update is running.
            return true;
        }

        ProcessUpdateLockTicket ticketLock = acquireProcessUpdateLockTicket(processUpdateLockTicketPath(path));
        if (ticketLock == null) {
            // A claimant/releaser currently owns the mutex. Report busy rather than observe the
            // main file in the middle of that operation.
            return true;
        }
        try {
            if (!Files.exists(path)) {
                processUpdateLockReleasePending.remove(path.toString());
                return false;
            }

            // A lock this node already finished with but could not release: the operation is over,
            // so clear it now rather than reporting a phantom in-progress update (which, before the
            // expiry elapsed, this otherwise would). Safe because the mutex is held and the on-disk
            // token still matches the generation this node abandoned.
            String releasePendingToken = processUpdateLockReleasePending.get(path.toString());
            if (releasePendingToken != null && releasePendingToken.equals(readLockOwnerToken(path))) {
                try {
                    Files.deleteIfExists(path);
                    processUpdateLockReleasePending.remove(path.toString(), releasePendingToken);
                    return false;
                } catch (IOException e) {
                    LogUtil.warn(ProcessUpdateLockManager.class.getName(), "Failed to clear finished-but-unreleased process update lock " + path + ": " + e.getMessage());
                    return true;
                }
            }

            if (!isProcessUpdateLockStale(path)) {
                return true;
            }

            String localToken = processUpdateLockOwners.get(path.toString());
            if (localToken != null && localToken.equals(readLockOwnerToken(path))) {
                // A slow but still-live operation in this JVM must not have its own lock cleared
                // by a concurrent status check merely because its heartbeat is overdue.
                return true;
            }

            try {
                Files.deleteIfExists(path);
                return false;
            } catch (IOException e) {
                LogUtil.warn(ProcessUpdateLockManager.class.getName(), "Failed to clear stale process update lock " + path + ": " + e.getMessage());
                return true;
            }
        } catch (IOException e) {
            // A read failure is an unknown/busy state, never a safe all-clear.
            return true;
        } finally {
            ticketLock.close();
        }
    }

    /**
     * Refreshes the process update lock's last-modified time so an in-progress migration is not
     * mistaken for one abandoned by a crashed node.
     * <p>
     * Only refreshes when this node's recorded owner token still matches the file's current
     * content; if another node has since reclaimed the lock as stale, blindly touching it would
     * revive a lock generation this node no longer legitimately holds. Gated behind the same
     * OS-backed mutex as claim/release/clear so that check-then-touch cannot race a concurrent
     * reclaim replacing the file in between; if the mutex is contended, this heartbeat is simply
     * skipped and retried on the next call rather than acting on a token that might already be
     * stale.
     * </p>
     * @param appDef the app definition whose process update lock should be refreshed
     */
    public void touchProcessUpdateLock(AppDefinition appDef) {
        try {
            Path path = processUpdateLockPath(appDef);
            String ownedToken = processUpdateLockOwners.get(path.toString());
            if (ownedToken == null) {
                return;
            }

            Path ticket = processUpdateLockTicketPath(path);
            ProcessUpdateLockTicket ticketLock = acquireProcessUpdateLockTicket(ticket);
            if (ticketLock == null) {
                // Another caller is concurrently claiming/clearing/releasing this lock; skip this
                // heartbeat rather than race it, the next call will try again.
                return;
            }
            try {
                String currentToken = readLockOwnerToken(path);
                if (!ownedToken.equals(currentToken)) {
                    LogUtil.warn(ProcessUpdateLockManager.class.getName(), "Process update lock for " + appDef.getAppId() + "_" + appDef.getVersion() + " is no longer owned by this node; skipping heartbeat.");
                    return;
                }
                if (Files.exists(path)) {
                    Files.setLastModifiedTime(path, FileTime.fromMillis(System.currentTimeMillis()));
                }
            } finally {
                ticketLock.close();
            }
        } catch (Exception e) {
            // Best effort heartbeat; a missed touch only risks another node reclaiming the lock early.
            LogUtil.debug(ProcessUpdateLockManager.class.getName(), "Unable to refresh process update lock for " + appDef.getAppId() + "_" + appDef.getVersion());
        }
    }

    /**
     * Builds the process update lock file path for an app version.
     * <p>
     * The path is profile-specific (via {@link SetupManager#getBaseDirectory()}), so ownership
     * tracking must key off this full path rather than just the file name — otherwise two virtual
     * host profiles deploying the same app id/version would collide on the same in-memory key.
     * </p>
     * @param appDef the app definition whose lock path to build
     * @return the lock file path
     */
    private Path processUpdateLockPath(AppDefinition appDef) {
        String key = SecurityUtil.normalizedFileName(appDef.getAppId() + "_" + appDef.getVersion().toString() + ".lock");
        return baseDirectorySupplier.get().resolve(PROCESS_MIGRATION_PATH).resolve(key);
    }

    /**
     * Checks whether a process update lock file has gone stale, i.e. no owning migration has
     * touched it within {@link #PROCESS_UPDATE_LOCK_EXPIRY_MS}. This is the only signal available
     * across cluster nodes, since the owner a lock records can only be checked on its own host.
     *
     * @param path the lock file path
     * @return true if the lock is old enough to be considered abandoned
     */
    private boolean isProcessUpdateLockStale(Path path) {
        try {
            long age = System.currentTimeMillis() - Files.getLastModifiedTime(path).toMillis();
            return age > PROCESS_UPDATE_LOCK_EXPIRY_MS;
        } catch (IOException e) {
            // Deleted concurrently by another node; nothing to reclaim.
            return false;
        }
    }

    /**
     * Claims the process update lock, whether it is currently absent or merely stale.
     * <p>
     * Every operation that reads or writes the main lock first acquires an exclusive OS-level lock
     * on the persistent mutex file. Unlike an expiring ticket implemented by deleting and
     * recreating a pathname, this mutex cannot be stolen while its holder is paused: the operating
     * system retains it until the channel closes or the owning process dies. Holding that mutex,
     * this method replaces the main lock's content with a fresh owner token and records the same
     * token locally for generation-safe heartbeat and release.
     * </p>
     * <p>
     * A path this JVM already believes it owns (its recorded token still matches the file's
     * current content) is never reclaimed here even if the file's mtime looks stale — e.g. a
     * still-running migration that simply hasn't heartbeat recently enough. {@link
     * #processUpdateLockOwners} holds at most one token per path, so letting a second, unrelated
     * claim overwrite that entry would leave the first (still-live) operation's eventual release
     * acting on the second operation's token instead of its own.
     * </p>
     * @param path the lock file path
     * @return true if this call claimed the lock
     */
    private boolean claimProcessUpdateLock(Path path) throws IOException {
        String pathKey = path.toString();
        Path ticket = processUpdateLockTicketPath(path);
        ProcessUpdateLockTicket ticketLock = acquireProcessUpdateLockTicket(ticket);
        if (ticketLock == null) {
            return false;
        }
        try {
            String existingOwnedToken = processUpdateLockOwners.get(pathKey);
            if (existingOwnedToken != null) {
                if (existingOwnedToken.equals(readLockOwnerToken(path))) {
                    // We still believe we own the current lock generation on this exact path;
                    // refuse to claim over ourselves rather than clobber our ownership record.
                    return false;
                }
                // Our record no longer reflects reality (another node reclaimed it, or it is
                // gone); safe to drop and fall through to a normal claim attempt.
                processUpdateLockOwners.remove(pathKey, existingOwnedToken);
            }

            // A generation this node finished with but could not release: reclaiming it is safe
            // even though it has not yet aged into staleness, because the operation that held it is
            // over. Take it over now instead of waiting for the expiry window.
            boolean ownReleasePending = false;
            String releasePendingToken = processUpdateLockReleasePending.get(pathKey);
            if (releasePendingToken != null && releasePendingToken.equals(readLockOwnerToken(path))) {
                ownReleasePending = true;
                processUpdateLockReleasePending.remove(pathKey, releasePendingToken);
            }

            if (!ownReleasePending && Files.exists(path) && !isProcessUpdateLockStale(path)) {
                return false;
            }

            String token = UuidGenerator.getInstance().getUuid();
            Path temp = path.resolveSibling(path.getFileName().toString() + ".claim-" + token);
            try {
                Files.write(temp, (token + describeLockOwner()).getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW);
            } catch (IOException e) {
                try {
                    Files.deleteIfExists(temp);
                } catch (Exception ignore) {
                    // Best effort cleanup of our own unused candidate file.
                }
                LogUtil.warn(ProcessUpdateLockManager.class.getName(), "Failed to claim process update lock " + path + ": " + e.getMessage());
                return false;
            }

            try {
                try {
                    Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    // Every reader and writer of the main lock is serialized by ticketLock, so a
                    // same-directory replacement remains safe even on a provider that cannot
                    // expose the stronger ATOMIC_MOVE option.
                    Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException e) {
                try {
                    Files.deleteIfExists(temp);
                } catch (Exception ignore) {
                    // Best effort cleanup of our own unused candidate file.
                }
                LogUtil.warn(ProcessUpdateLockManager.class.getName(), "Failed to claim process update lock " + path + ": " + e.getMessage());
                return false;
            }

            processUpdateLockOwners.put(pathKey, token);
            return true;
        } finally {
            ticketLock.close();
        }
    }

    /**
     * The second line of a lock file, recording which process holds it and where its process id was
     * issued, so that a restart can tell a lock its own previous run left behind from a live one. See
     * {@link #clearAbandonedProcessUpdateLocks()}.
     *
     * @return the line with its leading line break, or nothing when this process cannot describe
     *      itself, e.g. under a security manager. The lock then simply waits out its expiry.
     */
    private String describeLockOwner() {
        try {
            ProcessHandle current = ProcessHandle.current();
            long startTime = current.info().startInstant().map(Instant::toEpochMilli).orElse(-1L);
            String context = processContextSupplier.get();
            if (context == null) {
                context = "";
            }
            return "\n" + nodeIdSupplier.get() + PROCESS_UPDATE_LOCK_OWNER_SEPARATOR + context + PROCESS_UPDATE_LOCK_OWNER_SEPARATOR + current.pid() + PROCESS_UPDATE_LOCK_OWNER_SEPARATOR + startTime;
        } catch (Exception e) {
            LogUtil.debug(ProcessUpdateLockManager.class.getName(), "Unable to record this process as the owner of a process update lock: " + e.getMessage());
            return "";
        }
    }

    /**
     * Builds the ticket file path used to arbitrate a single lock file's claim attempts.
     * @param path the lock file path
     * @return the corresponding ticket file path
     */
    private Path processUpdateLockTicketPath(Path path) {
        return path.resolveSibling(path.getFileName().toString() + PROCESS_UPDATE_LOCK_TICKET_SUFFIX);
    }

    /**
     * Acquires the exclusive operating-system lock that serializes access to one main lock file.
     * <p>
     * The mutex file itself is persistent and is never deleted as part of arbitration. Only its
     * OS-level file lock conveys ownership, so there is no stale pathname generation to inspect or
     * delete. A process pause keeps the mutex held; a process crash closes the channel and the
     * operating system releases it automatically.
     * </p>
     * @param ticket the ticket file path
     * @return a handle that holds the file lock until closed; null if it could not be acquired
     */
    private ProcessUpdateLockTicket acquireProcessUpdateLockTicket(Path ticket) {
        FileChannel channel = null;
        try {
            channel = FileChannel.open(ticket, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock lock = channel.tryLock();
            if (lock == null) {
                channel.close();
                return null;
            }
            return new ProcessUpdateLockTicket(channel, lock);
        } catch (OverlappingFileLockException e) {
            try {
                if (channel != null) {
                    channel.close();
                }
            } catch (IOException ignore) {
                // Best effort cleanup of a channel that did not acquire the mutex.
            }
            return null;
        } catch (IOException e) {
            try {
                if (channel != null) {
                    channel.close();
                }
            } catch (IOException ignore) {
                // Best effort cleanup of a channel that did not acquire the mutex.
            }
            LogUtil.warn(ProcessUpdateLockManager.class.getName(), "Failed to acquire process update lock mutex " + ticket + ": " + e.getMessage());
            return null;
        }
    }

    private static final class ProcessUpdateLockTicket implements AutoCloseable {
        private final FileChannel channel;
        private final FileLock lock;

        private ProcessUpdateLockTicket(FileChannel channel, FileLock lock) {
            this.channel = channel;
            this.lock = lock;
        }

        @Override
        public void close() {
            try {
                lock.release();
            } catch (IOException ignore) {
                // Closing the channel below also releases any lock still associated with it.
            }
            try {
                channel.close();
            } catch (IOException ignore) {
                // Best effort; the operating system also releases it when the process exits.
            }
        }
    }

    /**
     * Reads the owner token currently stored in a lock file, if any: its first line.
     * <p>
     * Only a missing file is reported as {@code null} (i.e. "no owner"). Any other read failure
     * is a transient/unknown condition, not evidence that another node has taken over — it is
     * thrown so callers can leave ownership state untouched rather than mistakenly concluding
     * they no longer own the lock.
     * </p>
     * @param path the lock file path
     * @return the owner token, or null if the file does not exist
     * @throws IOException if the file exists but could not be read
     */
    private String readLockOwnerToken(Path path) throws IOException {
        try {
            String content = new String(Files.readAllBytes(path), StandardCharsets.UTF_8).trim();
            int lineEnd = content.indexOf('\n');
            return (lineEnd < 0) ? content : content.substring(0, lineEnd).trim();
        } catch (NoSuchFileException e) {
            return null;
        }
    }

    /**
     * Record what a process migration is about to do, so a server killed mid-migration can pick
     * it up again on startup.
     * <p>
     * Written before the migration starts and removed once it finishes, so the presence of a
     * sidecar means "a migration was started and did not finish". Best effort: if it cannot be
     * written the migration still runs, it just will not be resumed automatically.
     * </p>
     *
     * @param appDef the app definition whose migration this describes
     * @param fromVersion the package version the instances are migrating off
     * @param intent the serialised intent
     */
    public void writeProcessMigrationIntent(AppDefinition appDef, String fromVersion, String intent) {
        writeProcessMigrationIntentAt(processMigrationIntentPath(appDef, fromVersion), intent);
    }

    /**
     * Record a migration intent at an exact path.
     * <p>
     * Used when the caller already holds the sidecar's path, such as a recovery pass rewriting the
     * attempt count on an intent it read from a directory listing. Writing back to that exact
     * path, rather than rebuilding one from the app definition and versions, guarantees the
     * rewrite replaces the file that was read instead of creating a second one beside it.
     * </p>
     *
     * @param path the sidecar path to write
     * @param intent the serialised intent
     */
    public void writeProcessMigrationIntentAt(Path path, String intent) {
        //a unique staging name, matching claimProcessUpdateLock's ".claim-<token>": a fixed name
        //lets two concurrent writers truncate each other's content. A crash between the write and
        //the move leaves the staging file behind; it is never read as an intent
        Path temp = path.resolveSibling(path.getFileName().toString() + ".tmp-" + UuidGenerator.getInstance().getUuid());
        boolean published = false;
        try {
            Files.createDirectories(path.getParent());

            //write then move, so a crash midway cannot leave a half-written intent to be parsed
            Files.write(temp, intent.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            try {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
            published = true;
        } catch (Exception e) {
            LogUtil.warn(ProcessUpdateLockManager.class.getName(), "Unable to record the process migration intent " + path + ". An interrupted migration will not resume by itself: " + e.getMessage());
        } finally {
            if (!published) {
                try {
                    Files.deleteIfExists(temp);
                } catch (Exception ignore) {
                    // Best effort cleanup of our own unused staging file.
                }
            }
        }
    }

    /**
     * Remove the migration intent sidecar, marking the migration as finished.
     *
     * @param appDef the app definition whose migration has finished
     * @param fromVersion the package version the instances were migrating off
     */
    public void deleteProcessMigrationIntent(AppDefinition appDef, String fromVersion) {
        deleteProcessMigrationIntent(processMigrationIntentPath(appDef, fromVersion));
    }

    /**
     * Remove a migration intent sidecar by path, for a recovery pass that already holds one.
     *
     * @param intentPath the sidecar path
     */
    public void deleteProcessMigrationIntent(Path intentPath) {
        try {
            Files.deleteIfExists(intentPath);
        } catch (Exception e) {
            LogUtil.warn(ProcessUpdateLockManager.class.getName(), "Unable to clear the process migration intent " + intentPath + ": " + e.getMessage());
        }
    }

    /**
     * Set a migration intent aside so recovery no longer picks it up, but keep it for an operator
     * to inspect: it is renamed to {@code <name>.failed}, which {@link #listProcessMigrationIntents()}
     * does not match, and renaming it back has it retried on the next startup. When it cannot be
     * renamed it is deleted instead, so it is not retried forever.
     *
     * @param intentPath the sidecar path
     * @return the path it was renamed to, or null when it was deleted instead
     */
    public Path markProcessMigrationIntentFailed(Path intentPath) {
        Path failedPath = intentPath.resolveSibling(intentPath.getFileName().toString() + PROCESS_MIGRATION_INTENT_FAILED_SUFFIX);
        try {
            Files.move(intentPath, failedPath, StandardCopyOption.REPLACE_EXISTING);
            return failedPath;
        } catch (Exception e) {
            LogUtil.warn(ProcessUpdateLockManager.class.getName(), "Unable to set aside the process migration intent " + intentPath + ", so it is removed instead: " + e.getMessage());
            deleteProcessMigrationIntent(intentPath);
            return null;
        }
    }

    /**
     * List the migration intent sidecars left in the current profile's migration directory. A
     * non-empty result means a migration was started and never finished, normally because the
     * server was stopped while it was running.
     *
     * @return the sidecar paths, empty when there is nothing to resume
     */
    public Collection<Path> listProcessMigrationIntents() {
        return listProcessMigrationFiles("*" + PROCESS_MIGRATION_INTENT_SUFFIX);
    }

    /**
     * List files in the current profile's migration directory.
     *
     * @param glob the file names to match
     * @return the matching files, empty when there are none or the directory cannot be read
     */
    private Collection<Path> listProcessMigrationFiles(String glob) {
        Collection<Path> files = new ArrayList<Path>();

        Path directory;
        try {
            directory = baseDirectorySupplier.get().resolve(PROCESS_MIGRATION_PATH);
        } catch (Exception e) {
            //no base directory resolvable yet, e.g. before the datasource is configured
            return files;
        }

        if (!Files.isDirectory(directory)) {
            return files;
        }

        DirectoryStream<Path> stream = null;
        try {
            stream = Files.newDirectoryStream(directory, glob);
            for (Path path : stream) {
                if (Files.isRegularFile(path)) {
                    files.add(path);
                }
            }
        } catch (Exception e) {
            LogUtil.warn(ProcessUpdateLockManager.class.getName(), "Unable to list " + glob + " in " + directory + ": " + e.getMessage());
        } finally {
            if (stream != null) {
                try {
                    stream.close();
                } catch (IOException e) {
                    // ignore
                }
            }
        }

        return files;
    }

    /**
     * Read a migration intent sidecar.
     *
     * @param intentPath the sidecar path
     * @return its content, or null when it cannot be read
     */
    public String readProcessMigrationIntent(Path intentPath) {
        try {
            return new String(Files.readAllBytes(intentPath), StandardCharsets.UTF_8);
        } catch (Exception e) {
            LogUtil.warn(ProcessUpdateLockManager.class.getName(), "Unable to read the process migration intent " + intentPath + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * Builds the migration intent sidecar path, alongside the app version's lock file and, like it,
     * profile-specific.
     * <p>
     * The package version being migrated off is part of the name, not just the app id and app
     * version. What a sidecar describes is one (fromVersion -&gt; toVersion) package migration, and
     * several of those can be outstanding for the same app version at once: an interrupted 3-&gt;4
     * migration is still waiting to be resumed when an administrator saves the design again and
     * starts 4-&gt;5. Keyed only by app version, the second save would overwrite the first's sidecar
     * and the instances still on version 3 would be referenced by nothing.
     * </p>
     *
     * @param appDef the app definition whose intent path to build
     * @param fromVersion the package version the instances are migrating off
     * @return the sidecar path
     */
    private Path processMigrationIntentPath(AppDefinition appDef, String fromVersion) {
        String key = SecurityUtil.normalizedFileName(appDef.getAppId() + "_" + appDef.getVersion().toString() + "_" + fromVersion + PROCESS_MIGRATION_INTENT_SUFFIX);
        return baseDirectorySupplier.get().resolve(PROCESS_MIGRATION_PATH).resolve(key);
    }

    /**
     * How long a lock may go untouched before another node may reclaim it as abandoned.
     * <p>
     * Exposed so that whatever heartbeats a long-running operation can derive its interval from
     * this value rather than carry an independent constant that could drift past it.
     * </p>
     *
     * @return the expiry window in milliseconds
     */
    public static long getProcessUpdateLockExpiryMs() {
        return PROCESS_UPDATE_LOCK_EXPIRY_MS;
    }

    /**
     * @param timeMillis
     * @return true when that time is before this JVM started, so nothing running in it now can
     *      have been doing whatever happened then
     */
    public boolean isBeforeThisJvmStarted(long timeMillis) {
        return timeMillis < JVM_START_TIME;
    }

    /**
     * This node's identity, as recorded in lock files and migration intents.
     * <p>
     * The wflow.name system property when set, otherwise this host's name. Unset, wflow.name is
     * the same empty string on every node, which would make every node take every other node's
     * locks for its own.
     * </p>
     *
     * @return this node's identity, or an empty string when none can be determined
     */
    public String getNodeId() {
        return nodeIdSupplier.get();
    }

    private static String currentNodeId() {
        String serverName = ServerUtil.getServerName();
        if (serverName != null && !serverName.isEmpty()) {
            return serverName;
        }
        String hostName = localHostName;
        if (hostName == null) {
            try {
                hostName = InetAddress.getLocalHost().getHostName();
            } catch (Exception e) {
                hostName = "";
            }
            localHostName = hostName;
        }
        return hostName;
    }

    /**
     * Where this JVM's process ids are issued: the boot of its kernel and its PID namespace. A process
     * id recorded in a lock can only be looked up by a JVM in the same place: before a reboot, in
     * another container or on another host, the same number names a different process or none.
     * <p>
     * Read once per JVM. Never throws.
     * </p>
     *
     * @return "&lt;boot id&gt;/&lt;pid namespace&gt;", a part left empty when it cannot be read, or an
     *      empty string when neither can (not Linux, or the files cannot be read)
     */
    static String currentProcessContext() {
        String context = localProcessContext;
        if (context == null) {
            String bootId = "";
            String pidNamespace = "";
            try {
                bootId = new String(Files.readAllBytes(Paths.get("/proc/sys/kernel/random/boot_id")), StandardCharsets.UTF_8).trim();
            } catch (Exception e) {
                //not Linux, or not readable
            }
            try {
                pidNamespace = Files.readSymbolicLink(Paths.get("/proc/self/ns/pid")).toString().trim();
            } catch (Exception e) {
                //not Linux, or not readable
            }
            context = (bootId.isEmpty() && pidNamespace.isEmpty()) ? "" : bootId + "/" + pidNamespace;
            context = context.replace(PROCESS_UPDATE_LOCK_OWNER_SEPARATOR, " ").replace("\n", " ");
            localProcessContext = context;
        }
        return context;
    }

    /**
     * @return true when this node's identity is a name it was given (wflow.name), rather than its
     *      host name, which containers and cloned machines can share
     */
    private static boolean isNodeNameConfigured() {
        String serverName = ServerUtil.getServerName();
        return serverName != null && !serverName.isEmpty();
    }

    /**
     * Whether the process that wrote a lock's owner line is still running.
     *
     * @param pid the process id recorded in the lock
     * @param startTime the process start time recorded in the lock, in epoch milliseconds, or
     *      a negative value when it could not be determined
     * @return false only when that process is known to be gone. A different start time means a
     *      later process has reused the id, as a restarted container commonly does. Anything that
     *      cannot be determined counts as alive, which only costs waiting out the expiry.
     */
    static boolean isProcessAlive(Long pid, Long startTime) {
        try {
            Optional<ProcessHandle> process = ProcessHandle.of(pid);
            if (!process.isPresent() || !process.get().isAlive()) {
                return false;
            }
            Optional<Instant> started = process.get().info().startInstant();
            if (!started.isPresent() || startTime < 0) {
                return true;
            }
            return Math.abs(started.get().toEpochMilli() - startTime) <= PROCESS_START_TIME_TOLERANCE_MS;
        } catch (Exception e) {
            return true;
        }
    }

    /**
     * Clear the process update locks in the current profile's migration directory that a previous
     * run of this node left behind, instead of waiting out the full expiry window.
     * <p>
     * Without this, a server killed during a save or a migration restarts into its own still-fresh
     * lock: nothing can claim it, an interrupted migration cannot resume, and every process design
     * save for that app is refused until the expiry elapses. A kill during a save can leave such a
     * lock with no migration intent beside it, so this looks at the locks themselves.
     * </p>
     *
     * @return how many locks were cleared
     */
    public int clearAbandonedProcessUpdateLocks() {
        int cleared = 0;
        for (Path path : listProcessMigrationFiles("*.lock")) {
            if (clearAbandonedProcessUpdateLock(path)) {
                cleared++;
            }
        }
        return cleared;
    }

    /**
     * Clear one process update lock if it was left behind by a previous run of this node.
     * <p>
     * Every condition must hold before anything is deleted, because deleting a lock another
     * migration is actively holding would let two migrations run over the same app at once:
     * </p>
     * <ul>
     * <li>this JVM is not recorded as owning it;</li>
     * <li>it was last touched before this JVM started, so this JVM instance cannot have written it;</li>
     * <li>its owner line names this node, so a cluster peer's lock is never touched. A peer's lock,
     * and one written before locks recorded an owner in this form, is left to the ordinary staleness
     * expiry; and</li>
     * <li>either its owner line was written in this JVM's own boot and PID namespace, where the process
     * id it names can be looked up, and that process is gone, so a second server on this host sharing
     * this node's name keeps its lock; or it was written elsewhere (before a reboot, in another
     * container or on another host) and this node's name is one it was given (wflow.name), which says
     * that the name is this node's alone. A host name can be shared by containers and cloned machines,
     * so without a given name such a lock waits for its expiry.</li>
     * </ul>
     *
     * @param path the lock file path
     * @return true if the lock was actually cleared
     */
    private boolean clearAbandonedProcessUpdateLock(Path path) {
        //gone since it was listed. As in hasProcessUpdate, its mutex is left alone, so that a save
        //claiming the lock afresh right now is not refused for finding the mutex taken
        if (!Files.exists(path)) {
            return false;
        }

        ProcessUpdateLockTicket ticketLock = acquireProcessUpdateLockTicket(processUpdateLockTicketPath(path));
        if (ticketLock == null) {
            //someone is claiming, releasing or clearing it right now; leave it to them
            return false;
        }
        try {
            //a lock this JVM is recorded as owning belongs to a live operation, never an abandoned one
            if (processUpdateLockOwners.containsKey(path.toString()) || !Files.exists(path)) {
                return false;
            }

            if (Files.getLastModifiedTime(path).toMillis() >= JVM_START_TIME) {
                //written since this JVM started, so it is a live lock rather than a leftover
                return false;
            }

            if (!isOwnedByDeadProcessOfThisNode(path)) {
                return false;
            }

            Files.deleteIfExists(path);
            LogUtil.info(ProcessUpdateLockManager.class.getName(), "Cleared the process update lock " + path.getFileName() + " left behind by a server process of this node that is no longer running.");
            return true;
        } catch (IOException e) {
            LogUtil.warn(ProcessUpdateLockManager.class.getName(), "Failed to clear the abandoned process update lock " + path + ": " + e.getMessage());
            return false;
        } finally {
            ticketLock.close();
        }
    }

    /**
     * @param path the lock file path
     * @return true when the lock's owner line names this node and a process that is gone, judged as
     *      {@link #clearAbandonedProcessUpdateLock(Path)} describes; false when it names anything
     *      else, or records no owner or an unreadable one
     */
    private boolean isOwnedByDeadProcessOfThisNode(Path path) throws IOException {
        String[] lines = new String(Files.readAllBytes(path), StandardCharsets.UTF_8).split("\n");
        if (lines.length < 2) {
            return false;
        }

        String[] owner = lines[1].split(PROCESS_UPDATE_LOCK_OWNER_SEPARATOR, -1);
        String nodeId = nodeIdSupplier.get();
        if (owner.length != 4 || nodeId == null || nodeId.isEmpty() || !nodeId.equals(owner[0])) {
            return false;
        }

        long pid;
        long startTime;
        try {
            pid = Long.parseLong(owner[2].trim());
            startTime = Long.parseLong(owner[3].trim());
        } catch (NumberFormatException e) {
            return false;
        }

        String context = processContextSupplier.get();
        if (context == null) {
            context = "";
        }
        if (!context.equals(owner[1])) {
            //issued where this JVM cannot look a process id up: before a reboot, in another container, or on another
            //host. Only a name the operator gave this node says that such a lock is this node's own earlier run.
            return nodeNameConfigured.getAsBoolean();
        }
        return !processAliveCheck.test(pid, startTime);
    }
}
