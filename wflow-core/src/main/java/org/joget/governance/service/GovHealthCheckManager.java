package org.joget.governance.service;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializationContext;
import com.google.gson.JsonSerializer;
import com.google.gson.reflect.TypeToken;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.File;
import java.lang.reflect.Type;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ScheduledFuture;
import org.apache.commons.io.FileUtils;
import org.aspectj.util.FileUtil;
import org.joget.apps.app.lib.EmailTool;
import org.joget.apps.app.service.AppUtil;
import org.joget.commons.spring.model.Setting;
import org.joget.commons.util.ApplicationContextState;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.ResourceBundleUtil;
import org.joget.commons.util.ServerUtil;
import org.joget.commons.util.SetupManager;
import org.joget.commons.util.StringUtil;
import org.joget.governance.model.GovHealthCheck;
import org.joget.governance.model.GovHealthCheckAction;
import org.joget.governance.model.GovHealthCheckActionProvider;
import org.joget.governance.model.GovHealthCheckActionResult;
import org.joget.governance.model.GovHealthCheckResult;
import org.joget.governance.model.GovHealthCheckResult.Detail;
import org.joget.governance.model.GovHealthCheckResult.Status;
import org.joget.governance.model.GovHealthCheckTask;
import org.joget.plugin.base.Plugin;
import org.joget.plugin.base.PluginManager;
import org.joget.plugin.base.ProfilePluginCache;
import org.joget.plugin.property.model.PropertyEditable;
import org.joget.plugin.property.service.PropertyUtil;
import org.json.JSONObject;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;

// #2261: restored @Lazy after a real regression -- removing it (reasoning at the time: "the
// explicit govHealthCheckManager entry in appsApplicationContext.xml is the effective bean
// definition, this annotation is a stale no-op for the same bean id") was only true in a Spring
// context that ALSO loads appsApplicationContext.xml. In any OTHER context that just does
// <context:component-scan base-package="org.joget"/> without importing that file (confirmed live:
// wflow-eventstream-kafka's own narrow test context, which only imports wfengineApplicationContext
// .xml), the component scan is the ONLY registration for this class -- without @Lazy, Spring's own
// preInstantiateSingletons() now tries to eagerly construct it there too, and fails with
// UnsatisfiedDependencyException (no ThreadPoolTaskScheduler/SetupManager bean in that narrower
// context to satisfy the constructor). @Lazy defers that attempt until something actually asks for
// this bean by name, which nothing in that unrelated test ever does.
@Service
@Lazy
public class GovHealthCheckManager implements SmartInitializingSingleton {
    
    public static final long INTERVAL_MINIMUM = 300; // 5 mins
    public static final String SETTING = "governanceCheckerInterval";
    public static final String DEACTIVATE_PREFIX = "governance_deactivate_";
    protected static final long STARTUP_DELAY = 30000L;
    // #2475: the tasks released after startup start this far apart (a different phase for each
    // tenant, kept in every period), cycling over STARTUP_STAGGER_SLOTS offsets so that the spread
    // stays under a minute however many tenants there are
    protected static final long STARTUP_STAGGER = 3000L;
    protected static final int STARTUP_STAGGER_SLOTS = 20;
    
    @Autowired
    PluginManager pluginManager;
    
    protected SetupManager setupManager;
    protected ThreadPoolTaskScheduler govHealthCheckScheduler;
    protected SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd_hhmmss");
    protected Map<String, GovHealthCheckTask> tasks = new HashMap<String, GovHealthCheckTask>();
    protected Map<String, Map<String, GovHealthCheckResult>> lastResults = new HashMap<String, Map<String, GovHealthCheckResult>>();
    protected Map<String, String> lastResultsJson = new HashMap<String, String>();
    protected Map<String, String> serverBase = new HashMap<String, String>();
    
    // #2475: tasks are handed to the scheduler only once the application context has created its
    // singletons. Until then they are parked here, and so is a task the release could not schedule.
    // scheduleLock guards the parked tasks, schedulingOpen and every change of a task's schedule.
    // ScheduledFuture.cancel is called after the lock is released: the lock is node-wide, and a
    // task's future can be set by plugin code.
    private final Object scheduleLock = new Object();
    private boolean schedulingOpen;
    private final Map<GovHealthCheckTask, ParkedTask> parkedTasks = new LinkedHashMap<GovHealthCheckTask, ParkedTask>();

