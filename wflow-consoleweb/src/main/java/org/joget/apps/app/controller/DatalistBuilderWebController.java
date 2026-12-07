package org.joget.apps.app.controller;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.lang.StringEscapeUtils;
import org.joget.apps.datalist.table.DataListParamEncoder;
import org.joget.apps.app.dao.DatalistDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.DatalistDefinition;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.datalist.model.DataList;
import org.joget.apps.datalist.table.DataListExportSettings;
import org.joget.apps.datalist.model.DataListAction;
import org.joget.apps.datalist.model.DataListActionDefault;
import org.joget.apps.datalist.model.DataListBinder;
import org.joget.apps.datalist.model.DataListDisplayColumnDefault;
import org.joget.apps.datalist.model.DataListCollection;
import org.joget.apps.datalist.model.DataListColumn;
import org.joget.apps.datalist.model.DataListFilter;
import org.joget.apps.datalist.model.DataListFilterQueryObject;
import org.joget.apps.datalist.model.DataListFilterType;
import org.joget.apps.datalist.model.DataListTemplate;
import org.joget.apps.datalist.service.DataListDecorator;
import org.joget.apps.datalist.service.DataListService;
import org.joget.apps.datalist.service.DataListUtil;
import org.joget.apps.datalist.service.JsonUtil;
import org.joget.apps.ext.ConsoleWebPlugin;
import org.joget.apps.form.service.FormUtil;
import org.joget.apps.userview.model.Permission;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.ResourceBundleUtil;
import org.joget.commons.util.SecurityUtil;
import org.joget.commons.util.StringUtil;
import org.joget.plugin.base.DefaultPlugin;
import org.joget.plugin.base.Plugin;
import org.joget.plugin.base.PluginManager;
import org.joget.plugin.property.model.PropertyEditable;
import org.joget.plugin.property.service.PropertyUtil;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.springframework.ui.ModelMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.joget.apps.datalist.model.DataListDisplayColumn;
import org.joget.apps.datalist.model.DataListDisplayColumnProxy;
import org.joget.commons.util.SetupManager;
import org.springframework.context.annotation.Lazy;
import org.joget.apps.form.model.AutoCaseHandleCapable;

@Controller
@Lazy
public class DatalistBuilderWebController {

    public static final String PREFIX_SELECTED = "selected_";
    public static final String PREFIX_BINDER_PROPERTY = "binder_";
    @Autowired
    DataListService dataListService;
    @Autowired
    AppService appService;
    @Autowired
    DatalistDefinitionDao datalistDefinitionDao;
    @Autowired
    PluginManager pluginManager;
    @Autowired
    SetupManager setupManager;

    @RequestMapping("/console/app/(*:appId)/(~:version)/datalist/builder/(*:id)")
    public String builder(ModelMap map, HttpServletResponse response, @RequestParam("appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam("id") String id, @RequestParam(required = false) String json) throws Exception {
        // verify app version
        ConsoleWebPlugin consoleWebPlugin = (ConsoleWebPlugin)pluginManager.getPlugin(ConsoleWebPlugin.class.getName());
        String page = consoleWebPlugin.verifyAppVersion(appId, version);
        if (page != null) {
            return page;
        }

        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appId);
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);

        DatalistDefinition datalist = datalistDefinitionDao.loadById(id, appDef);
        String listJson = null;
        if (json != null && !json.trim().isEmpty()) {
            try {
                // validate JSON
                new JSONObject(json);
                
                // read custom JSON from request
                listJson = json;
            } catch (JSONException ex) {
                listJson = "{}";
            }
        } else {
            if (datalist == null) {
                response.sendError(HttpServletResponse.SC_NOT_FOUND);
                return null;
            }

            // get JSON from form definition
            listJson = datalist.getJson();
        }

