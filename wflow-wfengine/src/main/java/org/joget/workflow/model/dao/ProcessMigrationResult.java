package org.joget.workflow.model.dao;

/**
 * Outcome of migrating a single process instance to a new process version.
 * <p>
 * The caller aborts an instance only for an {@link #isAbortable() abortable} outcome, which
 * describes a permanent condition: the instance has no counterpart in the new version. Every
 * other outcome leaves the instance where it is. {@link #ERROR} in particular is transient, for
 * example a server shutdown closing the Hibernate session under the migration thread, so the
 * instance stays on its current version for a later migration to retry; aborting it would
 * destroy a healthy instance.
 * </p>
 */
public enum ProcessMigrationResult {

    /**
     * The instance now runs on the new process version, or was already on it.
     */
    MIGRATED,

    /**
     * The instance is no longer in a running state; it completed or was aborted between the
     * time the migration work list was queried and the time this instance was reached. There
     * is nothing to migrate and nothing to abort. Its completion bookkeeping belongs to whatever
     * closed it, never to the migration.
     */
    NOT_RUNNING,

    /**
     * The instance has a running activity that does not exist, or changed type, in the new
     * process version. The instance cannot be carried over.
     */
    MISSING_ACTIVITY,

    /**
     * The new package version has no definition for this instance's process, i.e. the process
     * was deleted or renamed in the new version. Permanent, not transient: a closed session
     * raises an exception rather than returning an empty definition list.
     */
    MISSING_PROCESS_DEFINITION,

    /**
     * Migration could not be evaluated or completed because of an error, such as the Hibernate
     * session being closed by a server shutdown, a deadlock, or the process definitions not being
     * readable. The instance must not be aborted. Its rows are either untouched or partly written in
     * a form the next migration attempt picks up and completes, because its process row, which that
     * attempt selects instances by, is always written last. That covers the rows only: the engine's
     * own step after the process row, which adds the new version's workflow variables and re-creates
     * deadlines, is not repeated by a later attempt, so an interruption inside it can leave the
     * instance on the new version without them.
     */
    ERROR;

    /**
     * Whether this outcome means the instance genuinely cannot exist in the new process
     * version and should therefore be aborted by the caller.
     *
     * @return true only for permanently unmigratable outcomes
     */
    public boolean isAbortable() {
        return this == MISSING_ACTIVITY || this == MISSING_PROCESS_DEFINITION;
    }
}