    public GovHealthCheckManager(ThreadPoolTaskScheduler govHealthCheckScheduler, SetupManager setupManager) {
        this.setupManager = setupManager;
        this.govHealthCheckScheduler = govHealthCheckScheduler;
        // created lazily after the context has refreshed: schedule at once, as before
        this.schedulingOpen = ApplicationContextState.isRefreshed(AppUtil.getApplicationContext());
        
        if (HostManager.isVirtualHostEnabled()) {
            // find all profiles and start threads
            Properties profiles = DynamicDataSourceManager.getProfileProperties();
            Set<String> profileSet = new HashSet(profiles.values());
            for (String profile : profileSet) {
                if (profile.contains(",")) {
                    continue;
                }
                // `switched` guards the finally's own resetProfile() call: HostManager
                // .setCurrentProfile only pushes a restore entry AFTER its own permission check
                // succeeds, so a REFUSED setCurrentProfile leaves nothing on the stack for this
                // iteration at all. Calling resetProfile() unconditionally in that case (the
                // previous shape of this loop) would pop/restore whatever entry some OUTER,
                // unrelated scope had already pushed -- corrupting that caller's own restore chain
                // instead of doing nothing.
                boolean switched = false;
                try {
                    HostManager.setCurrentProfile(profile);
                    switched = true;
                    initChecker();
                } catch(Exception e) {
                    LogUtil.error(getClass().getName(), e, "Error initializing GovHealthCheckManager for " + profile);
                } finally {
                    if (switched) {
                        HostManager.resetProfile();
                    }
                }
            }
        }
        else if (DynamicDataSourceManager.getCurrentProfile() == null) {
            // no datasource profile configured yet (fresh install before /setup): there are no
            // settings to read, and the setup wizard rebuilds the application context afterwards
            LogUtil.info(getClass().getName(), "No datasource profile configured, governance health check not started");
        }
        else {
            // start current profile
            initChecker();
        }
    }
    
    protected String getProfile() {
        String profile = null;
        try {
            profile = DynamicDataSourceManager.getCurrentProfile();
        } catch (Exception e) {
            LogUtil.debug(ProfilePluginCache.class.getName(), profile);
        }
        if (profile == null) {
            profile = DynamicDataSourceManager.DEFAULT_PROFILE;
        }
        return profile;
    }
    
    public GovHealthCheckTask getTask() {
        return tasks.get(getProfile());
    }
    
    public Map<String, GovHealthCheckResult> getLastResults() {
        return lastResults.get(getProfile());
    }
    
    public void setTask(GovHealthCheckTask task) {
        tasks.put(getProfile(), task);
    }
    
    protected String getFilepath(String name) {
        String serverName = ServerUtil.getServerName();
        return getFilepathByServer(name, serverName);
    }
    
    protected String getFilepathByServer(String name, String serverName) {
        if (serverName != null && !serverName.isEmpty()) {
            serverName = serverName + File.separator;
        }
        return SetupManager.getBaseDirectory() + File.separator + "app_governance" + File.separator + serverName + name + ".json";
    }
    
    public void setLastResults(Map<String, GovHealthCheckResult> lastResult) {
        String profile = getProfile();
        lastResults.put(profile, lastResult);
        Date timestamp = lastResult.get("lastCheckDate").getTimestamp();
        
        Gson gson = new GsonBuilder()
                .setPrettyPrinting()
                .registerTypeAdapter(Date.class, new JsonSerializer<Date>() {
                    @Override
                    public JsonElement serialize(Date date, Type typeOfSrc, JsonSerializationContext context) {
                        // convert date to long
                        return new JsonPrimitive(date.getTime());
                    }
                }).create();
        
        String lastResultJson = gson.toJson(lastResult);
        lastResultsJson.put(profile, lastResultJson);
        
        try {
            File path = new File(getFilepath("latest"));
            if (!path.getParentFile().exists()) {
                path.getParentFile().mkdirs();
            }
            FileUtils.writeStringToFile(path, lastResultJson, "UTF-8");
            
            File path2 = new File(getFilepath(sdf.format(timestamp)));
            if (!path2.getParentFile().exists()) {
                path2.getParentFile().mkdirs();
            }
            FileUtils.writeStringToFile(path2, lastResultJson, "UTF-8");
        } catch (Exception e) {
            LogUtil.error(GovHealthCheckManager.class.getName(), e, "");
        } 
    }
    
