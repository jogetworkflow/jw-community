package org.joget.apps.datalist.model;

import java.util.Map;
import org.junit.jupiter.api.Assertions;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.datalist.lib.FormRowDataListBinder;
import org.joget.workflow.model.service.WorkflowManager;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.context.ApplicationContext;

import static org.mockito.Mockito.when;

/**
 * Regression test for T8434 / T8445: an assignment can still be valid after its activity is
 * closed. The inbox condition listed the record of such an assignment, but the Data List Inbox
 * menu only builds actions for assignments of open activities that are not suspended, so the
 * listed rows and the rows with an action did not match. The inbox condition now also requires
 * such an activity.
 */
public class TestDataListInboxCondition {

    /** The condition built by the workflow manager for {@link #activitySetting()}. */
    protected static final String WM_QUERY = " AND (ass.ActivityId LIKE ?)  AND ass.IsValid IS TRUE";
    protected static final String WM_VALUE = "%_inboxBugDemo_demoProcess_reviewTask";

    /** A binder that does not override the activity state condition. */
    public static class PlainBinder extends DataListBinderDefault {
        public String getName() { return "PlainBinder"; }
        public String getVersion() { return "1.0"; }
        public String getDescription() { return ""; }
        public String getLabel() { return "Plain Binder"; }
        public String getClassName() { return getClass().getName(); }
        public String getPropertyOptions() { return "[]"; }
        public String getPrimaryKeyColumnName() { return "id"; }
        public DataListColumn[] getColumns() { return new DataListColumn[0]; }
        public DataListCollection getData(DataList dataList, Map properties, DataListFilterQueryObject[] filterQueryObjects, String sort, Boolean desc, Integer start, Integer rows) { return new DataListCollection(); }
        public int getDataTotalRowCount(DataList dataList, Map properties, DataListFilterQueryObject[] filterQueryObjects) { return 0; }
        public String getColumnName(String name) { return name; }
    }

    protected DataListInboxSetting activitySetting() {
        return new DataListInboxSetting("inboxBugDemo", "demoProcess", new String[]{"reviewTask"}, null);
    }

    /**
     * Stubs the workflow manager to return the condition it builds for {@link #activitySetting()}.
     */
    protected void stubWorkflowManager(MockedStatic<AppUtil> appUtil, final String query, final String[] values) {
        ApplicationContext context = Mockito.mock(ApplicationContext.class);
        WorkflowManager wm = Mockito.mock(WorkflowManager.class);
        when(context.getBean("workflowManager")).thenReturn(wm);
        when(wm.processInboxSetting(ArgumentMatchers.any())).thenAnswer(i -> i.getArgument(0));
        when(wm.buildInboxCondition(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any())).thenAnswer(i -> {
            DataListFilterQueryObject obj = i.getArgument(1);
            obj.setOperator("AND");
            obj.setQuery(query);
            obj.setValues(values);
            return obj;
        });
        appUtil.when(AppUtil::getApplicationContext).thenReturn(context);
    }

    protected DataListFilterQueryObject buildInboxCondition(DataListBinderDefault binder, String query, String[] values) {
        try (MockedStatic<AppUtil> appUtil = Mockito.mockStatic(AppUtil.class)) {
            stubWorkflowManager(appUtil, query, values);
            binder.driver = "com.mysql.cj.jdbc.Driver";
            binder.setDataListInboxSetting(activitySetting());
            return binder.buildInboxCondition();
        }
    }

    @Test
    public void testFormRowBinderOnlyListsOpenActivities() {
        DataListFilterQueryObject obj = buildInboxCondition(new FormRowDataListBinder(), WM_QUERY, new String[]{WM_VALUE});

        Assertions.assertEquals(WM_QUERY + " AND ass.ActivityState LIKE ? AND ass.ActivityState <> ?", obj.getQuery());

        //the parameters must be bound in the order of the placeholders
        String[] values = obj.getValues();
        Assertions.assertEquals(3, values.length);
        Assertions.assertEquals(WM_VALUE, values[0]);
        Assertions.assertEquals(DataListBinderDefault.INBOX_ACTIVITY_STATE, values[1]);
        Assertions.assertEquals("open.%", values[1]);
        Assertions.assertEquals(DataListBinderDefault.INBOX_EXCLUDED_ACTIVITY_STATE, values[2]);
        Assertions.assertEquals("open.not_running.suspended", values[2]);
    }

    @Test
    public void testConditionWithoutValues() {
        DataListFilterQueryObject obj = buildInboxCondition(new FormRowDataListBinder(), " AND ass.IsValid IS TRUE", null);

        Assertions.assertEquals(" AND ass.IsValid IS TRUE AND ass.ActivityState LIKE ? AND ass.ActivityState <> ?", obj.getQuery());
        Assertions.assertEquals(2, obj.getValues().length);
        Assertions.assertEquals("open.%", obj.getValues()[0]);
        Assertions.assertEquals("open.not_running.suspended", obj.getValues()[1]);
    }

    @Test
    public void testBinderWithoutOverrideIsUnchanged() {
        DataListFilterQueryObject obj = buildInboxCondition(new PlainBinder(), WM_QUERY, new String[]{WM_VALUE});

        Assertions.assertEquals(WM_QUERY, obj.getQuery());
        Assertions.assertEquals(1, obj.getValues().length);
    }

    @Test
    public void testEmptyConditionIsUnchanged() {
        //an empty condition is not used by the binders, so it must stay empty
        DataListFilterQueryObject obj = buildInboxCondition(new FormRowDataListBinder(), "", null);

        Assertions.assertEquals("", obj.getQuery());
        Assertions.assertNull(obj.getValues());
    }

    @Test
    public void testNotInboxReturnsNull() {
        Assertions.assertNull(new FormRowDataListBinder().buildInboxCondition());
    }
}
