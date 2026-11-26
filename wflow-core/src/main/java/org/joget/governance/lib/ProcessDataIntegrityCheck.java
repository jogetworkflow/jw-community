package org.joget.governance.lib;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import javax.sql.DataSource;
import org.joget.apps.app.service.AppUtil;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.ResourceBundleUtil;
import org.joget.commons.util.StringUtil;
import org.joget.directory.model.User;
import org.joget.directory.model.service.DirectoryUtil;
import org.joget.governance.model.GovHealthCheckAbstract;
import org.joget.governance.model.GovHealthCheckResult;

public class ProcessDataIntegrityCheck extends GovHealthCheckAbstract {

    private static final int MAX_DETAILS = 20;

    @Override
    public String getName() {
        return "ProcessDataIntegrityCheck";
    }

    @Override
    public String getVersion() {
        return "8.0-SNAPSHOT";
    }

    @Override
    public String getLabel() {
        return "Process Data Integrity";
    }

    @Override
    public String getDescription() {
        return "";
    }
    
    @Override
    public String getClassName() {
        return getClass().getName();
    }

    @Override
    public String getPropertyOptions() {
        return "";
    }

    @Override
    public String getCategory() {
        return ResourceBundleUtil.getMessage("governance.qualityAssurance");
    }

    @Override
    public String getSortPriority() {
        return "2";
    }

    @Override
    public GovHealthCheckResult performCheck(Date lastCheck, long intervalInMs, GovHealthCheckResult prevResult) {
        GovHealthCheckResult result = new GovHealthCheckResult();
        result.setStatus(GovHealthCheckResult.Status.PASS);
        result.setSuppressable(true);
        
        DataSource ds = (DataSource)AppUtil.getApplicationContext().getBean("setupDataSource");

        checkOid(result, ds);
        checkUsers(result, ds);
        checkAssignments(result, ds);
        
        return result;
    }
    
    void checkOid(GovHealthCheckResult result, DataSource ds) {
        String[] names = new String[]{"SHKActivities", "SHKActivityData", "SHKAndJoinTable", "SHKAssignmentsTable", "SHKDeadlines", 
            "SHKNextXPDLVersions", "SHKProcessData", "SHKProcessDefinitions", "SHKProcessRequesters", "SHKProcesses", "SHKResourcesTable", "SHKXPDLData", "SHKXPDLS"};
        
        try (Connection con = ds.getConnection()) {
            long nextoid = 0l;
            long minNextoid = 0l;
            try (PreparedStatement pstmt = con.prepareStatement("select nextoid from objectid"); ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    nextoid = rs.getLong(1);
                }
            }
            
            for (String name : names) {
                try (PreparedStatement pstmt = con.prepareStatement("select max(oid) from " + name); ResultSet rs = pstmt.executeQuery()) {
                    while (rs.next()) {
                        long temp = rs.getLong(1);
                        if (temp > minNextoid) {
                            minNextoid =  temp;
                        }
                    }
                }
            }
            
            if (nextoid < minNextoid) {
                result.setStatus(GovHealthCheckResult.Status.FAIL);
                result.addDetail(ResourceBundleUtil.getMessage("processDataCheck.oid", new String[]{Long.toString(minNextoid + 1)}));
            }
            
        } catch (Exception e) {
            LogUtil.error(getClassName(), e, "");
        }
    }
    
    private void checkUsers(GovHealthCheckResult result, DataSource ds) {
        Map<String, String> usernames = new HashMap<String, String>();
        try (Connection con = ds.getConnection();
                PreparedStatement pstmt = con.prepareStatement("select Username from SHKResourcesTable");
                ResultSet rs = pstmt.executeQuery()) {
            while (rs.next()) {
                usernames.put(rs.getString(1).toLowerCase(), rs.getString(1));
            }
        } catch (Exception e) {
            LogUtil.error(getClassName(), e, "");
            return;
        }
        try {
            Map<String, User> users = DirectoryUtil.getUsersMap();
            for (String username : users.keySet()) {
                if (usernames.containsKey(username.toLowerCase())) {
                    String compare = usernames.get(username.toLowerCase());
                    String actual = users.get(username).getUsername();
                    if (!compare.equals(actual)) {
                        result.setStatus(GovHealthCheckResult.Status.FAIL);
                        result.addDetail(ResourceBundleUtil.getMessage("processDataCheck.user", new String[]{actual}));
                    }
                }
            }
        } catch (Exception e) {
            LogUtil.error(getClassName(), e, "");
        }
    }
    
    private void checkAssignments(GovHealthCheckResult result, DataSource ds) {
        try (Connection con = ds.getConnection()) {
            // more than one assignment of the same user to an activity breaks the engine lookup of that assignment
            addAssignmentDetails(result, con, "select ActivityId, ResourceId from SHKAssignmentsTable group by ActivityId, ResourceId having count(*) > 1", "processDataCheck.assignmentDuplicate");
            
            // assignment pointing to the resource of another user
            addAssignmentDetails(result, con, "select distinct a.ActivityId, a.ResourceId from SHKAssignmentsTable a join SHKResourcesTable r on r.oid = a.TheResource where r.Username <> a.ResourceId", "processDataCheck.assignmentResource");
        } catch (Exception e) {
            LogUtil.error(getClassName(), e, "");
        }
    }
    
    private void addAssignmentDetails(GovHealthCheckResult result, Connection con, String sql, String messageKey) throws Exception {
        try (PreparedStatement pstmt = con.prepareStatement(sql); ResultSet rs = pstmt.executeQuery()) {
            int count = 0;
            while (rs.next()) {
                if (count < MAX_DETAILS) {
                    result.setStatus(GovHealthCheckResult.Status.FAIL);
                    result.addDetail(ResourceBundleUtil.getMessage(messageKey, new String[]{StringUtil.escapeString(rs.getString(2), StringUtil.TYPE_HTML, null), StringUtil.escapeString(rs.getString(1), StringUtil.TYPE_HTML, null)}));
                }
                count++;
            }
            if (count > MAX_DETAILS) {
                result.addDetail(ResourceBundleUtil.getMessage("processDataCheck.assignmentMore", new String[]{Integer.toString(count - MAX_DETAILS)}));
            }
        }
    }
    
    private Collection<String> getSharkUsers() {
        Collection<String> users = new ArrayList<String>();
        
        return users;
    }
}