    public String getLastResultsJson() {
        String json = lastResultsJson.get(getProfile());
        if (json == null) {
            json = "";
        }
        return json;
    }
    
    public String getLastResultsJson(String serverName) {
        String json = lastResultsJson.get(getProfile());
        if (json == null) {
            json = "";
        }
        return json;
    }
    
    public Map<String, List<GovHealthCheck>> getGovHealthChecker() {
        Map<String, List<GovHealthCheck>> categoryMap = new TreeMap<String, List<GovHealthCheck>>();

        // get available elements from the plugin manager
        Collection<Plugin> elementList = pluginManager.list(GovHealthCheck.class);

        for (Plugin element : elementList) {
            GovHealthCheck checker = (GovHealthCheck) element;
            PropertyEditable pe = (PropertyEditable) element;
            
            String deactivate = setupManager.getSettingValue(DEACTIVATE_PREFIX + pe.getClassName());
            pe.setProperty("deactivated", Boolean.toString(deactivate != null && deactivate.equals("true")));
            
            // get element list for the the category
            String category = checker.getCategory();
            List<GovHealthCheck> list = categoryMap.get(category);
            
            if (list == null) {
                list = new ArrayList<GovHealthCheck>();
                categoryMap.put(category, list);
            }

            // add element to the list
            list.add(checker);
        }
        
        for (String c : categoryMap.keySet()) {
            // sort by position
            Collections.sort(categoryMap.get(c), new Comparator<GovHealthCheck>() {

                @Override
                public int compare(GovHealthCheck o1, GovHealthCheck o2) {
                    return o1.getSortPriority().compareTo(o2.getSortPriority());
                }
            });
        }

        return categoryMap;
    }
    
    public void activate(String pluginClass) {
        setupManager.deleteSetting(DEACTIVATE_PREFIX + pluginClass);
    }
    
    public void deactivate(String pluginClass) {
        Setting deactivate = setupManager.getSettingByProperty(DEACTIVATE_PREFIX + pluginClass);
        if (deactivate == null) {
            deactivate = new Setting();
            deactivate.setProperty(DEACTIVATE_PREFIX + pluginClass);
        }
        deactivate.setValue("true");
        setupManager.saveSetting(deactivate);
    }
    
    public String suppress(String pluginClass, String detail) {
        Map<String, GovHealthCheckResult> prevResults = getLastResults();
        if (prevResults != null && prevResults.containsKey(pluginClass)) {
            GovHealthCheckResult result = prevResults.get(pluginClass);
            
            if (result != null && !result.getDetails().isEmpty()) {
                boolean allSuppressed = true;
                for (Detail d : result.getDetails()) {
                    if (detail.equals(StringUtil.stripAllHtmlTag(d.getDetail()))) {
                        d.setSuppressed(true);
                    }
                    
                    if (!d.getSuppressed()) {
                        allSuppressed = false;
                    }
                }
                
                if (allSuppressed) {
                    result.setStatus(Status.PASS);
                }
                
                setLastResults(prevResults);
            }
        }
        
        return getLastResultsJson();
    }
    
