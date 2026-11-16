package org.joget.workflow.shark.model;

public class SharkActivity {
    private String activityId;
    private String activityName;
    private String activityDefId;
    private Long activated;
    private String processDefId;
    private String processId;
    private String resourceId;
    private String performer;
    /**
     * When the activity last changed state, in epoch millis. Used to tell an activity that has been
     * sitting open long enough to be a recovery candidate from one that has only just started.
     *
     * <p>Deliberately a {@code Long} and not a primitive: {@code SHKActivities.LastStateTime} is NOT NULL
     * on MySQL and PostgreSQL but NULLABLE on Oracle and MSSQL, so a null is a value callers have to
     * handle. Anything comparing it must treat null as "age unknown", never as "too recent" - see
     * {@link org.joget.workflow.model.dao.WorkflowAssignmentDao#getRecoverableStuckTools(long)}.
     */
    private Long lastStateTime;

    private SharkActivityState state;

    public String getActivityId() {
        return activityId;
    }

    public void setActivityId(String activityId) {
        this.activityId = activityId;
    }

    public String getActivityName() {
        return activityName;
    }

    public void setActivityName(String activityName) {
        this.activityName = activityName;
    }

    public String getActivityDefId() {
        return activityDefId;
    }

    public void setActivityDefId(String activityDefId) {
        this.activityDefId = activityDefId;
    }

    public SharkActivityState getState() {
        return state;
    }

    public void setState(SharkActivityState state) {
        this.state = state;
    }

    public Long getActivated() {
        return activated;
    }

    public void setActivated(Long activated) {
        this.activated = activated;
    }

    public String getProcessDefId() {
        return processDefId;
    }

    public void setProcessDefId(String processDefId) {
        this.processDefId = processDefId;
    }

    public String getProcessId() {
        return processId;
    }

    public void setProcessId(String processId) {
        this.processId = processId;
    }
    
    public String getResourceId() {
        return resourceId;
    }

    public void setResourceId(String resourceId) {
        this.resourceId = resourceId;
    }

    public String getPerformer() {
        return performer;
    }

    public void setPerformer(String performer) {
        this.performer = performer;
    }

    public Long getLastStateTime() {
        return lastStateTime;
    }

    public void setLastStateTime(Long lastStateTime) {
        this.lastStateTime = lastStateTime;
    }

}
