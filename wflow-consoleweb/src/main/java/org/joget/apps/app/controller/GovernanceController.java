package org.joget.apps.app.controller;

import java.io.IOException;
import java.io.Writer;
import java.util.Date;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.lang.StringEscapeUtils;
import org.joget.commons.spring.model.Setting;
import org.joget.commons.util.SecurityUtil;
import org.joget.commons.util.ServerUtil;
import org.joget.commons.util.SetupManager;
import org.joget.commons.util.StringUtil;
import org.joget.apps.workflow.security.EnhancedWorkflowUserManager;
import org.joget.directory.model.service.DirectoryManager;
import org.joget.governance.model.GovHealthCheckResult;
import org.joget.governance.service.GovHealthCheckManager;
import org.joget.plugin.base.Plugin;
import org.joget.plugin.base.PluginManager;
import org.joget.plugin.property.model.PropertyEditable;
import org.joget.plugin.property.service.PropertyUtil;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.joget.workflow.util.WorkflowUtil;
import org.json.JSONException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Controller;
import org.springframework.ui.ModelMap;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
@Lazy
public class GovernanceController {
    
    @Autowired
    GovHealthCheckManager govHealthCheckManager;
    
    @Autowired
    PluginManager pluginManager;
    
    @Autowired
    SetupManager setupManager;

    @Autowired
    WorkflowUserManager workflowUserManager;

    @Autowired
    @Qualifier("main")
    DirectoryManager directoryManager;

    /**
     * Governance data is platform-wide (every app's findings, check activation, fix actions, data
     * clean-up, alert and check settings). The "/web/governance/*" endpoints fall under the generic
     * "/web/**" rule, which admits app designers and app creators, so every handler requires a real
     * system administrator by the actual directory roles; the console pages check it as well rather
     * than relying on their URL rule alone.
     */
    protected void requireSystemAdmin() {
        if (!isCurrentUserSystemAdmin()) {
            throw new AccessDeniedException("System administrator role required");
        }
    }

    /**
     * Delegates to {@link EnhancedWorkflowUserManager#isRealSystemAdmin}; an instance method so tests
     * can override it.
     */
    protected boolean isCurrentUserSystemAdmin() {
        return EnhancedWorkflowUserManager.isRealSystemAdmin(workflowUserManager, directoryManager);
    }
    
    @RequestMapping("/console/monitor/governance")
    public String governance(ModelMap map) {
        requireSystemAdmin();
        
        map.put("serverName", ServerUtil.getServerName());
        map.put("interval", govHealthCheckManager.getCheckInterval());
        map.put("checker", govHealthCheckManager.getGovHealthChecker());
        map.put("lastResult", govHealthCheckManager.getLastResultsJson());
        
        return "console/monitor/governance";
    }
    
    @RequestMapping("/console/monitor/governance/alert")
    public String governanceAlertConfig(ModelMap map) throws IOException {
        requireSystemAdmin();
        String properties = setupManager.getSettingValue("governance_alert");
        if (properties == null || properties.isEmpty()) {
            properties = "{}";
        }
        map.addAttribute("alertProp", PropertyUtil.propertiesJsonLoadProcessing(properties));
        return "console/monitor/governanceAlert";
    }
    
    @RequestMapping(value = "/console/monitor/governance/alert/submit", method = RequestMethod.POST)
    public String governanceAlertConfigSubmit(ModelMap map, @RequestParam(value = "properties", required = false) String properties, HttpServletRequest request) {
        requireSystemAdmin();
        Setting propertySetting = setupManager.getSettingByProperty("governance_alert");
        if (propertySetting == null) {
            propertySetting = new Setting();
            propertySetting.setProperty("governance_alert");
        }

        propertySetting.setValue(PropertyUtil.propertiesJsonStoreProcessing(propertySetting.getValue(), properties));
        setupManager.saveSetting(propertySetting);

        String contextPath = WorkflowUtil.getHttpServletRequest().getContextPath();
        String url = contextPath + "/web/console/monitor/governance";
        map.addAttribute("url", url);
        return "console/dialogClose";
    }
    
    @RequestMapping("/console/monitor/governance/config")
    public String governancePluginConfig(ModelMap map, @RequestParam("pluginclass") String pluginclass, HttpServletRequest request) throws IOException {
        requireSystemAdmin();
        pluginclass = SecurityUtil.validateStringInput(pluginclass);
        Plugin plugin = pluginManager.getPlugin(pluginclass);
        
        if (plugin != null) {
            String properties = setupManager.getSettingValue("governance_"+pluginclass);
            map.addAttribute("properties", PropertyUtil.propertiesJsonLoadProcessing(properties));

            if (plugin instanceof PropertyEditable) {
                PropertyEditable pe = (PropertyEditable) plugin;
                map.addAttribute("propertyEditable", pe);
                map.addAttribute("propertiesDefinition", PropertyUtil.injectHelpLink(plugin.getHelpLink(), pe.getPropertyOptions()));
            }

            map.addAttribute("plugin", plugin);

            String url = request.getContextPath() + "/web/console/monitor/governance/config/submit?pluginclass=" + StringEscapeUtils.escapeHtml(pluginclass);
            map.addAttribute("actionUrl", url);
            
            return "console/plugin/pluginConfig";
        } else {
            return "error404";
        }
    }
    