    /**
     * Find the action based on action id and plugin class and perform the action
     * 
     * @param pluginClass
     * @param detail
     * @param actionId
     * @param request
     * @param response
     * @return null if the http response is handled by the action itself.
     */
    public String performAction(String pluginClass, String detail, String actionId, HttpServletRequest request, HttpServletResponse response) {
        GovHealthCheck checker = (GovHealthCheck) pluginManager.getPlugin(pluginClass);
        GovHealthCheckActionResult actionResult = null;
        GovHealthCheckAction action = null;
        
        if (checker != null && checker instanceof GovHealthCheckActionProvider) {
            GovHealthCheckActionProvider provider = (GovHealthCheckActionProvider) checker;
            
            //find the action
            List<GovHealthCheckAction> actions = provider.getActions();
            for (GovHealthCheckAction a : actions) {
                if (a.getId().equals(actionId)) {
                    action = a;
                    break;
                }
            }
        }
        
        if (action != null) {
            actionResult = action.perform(pluginClass, detail, request, response);
        } else { 
            LogUtil.debug(GovHealthCheckAction.class.getName(), "No handler defined for action: " + actionId);
            actionResult = GovHealthCheckActionResult.fail(false, ResourceBundleUtil.getMessage("console.governance.actionNotFound"));
        }
        
        if (actionResult != null) {
            JSONObject jsonResult = new JSONObject();
            jsonResult.put("success", actionResult.isSuccess());
            if (actionResult.getRedirectUrl() != null && !actionResult.getRedirectUrl().isEmpty()) {
                jsonResult.put("redirectUrl", actionResult.getRedirectUrl());
            }
            if (actionResult.getMessage() != null && !actionResult.getMessage().isEmpty()) {
                jsonResult.put("message", actionResult.getMessage());
            }
            
            if (actionResult.isRemoveFromResult()) {
                Map<String, GovHealthCheckResult> prevResults = getLastResults();
                if (prevResults != null && prevResults.containsKey(pluginClass)) {
                    GovHealthCheckResult result = prevResults.get(pluginClass);

                    if (result != null && !result.getDetails().isEmpty()) {
                        boolean allSuppressed = true;

                        //remove the detail
                        result.getDetails().removeIf(d -> detail.equals(StringUtil.stripAllHtmlTag(d.getDetail())));

                        for (Detail d : result.getDetails()) {
                            if (!d.getSuppressed()) {
                                allSuppressed = false;
                            }
                        }

                        if (allSuppressed) {
                            result.setStatus(Status.PASS);
                        }

                        setLastResults(prevResults);
                    }
                }
                
                jsonResult.put("result", getLastResultsJson());
            }
            
            return jsonResult.toString();
        }
        return null;
    }
    
    public static List<GovHealthCheckAction> getActions(GovHealthCheck checker) {
        if (checker instanceof GovHealthCheckActionProvider) {
            return ((GovHealthCheckActionProvider) checker).getActions();
        }
        return null;
    }
    
    public void cleanData() {
        File dir = new File(SetupManager.getBaseDirectory() + File.separator + "app_governance");
        if (dir.exists()) {
            FileUtil.deleteContents(dir);
        }
        lastResultsJson.clear();
    }
    