        try {
            JSONObject obj = new JSONObject(listJson);
            JSONObject binder = obj.optJSONObject("binder");
            JSONObject props = binder.optJSONObject("properties");

            // Check if autoCaseHandle is enabled in the binder's properties
            if (props != null && "true".equalsIgnoreCase(props.optString("autoCaseHandle"))) {
                // Retrieve the plugin instance by class name
                PluginManager pm = (PluginManager) AppUtil.getApplicationContext().getBean("pluginManager");
                Plugin plugin = pm.getPlugin(binder.optString("className"));
                // If the plugin supports auto-case handling, process the JSON
                if (plugin instanceof AutoCaseHandleCapable) {
                    listJson = ((AutoCaseHandleCapable) plugin).autoCaseHandleEnabled(obj);
                }
            }
        } catch (Exception e) {
            LogUtil.error(DatalistBuilderWebController.class.getName(), e, "");
        }

        map.addAttribute("id", id);
        map.addAttribute("filterParam", new DataListParamEncoder(id).encodeParameterName(DataList.PARAMETER_FILTER_PREFIX));
        map.addAttribute("datalist", datalist);
        map.addAttribute("json", PropertyUtil.propertiesJsonLoadProcessing(listJson));
        
        String systemTheme = setupManager.getSettingValue("systemTheme");
        map.addAttribute("systemTheme", systemTheme);

        response.addHeader("X-XSS-Protection", "0");
        
        return "dbuilder/builder";
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/datalist/builderSave/(*:id)", method = RequestMethod.POST)
    @Transactional
    public String save(Writer writer, HttpServletResponse response, @RequestParam("appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam("id") String id, @RequestParam(value = "json", required = false) String json) throws Exception {
        // verify app license
        ConsoleWebPlugin consoleWebPlugin = (ConsoleWebPlugin)pluginManager.getPlugin(ConsoleWebPlugin.class.getName());
        String page = consoleWebPlugin.verifyAppVersion(appId, version);
        if (page != null) {
            return page;
        }

        //retrieve from request body if the json is send in file
        json = AppUtil.getSubmittedJsonDefinition(json);

        AppDefinition appDef = appService.getAppDefinition(appId, version);
        DatalistDefinition datalist = datalistDefinitionDao.loadById(id, appDef);
        if (datalist == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return null;
        }

        DataList dlist = dataListService.fromJson(json);
        datalist.setName(dlist.getName());
        datalist.setDescription(dlist.getDescription());
        datalist.setJson(PropertyUtil.propertiesJsonStoreProcessing(datalist.getJson(), json));

        // ensure JSON ID is equal to definition ID
        DataListUtil.validateDefinitionIdWithJson(datalist);

        boolean success = datalistDefinitionDao.update(datalist);
        JSONObject jsonObject = new JSONObject();
        jsonObject.put("success", success);
        jsonObject.put("data", PropertyUtil.propertiesJsonLoadProcessing(datalist.getJson()));
        jsonObject.write(writer);
        return null;
    }

    @RequestMapping(value = {"/console/app/(*:appId)/(~:appVersion)/datalist/builderPreview/(*:id)"})
    public String preview(ModelMap map, HttpServletRequest request, HttpServletResponse response, @RequestParam("appId") String appId, @RequestParam(value = "appVersion", required = false) String appVersion, @RequestParam("id") String id, @RequestParam(required = false) String json) throws Exception {
        String view = "dbuilder/view";

        // Builder preview renders a datalist (including script-capable binders) from a request-supplied
        // definition, either the "json" parameter or the list's encoded json parameter read by
        // parseFromJsonParameter. CSRFGuard leaves GET unprotected, so a victim designer following a
        // cross-site link would render an attacker-supplied definition; require a valid CSRF token
        // whenever the request carries a definition. The builder's preview is a form POST that carries
        // the token in its body. The default table's paging, sort and export links copy every request
        // parameter, so they carry both the definition and that token and pass this check. Links built
        // by DataListTemplate and the filter form carry neither (the template strips the token), so
        // they render without a definition and are left to the designer check below.
        if (hasRequestDefinition(request, id, json) && !SecurityUtil.validateCsrfToken(request)) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return null;
        }

        // get current app to set into thread
        AppDefinition appDef = appService.getAppDefinition(appId, appVersion);

        if (appDef == null || !AppUtil.isAppEditableByCurrentUser(appDef)) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return null;
        }

