package org.joget.workflow.shark;

import java.util.Collection;
import org.joget.workflow.model.WorkflowActivity;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.shark.migrate.model.MigrateActivity;
import org.joget.workflow.shark.migrate.model.MigrateProcess;

/**
 * Extension of WorkflowManager with Shark engine specific methods.
 */
public interface SharkWorkflowManager extends WorkflowManager {

    /**
     * Internal method used to updates workflow variable and deadline of migrated process instance
     * @param process
     * @param acts
     */
    public void internalUpdateMigratedProcess(MigrateProcess process, Collection<MigrateActivity> acts);

    /**
     * Internal method used by process instance migration to read the activity definitions of a
     * process definition. Unlike {@link #getProcessActivityDefinitionList(String)}, a failure is
     * thrown instead of being returned as an empty or partial list, so the migration can tell an
     * activity that is not in the definition from a definition that could not be read.
     * @param processDefId
     * @return the activity definitions
     * @throws Exception when the definition cannot be read
     */
    public Collection<WorkflowActivity> internalGetProcessActivityDefinitionList(String processDefId) throws Exception;
    
}