    public final void initChecker() {
        String checkerInterval = setupManager.getSettingValue(SETTING);
        // the first run is delayed; while the context is still starting the task is parked, see afterSingletonsInstantiated
        startChecker(checkerInterval, STARTUP_DELAY);
        
        try {
            String lastResultJson = readResultsByServer(null);
            if (lastResultJson != null && !lastResultJson.isEmpty()) {
                Gson gson = new GsonBuilder()
                    .registerTypeAdapter(Date.class, new JsonDeserializer<Date>() {
                        @Override
                        public Date deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
                            // convert long to date
                            return new Date(json.getAsLong());
                        }
                    }).create();
                Map<String, GovHealthCheckResult> lastResult = gson.fromJson(lastResultJson, new TypeToken<Map<String, GovHealthCheckResult>>(){}.getType());
                
                String profile = getProfile();
                lastResults.put(profile, lastResult);
                lastResultsJson.put(profile, lastResultJson);
            }
        } catch (Exception e) {
            LogUtil.error(GovHealthCheckManager.class.getName(), e, "");
        }
    }
    
    public String readResultsByServer(String serverName) {
        if (serverName == null) {
            serverName = ServerUtil.getServerName();
        }
        try {
            File file = new File(getFilepathByServer("latest", serverName));
            if (file.exists()) {
                return FileUtils.readFileToString(file, "UTF-8");
            }
        } catch (Exception e) {
            LogUtil.error(GovHealthCheckManager.class.getName(), e, "");
        }
        return null;
    }
    
    public String getServerBaseUrl() {
        if (HostManager.isVirtualHostEnabled()) {
            String profile = getProfile();
            if (!serverBase.containsKey(profile)) {
                Properties profiles = DynamicDataSourceManager.getProfileProperties();
                for (String key : profiles.stringPropertyNames()) {
                    String p = profiles.getProperty(key);
                    if (!p.isEmpty() && !p.contains(",")) {
                        serverBase.put(p, key);
                    }
                }
            }
            return serverBase.get(profile);
        } else {
            return "";
        }
    }
    
    public String getCheckInterval() {
        return normalizeCheckInterval(setupManager.getSettingValue(SETTING));
    }
    
    /**
     * The check interval is a whole number of seconds; anything else (empty, negative, too long
     * or non-numeric) is treated as "0" (disabled), so only digits are ever stored or rendered.
     */
    public static String normalizeCheckInterval(String interval) {
        if (interval != null) {
            interval = interval.trim();
            if (interval.matches("[0-9]{1,18}")) {
                return Long.toString(Long.parseLong(interval));
            }
        }
        return "0";
    }
    
    public long getCheckIntervalInMs() {
        try {
            return Long.parseLong(getCheckInterval());
        } catch (Exception e) {}
        return 0;
    }
    
    public void updateCheckInterval(String interval) {
        interval = normalizeCheckInterval(interval);
        Setting setting = setupManager.getSettingByProperty(SETTING);
        if (setting == null) {
            setting = new Setting();
            setting.setProperty(SETTING);
        }
        setting.setValue(interval);
        
        setupManager.saveSetting(setting);
        startChecker(interval, null);
    }
    
    public final void stopChecker() {
        GovHealthCheckTask task = getTask();
        if (task != null) {
            ScheduledFuture scheduledFuture;
            synchronized (scheduleLock) {
                parkedTasks.remove(task);
                scheduledFuture = task.getScheduledFuture();
                task.setScheduledFuture(null);
            }
            if (scheduledFuture != null) {
                // do not interrupt a check that is already running: an interrupt during its database I/O
                // (e.g. APM data in Glowroot's H2 store) closes that database for the rest of the JVM's life
                scheduledFuture.cancel(false);
            }
            LogUtil.debug(GovHealthCheckManager.class.getName(), "Gov Health Checker stopped");
        }
    }
    
    public final void startChecker(String intervalStr, Long delay) {
        long interval = 0;
        if (intervalStr != null && intervalStr.trim().length() > 0) {
            try {
                interval = Long.parseLong(intervalStr);
            } catch (Exception ex) {
                interval = 0;
            }
        }
        
        if (interval > 0) {
            if (interval < INTERVAL_MINIMUM) {
                interval = INTERVAL_MINIMUM;
            }
            
            GovHealthCheckTask task = getTask();
            if ((task != null && task.getInterval() != interval) || task == null || isParkedAfterStartup(task)) {
                stopChecker();
                
                if (task == null) {
                    task = new GovHealthCheckTask(interval);
                    setTask(task);
                }
                if (scheduleOrPark(task, delay, interval)) {
                    LogUtil.info(GovHealthCheckManager.class.getName(), "Gov Health Checker started");
                } else {
                    LogUtil.info(GovHealthCheckManager.class.getName(), "Gov Health Checker scheduled to start after startup");
                }
            }
        } else {
            stopChecker();
        }
    }
    
    /**
     * @return true when the task was scheduled, false when it was parked until startup has finished
     */
    private boolean scheduleOrPark(GovHealthCheckTask task, Long delay, long interval) {
        ScheduledFuture replaced;
        String profile = getProfile();
        synchronized (scheduleLock) {
            if (!schedulingOpen) {
                parkedTasks.put(task, new ParkedTask(interval, profile));
                return false;
            }
            replaced = schedule(task, delay, interval);
        }
        if (replaced != null) {
            replaced.cancel(false);
        }
        return true;
    }

    /**
     * Called with scheduleLock held. A task has at most one live schedule: returns the schedule this
     * one replaces (normally none, stopChecker has detached it), for the caller to cancel once it has
     * released the lock.
     */
    private ScheduledFuture schedule(GovHealthCheckTask task, Long delay, long interval) {
        ScheduledFuture previous = task.getScheduledFuture();
        ScheduledFuture scheduledFuture;
        if (delay != null) {
            scheduledFuture = govHealthCheckScheduler.scheduleAtFixedRate(task, new Date(System.currentTimeMillis() + delay), interval * 1000);
        } else {
            scheduledFuture = govHealthCheckScheduler.scheduleAtFixedRate(task, interval * 1000);
        }
        task.setScheduledFuture(scheduledFuture);
        return previous;
    }

    /** True for a task that is still parked although startup has finished: the release could not schedule it. */
    private boolean isParkedAfterStartup(GovHealthCheckTask task) {
        synchronized (scheduleLock) {
            return schedulingOpen && parkedTasks.containsKey(task);
        }
    }

    /**
     * Called by Spring on the startup thread once all singletons exist and bean creation is fully
     * locked again. Health check tasks must not run before this: they ask the context for lazy
     * DAOs, and doing that during startup can leave a DAO without its transaction proxy (#2475).
     * Only schedules, under the same lock as stopChecker/startChecker; the per-profile work stays
     * in the constructor. The first runs start STARTUP_DELAY from now, STARTUP_STAGGER apart. A
     * task that cannot be scheduled stays parked, and the next startChecker of its profile
     * schedules it, even with the same interval.
     */
    @Override
    public void afterSingletonsInstantiated() {
        int scheduled = 0;
        List<ScheduledFuture> replaced = new ArrayList<ScheduledFuture>();
        Map<ParkedTask, Exception> failed = new LinkedHashMap<ParkedTask, Exception>();
        synchronized (scheduleLock) {
            if (schedulingOpen) {
                return;
            }
            schedulingOpen = true;
            Iterator<Map.Entry<GovHealthCheckTask, ParkedTask>> parked = parkedTasks.entrySet().iterator();
            while (parked.hasNext()) {
                Map.Entry<GovHealthCheckTask, ParkedTask> entry = parked.next();
                long delay = STARTUP_DELAY + (scheduled % STARTUP_STAGGER_SLOTS) * STARTUP_STAGGER;
                try {
                    ScheduledFuture previous = schedule(entry.getKey(), delay, entry.getValue().interval);
                    if (previous != null) {
                        replaced.add(previous);
                    }
                    parked.remove();
                    scheduled++;
                } catch (Exception e) {
                    failed.put(entry.getValue(), e);
                }
            }
        }
        for (ScheduledFuture previous : replaced) {
            previous.cancel(false);
        }
        for (Map.Entry<ParkedTask, Exception> failure : failed.entrySet()) {
            LogUtil.error(getClass().getName(), failure.getValue(), "Gov Health Checker of profile " + failure.getKey().profile
                    + " could not be scheduled after startup; it is retried when its check interval is set on this node, or at the next restart");
        }
        if (scheduled > 0) {
            LogUtil.info(getClass().getName(), "Gov Health Checker: " + releaseSummary(scheduled));
        }
    }

    /** E.g. "2 checks of this node (all profiles) scheduled, their first runs in 30 to 33 s, 3 s apart". */
    private static String releaseSummary(int scheduled) {
        long first = STARTUP_DELAY / 1000;
        if (scheduled == 1) {
            return "1 check of this node (all profiles) scheduled, its first run in " + first + " s";
        }
        int slots = Math.min(scheduled, STARTUP_STAGGER_SLOTS);
        long last = (STARTUP_DELAY + (slots - 1) * STARTUP_STAGGER) / 1000;
        return scheduled + " checks of this node (all profiles) scheduled, their first runs in " + first + " to " + last + " s, "
                + (scheduled > slots ? slots + " start times " : "") + (STARTUP_STAGGER / 1000) + " s apart";
    }

    /** A task waiting for the release: its interval in seconds, and the profile it was started for (for the log). */
    private static final class ParkedTask {
        final long interval;
        final String profile;

        ParkedTask(long interval, String profile) {
            this.interval = interval;
            this.profile = profile;
        }
    }

    public void runCheck() {
        Collection<Plugin> elementList = pluginManager.list(GovHealthCheck.class);
        
        long interval = getCheckIntervalInMs();
        Date now = new Date();
        LogUtil.debug(GovHealthCheckManager.class.getName(), "Gov Health Checker start checking on " + now);
        
        Map<String, GovHealthCheckResult> prevResults = getLastResults();
        Map<String, GovHealthCheckResult> results = new HashMap<String, GovHealthCheckResult>();
        
        GovHealthCheckResult lastCheckDate = new GovHealthCheckResult();
        lastCheckDate.setTimestamp(now);
        results.put("lastCheckDate", lastCheckDate);
        Status status = Status.PASS;
        
        for (Plugin element : elementList) {
            PropertyEditable pe = (PropertyEditable) element;
            String deactivate = setupManager.getSettingValue(DEACTIVATE_PREFIX + pe.getClassName());
            if (deactivate != null && deactivate.equals("true")) {
                continue;
            }
            
            String properties = setupManager.getSettingValue("governance_"+pe.getClassName());
            if (properties != null && !properties.isEmpty()) {
                Map propertiesMap = PropertyUtil.getPropertiesValueFromJson(properties);
                pe.setProperties(propertiesMap);
            }
            GovHealthCheck checker = (GovHealthCheck) element;
            
            Date lastCheck = null;
            GovHealthCheckResult prevResult = null;
            if (prevResults != null) {
                prevResult = prevResults.get(pe.getClassName());
                if (prevResult != null) {
                    lastCheck = prevResult.getTimestamp();
                }
            }
            
            try {
                Date checkTime = new Date();
                GovHealthCheckResult result = checker.performCheck(lastCheck, interval, prevResult);
                if (result != null) {
                    result.setTimestamp(checkTime);
                    results.put(pe.getClassName(), result);
                    
                    if (result.getSuppressable()) {
                        if (prevResult != null && !prevResult.getDetails().isEmpty()) {
                            Set<String> suppressed = new HashSet<String>();
                            for (Detail d : prevResult.getDetails()) {
                                if (d.getSuppressed()) {
                                    suppressed.add(d.getDetail());
                                }
                            }
                            
                            if (!suppressed.isEmpty()) {
                                boolean allSuppressed = true;
                                for (Detail d : result.getDetails()) {
                                    if (suppressed.contains(d.getDetail())) {
                                        d.setSuppressed(true);
                                    }
                                    
                                    if (!d.getSuppressed()) {
                                        allSuppressed = false;
                                    }
                                }
                                
                                if (allSuppressed) {
                                    result.setStatus(Status.PASS);
                                }
                            }

                            setLastResults(prevResults);
                        }
                    }
                    
                    if (Status.FAIL.equals(result.getStatus())) {
                        status = Status.FAIL;
                    } else if (Status.WARN.equals(result.getStatus()) && !Status.FAIL.equals(result.getStatus())) {
                        status = Status.WARN;
                    }
                }
            } catch (Exception e) {
                LogUtil.error(pe.getClassName(), e, "");
            }
        }
        lastCheckDate.setStatus(status);
        
        //send email once when it fail or recover
        GovHealthCheckResult prevResult = null;
        if (prevResults != null) {
            prevResult = prevResults.get("lastCheckDate");
        }
        if ((prevResult == null && !(status.equals(Status.PASS) || status.equals(Status.INFO))) 
                || (prevResult != null && !prevResult.getStatus().equals(status))) {
            sendEmail(results, status);
        }
        
        setLastResults(results);
        
        LogUtil.debug(GovHealthCheckManager.class.getName(), "Gov Health Checker completed check on " + (new Date()));
    }
    
    public void sendEmail(Map<String, GovHealthCheckResult> results, Status status) {
        String sysHost = setupManager.getSettingValue("smtpHost");
        
        if ((sysHost == null || sysHost.isEmpty())) {
            LogUtil.warn(GovHealthCheckManager.class.getName(), "Send health check email failed, SMTP host not configured");
        } else {
            try {
                String properties = setupManager.getSettingValue("governance_alert");
                if (properties != null && !properties.isEmpty()) {
                    Map emailProp = PropertyUtil.getPropertiesValueFromJson(properties);
                    
                    if (emailProp != null && emailProp.containsKey("toSpecific") && !emailProp.get("toSpecific").toString().isEmpty()) {
                        Map dataModel = new HashMap();

                        dataModel.put("serverName", ServerUtil.getServerName());
                        dataModel.put("lastResult", results);
                        dataModel.put("checker", getGovHealthChecker());

                        PluginManager pluginManager = (PluginManager)AppUtil.getApplicationContext().getBean("pluginManager");
                        String content = pluginManager.getPluginFreeMarkerTemplate(dataModel, "org.joget.apps.app.lib.EmailTool", "/templates/governanceEmail.ftl", null);

                        String emailSubject = (String) emailProp.get("subject");
                        String serverName = ServerUtil.getServerName();
                        if (serverName != null && !serverName.isEmpty()) {
                            serverName = "[" + serverName + "]";
                        } else {
                            serverName = "";
                        }
                        emailSubject = emailSubject.replaceAll(StringUtil.escapeRegex("#serverName#"), serverName);
                        emailSubject = emailSubject.replaceAll(StringUtil.escapeRegex("#status#"), status.name());

                        emailProp.put("subject", emailSubject);
                        emailProp.put("isHtml", "true");
                        emailProp.put("message", content);

                        EmailTool tool = new EmailTool();
                        tool.execute(emailProp);
                    }
                }
            } catch (Exception e) {
                LogUtil.error(GovHealthCheckManager.class.getName(), e, "Send health check email failed");
            }
        }
    }
}
