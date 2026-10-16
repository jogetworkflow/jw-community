package org.joget.apps.datalist.model;

import java.util.Map;
import junit.framework.Assert;
import org.joget.apps.datalist.lib.FormRowDataListBinder;
import org.junit.Test;

/**
 * Regression test for T8434 / T8445: an assignment can still be valid after its activity is
 * closed. The inbox condition listed the record of such an assignment, but the Data List Inbox
 * menu only builds actions for assignments of open activities, so the listed rows and the rows
 * with an action did not match. The inbox condition now also requires an open activity.
 */
public class TestDataListInboxCondition {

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

    @Test
    public void testFormRowBinderOnlyListsOpenActivities() {
        FormRowDataListBinder binder = new FormRowDataListBinder();
        binder.driver = "com.mysql.cj.jdbc.Driver";
        binder.setDataListInboxSetting(activitySetting());

        DataListFilterQueryObject obj = binder.buildInboxCondition();
        String query = obj.getQuery();

        Assert.assertTrue("activity state condition is missing: " + query, query.contains("AND ass.ActivityState LIKE ?"));
        Assert.assertTrue("state condition must come before the valid flag: " + query, query.indexOf("ass.ActivityState") < query.indexOf("ass.IsValid = 1"));

        //the parameters must be bound in the order of the placeholders
        String[] values = obj.getValues();
        Assert.assertEquals(2, values.length);
        Assert.assertEquals("%_inboxBugDemo_demoProcess_reviewTask", values[0]);
        Assert.assertEquals(DataListBinderDefault.INBOX_ACTIVITY_STATE, values[1]);
        Assert.assertEquals("open.%", values[1]);
    }

    @Test
    public void testFormRowBinderStateConditionWithProcessFilter() {
        FormRowDataListBinder binder = new FormRowDataListBinder();
        binder.driver = "org.postgresql.Driver";
        binder.setDataListInboxSetting(new DataListInboxSetting("inboxBugDemo", "demoProcess", null, null));

        DataListFilterQueryObject obj = binder.buildInboxCondition();

        Assert.assertTrue(obj.getQuery().contains("ass.ActivityProcessDefName LIKE ? AND ass.ActivityState LIKE ? AND ass.IsValid IS TRUE"));
        Assert.assertEquals(2, obj.getValues().length);
        Assert.assertEquals("inboxBugDemo#%#demoProcess", obj.getValues()[0]);
        Assert.assertEquals("open.%", obj.getValues()[1]);
    }

    @Test
    public void testBinderWithoutOverrideIsUnchanged() {
        PlainBinder binder = new PlainBinder();
        binder.driver = "com.mysql.cj.jdbc.Driver";
        binder.setDataListInboxSetting(activitySetting());

        DataListFilterQueryObject obj = binder.buildInboxCondition();

        Assert.assertFalse(obj.getQuery().contains("State"));
        Assert.assertEquals(1, obj.getValues().length);
    }

    @Test
    public void testUnresolvedDriverDoesNotThrow() {
        PlainBinder binder = new PlainBinder() {
            @Override
            protected String getDriver() {
                return null;
            }
        };
        binder.setDataListInboxSetting(activitySetting());

        Assert.assertTrue(binder.buildInboxCondition().getQuery().endsWith("AND ass.IsValid = 1"));
    }
}