        if ("1".equals(request.getParameter("exportPreview"))) {
            // the export preview of List Builder, Export, Edit Header & Footer: the first rows only,
            // shown in the browser (see DataListExportSettings.PREVIEW_ROWS_ATTRIBUTE)
            request.setAttribute(DataListExportSettings.PREVIEW_ROWS_ATTRIBUTE, DataListExportSettings.PREVIEW_ROWS);
        }

        try {
            // get data list
            DataList dataList = new DataList();
            if (json != null && !json.trim().isEmpty()) {
                
                String tempJson = json;
                if (tempJson.contains(SecurityUtil.ENVELOPE) || tempJson.contains(PropertyUtil.PASSWORD_PROTECTED_VALUE)) {
                    DatalistDefinition datalistDef = datalistDefinitionDao.loadById(id, appDef);

                    if (datalistDef != null) {
                        tempJson = PropertyUtil.propertiesJsonStoreProcessing(datalistDef.getJson(), tempJson);
                    }
                }
                
                dataList = dataListService.fromJson(tempJson);
                dataList.setUseSession(false);
                map.addAttribute("json", json);
            } else {
                dataList = parseFromJsonParameter(map, dataList, id, request);
            }

            map.addAttribute("dataList", dataList);

        } catch (Exception ex) {
            StringWriter out = new StringWriter();
            ex.printStackTrace(new PrintWriter(out));
            String message = ex.toString();
            message += "\r\n<pre class=\"stacktrace\">" + out.getBuffer() + "</pre>";
            map.addAttribute("error", message);
        }

        // set map into model to be used in the JSP template
        map.addAttribute("properties", new HashMap(map));
        map.addAttribute("appId", appDef.getAppId());
        
        response.addHeader("X-XSS-Protection", "0");
        
