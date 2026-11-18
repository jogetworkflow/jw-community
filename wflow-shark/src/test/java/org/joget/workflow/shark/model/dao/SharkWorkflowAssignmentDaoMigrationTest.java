package org.joget.workflow.shark.model.dao;

import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.Transaction;
import org.hibernate.cfg.Configuration;
import org.joget.commons.cache.InMemoryCacheManager;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.LogInfoHelperImpl;
import org.joget.commons.util.SecurityUtil;
import org.joget.workflow.model.WorkflowActivity;
import org.joget.workflow.model.dao.ProcessMigrationResult;
import org.joget.workflow.shark.SharkWorkflowManager;
import org.joget.workflow.shark.migrate.model.MigrateActivity;
import org.joget.workflow.shark.migrate.model.MigrateAssignment;
import org.joget.workflow.shark.migrate.model.MigrateProcess;
import org.joget.workflow.shark.migrate.model.MigrateProcessDefinition;
import org.joget.workflow.util.WorkflowUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.context.support.StaticApplicationContext;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Covers how a single instance's migration outcome is classified, and what that outcome leaves
 * behind in the database.
 *
 * The caller aborts an instance only for an abortable outcome, so each situation has to be told
 * apart: an instance that genuinely cannot exist in the new version, one that closed on its own,
 * and an error such as a server shutdown closing the Hibernate session, which must never be
 * mistaken for either and must leave nothing behind that the next attempt cannot complete.
 *
 * This module has JUnit but no Mockito, so collaborators are stubbed by hand: the DAO by subclassing
 * and overriding its protected find/count seams and the targeted-column write seams
 * (updateActivityProcessDefId, updateAssignmentProcessDefId, updateProcessDefinition,
 * readProcessNameAndState), which keeps findSession() out of play, and the workflow manager it
 * looks up through WorkflowUtil by a dynamic proxy installed in a StaticApplicationContext. The
 * stubbed rows change only when a write succeeds, as they do in production, where each DAO write
 * commits on its own; that is what the interruption tests rely on. The real-database tests run
 * the HQL against an in-memory H2 database. AbstractSpringDao routes every query through the
 * configured query cache, looked up from the Spring context; outside the server there is none, so
 * a pass-through one is installed for every test.
 */
public class SharkWorkflowAssignmentDaoMigrationTest {

    private static final String TO_VERSION = "2";
    private static final long RUNNING = 1000001L;
    private static final long PROCESS_RUNNING = 1000000L;
    private static final long PROCESS_COMPLETED = 1000006L;
    private static final long COMPLETED = 1000007L;

    private ApplicationContext previousContext;
    private StaticApplicationContext context;
    private ApplicationContext previousSecurityContext;
    private StaticApplicationContext cacheContext;

    /** activity definitions per process definition name, served by the workflow manager stub */
    private final Map<String, Collection<WorkflowActivity>> activityDefinitions = new HashMap<String, Collection<WorkflowActivity>>();

    /** process ids passed to internalUpdateMigratedProcess, in order */
    private final List<String> internallyUpdated = new ArrayList<String>();

    /** a process definition whose activity definitions the workflow manager stub cannot read */
    private String unreadableDefinition;

    /** runs once, inside the workflow manager stub's read of this process definition's activities */
    private String definitionReadHookFor;
    private Runnable definitionReadHook;

    @BeforeEach
    public void setUp() throws Exception {
        previousContext = WorkflowUtil.getApplicationContext();
        context = new StaticApplicationContext();
        context.getBeanFactory().registerSingleton("workflowManager", workflowManagerStub());
        context.refresh();
        new WorkflowUtil().setApplicationContext(context);

        previousSecurityContext = SecurityUtil.getApplicationContext();
        cacheContext = passThroughQueryCache();
        new SecurityUtil().setApplicationContext(cacheContext);
    }

    @AfterEach
    public void tearDown() throws Exception {
        // the application contexts are statics shared by every test in this fork
        new WorkflowUtil().setApplicationContext(previousContext);
        context.close();
        new SecurityUtil().setApplicationContext(previousSecurityContext);
        cacheContext.close();
    }

    // ------------------------------------------------------------------ fixtures

    /**
     * Stubs the DAO's own database access. Rows are keyed by entity and by the first query
     * parameter, which is always the process id or the definition name in the queries the method
     * under test makes.
     *
     * Note the ArrayList return type for MigrateProcess and MigrateProcessDefinition: the method
     * under test casts those results to ArrayList, so handing back some other Collection would raise
     * a ClassCastException and be reported as ERROR -- which would make tests pass for the wrong
     * reason.
     *
     * find hands out copies, and the write seams change only the stored row's own columns, so a
     * stored row changes only when a write succeeds, and only in the column written. A whole-entity
     * saveOrUpdate fails the test: the migration must never write a loaded row back.
     */
    static class StubDao extends SharkWorkflowAssignmentDaoImpl {

        final Map<String, MigrateProcess> processes = new HashMap<String, MigrateProcess>();
        final Map<String, MigrateProcessDefinition> definitions = new HashMap<String, MigrateProcessDefinition>();
        final Map<String, List<MigrateActivity>> activities = new HashMap<String, List<MigrateActivity>>();
        final Map<String, List<MigrateAssignment>> assignments = new HashMap<String, List<MigrateAssignment>>();

        /** entity:id of every row written, in order */
        final List<String> writes = new ArrayList<String>();

        RuntimeException findFailure;
        String findFailureForId;
        String writeFailureForEntity;
        /** fail the write with this index (0 based, counting successful writes), or -1 */
        int failAtWrite = -1;

        Long countResult = 0L;
        RuntimeException countFailure;
        String lastCountCondition;
        Object[] lastCountParams;

        @Override
        protected Collection find(String entityName, String condition, Object[] params, String sort, Boolean desc, Integer start, Integer rows) {
            String key = (params != null && params.length > 0) ? String.valueOf(params[0]) : null;
            if (findFailure != null && (findFailureForId == null || findFailureForId.equals(key))) {
                throw findFailure;
            }

            if ("MigrateProcess".equals(entityName)) {
                ArrayList<MigrateProcess> result = new ArrayList<MigrateProcess>();
                if (processes.containsKey(key)) {
                    result.add(copy(processes.get(key)));
                }
                return result;
            }
            if ("MigrateProcessDefinition".equals(entityName)) {
                ArrayList<MigrateProcessDefinition> result = new ArrayList<MigrateProcessDefinition>();
                if (definitions.containsKey(key)) {
                    result.add(definitions.get(key));
                }
                return result;
            }
            if ("MigrateActivity".equals(entityName)) {
                List<MigrateActivity> all = activities.containsKey(key) ? activities.get(key) : Collections.<MigrateActivity>emptyList();
                ArrayList<MigrateActivity> result = new ArrayList<MigrateActivity>();
                for (MigrateActivity a : all) {
                    // the running-activity query filters on state; the "all activities" one does not
                    if (!condition.contains("e.state in") || a.getState() == RUNNING) {
                        result.add(copy(a));
                    }
                }
                return result;
            }
            if ("MigrateAssignment".equals(entityName)) {
                ArrayList<MigrateAssignment> result = new ArrayList<MigrateAssignment>();
                for (MigrateAssignment a : assignments.containsKey(key) ? assignments.get(key) : Collections.<MigrateAssignment>emptyList()) {
                    result.add(copy(a));
                }
                return result;
            }
            return new ArrayList<Object>();
        }