    @RequestMapping(value = "/console/monitor/governance/config/submit", method = RequestMethod.POST)
    public String governancePluginConfigSubmit(ModelMap map, @RequestParam("pluginclass") String pluginclass, @RequestParam(value = "pluginProperties", required = false) String pluginProperties, HttpServletRequest request) {
        requireSystemAdmin();
        Plugin plugin = (Plugin) pluginManager.getPlugin(pluginclass);

        //save plugin
        Setting propertySetting = setupManager.getSettingByProperty("governance_"+pluginclass);
        if (propertySetting == null) {
            propertySetting = new Setting();
            propertySetting.setProperty("governance_"+pluginclass);
        }

        propertySetting.setValue(PropertyUtil.propertiesJsonStoreProcessing(propertySetting.getValue(), pluginProperties));
        setupManager.saveSetting(propertySetting);

        String contextPath = WorkflowUtil.getHttpServletRequest().getContextPath();
        String url = contextPath + "/web/console/monitor/governance";
        map.addAttribute("url", url);
        return "console/dialogClose";
    }
    
    @RequestMapping(value = "/governance/updateInterval", method = RequestMethod.POST)
    public void updateInterval(Writer writer, @RequestParam("interval") String interval) throws IOException, JSONException {
        requireSystemAdmin();
        govHealthCheckManager.updateCheckInterval(interval);
    }
    
    @RequestMapping(value = "/governance/activate", method = RequestMethod.POST)
    public void activate(Writer writer, @RequestParam("pluginClass") String pluginClass) throws IOException, JSONException {
        requireSystemAdmin();
        govHealthCheckManager.activate(pluginClass);
    }
    
    @RequestMapping(value = "/governance/deactivate", method = RequestMethod.POST)
    public void deactivate(Writer writer, @RequestParam("pluginClass") String pluginClass) throws IOException, JSONException {
        requireSystemAdmin();
        govHealthCheckManager.deactivate(pluginClass);
    }
    
    @RequestMapping(value = "/governance/suppress", method = RequestMethod.POST)
    public void suppress(Writer writer, @RequestParam("pluginClass") String pluginClass, @RequestParam("detail") String detail) throws IOException, JSONException {
        requireSystemAdmin();
        String json = govHealthCheckManager.suppress(pluginClass, StringUtil.stripAllHtmlTag(detail));
        writer.write(json);
    }
    
    @RequestMapping(value = "/governance/action", method = RequestMethod.POST)
    public void performAction(Writer writer, HttpServletRequest request, HttpServletResponse response,  @RequestParam("pluginClass") String pluginClass, @RequestParam("detail") String detail, @RequestParam("actionId") String actionId) throws IOException, JSONException {
        requireSystemAdmin();
        String json = govHealthCheckManager.performAction(pluginClass, StringUtil.stripAllHtmlTag(detail), actionId, request, response);
        if (json != null) {
            writer.write(json);
        }
    }
    
    @RequestMapping(value = "/governance/deleteData", method = RequestMethod.POST)
    public void deleteData(Writer writer) throws IOException, JSONException {
        requireSystemAdmin();
        govHealthCheckManager.cleanData();
    }
    
    @RequestMapping(value = "/governance/checkNow", method = RequestMethod.POST)
    public void checkNow(Writer writer) throws IOException, JSONException {
        requireSystemAdmin();
        govHealthCheckManager.runCheck();
        String json = govHealthCheckManager.getLastResultsJson();
        writer.write(json);
    }
    
    @RequestMapping("/governance/lastResult")
    public void lastResult(Writer writer, @RequestParam(value = "lastCheck", required = false) Long lastCheckTimestamp) throws IOException, JSONException {
        requireSystemAdmin();
        if (lastCheckTimestamp != null) {
            Date lastCheck = new Date(lastCheckTimestamp);
            Map<String,GovHealthCheckResult> results = govHealthCheckManager.getLastResults();
            if (results != null && results.containsKey("lastCheckDate")) {
                Date resultDate = results.get("lastCheckDate").getTimestamp();
                if (lastCheck.equals(resultDate)) {
                    return;
                }
            }
        }
        
        String json = govHealthCheckManager.getLastResultsJson();
        writer.write(json);
    }
}