        return view;
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:appVersion)/builder/actions")
    public void getBuilderDataActionList(ModelMap map, Writer writer, @RequestParam("appId") String appId, @RequestParam(required = false) String appVersion, HttpServletRequest request) throws Exception {
        appService.getAppDefinition(appId, appVersion);
        JSONObject jsonObject = new JSONObject();

        // get available binders
        DataListAction[] actions = dataListService.getAvailableActions();

        Collection<Object> collection = new ArrayList<Object>();
        for (DataListAction action : actions) {
            Plugin p = (Plugin) action;
            HashMap hm = new HashMap();
            hm.put("name", p.getName());
            hm.put("label", p.getI18nLabel());
            hm.put("className", action.getClassName());
            if (action instanceof PropertyEditable) {
                String propertyOptions = ((PropertyEditable) action).getPropertyOptions();
                if (propertyOptions != null && !propertyOptions.isEmpty()) {
                    hm.put("propertyOptions", PropertyUtil.injectHelpLink(p.getHelpLink(), propertyOptions));
                }
            }
            hm.put("type", "text");
            hm.put("supportColumn", action.supportColumn());
            hm.put("supportRow", action.supportRow());
            hm.put("supportList", action.supportList());
            hm.put("developerMode", ((DefaultPlugin) action).getDeveloperMode());
            hm.put("icon", (action instanceof DataListActionDefault)?(((DataListActionDefault) action).getIcon()):"");
            hm.put("defaultPropertyValues", (action instanceof DataListActionDefault)?(((DataListActionDefault) action).getDefaultPropertyValues()):PropertyUtil.getDefaultPropertyValues(action.getPropertyOptions()));
            collection.add(hm);
        }
        jsonObject.accumulate("actions", collection);
        
        //get available display columns
        DataListDisplayColumn[] columns = dataListService.getAvailableDisplayColumns();
        JSONArray disArr = new JSONArray();
        for (DataListDisplayColumn column : columns) {
            Plugin p = (Plugin) column;
            HashMap hm = new HashMap();
            hm.put("name", p.getName());
            hm.put("label", p.getI18nLabel());
            hm.put("className", column.getClassName());
            if (column instanceof PropertyEditable) {
                String propertyOptions = ((PropertyEditable) column).getPropertyOptions();
                if (propertyOptions == null || propertyOptions.isEmpty()) {
                    propertyOptions = "[{\"title\":\""+p.getI18nLabel()+"\", \"properties\" :[]}]";
                }
                hm.put("propertyOptions", PropertyUtil.injectHelpLink(p.getHelpLink(), propertyOptions));
                hm.put("defaultPropertyValues", (column instanceof DataListDisplayColumnDefault)?(((DataListDisplayColumnDefault) column).getDefaultPropertyValues()):PropertyUtil.getDefaultPropertyValues(propertyOptions));
            }
            hm.put("icon", column.getIcon());
            hm.put("jscomponent", column.getBuilderJavaScriptComponent());
            disArr.put(hm);
        }
        jsonObject.put("displayColumns", disArr);
        
        jsonObject.write(writer);
    }

    @RequestMapping(value = "/json/console/app/(*:appId)/(~:appVersion)/builder/binder/columns", method = RequestMethod.POST)
    public void getBuilderDataColumnList(ModelMap map, Writer writer, @RequestParam("appId") String appId, @RequestParam(required = false) String appVersion, @RequestParam String id, @RequestParam String binderId, @RequestParam String binderJson, HttpServletRequest request, @RequestParam(required = false) Boolean retrieveSample, HttpServletResponse response) throws Exception {
        // POST-only, but served from "/web/json/*", which CSRFGuard excludes, so a cross-site form
        // POST would not be token-checked; validate the token here (the builder sends it on every XHR).
        if (!SecurityUtil.validateCsrfToken(request)) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        AppDefinition appDef = appService.getAppDefinition(appId, appVersion);

        // Building a binder from request JSON evaluates its column/data scripts; restrict to users
        // authorized to design the app so untrusted callers cannot run scripts.
        if (appDef == null || !AppUtil.isAppEditableByCurrentUser(appDef)) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }

        JSONObject jsonObject = new JSONObject();

        // get data list
        DataList dataList = new DataList();

        // parse JSON from request if available
        dataList = parseFromJsonParameter(map, dataList, id, request);

        // get binder from request
        DataListBinder binder = createDataListBinderFromRequestInternal(appDef, id, binderId, binderJson);
        if (binder != null) {
            dataList.setBinder(binder);
        }

        DataListColumn[] sourceColumns = (binder != null) ? binder.getColumns() : new DataListColumn[0];
 
        // sort columns by label
        List<DataListColumn> binderColumnList = Arrays.asList(sourceColumns);
        Collections.sort(binderColumnList, new Comparator<DataListColumn>() {

            public int compare(DataListColumn o1, DataListColumn o2) {
                return o1.getLabel().toLowerCase().compareTo(o2.getLabel().toLowerCase());
            }
        });
        
        Collection<String> columnNameList = new HashSet<String>();
        DataListColumn[] targetColumns = dataList.getColumns();
        if (targetColumns != null) {
            for (DataListColumn selectedColumn : targetColumns) {
                columnNameList.add(selectedColumn.getName());
            }
        }
        for (Iterator i = binderColumnList.iterator(); i.hasNext();) {
            DataListColumn column = (DataListColumn) i.next();
            if (columnNameList.contains(column.getName())) {
                i.remove();
            }
        }
        sourceColumns = (DataListColumn[]) binderColumnList.toArray(new DataListColumn[0]);
        DataList sourceDataList = new DataList();
        sourceDataList.setColumns(sourceColumns);

        Collection<Object> collection = new ArrayList<Object>();
        for (DataListColumn sourceColumn : sourceColumns) {
            HashMap hm = new HashMap();
            hm.put("name", sourceColumn.getName());
            hm.put("label", sourceColumn.getLabel());
            hm.put("displayLabel", StringUtil.stripHtmlRelaxed(AppUtil.processHashVariable(sourceColumn.getLabel(), null, null, null, appDef)));
            hm.put("sortable", true);
            hm.put("filterable", sourceColumn.isFilterable());
            hm.put("type", (sourceColumn.getType() != null)?sourceColumn.getType():"");
            collection.add(hm);
        }
        jsonObject.accumulate("columns", collection);
        
        if (retrieveSample != null && retrieveSample) {
            DataListCollection sample = binder.getData(sourceDataList, binder.getProperties(), new DataListFilterQueryObject[0], null, null, 0, 1);
            if (sample != null && sample.size() > 0) {
                Object obj = sample.get(0);
                JSONObject sampleObj = new JSONObject();
                for (DataListColumn sourceColumn : sourceColumns) {
                    Object value = DataListService.evaluateColumnValueFromRow(obj, sourceColumn.getName());
                    sampleObj.put(sourceColumn.getName(), value);
                }

                jsonObject.put("sample", sampleObj);
            }
        }
        
        jsonObject.write(writer);
    }
    
    @RequestMapping(value = "/dbuilder/getRenderingTemplate", method = RequestMethod.POST)
    public void getRenderingTemplate(ModelMap model, Writer writer, @RequestParam("json") String json, @RequestParam("listId") String listId) throws Exception {
        try {
            json = AppUtil.replaceAppMessages(json, StringUtil.TYPE_JSON);
            JSONObject obj = new JSONObject(json);
        
            PluginManager pluginManager = (PluginManager) AppUtil.getApplicationContext().getBean("pluginManager");
            if (obj.has("className")) {
                String className = obj.getString("className");
                DataListTemplate template = (DataListTemplate) pluginManager.getPlugin(className);
                if (template != null) {
                    DataList datalist = new DataList();
                    datalist.setId(listId);
                    template.setDatalist(datalist);
                    
                    if (!obj.isNull(FormUtil.PROPERTY_PROPERTIES)) {
                        JSONObject objProperty = obj.getJSONObject(FormUtil.PROPERTY_PROPERTIES);
                        template.setProperties(PropertyUtil.getProperties(objProperty));
                    }
                    
                    
                    //Handle template styling
                    Map<String, String> styles = new HashMap<String, String>();
                    styles.put("MOBILE_STYLE", "");
                    styles.put("TABLET_STYLE", "");
                    styles.put("STYLE", "");
                    
                    Map<String, String> templateStyles = template.getStyles();
                    for (String key : templateStyles.keySet()) {
                        styles.put(key, styles.get(key) + " " + templateStyles.get(key));
                    }
                    String css = styles.get("STYLE");
                    if (!styles.get("TABLET_STYLE").isEmpty()) {
                        css +=  "@media (max-width: 991px) {" + styles.get("TABLET_STYLE") + "}";
                    }
                    if (!styles.get("MOBILE_STYLE").isEmpty()) {
                        css +=  "@media (max-width: 767px) {" + styles.get("MOBILE_STYLE") + "}";
                    }
                    if (!css.isEmpty()) {
                        css = "<style>"+ css + "</style>";
                    }
                    
                    writer.write(css + template.getTemplate());
                }
            }
        } catch (Exception e) {
            LogUtil.error(DatalistBuilderWebController.class.getName(), e, "");
        }
    }
    
    @RequestMapping(value = "/dbuilder/getFormatterTemplate", method = RequestMethod.POST)
    public void getColumnFormatterTemplate(ModelMap map, Writer writer, @RequestParam("appId") String appId, @RequestParam(required = false) String appVersion, @RequestParam String listId, @RequestParam String value, @RequestParam String row, @RequestParam String column, @RequestParam String binderId, @RequestParam String binderJson, HttpServletRequest request, HttpServletResponse response) throws Exception {
        AppDefinition appDef = appService.getAppDefinition(appId, appVersion);

        // Formatting a column from request JSON evaluates its formatter/column scripts; restrict to
        // users authorized to design the app so untrusted callers cannot run scripts.
        if (appDef == null || !AppUtil.isAppEditableByCurrentUser(appDef)) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        try {
            // get data list
            DataList dataList = new DataList();

            // parse JSON from request if available
            dataList = parseFromJsonParameter(map, dataList, listId, request);

            // get binder from request
            DataListBinder binder = createDataListBinderFromRequestInternal(appDef, listId, binderId, binderJson);
            if (binder != null) {
                dataList.setBinder(binder);
            }
            
            DataListColumn c;
            Map rowData = PropertyUtil.getPropertiesValueFromJson(row);
            DataListDecorator deco = new DataListDecorator(dataList);
            JSONObject jsonObject = new JSONObject();
            JSONObject colObj = new JSONObject(column);
            
            if (colObj.has(JsonUtil.PROPERTY_CLASS_NAME)) {
                c = JsonUtil.parseDisplayColumnFromJsonObject(colObj, Permission.DEFAULT);
                ((DataListDisplayColumnProxy) c).setDatalist(dataList);
                value = ((DataListDisplayColumnProxy) c).getRowValue(rowData, 0);
            } else {
                c = JsonUtil.parseColumnFromJsonObject(colObj, Permission.DEFAULT);
            }
            String formatted = deco.formatColumn(c, rowData, value);

            jsonObject.accumulate("formatted", formatted);
            jsonObject.write(writer);
        } catch (Exception e) {
            LogUtil.error(DatalistBuilderWebController.class.getName(), e, "");
        }
    }

    @RequestMapping("/dbuilder/getFilterTemplate")
    public String getBuilderFilterTemplate(ModelMap model, HttpServletRequest request, HttpServletResponse response, @RequestParam("json") String json) throws Exception {
        // Renders a filter type plugin template from request JSON; CSRFGuard leaves GET unprotected,
        // so require a valid CSRF token (sent by the builder) to block cross-site rendering.
        if (!SecurityUtil.validateCsrfToken(request)) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return null;
        }
        Map<String, Object> obj = PropertyUtil.getPropertiesValueFromJson(json);
        DataListFilter filter = new DataListFilter();
        filter.setLabel(obj.get("label").toString());
        filter.setName(obj.get("name").toString());
        if (obj.get("operator") != null) {
            filter.setOperator(obj.get("operator").toString());
        }
        if (obj.get("type") != null) {
            Map typeMap = (Map) obj.get("type");
            DataListFilterType type = (DataListFilterType) pluginManager.getPlugin(typeMap.get("className").toString());
            if (type != null) {
                if (!"{}".equals(typeMap.get("properties"))) {
                    type.setProperties((Map) typeMap.get("properties"));
                }
                filter.setType(type);
            }
        }

        model.addAttribute("template", filter.getType().getTemplate(new DataList(), filter.getName(), filter.getLabel()));
        return "dbuilder/filterTmplate";
    }

    protected DataListBinder createDataListBinderFromRequestInternal(AppDefinition appDef, String datalistId, String binderId, String binderJson) {
        DataListBinder binder = null;
        if (binderId != null && binderId.trim().length() > 0) {
            // create binder
            binder = dataListService.getBinder(binderId);
            
            if (binder != null) {
                if (binderJson.contains(SecurityUtil.ENVELOPE) || binderJson.contains(PropertyUtil.PASSWORD_PROTECTED_VALUE)) {
                    DatalistDefinition datalistDef = datalistDefinitionDao.loadById(datalistId, appDef);

                    if (datalistDef != null) {
                        binderJson = PropertyUtil.propertiesJsonStoreProcessing(datalistDef.getJson(), binderJson);
                    }
                }

                if (binderJson != null && binderJson.length() > 2) {
                    binder.setProperties(PropertyUtil.getPropertiesValueFromJson(binderJson));
                }
            }
        }
        return binder;
    }

    /**
     * Whether the request supplies a datalist definition of its own, in the "json" parameter or in
     * the list's encoded json parameter that {@link #parseFromJsonParameter} reads.
     */
    protected static boolean hasRequestDefinition(HttpServletRequest request, String id, String json) {
        if (json != null && !json.trim().isEmpty()) {
            return true;
        }
        String encodedJson = request.getParameter(new DataListParamEncoder(id).encodeParameterName("json"));
        return encodedJson != null && !encodedJson.trim().isEmpty();
    }

    protected DataList parseFromJsonParameter(ModelMap map, DataList dataList, String id, HttpServletRequest request) {
        // get parameters

        String jsonParam = new DataListParamEncoder(id).encodeParameterName("json");
        String json = request.getParameter(jsonParam);

        // use preview json if available
        if (json != null && json.trim().length() > 0) {
            try {
                String tempJson = json;
                if (tempJson.contains(SecurityUtil.ENVELOPE) || tempJson.contains(PropertyUtil.PASSWORD_PROTECTED_VALUE)) {
                    AppDefinition appDef = AppUtil.getCurrentAppDefinition();
                    DatalistDefinition datalist = datalistDefinitionDao.loadById(id, appDef);

                    if (datalist != null) {
                        tempJson = PropertyUtil.propertiesJsonStoreProcessing(datalist.getJson(), tempJson);
                    }
                }
                
                dataList = dataListService.fromJson(tempJson);
                dataList.setId(id);
            } catch (Exception ex) {
                map.addAttribute("dataListError", ex.toString());
            }
        }/* else {
        json = dataListService.toJson(dataList);
        }*/

        String jsonEncoded = null;
        try {
            if (json != null) {
                jsonEncoded = URLEncoder.encode(json, "UTF-8");
            }
        } catch (Exception ex) {
            LogUtil.error(this.getClass().getName(), ex, "parseFromJsonParameter Error!");
        }

        // set for view
        map.addAttribute("json", json);
        map.addAttribute("jsonEncoded", jsonEncoded);
        map.addAttribute("jsonParam", jsonParam);
        return dataList;
    }
    
    @RequestMapping("/app/(*:appId)/(~:appVersion)/datalist/embed")
    public String embedDatalist(ModelMap model, HttpServletResponse response, @RequestParam("appId") String appId, @RequestParam(value = "appVersion", required = false) String version, HttpServletRequest request, @RequestParam("_submitButtonLabel") String buttonLabel, @RequestParam("_callback") String callback, @RequestParam("_setting") String callbackSetting, @RequestParam(required = false) String id, @RequestParam(value = "_listId", required = false) String listId, @RequestParam(value = "_type", required = false) String selectionType) throws JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        
        if (appDef == null) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return null;
        }
        
        String nonce = request.getParameter("_nonce");
        if (!SecurityUtil.verifyNonce(nonce, new String[]{"EmbedList", appDef.getAppId(), appDef.getVersion().toString(), listId})) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return null;
        }
        
        DatalistDefinition datalistDefinition = datalistDefinitionDao.loadById(listId, appDef);
        
        if (datalistDefinition == null) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return null;
        }
        
        String json = datalistDefinition.getJson();
        String escapedJson = StringEscapeUtils.escapeJavaScript(json);
        DataList dataList = dataListService.fromJson(json);
        dataList.setSelectionType(selectionType);
        
        if (buttonLabel.isEmpty()) {
            buttonLabel = ResourceBundleUtil.getMessage("general.method.label.submit");
        }
        
        model.addAttribute("id", id);
        model.addAttribute("appId", appDef.getAppId());
        model.addAttribute("appVersion", appDef.getVersion().toString());
        model.addAttribute("json", escapedJson);
        model.addAttribute("buttonLabel", buttonLabel);
        model.addAttribute("dataList", dataList);
        model.addAttribute("setting", callbackSetting);
        model.addAttribute("callback", callback);
        
        if (request.getParameter("_mapp") != null) {
            String origin = request.getHeader("Origin");
            if (origin != null) {
                origin = origin.replace("\n", "").replace("\r", "");
            }
            response.setHeader("Access-Control-Allow-Origin", origin);
            response.setHeader("Access-Control-Allow-Credentials", "true");
            response.setHeader("Content-type", "application/xml");
        
            return "mapp/embedDatalist";
        } else {   
            return "dbuilder/embedDatalist";
        }
    }
}