        @Override
        protected void saveOrUpdate(String entityName, Object obj) {
            // an Error, not an Exception: the method under test catches Exception into ERROR
            throw new AssertionError("whole-entity write of " + entityName + ":" + idOf(obj));
        }

        /** a write that fails here is reported as the database would: an exception, nothing written */
        private void beforeWrite(String entityName) {
            if (entityName.equals(writeFailureForEntity) || writes.size() == failAtWrite) {
                throw new IllegalStateException("Lock wait timeout exceeded; try restarting transaction");
            }
        }

        @Override
        protected int updateActivityProcessDefId(String activityId, String processDefId) {
            beforeWrite("MigrateActivity");
            for (List<MigrateActivity> list : activities.values()) {
                for (MigrateActivity a : list) {
                    if (a.getId().equals(activityId)) {
                        a.setProcessDefId(processDefId);
                        writes.add("MigrateActivity:" + activityId);
                        return 1;
                    }
                }
            }
            return 0;
        }

        @Override
        protected int updateAssignmentProcessDefId(Long assignmentOid, String processDefId) {
            beforeWrite("MigrateAssignment");
            for (List<MigrateAssignment> list : assignments.values()) {
                for (MigrateAssignment a : list) {
                    if (a.getOid().equals(assignmentOid)) {
                        a.setProcessDefId(processDefId);
                        writes.add("MigrateAssignment:" + assignmentOid);
                        return 1;
                    }
                }
            }
            return 0;
        }

        @Override
        protected int updateProcessDefinition(String processId, String fromProcessDefId, String toProcessDefId, Long definitionOid) {
            beforeWrite("MigrateProcess");
            MigrateProcess row = processes.get(processId);
            if (row == null || !row.getName().equals(fromProcessDefId) || !isOpen(row.getState())) {
                return 0;
            }
            row.setName(toProcessDefId);
            row.setProcessDefinition(definitionOid);
            writes.add("MigrateProcess:" + processId);
            return 1;
        }

        @Override
        protected Object[] readProcessNameAndState(String processId) {
            MigrateProcess row = processes.get(processId);
            return (row == null) ? null : new Object[]{row.getName(), row.getState()};
        }

        private static boolean isOpen(Long state) {
            return state == 1000000L || state == 1000002L || state == 1000004L;
        }

        private static MigrateProcess copy(MigrateProcess source) {
            MigrateProcess copy = new MigrateProcess();
            copy.setId(source.getId());
            copy.setName(source.getName());
            copy.setState(source.getState());
            copy.setOid(source.getOid());
            copy.setProcessDefinition(source.getProcessDefinition());
            return copy;
        }

        private static MigrateActivity copy(MigrateActivity source) {
            MigrateActivity copy = new MigrateActivity();
            copy.setId(source.getId());
            copy.setProcessId(source.getProcessId());
            copy.setProcessDefId(source.getProcessDefId());
            copy.setDefId(source.getDefId());
            copy.setPerformer(source.getPerformer());
            copy.setState(source.getState());
            return copy;
        }

        private static MigrateAssignment copy(MigrateAssignment source) {
            MigrateAssignment copy = new MigrateAssignment();
            copy.setOid(source.getOid());
            copy.setProcessId(source.getProcessId());
            copy.setProcessDefId(source.getProcessDefId());
            return copy;
        }

        @Override
        protected Long count(String entityName, String condition, Object[] params) {
            lastCountCondition = condition;
            lastCountParams = params;
            if (countFailure != null) {
                throw countFailure;
            }
            return countResult;
        }

        private static String idOf(Object obj) {
            if (obj instanceof MigrateProcess) {
                return ((MigrateProcess) obj).getId();
            }
            if (obj instanceof MigrateActivity) {
                return ((MigrateActivity) obj).getId();
            }
            if (obj instanceof MigrateAssignment) {
                return String.valueOf(((MigrateAssignment) obj).getOid());
            }
            return String.valueOf(obj);
        }

        /** a running process on the given definition, with one running activity */
        StubDao running(String processId, String processDefName, String activityDefId, String performer) {
            MigrateProcess process = new MigrateProcess();
            process.setId(processId);
            process.setName(processDefName);
            process.setState(1000000L);
            process.setOid(1L);
            processes.put(processId, process);

            MigrateActivity activity = new MigrateActivity();
            activity.setId(processId + "-" + activityDefId);
            activity.setProcessId(processId);
            activity.setProcessDefId(processDefName);
            activity.setDefId(activityDefId);
            activity.setPerformer(performer);
            activity.setState(RUNNING);
            activities.put(processId, new ArrayList<MigrateActivity>(Arrays.asList(activity)));

            MigrateAssignment assignment = new MigrateAssignment();
            assignment.setOid((long) processId.hashCode());
            assignment.setProcessId(processId);
            assignment.setProcessDefId(processDefName);
            assignments.put(processId, new ArrayList<MigrateAssignment>(Arrays.asList(assignment)));
            return this;
        }

        StubDao deployed(String processDefName) {
            definitions.put(processDefName, definition(processDefName, 99L));
            return this;
        }
    }

    static MigrateProcessDefinition definition(String name, long oid) {
        MigrateProcessDefinition definition = new MigrateProcessDefinition();
        definition.setName(name);
        definition.setOid(oid);
        return definition;
    }

    private void defineActivity(String processDefName, String activityDefId, String type) {
        WorkflowActivity activity = new WorkflowActivity();
        activity.setId(activityDefId);
        activity.setType(type);
        Collection<WorkflowActivity> list = activityDefinitions.get(processDefName);
        if (list == null) {
            list = new ArrayList<WorkflowActivity>();
            activityDefinitions.put(processDefName, list);
        }
        list.add(activity);
    }

    /** a process whose single step "approve" is a normal activity in both versions */
    private StubDao migratableProcess(String processId) {
        defineActivity("app#1#proc", "approve", WorkflowActivity.TYPE_NORMAL);
        defineActivity("app#2#proc", "approve", WorkflowActivity.TYPE_NORMAL);
        return new StubDao().running(processId, "app#1#proc", "approve", null).deployed("app#2#proc");
    }

    /** a parent parked on subflow step "sub" whose performer is child "c1" */
    private StubDao parentWithSubflowChild() {
        defineActivity("app#1#parent", "sub", WorkflowActivity.TYPE_SUBFLOW);
        defineActivity("app#2#parent", "sub", WorkflowActivity.TYPE_SUBFLOW);
        return new StubDao().running("p1", "app#1#parent", "sub", "c1").deployed("app#2#parent");
    }

    private Object workflowManagerStub() {
        return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{SharkWorkflowManager.class}, new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) throws Exception {
                String name = method.getName();
                if ("getProcessActivityDefinitionList".equals(name) || "internalGetProcessActivityDefinitionList".equals(name)) {
                    if (definitionReadHook != null && args[0].equals(definitionReadHookFor)) {
                        Runnable hook = definitionReadHook;
                        definitionReadHook = null;
                        hook.run();
                    }
                    if (args[0].equals(unreadableDefinition)) {
                        if ("internalGetProcessActivityDefinitionList".equals(name)) {
                            throw new IllegalStateException("Cannot get a connection, pool exhausted");
                        }
                        // what the production method returns when it fails
                        return new ArrayList<WorkflowActivity>();
                    }
                    Collection<WorkflowActivity> list = activityDefinitions.get((String) args[0]);
                    return (list != null) ? list : new ArrayList<WorkflowActivity>();
                }
                if ("internalUpdateMigratedProcess".equals(name)) {
                    internallyUpdated.add(((MigrateProcess) args[0]).getId());
                    return null;
                }
                if ("toString".equals(name)) {
                    return "WorkflowManagerStub";
                }
                if ("hashCode".equals(name)) {
                    return System.identityHashCode(proxy);
                }
                if ("equals".equals(name)) {
                    return proxy == args[0];
                }
                Class<?> type = method.getReturnType();
                if (type == boolean.class) {
                    return false;
                }
                if (type.isPrimitive() && type != void.class) {
                    return 0;
                }
                return null;
            }
        });
    }

    // ------------------------------------------------------------------ outcome classification

    /**
     * A closed session -- or any other infrastructure failure -- must
     * be reported as an error, never as an instance that cannot be migrated, because the caller is
     * entitled to abort the latter.
     */
    @Test
    public void testQueryFailureIsReportedAsError() throws Exception {
        StubDao dao = new StubDao();
        dao.findFailure = new IllegalStateException("Session is closed");

        ProcessMigrationResult result = dao.migrateProcessInstanceWithResult("p1", TO_VERSION);

        assertEquals(ProcessMigrationResult.ERROR, result);
        assertFalse(result.isAbortable(), "an error is never abortable");
    }

    /**
     * An instance that closed between the work list being queried and its turn coming round.
     * There is nothing to migrate and nothing to abort.
     */
    @Test
    public void testNoRunningProcessIsReportedAsNotRunning() throws Exception {
        ProcessMigrationResult result = new StubDao().migrateProcessInstanceWithResult("p1", TO_VERSION);

        assertEquals(ProcessMigrationResult.NOT_RUNNING, result);
        assertFalse(result.isAbortable());
    }

    /**
     * An instance already on the target version is migrated by definition and is not re-written.
     * This is what makes a resumed migration idempotent.
     */
    @Test
    public void testAlreadyOnTargetVersionIsReportedAsMigrated() throws Exception {
        StubDao dao = new StubDao().running("p1", "app#2#proc", "approve", null);

        assertEquals(ProcessMigrationResult.MIGRATED, dao.migrateProcessInstanceWithResult("p1", TO_VERSION));
        assertTrue(dao.writes.isEmpty());
    }

    /**
     * The process was deleted or renamed in the new package version: permanent, so abortable, and
     * deliberately not an error -- a closed session raises an exception instead of returning an
     * empty definition list.
     */
    @Test
    public void testMissingTargetDefinitionIsReportedAsMissingProcessDefinition() throws Exception {
        StubDao dao = new StubDao().running("p1", "app#1#proc", "approve", null);

        ProcessMigrationResult result = dao.migrateProcessInstanceWithResult("p1", TO_VERSION);

        assertEquals(ProcessMigrationResult.MISSING_PROCESS_DEFINITION, result);
        assertTrue(result.isAbortable());
        assertTrue(dao.writes.isEmpty());
    }

    /**
     * A running instance with no running activity has nothing to carry over.
     */
    @Test
    public void testNoRunningActivityIsReportedAsMissingActivity() throws Exception {
        StubDao dao = new StubDao().running("p1", "app#1#proc", "approve", null).deployed("app#2#proc");
        dao.activities.get("p1").get(0).setState(1000006L);

        assertEquals(ProcessMigrationResult.MISSING_ACTIVITY, dao.migrateProcessInstanceWithResult("p1", TO_VERSION));
    }

    /**
     * A missing process id is an error, not something to abort.
     */
    @Test
    public void testNullAndEmptyProcessIdAreErrors() throws Exception {
        StubDao dao = new StubDao();

        assertEquals(ProcessMigrationResult.ERROR, dao.migrateProcessInstanceWithResult(null, TO_VERSION));
        assertEquals(ProcessMigrationResult.ERROR, dao.migrateProcessInstanceWithResult("", TO_VERSION));
    }

    // ------------------------------------------------------------------ the write path

    /**
     * A migratable instance has its process, activity and assignment rows moved to the new version
     * and its runtime state migrated.
     */
    @Test
    public void testSuccessfulMigrationRewritesEveryRow() throws Exception {
        StubDao dao = migratableProcess("p1");

        assertEquals(ProcessMigrationResult.MIGRATED, dao.migrateProcessInstanceWithResult("p1", TO_VERSION));

        assertEquals("app#2#proc", dao.processes.get("p1").getName());
        assertEquals(Long.valueOf(99L), dao.processes.get("p1").getProcessDefinition());
        assertEquals("app#2#proc", dao.activities.get("p1").get(0).getProcessDefId());
        assertEquals("app#2#proc", dao.assignments.get("p1").get(0).getProcessDefId());
        assertTrue(dao.writes.contains("MigrateProcess:p1"));
        assertTrue(dao.writes.contains("MigrateActivity:p1-approve"));
        assertEquals(1, countPrefixed(dao.writes, "MigrateAssignment:"));
        assertEquals(Arrays.asList("p1"), internallyUpdated);
    }

    /**
     * A running step that does not exist in the new version strands the instance.
     */
    @Test
    public void testStepMissingInNewVersionIsMissingActivity() throws Exception {
        defineActivity("app#1#proc", "approve", WorkflowActivity.TYPE_NORMAL);
        defineActivity("app#2#proc", "review", WorkflowActivity.TYPE_NORMAL);
        StubDao dao = new StubDao().running("p1", "app#1#proc", "approve", null).deployed("app#2#proc");

        assertEquals(ProcessMigrationResult.MISSING_ACTIVITY, dao.migrateProcessInstanceWithResult("p1", TO_VERSION));
        assertTrue(dao.writes.isEmpty(), "nothing may be written for an unmigratable instance");
    }

    /**
     * A running step whose type changed in the new version cannot be carried over either.
     */
    @Test
    public void testStepTypeChangedIsMissingActivity() throws Exception {
        defineActivity("app#1#proc", "approve", WorkflowActivity.TYPE_NORMAL);
        defineActivity("app#2#proc", "approve", WorkflowActivity.TYPE_TOOL);
        StubDao dao = new StubDao().running("p1", "app#1#proc", "approve", null).deployed("app#2#proc");

        assertEquals(ProcessMigrationResult.MISSING_ACTIVITY, dao.migrateProcessInstanceWithResult("p1", TO_VERSION));
        assertTrue(dao.writes.isEmpty());
    }

    // ------------------------------------------------------------------ subflows

    /**
     * A parent whose subflow child migrates is migrated too.
     */
    @Test
    public void testParentMigratesWithItsSubflowChild() throws Exception {
        StubDao dao = parentWithSubflowChild();
        defineActivity("app#1#child", "approve", WorkflowActivity.TYPE_NORMAL);
        defineActivity("app#2#child", "approve", WorkflowActivity.TYPE_NORMAL);
        dao.running("c1", "app#1#child", "approve", null).deployed("app#2#child");

        assertEquals(ProcessMigrationResult.MIGRATED, dao.migrateProcessInstanceWithResult("p1", TO_VERSION));
        assertEquals(Arrays.asList("c1", "p1"), internallyUpdated);
    }

    /**
     * A child that genuinely cannot exist in the new version still blocks its parent.
     */
    @Test
    public void testUnmigratableChildMakesParentMissingActivity() throws Exception {
        StubDao dao = parentWithSubflowChild();
        // child is running but its definition is absent from version 2
        dao.running("c1", "app#1#child", "approve", null);

        assertEquals(ProcessMigrationResult.MISSING_ACTIVITY, dao.migrateProcessInstanceWithResult("p1", TO_VERSION));
    }

    /**
     * A child that has already closed needs no migration, so it neither gets the healthy parent
     * aborted nor holds it back: the parent migrates on its own.
     */
    @Test
    public void testClosedChildDoesNotBlockItsParent() throws Exception {
        StubDao dao = parentWithSubflowChild();
        // no running process "c1"

        ProcessMigrationResult result = dao.migrateProcessInstanceWithResult("p1", TO_VERSION);

        assertEquals(ProcessMigrationResult.MIGRATED, result);
        assertEquals("app#2#parent", dao.processes.get("p1").getName());
        assertEquals(Arrays.asList("p1"), internallyUpdated);
    }

    /**
     * A child that fails transiently makes the parent an error too, never unmigratable.
     */
    @Test
    public void testFailingChildMakesParentAnError() throws Exception {
        StubDao dao = parentWithSubflowChild();
        dao.findFailure = new IllegalStateException("Session is closed");
        dao.findFailureForId = "c1";

        assertEquals(ProcessMigrationResult.ERROR, dao.migrateProcessInstanceWithResult("p1", TO_VERSION));
    }

    // ------------------------------------------------------------------ interrupted writes

    /**
     * The process row is written last. It is what getMigrateProcessInstances selects instances by,
     * so while it still names the old version an interrupted instance is picked up again.
     */
    @Test
    public void testProcessRowIsWrittenLast() throws Exception {
        StubDao dao = migratableProcess("p1");

        assertEquals(ProcessMigrationResult.MIGRATED, dao.migrateProcessInstanceWithResult("p1", TO_VERSION));

        assertEquals(Arrays.asList("MigrateActivity:p1-approve", "MigrateAssignment:" + "p1".hashCode(), "MigrateProcess:p1"), dao.writes);
    }

    /**
     * Each write commits on its own, so an interruption can land between any two of them. Whichever
     * write fails, the instance is reported as an error, its process row still names the old
     * version, and the next attempt completes it.
     */
    @Test
    public void testInterruptionAtAnyWriteIsCompletedByTheNextAttempt() throws Exception {
        for (int failAt = 0; failAt < 3; failAt++) {
            activityDefinitions.clear();
            internallyUpdated.clear();
            StubDao dao = migratableProcess("p1");
            dao.failAtWrite = failAt;

            ProcessMigrationResult interrupted = dao.migrateProcessInstanceWithResult("p1", TO_VERSION);

            assertEquals(ProcessMigrationResult.ERROR, interrupted, "write " + failAt);
            assertEquals("app#1#proc", dao.processes.get("p1").getName(), "write " + failAt + ": the instance must still be selected as on the old version");
            assertTrue(internallyUpdated.isEmpty(), "write " + failAt);

            dao.failAtWrite = -1;
            assertEquals(ProcessMigrationResult.MIGRATED, dao.migrateProcessInstanceWithResult("p1", TO_VERSION), "write " + failAt);
            assertEquals("app#2#proc", dao.processes.get("p1").getName());
            assertEquals("app#2#proc", dao.activities.get("p1").get(0).getProcessDefId());
            assertEquals("app#2#proc", dao.assignments.get("p1").get(0).getProcessDefId());
            assertEquals(Arrays.asList("p1"), internallyUpdated);
        }
    }

    /**
     * A parent interrupted after its subflow child was migrated is completed on the next attempt:
     * the child is simply already migrated by then.
     */
    @Test
    public void testParentInterruptedAfterItsChildIsCompletedByTheNextAttempt() throws Exception {
        StubDao dao = parentWithSubflowChild();
        defineActivity("app#1#child", "approve", WorkflowActivity.TYPE_NORMAL);
        defineActivity("app#2#child", "approve", WorkflowActivity.TYPE_NORMAL);
        dao.running("c1", "app#1#child", "approve", null).deployed("app#2#child");
        // the child's three writes succeed, the parent's first one fails
        dao.failAtWrite = 3;

        assertEquals(ProcessMigrationResult.ERROR, dao.migrateProcessInstanceWithResult("p1", TO_VERSION));
        assertEquals("app#2#child", dao.processes.get("c1").getName());
        assertEquals("app#1#parent", dao.processes.get("p1").getName());

        dao.failAtWrite = -1;
        assertEquals(ProcessMigrationResult.MIGRATED, dao.migrateProcessInstanceWithResult("p1", TO_VERSION));
        assertEquals("app#2#parent", dao.processes.get("p1").getName());
    }

    /**
     * The process row is written only while it is still open and still on the definition it was
     * read on. When that no longer holds, the outcome comes from the row as it is now: closed or
     * gone is NOT_RUNNING, already on the target is MIGRATED (another migration got there), and
     * anything else is an error. The engine step runs in none of them, and the row is left as the
     * other party left it.
     */
    @Test
    public void testProcessRowChangedDuringTheMigrationIsNotOverwritten() throws Exception {
        String[] changes = {"closed", "removed", "migrated", "moved"};
        ProcessMigrationResult[] expected = {ProcessMigrationResult.NOT_RUNNING, ProcessMigrationResult.NOT_RUNNING, ProcessMigrationResult.MIGRATED, ProcessMigrationResult.ERROR};
        for (int i = 0; i < changes.length; i++) {
            final String change = changes[i];
            activityDefinitions.clear();
            internallyUpdated.clear();
            final StubDao dao = migratableProcess("p1");
            definitionReadHookFor = "app#2#proc";
            definitionReadHook = () -> {
                MigrateProcess row = dao.processes.get("p1");
                if ("closed".equals(change)) {
                    row.setState(PROCESS_COMPLETED);
                } else if ("removed".equals(change)) {
                    dao.processes.remove("p1");
                } else if ("migrated".equals(change)) {
                    row.setName("app#2#proc");
                    row.setProcessDefinition(99L);
                } else {
                    row.setName("app#3#proc");
                    row.setProcessDefinition(77L);
                }
            };

            assertEquals(expected[i], dao.migrateProcessInstanceWithResult("p1", TO_VERSION), change);
            assertFalse(dao.writes.contains("MigrateProcess:p1"), change);
            assertTrue(internallyUpdated.isEmpty(), change + ": the engine step must not run");
            if ("closed".equals(change)) {
                assertEquals(Long.valueOf(PROCESS_COMPLETED), dao.processes.get("p1").getState());
                assertEquals("app#1#proc", dao.processes.get("p1").getName());
            } else if ("moved".equals(change)) {
                assertEquals("app#3#proc", dao.processes.get("p1").getName());
                assertEquals(Long.valueOf(77L), dao.processes.get("p1").getProcessDefinition());
            }
        }
    }

    // ------------------------------------------------------------------ activity definitions

    /**
     * Activity definitions that cannot be read, of the version being migrated off or of the one
     * being migrated to, are an error. Read as the empty list the non-throwing lookup returns, they
     * would make every running activity look missing and get a healthy instance aborted.
     */
    @Test
    public void testUnreadableActivityDefinitionsAreAnError() throws Exception {
        for (String unreadable : Arrays.asList("app#1#proc", "app#2#proc")) {
            activityDefinitions.clear();
            StubDao dao = migratableProcess("p1");
            unreadableDefinition = unreadable;

            ProcessMigrationResult result = dao.migrateProcessInstanceWithResult("p1", TO_VERSION);

            assertEquals(ProcessMigrationResult.ERROR, result, unreadable);
            assertFalse(result.isAbortable());
            assertTrue(dao.writes.isEmpty());
        }
    }

    /**
     * A process always has activities, so an empty list for either version means the definition
     * did not read properly. That is an error: taken at face value, every running activity would
     * look missing and a healthy instance would be aborted.
     */
    @Test
    public void testEmptyActivityDefinitionsAreAnError() throws Exception {
        for (String defined : Arrays.asList("app#1#proc", "app#2#proc")) {
            activityDefinitions.clear();
            defineActivity(defined, "approve", WorkflowActivity.TYPE_NORMAL);
            StubDao dao = new StubDao().running("p1", "app#1#proc", "approve", null).deployed("app#2#proc");

            ProcessMigrationResult result = dao.migrateProcessInstanceWithResult("p1", TO_VERSION);

            assertEquals(ProcessMigrationResult.ERROR, result, defined);
            assertFalse(result.isAbortable());
            assertTrue(dao.writes.isEmpty());
        }
    }

    /**
     * The definitions list only top-level activities, so a running activity inside an ActivitySet
     * is absent from a list that did read properly. It cannot be matched to the new version, so it
     * is handled as a step that has gone, as it always was.
     */
    @Test
    public void testRunningActivityMissingFromItsOwnDefinitionIsMissingActivity() throws Exception {
        defineActivity("app#1#proc", "review", WorkflowActivity.TYPE_NORMAL);
        defineActivity("app#2#proc", "review", WorkflowActivity.TYPE_NORMAL);
        StubDao dao = new StubDao().running("p1", "app#1#proc", "approve", null).deployed("app#2#proc");

        ProcessMigrationResult result = dao.migrateProcessInstanceWithResult("p1", TO_VERSION);

        assertEquals(ProcessMigrationResult.MISSING_ACTIVITY, result);
        assertTrue(dao.writes.isEmpty());
    }

    // ------------------------------------------------------------------ deployment check

    /**
     * The deployment check escapes LIKE wildcards in the package id and lets failures propagate,
     * so a caller can tell "not deployed" from "could not check".
     */
    @Test
    public void testDeploymentCheckEscapesAndPropagates() throws Exception {
        StubDao dao = new StubDao();
        dao.countResult = 1L;

        assertTrue(dao.isProcessVersionDeployed("my_app", "2"));
        assertTrue(dao.lastCountCondition.contains("escape '!'"));
        assertEquals("my!_app#2#%", dao.lastCountParams[0]);

        dao.countResult = 0L;
        assertFalse(dao.isProcessVersionDeployed("my_app", "2"));

        dao.countFailure = new IllegalStateException("Session is closed");
        try {
            dao.isProcessVersionDeployed("my_app", "2");
            fail("a failed check must not read as 'not deployed'");
        } catch (IllegalStateException expected) {
            // propagated
        }
    }

    @Test
    public void testLikePatternEscaping() throws Exception {
        assertEquals("my!_app", SharkWorkflowAssignmentDaoImpl.escapeLikePattern("my_app"));
        assertEquals("50!%!!", SharkWorkflowAssignmentDaoImpl.escapeLikePattern("50%!"));
        assertEquals("plain", SharkWorkflowAssignmentDaoImpl.escapeLikePattern("plain"));
    }

    /**
     * The deployment check's HQL, including its escape clause, against a real database. A query the
     * ORM could not parse would make every migration bail out with "unable to verify", which no
     * stubbed test would notice.
     */
    @Test
    public void testDeploymentCheckAgainstARealDatabase() throws Exception {
        SessionFactory sessionFactory = h2SessionFactory("migration_process_definitions");
        try {
            SharkWorkflowAssignmentDaoImpl dao = new SharkWorkflowAssignmentDaoImpl();
            dao.setSessionFactory(sessionFactory);

            Session session = sessionFactory.getCurrentSession();
            Transaction transaction = session.beginTransaction();
            try {
                session.persist("MigrateProcessDefinition", definition("app#2#proc", 1L));
                session.persist("MigrateProcessDefinition", definition("myXapp#2#proc", 2L));
                session.flush();

                assertTrue(dao.isProcessVersionDeployed("app", "2"));
                assertFalse(dao.isProcessVersionDeployed("app", "3"));
                assertFalse(dao.isProcessVersionDeployed("my_app", "2"), "'_' in a package id must not act as a wildcard");
            } finally {
                transaction.rollback();
            }
        } finally {
            sessionFactory.close();
        }
    }

    /**
     * An instance interrupted just before its process row was written, against a real database:
     * its activities and assignments are already on the new version, yet the old-version query
     * still selects it, its old version still counts as used (removing a version deletes every
     * process on it), and the next attempt completes it.
     */
    @Test
    public void testInterruptedInstanceAgainstARealDatabase() throws Exception {
        defineActivity("app#1#proc", "approve", WorkflowActivity.TYPE_NORMAL);
        defineActivity("app#2#proc", "approve", WorkflowActivity.TYPE_NORMAL);
        SessionFactory sessionFactory = h2SessionFactory("migration_interrupted");
        try {
            InterruptibleDao dao = new InterruptibleDao();
            dao.setSessionFactory(sessionFactory);

            Session session = sessionFactory.getCurrentSession();
            Transaction transaction = session.beginTransaction();
            try {
                persistRunningInstance(session, "p1", "app#1#proc", 1L);
                session.persist("MigrateProcessDefinition", definition("app#1#proc", 10L));
                session.persist("MigrateProcessDefinition", definition("app#2#proc", 20L));
                session.flush();
                session.clear();

                dao.failWritesOf = "MigrateProcess";
                assertEquals(ProcessMigrationResult.ERROR, dao.migrateProcessInstanceWithResult("p1", "2"));

                assertEquals(Arrays.asList("p1"), new ArrayList<String>(dao.getMigrateProcessInstances("app#1")));
                assertEquals("app#2#proc", ((MigrateActivity) session.get("MigrateActivity", "p1-approve")).getProcessDefId());
                assertTrue(dao.getUsedVersion("app").contains("app#1#proc"), "the process row must keep its version in use");
                assertTrue(internallyUpdated.isEmpty());

                dao.failWritesOf = null;
                assertEquals(ProcessMigrationResult.MIGRATED, dao.migrateProcessInstanceWithResult("p1", "2"));
                assertTrue(dao.getMigrateProcessInstances("app#1").isEmpty());
                // the update went to the database, not to the row the session loaded before it
                session.clear();
                assertEquals("app#2#proc", ((MigrateProcess) session.get("MigrateProcess", "p1")).getName());
                assertEquals(Arrays.asList("p1"), internallyUpdated);
            } finally {
                transaction.rollback();
            }
        } finally {
            sessionFactory.close();
        }
    }

    /**
     * The instance and used-version queries escape the package id, against a real database: the '_'
     * in "my_app" must not select or protect myXapp's instances, which the migration would
     * otherwise abort for having no definition in this package.
     */
    @Test
    public void testInstanceQueriesEscapeThePackageIdAgainstARealDatabase() throws Exception {
        SessionFactory sessionFactory = h2SessionFactory("migration_escaping");
        try {
            SharkWorkflowAssignmentDaoImpl dao = new SharkWorkflowAssignmentDaoImpl();
            dao.setSessionFactory(sessionFactory);

            Session session = sessionFactory.getCurrentSession();
            Transaction transaction = session.beginTransaction();
            try {
                persistRunningInstance(session, "m1", "my_app#1#proc", 1L);
                persistRunningInstance(session, "x1", "myXapp#1#proc", 2L);
                session.flush();

                assertEquals(Arrays.asList("m1"), new ArrayList<String>(dao.getMigrateProcessInstances("my_app#1")));
                Set<String> used = dao.getUsedVersion("my_app");
                assertEquals(Collections.singleton("my_app#1#proc"), used);
            } finally {
                transaction.rollback();
            }
        } finally {
            sessionFactory.close();
        }
    }

    /**
     * The engine completes an activity and starts the next one while the migration is reading the
     * definitions, committing from its own connection. The migration must move the rows to the new
     * version without writing back the State it read before that: written back, the completed
     * activity would be running again next to its successor.
     */
    @Test
    public void testEngineClosingAnActivityDuringTheMigrationIsNotOverwritten() throws Exception {
        defineActivity("app#1#proc", "approve", WorkflowActivity.TYPE_NORMAL);
        defineActivity("app#1#proc", "review", WorkflowActivity.TYPE_NORMAL);
        defineActivity("app#2#proc", "approve", WorkflowActivity.TYPE_NORMAL);
        defineActivity("app#2#proc", "review", WorkflowActivity.TYPE_NORMAL);
        final String database = "migration_engine_closes_activity";
        SessionFactory sessionFactory = h2SessionFactory(database);
        try {
            // committed, so that the engine's own connection can see and change the rows
            Session seed = sessionFactory.getCurrentSession();
            Transaction seeding = seed.beginTransaction();
            persistRunningInstance(seed, "p1", "app#1#proc", 1L);
            seed.persist("MigrateProcessDefinition", definition("app#1#proc", 10L));
            seed.persist("MigrateProcessDefinition", definition("app#2#proc", 20L));
            seeding.commit();

            definitionReadHookFor = "app#2#proc";
            definitionReadHook = () -> engineCommits(database,
                    "update SHKActivities set State=" + COMPLETED + " where Id='p1-approve'",
                    "insert into SHKActivities (Id, ProcessId, PDefName, ActivityDefinitionId, State) values ('p1-review', 'p1', 'app#1#proc', 'review', " + RUNNING + ")");

            ProcessMigrationResult result = migrateInOwnTransaction(sessionFactory, "p1", "2");

            assertEquals(ProcessMigrationResult.MIGRATED, result);
            assertEquals("app#2#proc/" + COMPLETED, row(database, "select PDefName, State from SHKActivities where Id='p1-approve'"), "the engine's State must survive the migration");
            assertEquals("app#2#proc/" + RUNNING, row(database, "select PDefName, State from SHKActivities where Id='p1-review'"));
            assertEquals("app#2#proc/20/" + PROCESS_RUNNING, row(database, "select PDefName, ProcessDefinition, State from SHKProcesses where Id='p1'"));
            assertEquals(Arrays.asList("p1"), internallyUpdated);
        } finally {
            sessionFactory.close();
        }
    }

    /**
     * A parent's subflow child completes while the parent is being migrated: in one engine
     * transaction the child closes, the parent's subflow step closes and the parent's next step
     * starts. The closed child needs no migration, and the parent must keep its closed subflow
     * step: written back as running, the parent would wait forever on a child that has ended.
     */
    @Test
    public void testParentWhoseSubflowChildClosesDuringTheMigrationKeepsItsClosedStep() throws Exception {
        defineActivity("app#1#parent", "sub", WorkflowActivity.TYPE_SUBFLOW);
        defineActivity("app#1#parent", "next", WorkflowActivity.TYPE_NORMAL);
        defineActivity("app#2#parent", "sub", WorkflowActivity.TYPE_SUBFLOW);
        defineActivity("app#2#parent", "next", WorkflowActivity.TYPE_NORMAL);
        defineActivity("app#1#child", "approve", WorkflowActivity.TYPE_NORMAL);
        defineActivity("app#2#child", "approve", WorkflowActivity.TYPE_NORMAL);
        final String database = "migration_subflow_child_closes";
        SessionFactory sessionFactory = h2SessionFactory(database);
        try {
            Session seed = sessionFactory.getCurrentSession();
            Transaction seeding = seed.beginTransaction();
            MigrateProcess parent = new MigrateProcess();
            parent.setId("P");
            parent.setName("app#1#parent");
            parent.setState(PROCESS_RUNNING);
            parent.setOid(1L);
            parent.setProcessDefinition(10L);
            seed.persist("MigrateProcess", parent);
            MigrateActivity subflowStep = new MigrateActivity();
            subflowStep.setId("P-sub");
            subflowStep.setProcessId("P");
            subflowStep.setProcessDefId("app#1#parent");
            subflowStep.setDefId("sub");
            subflowStep.setPerformer("C");
            subflowStep.setState(RUNNING);
            seed.persist("MigrateActivity", subflowStep);
            persistRunningInstance(seed, "C", "app#1#child", 2L);
            seed.persist("MigrateProcessDefinition", definition("app#1#parent", 10L));
            seed.persist("MigrateProcessDefinition", definition("app#2#parent", 20L));
            seed.persist("MigrateProcessDefinition", definition("app#1#child", 30L));
            seed.persist("MigrateProcessDefinition", definition("app#2#child", 40L));
            seeding.commit();

            definitionReadHookFor = "app#2#parent";
            definitionReadHook = () -> engineCommits(database,
                    "update SHKProcesses set State=" + PROCESS_COMPLETED + " where Id='C'",
                    "update SHKActivities set State=" + COMPLETED + " where Id in ('C-approve', 'P-sub')",
                    "insert into SHKActivities (Id, ProcessId, PDefName, ActivityDefinitionId, State) values ('P-next', 'P', 'app#1#parent', 'next', " + RUNNING + ")");

            ProcessMigrationResult result = migrateInOwnTransaction(sessionFactory, "P", "2");

            assertEquals(ProcessMigrationResult.MIGRATED, result);
            assertEquals("app#2#parent/" + COMPLETED, row(database, "select PDefName, State from SHKActivities where Id='P-sub'"), "the closed subflow step must stay closed");
            assertEquals("app#2#parent/" + RUNNING, row(database, "select PDefName, State from SHKActivities where Id='P-next'"));
            assertEquals("app#2#parent/20/" + PROCESS_RUNNING, row(database, "select PDefName, ProcessDefinition, State from SHKProcesses where Id='P'"));
            assertEquals("app#1#child/" + PROCESS_COMPLETED, row(database, "select PDefName, State from SHKProcesses where Id='C'"), "the closed child is left as it is");
            assertEquals(Arrays.asList("P"), internallyUpdated);
        } finally {
            sessionFactory.close();
        }
    }

    /**
     * The engine completes the process while the migration is reading the definitions, committing
     * from its own connection. The process row is moved only while it is still open, so it stays
     * closed and on its version, and the engine step does not run for it.
     */
    @Test
    public void testProcessClosedDuringTheMigrationStaysClosedAgainstARealDatabase() throws Exception {
        String outcome = migrateWhileTheProcessRowChanges("migration_process_closes",
                "update SHKActivities set State=" + COMPLETED + " where Id='p1-approve'",
                "update SHKProcesses set State=" + PROCESS_COMPLETED + " where Id='p1'");

        assertEquals("NOT_RUNNING app#1#proc/1/" + PROCESS_COMPLETED, outcome);
        assertTrue(internallyUpdated.isEmpty(), "the engine step must not run for a closed process");
    }

    /**
     * Another migration moves the process to the target version while this one is reading the
     * definitions. The process row is moved only while it is still on the definition it was read
     * on, so this migration reports it migrated and does not run the engine step a second time.
     */
    @Test
    public void testProcessMigratedMeanwhileIsNotMigratedTwiceAgainstARealDatabase() throws Exception {
        String outcome = migrateWhileTheProcessRowChanges("migration_process_migrated_meanwhile",
                "update SHKActivities set PDefName='app#2#proc' where ProcessId='p1'",
                "update SHKProcesses set PDefName='app#2#proc', ProcessDefinition=20 where Id='p1'");

        assertEquals("MIGRATED app#2#proc/20/" + PROCESS_RUNNING, outcome);
        assertTrue(internallyUpdated.isEmpty(), "the other migration ran the engine step");
    }

    /**
     * Another migration moves the process to a third version while this one is reading the
     * definitions. The process row stays where that migration put it, and this one reports an
     * error instead of moving it back.
     */
    @Test
    public void testProcessMovedToAnotherVersionMeanwhileIsLeftThereAgainstARealDatabase() throws Exception {
        String outcome = migrateWhileTheProcessRowChanges("migration_process_moved_meanwhile",
                "update SHKProcesses set PDefName='app#3#proc', ProcessDefinition=30 where Id='p1'");

        assertEquals("ERROR app#3#proc/30/" + PROCESS_RUNNING, outcome);
        assertTrue(internallyUpdated.isEmpty());
    }

    /**
     * Migrates the committed running instance p1 from app#1#proc to version 2 with the production
     * DAO, while the given statements commit from another connection inside its read of the
     * definitions.
     *
     * @return the outcome, then p1's process row as committed afterwards (PDefName/ProcessDefinition/State)
     */
    private String migrateWhileTheProcessRowChanges(final String database, final String... engineSql) throws Exception {
        defineActivity("app#1#proc", "approve", WorkflowActivity.TYPE_NORMAL);
        defineActivity("app#2#proc", "approve", WorkflowActivity.TYPE_NORMAL);
        SessionFactory sessionFactory = h2SessionFactory(database);
        try {
            Session seed = sessionFactory.getCurrentSession();
            Transaction seeding = seed.beginTransaction();
            persistRunningInstance(seed, "p1", "app#1#proc", 1L);
            seed.persist("MigrateProcessDefinition", definition("app#1#proc", 10L));
            seed.persist("MigrateProcessDefinition", definition("app#2#proc", 20L));
            seeding.commit();

            definitionReadHookFor = "app#2#proc";
            definitionReadHook = () -> engineCommits(database, engineSql);

            ProcessMigrationResult result = migrateInOwnTransaction(sessionFactory, "p1", "2");

            return result + " " + row(database, "select PDefName, ProcessDefinition, State from SHKProcesses where Id='p1'");
        } finally {
            sessionFactory.close();
        }
    }

    /** the production DAO, in a transaction of its own that commits */
    private static ProcessMigrationResult migrateInOwnTransaction(SessionFactory sessionFactory, String processId, String version) {
        SharkWorkflowAssignmentDaoImpl dao = new SharkWorkflowAssignmentDaoImpl();
        dao.setSessionFactory(sessionFactory);
        Transaction transaction = sessionFactory.getCurrentSession().beginTransaction();
        try {
            ProcessMigrationResult result = dao.migrateProcessInstanceWithResult(processId, version);
            transaction.commit();
            return result;
        } catch (RuntimeException e) {
            transaction.rollback();
            throw e;
        }
    }

    /** what the workflow engine does from its own connection: each statement commits at once */
    private static void engineCommits(String database, String... sql) {
        try (Connection connection = DriverManager.getConnection("jdbc:h2:mem:" + database + ";DB_CLOSE_DELAY=-1", "sa", "");
                Statement statement = connection.createStatement()) {
            for (String s : sql) {
                statement.execute(s);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** one row as committed, its columns joined by '/' */
    private static String row(String database, String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection("jdbc:h2:mem:" + database + ";DB_CLOSE_DELAY=-1", "sa", "");
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(sql)) {
            if (!rs.next()) {
                return "<no row>";
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                sb.append(i > 1 ? "/" : "").append(rs.getObject(i));
            }
            return sb.toString();
        }
    }

    /** The DAO against a real database, failing every write of one entity when told to. */
    static class InterruptibleDao extends SharkWorkflowAssignmentDaoImpl {
        String failWritesOf;

        private void beforeWrite(String entityName) {
            if (entityName.equals(failWritesOf)) {
                throw new IllegalStateException("Connection is closed");
            }
        }

        @Override
        protected int updateActivityProcessDefId(String activityId, String processDefId) {
            beforeWrite("MigrateActivity");
            return super.updateActivityProcessDefId(activityId, processDefId);
        }

        @Override
        protected int updateAssignmentProcessDefId(Long assignmentOid, String processDefId) {
            beforeWrite("MigrateAssignment");
            return super.updateAssignmentProcessDefId(assignmentOid, processDefId);
        }

        @Override
        protected int updateProcessDefinition(String processId, String fromProcessDefId, String toProcessDefId, Long definitionOid) {
            beforeWrite("MigrateProcess");
            return super.updateProcessDefinition(processId, fromProcessDefId, toProcessDefId, definitionOid);
        }
    }

    /**
     * A query cache that caches nothing: setCacheable hands the query straight back. The context
     * also carries the log helper LogUtil looks up in it, so logging keeps working while it is
     * installed.
     */
    private static StaticApplicationContext passThroughQueryCache() {
        StaticApplicationContext cacheContext = new StaticApplicationContext();
        cacheContext.getBeanFactory().registerSingleton("logInfoHelper", new LogInfoHelperImpl());
        cacheContext.getBeanFactory().registerSingleton("inMemoryCacheManager", Proxy.newProxyInstance(
                SharkWorkflowAssignmentDaoMigrationTest.class.getClassLoader(), new Class<?>[]{InMemoryCacheManager.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        String name = method.getName();
                        if ("setCacheable".equals(name)) {
                            return args[0];
                        }
                        if ("toString".equals(name)) {
                            return "PassThroughQueryCache";
                        }
                        if ("hashCode".equals(name)) {
                            return System.identityHashCode(proxy);
                        }
                        if ("equals".equals(name)) {
                            return proxy == args[0];
                        }
                        Class<?> type = method.getReturnType();
                        if (type == boolean.class) {
                            return false;
                        }
                        if (type.isPrimitive() && type != void.class) {
                            return 0;
                        }
                        return null;
                    }
                }));
        cacheContext.refresh();
        return cacheContext;
    }

    private static SessionFactory h2SessionFactory(String database) {
        return new Configuration()
                .addResource("org/joget/workflow/shark/migrate/model/MigrateProcess.hbm.xml")
                .addResource("org/joget/workflow/shark/migrate/model/MigrateActivity.hbm.xml")
                .addResource("org/joget/workflow/shark/migrate/model/MigrateAssignment.hbm.xml")
                .addResource("org/joget/workflow/shark/migrate/model/MigrateProcessDefinition.hbm.xml")
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:" + database + ";DB_CLOSE_DELAY=-1")
                .setProperty("hibernate.connection.username", "sa")
                .setProperty("hibernate.dialect", "org.hibernate.dialect.H2Dialect")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop")
                .setProperty("hibernate.current_session_context_class", "thread")
                .buildSessionFactory();
    }

    /** a running process with one running activity "approve" and one assignment */
    private static void persistRunningInstance(Session session, String processId, String processDefName, long oid) {
        MigrateProcess process = new MigrateProcess();
        process.setId(processId);
        process.setName(processDefName);
        process.setState(1000000L);
        process.setOid(oid);
        process.setProcessDefinition(oid);
        session.persist("MigrateProcess", process);

        MigrateActivity activity = new MigrateActivity();
        activity.setId(processId + "-approve");
        activity.setProcessId(processId);
        activity.setProcessDefId(processDefName);
        activity.setDefId("approve");
        activity.setState(RUNNING);
        session.persist("MigrateActivity", activity);

        MigrateAssignment assignment = new MigrateAssignment();
        assignment.setOid(oid);
        assignment.setProcessId(processId);
        assignment.setProcessDefId(processDefName);
        session.persist("MigrateAssignment", assignment);
    }

    // ------------------------------------------------------------------ error log throttle

    /**
     * One stack trace per window per profile, profiles independent of each other, and the count of
     * suppressed errors reported with the next one that is logged.
     */
    @Test
    public void testErrorLogThrottleIsPerProfile() throws Exception {
        // unique names: the throttle state is static and shared with every other test in the fork
        String a = "profile-a-" + System.nanoTime();
        String b = "profile-b-" + System.nanoTime();
        // far from the epoch, and the later time far past any configured window
        long t0 = 1_000_000_000_000L;
        long later = t0 + 10L * 24 * 60 * 60 * 1000;

        assertEquals(0, SharkWorkflowAssignmentDaoImpl.claimMigrationErrorLogWindow(a, t0), "the first error in a profile is logged");
        assertEquals(-1, SharkWorkflowAssignmentDaoImpl.claimMigrationErrorLogWindow(a, t0 + 1));
        assertEquals(-1, SharkWorkflowAssignmentDaoImpl.claimMigrationErrorLogWindow(a, t0 + 2));
        assertEquals(0, SharkWorkflowAssignmentDaoImpl.claimMigrationErrorLogWindow(b, t0 + 3), "another tenant's errors must not be silenced");
        assertEquals(2, SharkWorkflowAssignmentDaoImpl.claimMigrationErrorLogWindow(a, later), "the next logged error reports what was suppressed");
    }

    /**
     * Errors are counted against the profile the migration runs in, not one shared window.
     */
    @Test
    public void testErrorLogThrottleUsesTheProfileOfTheMigration() throws Exception {
        String profile = "profile-c-" + System.nanoTime();
        SharkWorkflowAssignmentDaoImpl dao = new SharkWorkflowAssignmentDaoImpl();
        HostManager.setCurrentProfile(profile);
        try {
            dao.logMigrationError("proc-a", new IllegalStateException("logged"));
            dao.logMigrationError("proc-b", new IllegalStateException("counted"));
        } finally {
            HostManager.resetProfile();
        }

        long later = System.currentTimeMillis() + 10L * 24 * 60 * 60 * 1000;
        assertEquals(1, SharkWorkflowAssignmentDaoImpl.claimMigrationErrorLogWindow(profile, later), "the second error was counted in that profile");
    }

    // ------------------------------------------------------------------ API contract

    /**
     * The retained boolean API stays strictly "did it end up on the new version", so an existing
     * caller cannot read a transient failure as a successful migration.
     */
    @Test
    public void testBooleanApiIsTrueOnlyForMigrated() throws Exception {
        assertTrue(new StubDao().running("p1", "app#2#proc", "approve", null).migrateProcessInstance("p1", TO_VERSION));

        StubDao failing = new StubDao();
        failing.findFailure = new IllegalStateException("Session is closed");
        assertFalse(failing.migrateProcessInstance("p1", TO_VERSION));
        assertFalse(new StubDao().migrateProcessInstance("p1", TO_VERSION));
        assertFalse(new StubDao().running("p1", "app#1#proc", "approve", null).migrateProcessInstance("p1", TO_VERSION));
    }

    /**
     * Only the two permanent outcomes may ever lead to an abort.
     */
    @Test
    public void testOnlyPermanentOutcomesAreAbortable() throws Exception {
        assertTrue(ProcessMigrationResult.MISSING_ACTIVITY.isAbortable());
        assertTrue(ProcessMigrationResult.MISSING_PROCESS_DEFINITION.isAbortable());
        assertFalse(ProcessMigrationResult.ERROR.isAbortable());
        assertFalse(ProcessMigrationResult.MIGRATED.isAbortable());
        assertFalse(ProcessMigrationResult.NOT_RUNNING.isAbortable());
    }

    private static int countPrefixed(List<String> values, String prefix) {
        int n = 0;
        for (String v : values) {
            if (v.startsWith(prefix)) {
                n++;
            }
        }
        return n;
    }
}
