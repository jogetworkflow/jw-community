package org.joget.apps.app.service;

import com.github.underscore.U;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.lang.reflect.Field;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.text.DecimalFormat;
import java.text.SimpleDateFormat;
import java.time.DayOfWeek;
import java.time.temporal.WeekFields;
import java.util.*;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.activation.FileDataSource;
import javax.mail.internet.MimeUtility;
import javax.mail.util.ByteArrayDataSource;
import org.hibernate.ObjectNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import net.fortuna.ical4j.model.Calendar;
import net.fortuna.ical4j.model.DateTime;
import net.fortuna.ical4j.model.TimeZoneRegistry;
import net.fortuna.ical4j.model.TimeZoneRegistryFactory;
import net.fortuna.ical4j.model.component.VEvent;
import net.fortuna.ical4j.model.component.VTimeZone;
import net.fortuna.ical4j.model.parameter.Cn;
import net.fortuna.ical4j.model.parameter.Role;
import net.fortuna.ical4j.model.property.Attendee;
import net.fortuna.ical4j.model.property.CalScale;
import net.fortuna.ical4j.model.property.Description;
import net.fortuna.ical4j.model.property.DtEnd;
import net.fortuna.ical4j.model.property.DtStart;
import net.fortuna.ical4j.model.property.Location;
import net.fortuna.ical4j.model.property.Method;
import net.fortuna.ical4j.model.property.Organizer;
import net.fortuna.ical4j.model.property.ProdId;
import net.fortuna.ical4j.model.property.Summary;
import net.fortuna.ical4j.model.property.Version;
import net.fortuna.ical4j.util.FixedUidGenerator;
import net.fortuna.ical4j.util.MapTimeZoneCache;
import net.fortuna.ical4j.util.UidGenerator;
import org.apache.commons.io.FileUtils;
import org.apache.commons.mail.EmailAttachment;
import org.apache.commons.mail.EmailException;
import org.apache.commons.mail.HtmlEmail;
import org.joget.apps.app.dao.EnvironmentVariableDao;
import org.joget.apps.app.dao.MessageDao;
import org.joget.apps.app.dao.PackageDefinitionDao;
import org.joget.apps.app.dao.UserReplacementDao;
import org.joget.apps.app.lib.CircularReferencedHashVariableException;
import org.joget.apps.app.lib.EmailTool;
import org.joget.apps.app.lib.HashVariableRecursionDepthException;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.BuilderDefinition;
import org.joget.apps.app.model.CreateAppOption;
import org.joget.apps.app.model.CustomBuilder;
import org.joget.apps.app.model.DatalistDefinition;
import org.joget.apps.app.model.FormDefinition;
import org.joget.apps.app.model.HashVariablePlugin;
import org.joget.apps.app.model.Message;
import org.joget.apps.app.model.PackageActivityForm;
import org.joget.apps.app.model.PackageActivityPlugin;
import org.joget.apps.app.model.PackageDefinition;
import org.joget.apps.app.model.PackageParticipant;
import org.joget.apps.app.model.PluginDefaultProperties;
import org.joget.apps.app.model.UserReplacement;
import org.joget.apps.app.model.UserviewDefinition;
import org.joget.apps.form.lib.DefaultFormBinder;
import org.joget.apps.form.model.Element;
import org.joget.apps.form.model.Form;
import org.joget.apps.form.model.FormData;
import org.joget.apps.form.service.FileUtil;
import org.joget.apps.form.service.FormUtil;
import org.joget.apps.userview.lib.AjaxUniversalTheme;
import org.joget.apps.userview.model.UserviewTheme;
import org.joget.apps.userview.model.UserviewV5Theme;
import org.joget.apps.userview.service.UserviewService;
import org.joget.commons.spring.model.Setting;
import org.joget.commons.util.DistributedIdGenerator;
import org.joget.commons.util.FileLimitException;
import org.joget.commons.util.FileStore;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.PlatformCacheRegistrar;
import org.joget.commons.util.ResourceBundleUtil;
import org.joget.commons.util.SecurityUtil;
import org.joget.commons.util.SetupDao;
import org.joget.commons.util.SetupManager;
import org.joget.commons.util.StringUtil;
import org.joget.commons.util.TimeZoneUtil;
import org.joget.directory.model.User;
import org.joget.directory.model.service.DirectoryManager;
import org.joget.plugin.base.Plugin;
import org.joget.plugin.base.PluginManager;
import org.joget.plugin.base.SystemConfigurablePlugin;
import org.joget.plugin.base.UiHtmlInjectorPlugin;
import org.joget.plugin.property.model.PropertyEditable;
import org.joget.plugin.property.service.PropertyUtil;
import org.joget.workflow.model.WorkflowAssignment;
import org.joget.workflow.model.WorkflowProcess;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;
import org.joget.workflow.util.WorkflowUtil;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.springframework.beans.BeansException;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.AntPathMatcher;
import org.springframework.util.ClassUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.util.HtmlUtils;
import javax.cache.Cache;
import javax.cache.CacheManager;
import org.joget.apps.workflow.security.EnhancedWorkflowUserManager;
import org.joget.directory.dao.UserDao;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.springframework.util.StringUtils;

/**
 * Utility methods is used by App in runtime
 * 
 */
@Service("appUtil")
public class AppUtil implements ApplicationContextAware {

    public static final String PREFIX_WORKFLOW_VARIABLE = "var_";
    public static final String PROPERTY_WORKFLOW_VARIABLE = "workflowVariable";
    private static final String UI_SESSION_KEY = "UI_SESSION_KEY";
    private static final String HASH_NO_ESCAPE = "noescape";
    private static final int STALE_PACKAGE_CACHE_RETRY_LIMIT = 5;
    /**
     * Matches a Hash Variable such as #prefix.key#. The first character after the opening # may
     * itself be a dot; after it, the part before the split excludes dots, so the split can only
     * fall on the first dot. That keeps matching linear on long values (a split that could fall
     * on any dot made it quadratic) and gives the same matches as the old
     * "\#([^#" ]+)\.([^#"]+)\#". Do not shorten it to "#[^#". ]+\.[^#"]+#": that
     * version changes the matches (e.g. "#..a.#") and where find() resumes.
     */
    static final Pattern HASH_VARIABLE_PATTERN = Pattern.compile("#[^#\" ][^#\". ]*\\.[^#\"]+#");

    /**
     * Matches the Hash Variables that escapeHashVariable escapes. The part before the dot
     * excludes dots, so the split can only fall on the first dot: matching stays linear on long
     * values and gives the same matches as the old "\#([^#^"^ ])*\.([^#^"])*\#".
     * A literal ^ stays excluded, as in the old character classes; dropping it would change
     * which values are escaped.
     */
    static final Pattern ESCAPE_HASH_VARIABLE_PATTERN = Pattern.compile("#[^#^\". ]*\\.[^#^\"]*#");

    /**
     * Matches one innermost {...} in a hash variable. No capture group: a quantified group recurses once per
     * repetition whenever the matched length changes, and a character outside the BMP is two chars, so a long
     * value mixing emoji and plain text used to overflow the stack. Only group() is read, and the matches are
     * the same as the old "\{([^\{\}])*\}".
     */
    static final Pattern NESTED_HASH_VARIABLE_PATTERN = Pattern.compile("\\{[^\\{\\}]*\\}");

    // same "className" pattern used by findCustomPlugins
    private static final Pattern PLUGIN_CLASS_NAME_PATTERN = Pattern.compile("([\"'])className\\1\\s*:\\s*\\1([^\"']+)\\1");

    /**
     * System property to turn off the default escaping of Hash Variables that are used in
     * script & SQL typed plugin properties. Set to "false" to fully restore the pre 9.0
     * behavior where such Hash Variables are substituted raw.
     */
    public static final String SYSTEM_PROPERTY_HASH_DEFAULT_ESCAPE = "wflow.hashVariable.defaultEscape";

    /**
     * System property to override the list of Hash Variable prefixes (comma separated) that are
     * escaped by default when used in a script & SQL typed plugin property.
     */
    public static final String SYSTEM_PROPERTY_HASH_DEFAULT_ESCAPE_PREFIXES = "wflow.hashVariable.defaultEscape.prefixes";

    /**
     * Hash Variable prefixes that resolve to end user supplied data (request scoped or stored
     * user input). Only these are escaped by default in script & SQL typed properties, so that
     * designer controlled sources (eg. envVariable, beanshell) that are commonly used to compose
     * dynamic script/SQL fragments keep working exactly as before.
     *
     * <p>The list is the outcome of an audit of every registered HashVariablePlugin's
     * processHashVariable implementation on both the community and the enterprise classpath. A
     * prefix belongs here only when a specific code path makes its resolved value depend on end
     * user supplied input; the deliberate exclusions are as important as the inclusions, because
     * escaping a designer authored fragment is what breaks designer composed dynamic SQL:</p>
     * <ul>
     * <li><b>binder</b> (FormBinderHashVariable, enterprise) - runs a form's load binders for a
     *     primary key taken straight off the request (FormHashVariable.getPrimaryKeyFromRequest,
     *     ie. the "id" parameter) and returns the stored field value. Same threat class as
     *     <b>form</b>, which was already listed.</li>
     * <li><b>datalist</b> (DatalistHashVariable, enterprise) - returns stored record data via
     *     DataListService.evaluateColumnValueFromRow (the col/csv/json/html/total formats), ie.
     *     whatever end users submitted into the underlying table.</li>
     * <li><b>users</b> (UsersHashVariable, enterprise) - returns firstName/lastName/fullName/email
     *     of the users in a group/grade/department/organization. Those are user editable profile
     *     fields, the same fields <b>user</b>/<b>currentUser</b> are listed for.</li>
     * <li><i>not</i> <b>process</b> / <b>assignment</b> - resolve to engine generated instance ids,
     *     process/activity definition names authored by the designer, timestamps and usernames.
     *     A username is created through the directory rather than supplied as free text by the end
     *     user, so no code path here carries end user text.</li>
     * <li><i>not</i> <b>stats</b> - counts, APM/governance telemetry, admin created group names and
     *     designer authored app/form/list/ui names only.</li>
     * <li><i>not</i> <b>uiListCount</b> - always an integer (DataList.getTotal), so it cannot
     *     carry a payload, even though its key is derived from request parameters.</li>
     * <li><i>not</i> <b>envVariable</b> / <b>appVariable</b> / <b>sysVariable</b> /
     *     <b>beanshell</b> - designer or admin authored content, and the sources designers use
     *     precisely to compose dynamic script/SQL. Escaping these is the documented non goal.</li>
     * <li><i>not</i> <b>i18n</b>, <b>appResource</b>, <b>appDef</b>, <b>platform</b>,
     *     <b>date</b>/<b>dateLocale</b>/<b>dateEN</b>, <b>exp</b> - designer or admin authored
     *     configuration, or values derived from a designer authored format/expression.</li>
     * </ul>
     */
    private static final String DEFAULT_ESCAPE_PREFIXES = "requestParam,request,form,variable,currentUser,performer,user,uservariable,binder,datalist,users";

    /**
     * The escape prefixes configuration string and the prefix set parsed from it, published
     * together in one immutable object. Two independent volatile fields could be seen torn by a
     * reader (a config string paired with another config's prefix set), which would silently
     * narrow or widen the default escaping - a single volatile reference to an immutable holder
     * cannot.
     */
    private static final class EscapePrefixes {
        final String config;
        final Set<String> prefixes;

        EscapePrefixes(String config, Set<String> prefixes) {
            this.config = config;
            this.prefixes = prefixes;
        }
    }

    private static volatile EscapePrefixes cachedEscapePrefixes = null;

    /**
     * Session attribute holding the per app "is this app editable by the session's user" decisions
     * memoized by {@link #isAppEditableByCurrentUser(AppDefinition, Boolean, Boolean)}.
     */
    static final String SESSION_ATTRIBUTE_USER_EDITABLE_APPS = "USER_EDITABLE_APPS";

    /**
     * Session attribute holding the username the {@link #SESSION_ATTRIBUTE_USER_EDITABLE_APPS} map
     * was populated for.
     */
    static final String SESSION_ATTRIBUTE_USER_EDITABLE_APPS_USERNAME = "USER_EDITABLE_APPS_USERNAME";

    /**
     * Session attribute holding the {@link System#currentTimeMillis()} the
     * {@link #SESSION_ATTRIBUTE_USER_EDITABLE_APPS} map was last (re)populated at.
     */
    static final String SESSION_ATTRIBUTE_USER_EDITABLE_APPS_TIME = "USER_EDITABLE_APPS_TIME";

    /**
     * System property to override, in milliseconds, how long
     * {@link #isAppEditableByCurrentUser(AppDefinition, Boolean, Boolean)} may keep honouring a
     * memoized decision before re-evaluating the role/group assignments behind it. A value of 0
     * disables the memoization entirely.
     */
    public static final String SYSTEM_PROPERTY_USER_EDITABLE_APPS_CACHE_TTL = "wflow.userEditableApps.cacheTtl";

    /**
     * Default lifetime, in milliseconds, of a memoized "app editable by current user" decision.
     * Deliberately short: the decision is derived from the app's "Delegate app designer" user and
     * group assignments, so an unbounded per session cache leaves a user whose assignment was just
     * revoked authorized for the remaining lifetime of their session. This bounds that staleness
     * without giving up the memoization the design time UI relies on to avoid re-reading the
     * assignments (and, for a group assignment, re-querying the directory) on every single check.
     */
    static final long DEFAULT_USER_EDITABLE_APPS_CACHE_TTL = 60000L;

    static ApplicationContext appContext;
    static ThreadLocal currentAssignment = new ThreadLocal();
    static ThreadLocal currentAssignmentRequiredReset = new ThreadLocal();
    static ThreadLocal currentAppDefinition = new ThreadLocal();
    static ThreadLocal resetAppDefinition = new ThreadLocal();
    static ThreadLocal processAppDefinition = new ThreadLocal();
    static ThreadLocal<Boolean> partialParsing = ThreadLocal.withInitial(() -> false);
    static String designerContextPath = "/jwdesigner";

    /**
     * Method used for system to set ApplicationContext
     * @param ac
     * @throws BeansException
     */
    @Override
    public void setApplicationContext(ApplicationContext ac) throws BeansException {
        appContext = ac;
    }

    /**
     * Utility method to retrieve the ApplicationContext of the system
     * @return
     */
    public static ApplicationContext getApplicationContext() {
        return WorkflowUtil.getApplicationContext();
    }

    /**
     * Used by system to sets designer context path
     * @param path
     */
    public static void setDesignerContextPath(String path) {
        designerContextPath = path;
    }

    /**
     * Used by system to gets designer context path
     * @return
     */
    public static String getDesignerContextPath() {
        return designerContextPath;
    }

    /**
     * Ties an Assignment to the current thread.
     * @param assignment
     * @throws BeansException
     */
    public static void setCurrentAssignment(WorkflowAssignment assignment) throws BeansException {
        setCurrentAssignment(assignment, false);
    }

    /**
     * Ties an Assignment to the current thread. Set requiredReset to true if for temporary.
     * Used by AppPluginUtil.getDefaultProperties
     * @param assignment
     * @param requiredReset
     * @throws BeansException
     */
    public static void setCurrentAssignment(WorkflowAssignment assignment, boolean requiredReset) throws BeansException {
        if (requiredReset) {
            WorkflowAssignment current = (WorkflowAssignment) currentAssignment.get();
            if ((assignment != null && current != null && !assignment.equals(current))
                    || (assignment != null && current == null)
                    || (assignment == null && current != null)) {
                if (current != null) {
                    currentAssignmentRequiredReset.set(current);
                } else {
                    currentAssignmentRequiredReset.set(Boolean.TRUE);
                }
            } else {
                currentAssignmentRequiredReset.remove(); //it is same, no need reset 
            }
        }

        currentAssignment.set(assignment);
    }

    /**
     * Reset the Assignment tied to the current thread. Used by HashVariableSupportedMapImpl
     * @throws BeansException
     */
    public static void resetCurrentAssignment() throws BeansException {
        Object resetAssignment = currentAssignmentRequiredReset.get();
        if (resetAssignment != null) {
            if (resetAssignment instanceof WorkflowAssignment) {
                currentAssignment.set((WorkflowAssignment) resetAssignment);
            } else {
                currentAssignment.remove();
            }
            currentAssignmentRequiredReset.remove();
        }
    }

    /**
     * Retrieve the WorkflowAssignment for the current thread.
     * @return null if there is no WorkflowAssignment tied to the current thread.
     */
    public static WorkflowAssignment getCurrentAssignment() {
        WorkflowAssignment assignment = (WorkflowAssignment) currentAssignment.get();
        return assignment;
    }

    /**
     * Ties an AppDefinition to the current thread.
     * @param appDef
     * @throws BeansException
     */
    public static void setCurrentAppDefinition(AppDefinition appDef) throws BeansException {
        currentAppDefinition.set(appDef);
        resetAppDefinition.remove();
    }

    /**
     * Retrieve the AppDefinition for the current thread.
     * @return null if there is no AppDefinition tied to the current thread.
     */
    public static AppDefinition getCurrentAppDefinition() {
        AppDefinition appDef = (AppDefinition) currentAppDefinition.get();
        return appDef;
    }

    /**
     * Method used by system to clear the AppDefinition of current thread once the request
     * is processing finish
     * @throws BeansException
     */
    public static void resetAppDefinition() throws BeansException {
        resetAppDefinition.set(Boolean.TRUE);
    }

    /**
     * Method used by system to check whether there is an AppDefinition exist in
     * current thread
     * @return
     * @throws BeansException
     */
    public static boolean isAppDefinitionReset() throws BeansException {
        return resetAppDefinition.get() != null;
    }

    /**
     * Converts a String version to its Long equivalent.
     * @param version Null if no specific version is specified, or if there is a number format error.
     * @return
     */
    public static Long convertVersionToLong(String version) {
        Long versionLong = null;
        if (version == null || version.isEmpty() || AppDefinition.VERSION_LATEST.equals(version)) {
        } else {
            // load specific version
            try {
                versionLong = Long.parseLong(version);
            } catch (NumberFormatException e) {
                // if version is not empty and not number, get published version,
                // issue is EnhancedWorkflowUserManager parsing the UI URL may not have version number, 
                // the version is UI id
                versionLong = -1l;
            } catch (NullPointerException e) {
                // TODO: handle exception
            }
        }
        return versionLong;
    }

    /**
     * Forms the full process definition ID which includes the package and version.
     * @param appId
     * @param version
     * @param processDefId
     * @return
     */
    public static String getProcessDefIdWithVersion(String appId, String version, String processDefId) {
        String result = null;
        if (processDefId != null && processDefId.indexOf("#") > 0) {
            result = processDefId;
        } else {
            result = appId + "#" + version + "#" + processDefId;
        }
        return result;
    }

    /**
     * Returns the URL to the workflow web designer
     * @param request
     * @return
     */
    public static String getDesignerWebBaseUrl() {
        String defaultContext = getDesignerContextPath();
        HttpServletRequest request = ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
        String serverBaseUrl = (request != null) ? request.getScheme() + "://" + request.getServerName() + ":" + request.getServerPort() : "";
        String designerWebBaseUrl = WorkflowUtil.getSystemSetupValue("designerwebBaseUrl");
        if (designerWebBaseUrl == null || designerWebBaseUrl.trim().isEmpty() || "/".equals(designerWebBaseUrl)) {
            // use default context
            designerWebBaseUrl = serverBaseUrl + defaultContext;
        } else if (designerWebBaseUrl.startsWith("http")) {
            try {
                // remove trailing slash
                if (designerWebBaseUrl.endsWith("/")) {
                    designerWebBaseUrl = designerWebBaseUrl.substring(0, designerWebBaseUrl.length() - 1);
                }

                // check if context path is specified
                URL url = new URL(designerWebBaseUrl);
                String path = url.getPath();
                if (path == null || path.isEmpty()) {
                    designerWebBaseUrl += defaultContext;
                }
            } catch (Exception ex) {
                // use default context
                designerWebBaseUrl = serverBaseUrl + defaultContext;
            }
        } else {
            // remove preceding slash
            if (designerWebBaseUrl.startsWith("/")) {
                designerWebBaseUrl = designerWebBaseUrl.substring(1);
            }

            // prepend base URL
            designerWebBaseUrl = serverBaseUrl + "/" + designerWebBaseUrl;
        }
        return designerWebBaseUrl;
    }

    /**
     * Retrieves workflow variable values from request parameters and populate into a Map
     * @param request
     * @return
     */
    public static Map<String, String> retrieveVariableDataFromRequest(HttpServletRequest request) {
        Map<String, String> variables = new HashMap<String, String>();

        if (request != null) {
            Enumeration<String> enumeration = request.getParameterNames();
            //loop through all parameters to get the workflow variables
            while (enumeration.hasMoreElements()) {
                String paramName = enumeration.nextElement();
                if (paramName.startsWith(PREFIX_WORKFLOW_VARIABLE)) {
                    variables.put(paramName.replace(PREFIX_WORKFLOW_VARIABLE, ""), request.getParameter(paramName));
                }
            }
        }
        return variables;
    }

    /**
     * Retrieves workflow variable values from a Map and populate into another Map
     * @param parameters
     * @return
     */
    public static Map<String, String> retrieveVariableDataFromMap(Map parameters) {
        Map<String, String> variables = new HashMap<String, String>();

        if (parameters != null) {
            for (Iterator i = parameters.keySet().iterator(); i.hasNext();) {
                String paramName = (String) i.next();
                if (paramName.startsWith(PREFIX_WORKFLOW_VARIABLE)) {
                    variables.put(paramName.replace(PREFIX_WORKFLOW_VARIABLE, ""), (String) parameters.get(paramName));
                }
            }
        }
        return variables;
    }

    /**
     * Read locale from Setup
     * @return Locale code
     */
    public static String getAppLocale() {
        return LocaleContextHolder.getLocale().toString();
    }

    /**
     * Check it is in RTL mode
     * @return Locale code
     */
    public static boolean isRTL() {
        return "true".equalsIgnoreCase(WorkflowUtil.getSystemSetupValue("rightToLeft")) || getAppLocale().startsWith("ar");
    }

    /**
     * Check is it following device theme
     */
    public static boolean isFollowDeviceTheme() {
        String systemTheme = WorkflowUtil.getSystemSetupValue("systemTheme");
        
        //handle old version setting which is set to classic, make it to follow device
        if (systemTheme == null || "classic".equalsIgnoreCase(systemTheme)) {
            systemTheme = "";
        }
        
        return systemTheme.isEmpty();
    }
    
    /**
     * Return the system theme setting based on system setting or the device theme
     */
    public static String getSystemTheme() {
        String systemTheme = WorkflowUtil.getSystemSetupValue("systemTheme");
        
        //handle old version setting which is set to classic, make it to follow device
        if (!"light".equalsIgnoreCase(systemTheme) && !"dark".equalsIgnoreCase(systemTheme)) {
            systemTheme = "";
        }
        
        //handle follow device theme here
        if (systemTheme.isEmpty()) {
            HttpSession session = WorkflowUtil.getHttpServletRequest().getSession();
            if (session != null) {
                systemTheme = (String) session.getAttribute("systemDeviceTheme");
            }
        }
        
        //if theme is null or empty, default to light
        if (systemTheme == null || systemTheme.isEmpty()) {
            systemTheme = "light";
        }
        
        return systemTheme;
    }
    
    /**
     * Version channels offered as options in System Settings.
     * The default below is what an unconfigured instance gets.
     */
    public static final String[] TINYMCE_CLOUD_CHANNELS = new String[]{"7", "8"};
    
    /**
     * Version channel used when none is configured.
     */
    public static final String TINYMCE_CLOUD_CHANNEL_DEFAULT = "7";
    
    private static final Pattern TINYMCE_CLOUD_VALUE = Pattern.compile("[a-zA-Z0-9.-]+");
    
    /**
     * Gets the configured Tiny Cloud api key, or null when it is not set or not key shaped.
     * The key is not a secret, Tiny validates it against the domains registered by the
     * customer, so it is stored and displayed as plain text.
     * @return 
     */
    public static String getTinymceCloudApiKey() {
        String apiKey = WorkflowUtil.getSystemSetupValue("tinymceCloudApiKey");
        if (apiKey == null || apiKey.trim().isEmpty()) {
            return null;
        }
        apiKey = apiKey.trim();
        
        //the value ends up in a script src, never emit one that is not key shaped
        if (!TINYMCE_CLOUD_VALUE.matcher(apiKey).matches()) {
            LogUtil.warn(AppUtil.class.getName(), "Invalid TinyMCE Cloud api key configured, falling back to the bundled TinyMCE.");
            return null;
        }
        return apiKey;
    }
    
    /**
     * Gets the configured Tiny Cloud version channel, defaulted when not set or not valid.
     * @return 
     */
    public static String getTinymceCloudChannel() {
        String channel = WorkflowUtil.getSystemSetupValue("tinymceCloudChannel");
        if (channel == null || channel.trim().isEmpty()) {
            return TINYMCE_CLOUD_CHANNEL_DEFAULT;
        }
        channel = channel.trim();
        
        if (!TINYMCE_CLOUD_VALUE.matcher(channel).matches()) {
            LogUtil.warn(AppUtil.class.getName(), "Invalid TinyMCE Cloud version channel configured, using " + TINYMCE_CLOUD_CHANNEL_DEFAULT + ".");
            return TINYMCE_CLOUD_CHANNEL_DEFAULT;
        }
        return channel;
    }
    
    /**
     * Prefix of the bundled TinyMCE folder, relative to the context path. Everything TinyMCE
     * fetches after the main script, its theme, model, icons, skins and plugins, sits under here.
     */
    public static final String TINYMCE_LOCAL_PREFIX = "/js/tiny_mce/js/tinymce/";

    /**
     * Token that changes whenever the configured Tiny Cloud does. Pages put it on the url they
     * ask for so that the browser treats a reconfigured editor as a different file. Without it a
     * browser holding the answer to the old configuration never asks again, and a key corrected
     * in System Settings goes on being ignored.
     * @return
     */
    public static String getTinymceCacheToken() {
        String apiKey = getTinymceCloudApiKey();
        if (apiKey == null) {
            return "bundled";
        }
        return Integer.toHexString((apiKey + "|" + getTinymceCloudChannel()).hashCode());
    }

    /**
     * Prefix a page asks for when it wants the bundled copy explicitly, so that a client side
     * fallback can reach it without being redirected straight back to the cloud it just failed on.
     * The marker sits in the folder rather than in a query string because TinyMCE derives the
     * folder of every asset it loads later from the url of the main script, keeping whatever comes
     * before the last slash and dropping everything after it.
     */
    public static final String TINYMCE_BYPASS_PREFIX = "/js/tiny_mce_local/js/tinymce/";

    /**
     * Tiny Cloud CDN asset url.
     */
    public static final String TINYMCE_CLOUD_ASSET_URL = "https://cdn.tiny.cloud/1/%s/tinymce/%s/%s";

    private static final Pattern TINYMCE_ASSET_PATH = Pattern.compile("[A-Za-z0-9._/-]+");

    /**
     * Gets the Tiny Cloud url for an asset under the TinyMCE folder, or null when Tiny Cloud is
     * not configured or the path is not one worth putting in a redirect.
     * @param relativePath asset path relative to the TinyMCE folder, e.g. "plugins/lists/plugin.min.js"
     * @return
     */
    public static String getTinymceCloudAssetUrl(String relativePath) {
        String apiKey = getTinymceCloudApiKey();
        if (apiKey == null) {
            return null;
        }

        //the path is interpolated into a Location header, refuse anything that could escape it
        if (relativePath == null || relativePath.isEmpty() || relativePath.contains("..")
                || !TINYMCE_ASSET_PATH.matcher(relativePath).matches()) {
            return null;
        }
        return String.format(TINYMCE_CLOUD_ASSET_URL, apiKey, getTinymceCloudChannel(), relativePath);
    }
    
    /**
     * Read firstDayifWeek from locale
     * @return fdow
     */
    public static String getAppFirstDayOfWeek() {
        String fdow = "0";
        SetupManager setupManager = (SetupManager) AppUtil.getApplicationContext().getBean("setupManager");
        if ("true".equalsIgnoreCase(setupManager.getSettingValue("datepickerFollowLocale"))) {
            Locale locale = LocaleContextHolder.getLocale();
            DayOfWeek firstDayOfWeek = WeekFields.of(locale).getFirstDayOfWeek();

            if (firstDayOfWeek.toString().equalsIgnoreCase("Saturday")) {
                fdow = "6";
            } else if (firstDayOfWeek.toString().equalsIgnoreCase("Monday")) {
                fdow = "1";
            }
        }
        return fdow;
    }

    /**
     * Read language from Setup
     * @return Language code
     */
    public static String getAppLanguage() {
        return StringUtil.stripAllHtmlTag(LocaleContextHolder.getLocale().getLanguage());
    }

    /**
     * Read timezone from Setup
     * @return timezone id
     */
    public static String getAppTimezone() {
        return StringUtil.stripAllHtmlTag(LocaleContextHolder.getTimeZone().getID());
    }

    /**
     * Read date format from Setup
     * @return Date format
     */
    public static String getAppDateFormat() {
        SetupManager setupManager = (SetupManager) AppUtil.getApplicationContext().getBean("setupManager");

        if ("true".equalsIgnoreCase(setupManager.getSettingValue("dateFormatFollowLocale"))) {
            Locale locale = LocaleContextHolder.getLocale();
            DateFormat dateInstance = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM, locale);
            if (dateInstance instanceof SimpleDateFormat) {
                return ((SimpleDateFormat) dateInstance).toPattern();
            }
        }
        String systemDateFormat = setupManager.getSettingValue("systemDateFormat");
        if (systemDateFormat != null && !systemDateFormat.isEmpty()) {
            return systemDateFormat;
        } else {
            return ResourceBundleUtil.getMessage("console.setting.general.default.systemDateFormat");
        }
    }

    /**
     * Convenience method to retrieve the current request context path
     * @return
     */
    public static String getRequestContextPath() {
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        String url = (request != null) ? request.getContextPath() : "";
        return url;
    }

    /**
     * Ties an partial parse flag to the current thread.
     * @param isEnabled
     * @throws BeansException
     */
    public static void allowPartialParsing(Boolean allow) throws BeansException {
        partialParsing.set(allow);
    }

    /**
     * Retrieve the partial parse flag for the current thread.
     */
    public static Boolean isPartialParsingAllowed() {
        Boolean isEnabled = (Boolean) partialParsing.get();
        return isEnabled;
    }

    /**
     * Reads a resource from a plugin
     * @param pluginName
     * @param resourceUrl
     * @return null if the resource is not found or in the case of an exception
     */
    public static String readPluginResource(String pluginName, String resourceUrl) {
        return readPluginResource(pluginName, resourceUrl, null, false, null);
    }

    /**
     * Reads a resource from a plugin. java.util.Formatter text patterns supported.
     * @param pluginName
     * @param resourceUrl
     * @param arguments
     * @param removeNewLines
     * @return null if the resource is not found or in the case of an exception
     * @see java.util.Formatter
     */
    public static String readPluginResource(String pluginName, String resourceUrl, Object[] arguments, boolean removeNewLines) {
        return readPluginResource(pluginName, resourceUrl, arguments, removeNewLines, null);
    }

    /**
     * Reads a resource from a plugin. java.util.Formatter text patterns supported.
     * @param pluginName
     * @param resourceUrl
     * @param arguments
     * @param removeNewLines
     * @param translationFileName
     * @return null if the resource is not found or in the case of an exception
     * @see java.util.Formatter
     */
    public static String readPluginResource(String pluginName, String resourceUrl, Object[] arguments, boolean removeNewLines, String translationFileName) {
        String output = null;
        if (pluginName != null && resourceUrl != null) {
            PluginManager pluginManager = (PluginManager) appContext.getBean("pluginManager");
            output = pluginManager.readPluginResourceAsString(pluginName, resourceUrl, arguments, removeNewLines, translationFileName);
        }
        // replace app path
        if (output != null && !output.isEmpty()) {
            String appPath = "";
            AppDefinition appDef = AppUtil.getCurrentAppDefinition();
            if (appDef != null) {
                appPath = "/" + appDef.getAppId() + "/" + appDef.getVersion();
            }
            output = output.replaceAll("\\[APP_PATH\\]", appPath);
        }
        return output;
    }

    /**
     * Used to escapes all the Hash Variables found in the content
     * @param content
     * @return
     */
    public static String escapeHashVariable(String content) {
        content = StringUtil.decryptContent(content);

        // check for hash # to avoid unnecessary processing
        if (!containsHashVariable(content)) {
            return content;
        }

        //parse content
        if (content != null) {
            Matcher matcher = ESCAPE_HASH_VARIABLE_PATTERN.matcher(content);
            Set<String> varList = new HashSet<String>();
            while (matcher.find()) {
                varList.add(matcher.group());
            }

            try {
                if (!varList.isEmpty()) {
                    PluginManager pluginManager = (PluginManager) appContext.getBean("pluginManager");
                    Collection<Plugin> pluginList = pluginManager.list(HashVariablePlugin.class);

                    for (String var : varList) {
                        String tempVar = var.replaceAll("#", "");

                        for (Plugin p : pluginList) {
                            HashVariablePlugin hashVariablePlugin = (HashVariablePlugin) p;
                            if (tempVar.startsWith(hashVariablePlugin.getPrefix() + ".")) {
                                var = hashVariablePlugin.escapeHashVariable(var);
                                content = content.replaceAll(var, var.replaceAll("#", "&#35;"));
                            }
                        }
                    }
                }
            } catch (Exception ex) {
                LogUtil.error(AppUtil.class.getName(), ex, "");
            }
        }
        return content;
    }

    /**
     * Retrieve a HashVariablePlugin from request scope 
     * 
     * @param className
     * @param appDef
     * @return
     */
    protected static HashVariablePlugin getHashVariablePluginFromRequest(String className, AppDefinition appDef) {
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null) {
            String appId = appDef != null ? ("_" + appDef.getAppId()) : "";
            
            Map<String, HashVariablePlugin> cache = (Map<String, HashVariablePlugin>) request
                    .getAttribute("HASH_VARIABLE_PLUGIN_CACHE" + appId);
            if (cache != null) {
                return cache.get(className);
            }
        }
        return null;
    }

    /**
     * Put used HashVariablePlugin instances back to request scope
     * 
     * @param plugins
     * @param appDef
     */
    protected static void putHashVariablePluginsToRequest(Map<String, HashVariablePlugin> plugins, AppDefinition appDef) {
        if (plugins == null || plugins.isEmpty()) {
            return;
        }

        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null) {
            String appId = appDef != null ? ("_" + appDef.getAppId()) : "";
            
            Map<String, HashVariablePlugin> cache = (Map<String, HashVariablePlugin>) request
                    .getAttribute("HASH_VARIABLE_PLUGIN_CACHE" + appId);
            if (cache == null) {
                cache = new HashMap<String, HashVariablePlugin>();
                request.setAttribute("HASH_VARIABLE_PLUGIN_CACHE" + appId, cache);
            }

            cache.putAll(plugins);
        }
    }

    public static void removeHashVariablePluginsFromRequest(AppDefinition appDef) {
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null) {
            String appId = appDef != null ? ("_" + appDef.getAppId()) : "";
            request.removeAttribute("HASH_VARIABLE_PLUGIN_CACHE" + appId);
        }
    }

    /**
     * Used to parses Hash Variables found in the content and replace it to the Hash
     * Variable value
     * @param content
     * @param wfAssignment
     * @param escapeFormat
     * @param replaceMap
     * @return
     */
    public static String processHashVariable(String content, WorkflowAssignment wfAssignment, String escapeFormat, Map<String, String> replaceMap) {
        return processHashVariable(content, wfAssignment, escapeFormat, replaceMap, null);
    }

    /**
     * Used to parses Hash Variables found in the content and replace it to the Hash
     * Variable value
     * @param content
     * @param wfAssignment
     * @param escapeFormat
     * @param replaceMap
     * @param appDef
     * @return
     */
    public static String processHashVariable(String content, WorkflowAssignment wfAssignment, String escapeFormat, Map<String, String> replaceMap, AppDefinition appDef) {
        return processHashVariable(content, wfAssignment, escapeFormat, replaceMap, null, true);
    }

    /**
     * Used to parses Hash Variables found in the content and replace it to the Hash
     * Variable value
     * @param content
     * @param wfAssignment
     * @param escapeFormat
     * @param replaceMap
     * @param appDef
     * @param decryptContent
     * @return
     */
    public static String processHashVariable(String content, WorkflowAssignment wfAssignment, String escapeFormat, Map<String, String> replaceMap, AppDefinition appDef, boolean decryptContent) {
        return processHashVariable(content, wfAssignment, escapeFormat, replaceMap, appDef, decryptContent, null);
    }

    /**
     * Returns the escape format that should be applied by default to the Hash Variables found in
     * the value of a plugin property, based on the property key.
     *
     * Properties that are eventually handed to a script interpreter or concatenated into an SQL
     * statement (eg. "script", "sql", "query", "extraCondition") get a safe default so that a
     * value supplied by an end user cannot break out of the string literal it is placed in.
     *
     * The matching is intentionally strict (exact name, camel case suffix or snake_case suffix)
     * because a loose "contains" match would also hit unrelated properties such as "description"
     * (which contains "script") and "colorTextDescription".
     *
     * <p><b>Known limitation - the default escaping only protects a QUOTED literal.</b> Both
     * formats make an end user value safe as a <i>string literal</i>; neither makes it inert as
     * <i>code</i>. A Hash Variable interpolated <b>outside</b> a quoted string is not protected,
     * because there is no literal for the value to break out of:
     * <ul>
     *   <li>an unquoted SQL comparison - {@code ... WHERE id = #requestParam.id#} - where
     *       {@code 1 OR 1=1} needs no quote at all;</li>
     *   <li>a bare BeanShell/Java expression - {@code if (#requestParam.n# &gt; 5) { ... }} - where
     *       the substituted text is parsed as code.</li>
     * </ul>
     * Always write an end user Hash Variable inside quotes in a "script" or "sql" typed property,
     * or bind it as a statement parameter. This limitation is in addition to the name-based
     * coverage limitation above (a custom plugin with a differently named script/SQL property is
     * not covered either).
     *
     * @param propertyKey the plugin property key
     * @return StringUtil.TYPE_JAVA, StringUtil.TYPE_SQL or null when no default applies
     */
    public static String getPropertyDefaultHashEscapeFormat(String propertyKey) {
        if (propertyKey == null || propertyKey.isEmpty() || !isHashVariableDefaultEscapeEnabled()) {
            return null;
        }
        if ("script".equals(propertyKey) || propertyKey.endsWith("Script")) {
            return StringUtil.TYPE_JAVA;
        }
        if ("sql".equals(propertyKey) || "query".equals(propertyKey) || "extraCondition".equals(propertyKey)
                || propertyKey.endsWith("Sql") || propertyKey.endsWith("SQL")
                || propertyKey.endsWith("Query") || propertyKey.endsWith("ExtraCondition")
                //snake_case variants used by bundled plugins, eg. the JDBC Store Binder's
                //check_sql / insert_sql / update_sql / delete_sql, which are handed straight to
                //Connection.prepareStatement and match none of the camel case suffixes above
                || propertyKey.toLowerCase().endsWith("_sql")
                || propertyKey.toLowerCase().endsWith("_query")) {
            return StringUtil.TYPE_SQL;
        }
        return null;
    }

    /**
     * Whether the default escaping of Hash Variables in script &amp; SQL typed plugin properties is
     * enabled for this deployment (see SYSTEM_PROPERTY_HASH_DEFAULT_ESCAPE). Public so that a
     * caller which passes a hardcoded defaultHashFormat to processHashVariable - instead of
     * deriving it from a property key through getPropertyDefaultHashEscapeFormat - can honour the
     * same kill switch.
     * @return
     */
    public static boolean isHashVariableDefaultEscapeEnabled() {
        return !"false".equalsIgnoreCase(System.getProperty(SYSTEM_PROPERTY_HASH_DEFAULT_ESCAPE, "true"));
    }

    /**
     * Checks whether the default escaping applies to the Hash Variable of the given prefix.
     * @param prefix Hash Variable prefix, eg. "requestParam"
     * @return
     */
    protected static boolean isDefaultEscapeApplicable(String prefix) {
        if (prefix == null || prefix.isEmpty()) {
            return false;
        }
        String config = System.getProperty(SYSTEM_PROPERTY_HASH_DEFAULT_ESCAPE_PREFIXES, DEFAULT_ESCAPE_PREFIXES);
        EscapePrefixes cached = cachedEscapePrefixes;
        if (cached == null || !config.equals(cached.config)) {
            Set<String> prefixes = new HashSet<String>();
            for (String p : config.split(",")) {
                p = p.trim().toLowerCase();
                if (!p.isEmpty()) {
                    prefixes.add(p);
                }
            }
            //the config and the set it was parsed from are published as one immutable value, so a
            //concurrent reader can never pair one config with another config's prefix set
            cached = new EscapePrefixes(config, prefixes);
            cachedEscapePrefixes = cached;
        }
        return cached.prefixes.contains(prefix.toLowerCase());
    }

    /**
     * Used to parses Hash Variables found in the content and replace it to the Hash
     * Variable value
     * @param content
     * @param wfAssignment
     * @param escapeFormat
     * @param replaceMap
     * @param appDef
     * @param decryptContent
     * @param defaultHashFormat escape format applied to a Hash Variable when the designer did not
     *      specify an explicit "?format" suffix on it, and the Hash Variable prefix resolves to end
     *      user supplied data. Use null to keep the legacy raw substitution.
     * @return
     */
    public static String processHashVariable(String content, WorkflowAssignment wfAssignment, String escapeFormat, Map<String, String> replaceMap, AppDefinition appDef, boolean decryptContent, String defaultHashFormat) {
        if (content == null || content.isEmpty()) {
            return content;
        }

        if (decryptContent) {
            content = StringUtil.decryptContent(content);
        }
        AppDefinition originalAppDef = AppUtil.getCurrentAppDefinition();
        Map<String, HashVariablePlugin> hashVariablePluginCache = new HashMap<String, HashVariablePlugin>();

        try {
            if (!containsHashVariable(content)) {
                return content;
            }

            if (appDef != null) {
                AppUtil.setCurrentAppDefinition(appDef);
            }

            if (appDef == null && originalAppDef == null && wfAssignment != null) {
                //retrieve appDef based on wf assignment
                AppService appService = (AppService) AppUtil.getApplicationContext().getBean("appService");
                if (wfAssignment.getProcessDefId() != null) {
                    appDef = appService.getAppDefinitionWithProcessDefId(wfAssignment.getProcessDefId());
                } else {
                    appDef = appService.getAppDefinitionForWorkflowProcess(wfAssignment.getProcessId());
                }
            }

            //parse content
            if (content != null) {
                Matcher matcher = HASH_VARIABLE_PATTERN.matcher(content);
                Set<String> varList = new HashSet<String>();
                while (matcher.find()) {
                    varList.add(matcher.group());
                }

                try {
                    if (!varList.isEmpty()) {
                        PluginManager pluginManager = (PluginManager) appContext.getBean("pluginManager");
                        Collection<Plugin> pluginList = pluginManager.list(HashVariablePlugin.class);
                        Map<String, String> pluginPrefixMap = new HashMap<String, String>();
                        for (Plugin p : pluginList) {
                            HashVariablePlugin hashVariablePlugin = (HashVariablePlugin) p;
                            String pluginPrefix = hashVariablePlugin.getPrefix();
                            if (pluginPrefix != null && !pluginPrefix.isEmpty()) {
                                pluginPrefixMap.put(pluginPrefix, ClassUtils.getUserClass(p).getName());
                            }
                        }

                        for (String var : varList) {
                            try {
                                String tempVar = var.replace("#", "");
                                int dotIdx = tempVar.indexOf(".");
                                if (dotIdx <= 0 || dotIdx >= tempVar.length() - 1) {
                                    continue;
                                }
                                String prefix = tempVar.substring(0, dotIdx);

                                String hashVariableClass = pluginPrefixMap.get(prefix);
                                if (hashVariableClass == null || hashVariableClass.isEmpty()) {
                                    continue;
                                }

                                tempVar = tempVar.replaceFirst(StringUtil.escapeRegex(prefix + "."), "");

                                HashVariablePlugin cachedPlugin = hashVariablePluginCache.get(hashVariableClass);
                                if (cachedPlugin == null) {
                                    cachedPlugin = getHashVariablePluginFromRequest(hashVariableClass, appDef);
                                    if (cachedPlugin == null) {
                                        cachedPlugin = (HashVariablePlugin) pluginManager.getPlugin(hashVariableClass);
                                        if (cachedPlugin == null) {
                                            continue;
                                        }
                                        // get default plugin properties

                                        if (appDef == null) {
                                            appDef = AppUtil.getCurrentAppDefinition();
                                        }
                                        PluginDefaultProperties pluginDefaultProperties = AppPluginUtil.getPluginDefaultProperties(cachedPlugin.getClass().getName(), appDef);
                                        if (pluginDefaultProperties != null && pluginDefaultProperties.getPluginProperties() != null && !pluginDefaultProperties.getPluginProperties().trim().isEmpty()) {
                                            cachedPlugin.setProperties(PropertyUtil.getPropertiesValueFromJson(pluginDefaultProperties.getPluginProperties()));
                                        }
                                    }

                                    //put appDef & wfAssignment to properties
                                    cachedPlugin.setProperty("appDefinition", appDef);
                                    cachedPlugin.setProperty("workflowAssignment", wfAssignment);
                                    hashVariablePluginCache.put(hashVariableClass, cachedPlugin);
                                }

                                //snapshot the "?format" suffix the designer actually wrote on this Hash
                                //Variable, BEFORE the nested hash substitution below rewrites tempVar in
                                //place. A nested expansion can be end user controlled (eg.
                                //"#requestParam.{requestParam.inner}#" with inner="id?noescape"), so a
                                //format that only appears AFTER substitution is data, not an explicit
                                //opt-out, and must not be allowed to suppress the key-derived default
                                //escaping below.
                                String designerHashFormat = getExplicitHashFormat(tempVar);

                                String nestedHashVar = tempVar;

                                //process nested hash
                                while (nestedHashVar.contains("{") && nestedHashVar.contains("}")) {
                                    boolean hasMatch = false;
                                    Matcher nestedMatcher = NESTED_HASH_VARIABLE_PATTERN.matcher(nestedHashVar);
                                    while (nestedMatcher.find()) {
                                        hasMatch = true;

                                        String nestedHash = nestedMatcher.group();
                                        String nestedHashString = nestedHash.replace("{", "#");
                                        nestedHashString = nestedHashString.replace("}", "#");

                                        String processedNestedHashValue = processHashVariable(nestedHashString, wfAssignment, escapeFormat, replaceMap, appDef);

                                        String escapedNestedHash = StringUtil.escapeRegex(nestedHash);
                                        String escapedProcessedNestedHashValue = StringUtil.escapeRegex(processedNestedHashValue);

                                        //if being process
                                        if (!nestedHashString.equals(processedNestedHashValue)) {
                                            tempVar = tempVar.replaceAll(escapedNestedHash, escapedProcessedNestedHashValue);
                                        }

                                        //remove nested hash
                                        nestedHashVar = nestedHashVar.replaceAll(escapedNestedHash, escapedProcessedNestedHashValue);
                                    }
                                    if (!hasMatch) {
                                        //no nested hash syntax found
                                        break;
                                    }
                                }

                                if (escapeFormat != null) {
                                    tempVar = StringUtil.unescapeString(tempVar, escapeFormat, null);
                                }

                                //get result from plugin
                                try {
                                    String removeFormatVar = tempVar;
                                    String hashFormat = "";
                                    boolean hasExplicitFormat = false;
                                    if (removeFormatVar.contains("?")) {
                                        int formatIdx = tempVar.lastIndexOf("?");
                                        hashFormat = tempVar.substring(formatIdx + 1);
                                        if (!hashFormat.contains("}") && isHashEscapeFormat(hashFormat)) {
                                            removeFormatVar = tempVar.substring(0, formatIdx);
                                            //only an explicit "?noescape", or an explicit format that already
                                            //provides the guarantee the property's default format exists for
                                            //(eg. "?sql" or "?expression" on a "sql" property), may suppress
                                            //the key-derived default below. A format such as "?html"/"?json"/
                                            //"?url" leaves the value just as unsafe for SQL/script context as
                                            //no format at all, so it must not disable the default escaping.
                                            //...and only when that format is the one the designer wrote in
                                            //the property itself (designerHashFormat), never one contributed
                                            //by a nested Hash Variable expansion.
                                            hasExplicitFormat = hashFormat.equals(designerHashFormat)
                                                    && (HASH_NO_ESCAPE.equals(hashFormat)
                                                        || formatSatisfiesDefault(hashFormat, defaultHashFormat));
                                        }
                                    }

                                    String value = cachedPlugin.processHashVariable(removeFormatVar);

                                    if (value != null) {
                                        //escape based on hash variable
                                        if (!hashFormat.isEmpty()) {
                                            value = StringUtil.escapeString(value, hashFormat, null);
                                        }

                                        if (requiredXssPrevention(hashFormat)){
                                            // clean to prevent XSS
                                            value = StringUtil.stripHtmlRelaxed(value);
                                        }

                                        //escape based on the context of the content (eg. a script or an SQL statement).
                                        //skipped only for "?noescape" or an explicit format that already provides
                                        //the same guarantee (see formatSatisfiesDefault); any other explicit
                                        //format is chained BEFORE this default, not a substitute for it.
                                        if (!hasExplicitFormat && defaultHashFormat != null && isDefaultEscapeApplicable(prefix)) {
                                            value = StringUtil.escapeString(value, defaultHashFormat, null);
                                        }

                                        //escape based on api call
                                        value = StringUtil.escapeString(value, escapeFormat, replaceMap);

                                        //escape special char in HashVariable
                                        var = cachedPlugin.escapeHashVariable(var);
                                        value = cachedPlugin.escapeHashVariableValue(value);

                                        //escape regex for replaceAll
                                        if (!StringUtil.TYPE_REGEX.equals(escapeFormat)) {
                                            value = StringUtil.escapeRegex(value);
                                        }

                                        content = content.replaceAll(var, value);
                                    }
                                } catch (CircularReferencedHashVariableException |
                                         HashVariableRecursionDepthException circularRefEx) {
                                    LogUtil.warn(AppUtil.class.getName(), circularRefEx.getMessage());
                                }
                            } catch (Exception e) {
                                LogUtil.error(AppUtil.class.getName(), e, "Error processing hash variable " + var);
                            }
                        }
                    }
                } catch (Exception ex) {
                    LogUtil.error(AppUtil.class.getName(), ex, ex.getMessage());
                }
            }
        } finally {
            putHashVariablePluginsToRequest(hashVariablePluginCache, appDef);
            AppUtil.setCurrentAppDefinition(originalAppDef);
        }
        return content;
    }
    
    // A direct CacheManager.getCache(name) fetch (the fallback below) returns the raw JSR-107
    // provider cache object, not the PlatformCacheRegistrar-registered, MultiTenantPluginAspect-
    // guarded net.sf.ehcache.Cache wrapper bean -- two different Java objects backed by the same
    // underlying data. The security guards are woven onto the wrapper's own put/get/remove method
    // bodies, so calling those same method names on the raw provider object dispatches to
    // unadvised provider bytecode instead, leaving every guard silently unreachable.
    // PlatformCacheRegistrar.getRegisteredCache(String) must be keyed by the ehcache.xml alias
    // (cache.getName(), e.g. "org.joget.cache.CSS_CACHE") rather than the Spring bean id ("cssCache")
    // -- every real call site here passes the alias, not the bean id -- so this returns the same
    // registered, guarded instance those callers expect, without changing the data or the return
    // type (net.sf.ehcache.Cache already implements the javax.cache.Cache this method declares).
    public static Cache getCache(String cacheName) {
        Cache registered = PlatformCacheRegistrar.getRegisteredCache(cacheName);
        if (registered != null) {
            return registered;
        }
        Cache cache = ((CacheManager)AppUtil.getApplicationContext().getBean("cacheManager")).getCache(cacheName);
        return cache;
    }
    
    /**
     * Returns the prefixes of the nested Hash Variables ({prefix.key}) in the content: the text
     * between a '{' and the first '.' after it, for each '{'..'}' span with a dot that has at
     * least one character on each side of it. Gives the same prefixes as the old regex loop on
     * "\{[^\}]+\.[^\}]+\}", including its quirks ("{{a.b}" gives "{a", "{..a}" gives "").
     *
     * This is a single pass instead of a regex because that regex restarts at every '{' and
     * rescans to the next '}', and tries every dot as the split: both are quadratic on long
     * values. Do not shorten it with indexOf/lastIndexOf either, which is quadratic again on
     * input such as "{a}{a}{a}...".
     */
    static Set<String> findNestedHashVariablePrefixes(String content) {
        Set<String> foundPrefixes = new HashSet<String>();
        // the first '{' since the previous '}', where the old regex match would start
        int open = -1;
        // the first '.' after open, which ends the prefix
        int firstDot = -1;
        // the first '.' at open + 2 or later, so that at least one character precedes it
        int splitDot = -1;
        for (int i = 0, len = content.length(); i < len; i++) {
            char c = content.charAt(i);
            if (c == '}') {
                // at least one character must follow the split dot before the '}'
                if (splitDot >= 0 && splitDot <= i - 2) {
                    foundPrefixes.add(content.substring(open + 1, firstDot));
                }
                open = -1;
                firstDot = -1;
                splitDot = -1;
            } else if (open < 0) {
                if (c == '{') {
                    open = i;
                }
            } else if (c == '.') {
                if (firstDot < 0) {
                    firstDot = i;
                }
                if (splitDot < 0 && i >= open + 2) {
                    splitDot = i;
                }
            }
        }
        return foundPrefixes;
    }

    public static boolean hasUnparsedNestedHashVariable(String content) {
        if (content != null && !content.isEmpty()) {
            if (content.contains("{") && content.contains("}")) {
                Set<String> foundPrefixes = findNestedHashVariablePrefixes(content);
                if (!foundPrefixes.isEmpty()) {
                    PluginManager pluginManager = (PluginManager) appContext.getBean("pluginManager");
                    Collection<Plugin> pluginList = pluginManager.list(HashVariablePlugin.class);
                    for (Plugin p : pluginList) {
                        HashVariablePlugin hashVariablePlugin = (HashVariablePlugin) p;
                        if (foundPrefixes.contains(hashVariablePlugin.getPrefix())) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /**
     * Returns the explicit "?format" suffix written on the Hash Variable itself, or null when
     * there is none. Called with the Hash Variable as the designer wrote it, ie. before any nested
     * Hash Variable inside it has been expanded, so that a "?format" that only appears in the
     * expanded text cannot be mistaken for an explicit opt-out chosen by the designer.
     * @param hashVariable the Hash Variable without its leading prefix, eg. "q?noescape"
     * @return the recognised escape format, or null
     */
    protected static String getExplicitHashFormat(String hashVariable) {
        if (hashVariable == null || !hashVariable.contains("?")) {
            return null;
        }
        String format = hashVariable.substring(hashVariable.lastIndexOf("?") + 1);
        //same recognition rule as the caller: a "}" means the "?" belongs to an unexpanded nested
        //Hash Variable, not to a format suffix
        if (format.contains("}") || !isHashEscapeFormat(format)) {
            return null;
        }
        return format;
    }

    /**
     * Explicit hash-variable formats that already give the same safety guarantee as a given
     * key-derived default format, and so may suppress it instead of being chained with it.
     * Tests the guarantee, not the format's spelling: "?expression" doubles single quotes exactly
     * like TYPE_SQL's own escaping, and "?javascript" escapes backslash/quote for a string literal
     * exactly like TYPE_JAVA's own escaping.
     */
    private static final Map<String, Set<String>> HASH_FORMAT_SATISFIES = Collections.unmodifiableMap(
            new HashMap<String, Set<String>>() {{
                put(StringUtil.TYPE_SQL, new HashSet<String>(Arrays.asList(StringUtil.TYPE_SQL, StringUtil.TYPE_EXP)));
                put(StringUtil.TYPE_JAVA, new HashSet<String>(Arrays.asList(StringUtil.TYPE_JAVA, StringUtil.TYPE_JAVASCIPT)));
            }});

    protected static boolean formatSatisfiesDefault(String hashFormat, String defaultHashFormat) {
        Set<String> satisfying = HASH_FORMAT_SATISFIES.get(defaultHashFormat);
        if (satisfying == null) {
            return false;
        }
        for (String format : hashFormat.split(";")) {
            if (satisfying.contains(format)) {
                return true;
            }
        }
        return false;
    }

    protected static boolean isHashEscapeFormat(String hashFormat) {
        boolean isValid = true;
        String[] formats = hashFormat.split(";");
        for (String format : formats) {
            if (!(format.equals(StringUtil.TYPE_HTML)
                    || format.equals(StringUtil.TYPE_JAVA)
                    || format.equals(StringUtil.TYPE_JAVASCIPT)
                    || format.equals(StringUtil.TYPE_JSON)
                    || format.equals(StringUtil.TYPE_NL2BR)
                    || format.equals(StringUtil.TYPE_IMG2BASE64)
                    || format.startsWith(StringUtil.TYPE_DATA2BASE64)
                    || format.equals(StringUtil.TYPE_REGEX)
                    || format.equals(StringUtil.TYPE_SQL)
                    || format.equals(StringUtil.TYPE_URL)
                    || format.equals(StringUtil.TYPE_XML)
                    || format.startsWith(StringUtil.TYPE_SEPARATOR)
                    || format.equals(StringUtil.TYPE_EXP)
                    || format.startsWith(StringUtil.TYPE_DECIMAL)
                    || format.equals(HASH_NO_ESCAPE))) {
                isValid = false;
            }
            //check for 1 enough
            break;
        }
        return isValid;
    }

    protected static boolean requiredXssPrevention(String hashFormat) {
        boolean required = true;
        String[] formats = hashFormat.split(";");
        for (String format : formats) {
            if (format.equals(StringUtil.TYPE_HTML)
                    || format.equals(StringUtil.TYPE_JAVA)
                    || format.equals(StringUtil.TYPE_JAVASCIPT)
                    || format.equals(StringUtil.TYPE_JSON)
                    || format.equals(StringUtil.TYPE_REGEX)
                    || format.equals(StringUtil.TYPE_SQL)
                    || format.equals(StringUtil.TYPE_URL)
                    || format.equals(StringUtil.TYPE_XML)
                    || format.equals(StringUtil.TYPE_EXP)
                    || format.equals(HASH_NO_ESCAPE)) {
                required = false;
                break;
            }
        }
        return required;
    }

    /**
     * Used to checks a content may contains Hash Variable or not
     * @param content
     * @return
     */
    public static boolean containsHashVariable(String content) {
        boolean result = (content != null && content.indexOf("#") >= 0);
        return result;
    }

    /**
     * Used to retrieves email list based on Participant Id and To email String.
     * Username will auto convert to email address belongs to the user.
     * @param toParticipantId
     * @param toSpecific
     * @param wfAssignment
     * @param appDef
     * @return
     */
    public static Collection<String> getEmailList(String toParticipantId, String toSpecific, WorkflowAssignment wfAssignment, AppDefinition appDef) {
        Collection<String> addresses = new HashSet<String>();
        Collection<String> users = new HashSet<String>();

        if (toParticipantId != null && !toParticipantId.isEmpty() && wfAssignment != null) {
            WorkflowManager workflowManager = (WorkflowManager) AppUtil.getApplicationContext().getBean("workflowManager");
            WorkflowProcess process = workflowManager.getProcess(wfAssignment.getProcessDefId());
            toParticipantId = toParticipantId.replace(";", ",");
            String pIds[] = toParticipantId.split(",");
            for (String pId : pIds) {
                pId = pId.trim();
                if (pId.length() == 0) {
                    continue;
                }

                Collection<String> userList = null;
                userList = WorkflowUtil.getAssignmentUsers(process.getPackageId(), wfAssignment.getProcessDefId(), wfAssignment.getProcessId(), wfAssignment.getProcessVersion(), wfAssignment.getActivityId(), "", pId.trim());

                if (userList != null && userList.size() > 0) {
                    users.addAll(userList);
                }
            }

            //send to replacement user
            if (!users.isEmpty()) {
                Collection<String> userList = new HashSet<String>();
                String args[] = wfAssignment.getProcessDefId().split("#");

                for (String u : users) {
                    UserReplacementDao urDao = (UserReplacementDao) AppUtil.getApplicationContext().getBean("userReplacementDao");
                    Collection<UserReplacement> replaces = urDao.getUserTodayReplacedBy(u, args[0], args[2]);
                    if (replaces != null && !replaces.isEmpty()) {
                        for (UserReplacement ur : replaces) {
                            userList.add(ur.getReplacementUser());
                        }
                    }
                }

                if (userList.size() > 0) {
                    users.addAll(userList);
                }
            }
        }

        if (toSpecific != null && toSpecific.trim().length() != 0) {
            toSpecific = AppUtil.processHashVariable(toSpecific, wfAssignment, null, null, appDef);
            toSpecific = toSpecific.replace(";", ","); // add support for MS-style semi-colon (;) as a delimiter
            String emailList[] = toSpecific.split(",");
            for (String email : emailList) {
                email = email.trim();
                if (email.length() == 0) {
                    continue;
                }

                //to support retrieve email by putting username
                if (!email.contains("@")) {
                    users.add(email);
                } else {
                    addresses.add(email);
                }
            }
        }

        if (!users.isEmpty()) {
            DirectoryManager directoryManager = (DirectoryManager) AppUtil.getApplicationContext().getBean("directoryManager");
            for (String username : users) {
                try {
                    User user = directoryManager.getUserByUsername(username);
                    if (user != null) {
                        String userEmail = user.getEmail().replace(";", ",");
                        String userEmails[] = userEmail.split(",");
                        for (String email : userEmails) {
                            email = email.trim();
                            if (email.length() == 0) {
                                continue;
                            }
                            addresses.add(email);
                        }
                    }
                } catch (Exception e) {}
                }
            }

        return addresses;
    }

    /**
     * Checks permission whether front-end quick edit is enabled.
     * @return 
     */
    public static boolean isQuickEditEnabled() {
        boolean isAdmin = false;
        boolean isAppDesigner = false;

        // lookup cache in request
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null && request.getAttribute("isAdmin") != null) {
            isAdmin = "true".equals(request.getAttribute("isAdmin"));
            isAppDesigner = "true".equals(request.getAttribute("isAppDesigner"));
        } else {
            isAdmin = WorkflowUtil.isCurrentUserInRole(WorkflowUtil.ROLE_ADMIN);
            isAppDesigner = EnhancedWorkflowUserManager.isAppDesignerRole();
            
            if (request != null) {
                // cache value in request
                request.setAttribute("isAdmin", Boolean.toString(isAdmin));
                request.setAttribute("isAppDesigner", Boolean.toString(isAppDesigner));
            }
        }
        boolean enabled = isAdmin || isAppDesigner;
        return enabled;
    }

    /**
     * Returns the current system version.
     * @since 3.2
     * @return
     */
    public static String getSystemVersion() {
        String version = ResourceBundleUtil.getMessage("console.footer.label.revision");
        return version;
    }

    /**
     * Used to set an once time HTML which will append to the page when next page load.
     * @param value
     */
    public static void setSystemAlert(String value) {
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null) {
            HttpSession session = request.getSession(true);
            if (session != null) {
                String[] values = (String[]) session.getAttribute(UI_SESSION_KEY);
                Collection<String> sessionValues = new ArrayList<String>();
                if (values != null && values.length > 0) {
                    sessionValues.addAll(Arrays.asList(values));
                }
                sessionValues.add(value);
                session.setAttribute(UI_SESSION_KEY, sessionValues.toArray(new String[0]));
            }
        }
    }

    /**
     * Used by system to retrieves the once time HTML to append on the page load.
     * The once time HTML will be remove after this method call.
     * @return
     */
    public static String getSystemAlert() {
        String script = "";
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null) {
            HttpSession session = request.getSession(true);
            if (session != null) {
                String[] values = (String[]) session.getAttribute(UI_SESSION_KEY);
                if (values != null && values.length > 0) {
                    session.removeAttribute(UI_SESSION_KEY);

                    for (String v : values) {
                        script += v;
                    }
                }
            }
        }
        return script;
    }

    /**
     * Get the userview theme css depends on the userview parameter in request
     * @return
     */
    public static String getUserviewThemeCss() {
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null &&
                ((request.getParameterValues("__a_") != null && request.getParameterValues("__a_").length > 0 &&
                        request.getParameterValues("__u_") != null && request.getParameterValues("__u_").length > 0) ||
                (request.getRequestURI().contains("/jsp/userview/popupTemplate.jsp") && //is userview popup & referer is userview
                request.getHeader("referer") != null && (request.getHeader("referer").contains("/web/userview/") || 
                                        request.getHeader("referer").contains("/web/embed/userview/"))))) {

            AppDefinition oriAppDef = AppUtil.getCurrentAppDefinition();

            try {
                String appId = "";
                String uId = "";

                if (request.getParameterValues("__a_") != null && request.getParameterValues("__a_").length > 0 &&
                        request.getParameterValues("__u_") != null && request.getParameterValues("__u_").length > 0) {
                    appId = request.getParameterValues("__a_")[0];
                    uId = request.getParameterValues("__u_")[0];
                } else {
                    String[] temp = request.getHeader("referer").substring(request.getHeader("referer").indexOf("/userview/") + 10).split("/");
                    if (temp.length > 2) {
                        appId = temp[0];
                        uId = temp[1];
                    }
                }
                appId = SecurityUtil.validateStringInput(appId);
                uId = SecurityUtil.validateStringInput(uId);

                if (!appId.isEmpty() && !uId.isEmpty()) {
                    if ("_builder_dark_mode".equals(uId) || "_builder_light_mode".equals(uId) || "_builder_classic_mode".equals(uId) ) {
                        String html = "<link rel=\"stylesheet\" href=\"" + request.getContextPath() + "/wro/ajaxuniversal.preload.min.css\"></link>\n";
                        html += "<link rel=\"stylesheet\" href=\"" + request.getContextPath() + "/wro/ajaxuniversal.min.css\"></link>\n";
                        if ("_builder_dark_mode".equals(uId)){
                            html += "<link rel=\"stylesheet\" href=\"" + request.getContextPath() + "/wro/darkTheme.css\"></link>\n";
                        }
                        html += "<script src=\"" + request.getContextPath() + "/wro/ajaxuniversal.min.js\" defer></script>\n";
                        return html;
                    } else {
                        UserviewService userviewService = (UserviewService) appContext.getBean("userviewService");
                        UserviewTheme theme = userviewService.getUserviewTheme(appId, uId);

                        if (theme != null) {
                            if (theme instanceof UserviewV5Theme) {
                                UserviewV5Theme v5Theme = (UserviewV5Theme) theme;
                                Map<String, Object> data = new HashMap<String, Object>();
                                data.put("params", request.getParameterMap());
                                data.put("context_path", request.getContextPath());
                                data.put("build_number", ResourceBundleUtil.getMessage("build.number"));
                                data.put("right_to_left", isRTL());
                                String locale = AppUtil.getAppLocale();
                                data.put("locale", locale);
                                data.put("is_popup_view", true);

                                String jsCssLib = v5Theme.getJsCssLib(data);
                                String css = v5Theme.getCss(data);
                                String js = v5Theme.getJs(data);

                                String html = jsCssLib;

                                if ("BUILDER_PREVIEW_DARK".equals(uId)){
                                    html += "<link rel=\"stylesheet\" href=\"" + request.getContextPath() + "/wro/darkTheme.css\"></link>\n";
                                }

                                if (js != null && !js.isEmpty()) {
                                    html += "<script type=\"text/javascript\">\n" + js + "\n</script>";
                                }

                                if (css != null && !css.isEmpty()) {
                                    html += "<style type=\"text/css\">\n" + css + "\n</style>";
                                }

                                if (!(theme instanceof AjaxUniversalTheme)) {
                                    html = "<link rel=\"stylesheet\" type=\"text/css\" href=\""+data.get("context_path").toString()+"/css/userview_popup.css?build="+data.get("build_number").toString()+"\">" + html;
                                }

                                return html;
                            } else if (theme.getCss() != null) {
                                return "<link href=\""+request.getContextPath()+"/wro/userview.min.css?build="+ResourceBundleUtil.getMessage("build.number")+"\" rel=\"stylesheet\" type=\"text/css\" />\n<style type=\"text/css\">\n" + theme.getCss() + "\n</style>";
                            }
                        }
                    }
                }
            } catch (Exception e) {
                LogUtil.error(AppUtil.class.getName(), e, "getUserviewThemeCss Error!");
            } finally {
                AppUtil.setCurrentAppDefinition(oriAppDef);
            }
        }

        return "";
    }

    /**
     * Convenient method used to write JSON Object to the response
     * @param writer
     * @param jsonObject
     * @param callback
     * @throws IOException
     * @throws JSONException
     */
    public static void writeJson(Writer writer, JSONObject jsonObject, String callback) throws IOException, JSONException {
        if (callback != null && callback.trim().length() > 0) {
            writer.write(HtmlUtils.htmlEscape(SecurityUtil.validateStringInput(callback)) + "(");
        }
        jsonObject.write(writer);
        if (callback != null && callback.trim().length() > 0) {
            writer.write(")");
        }
    }

    /**
     * Convenient method used to write JSON Array to the response
     * @param writer
     * @param jsonArray
     * @param callback
     * @throws IOException
     * @throws JSONException
     */
    public static void writeJson(Writer writer, JSONArray jsonArray, String callback) throws IOException, JSONException {
        if (callback != null && callback.trim().length() > 0) {
            writer.write(HtmlUtils.htmlEscape(SecurityUtil.validateStringInput(callback)) + "(");
        }
        jsonArray.write(writer);
        if (callback != null && callback.trim().length() > 0) {
            writer.write(")");
        }
    }

    /**
     * Method called at the start of a HTTP request
     */
    public static void initRequest() {
        // clear current app in thread
        AppUtil.resetAppDefinition();
        currentAssignment.remove();
        currentAssignmentRequiredReset.remove();
    }

    /**
     * Method called at the end of a HTTP request
     */
    public static void clearRequest() {
        AppUtil.clearAppMessages();
        currentAppDefinition.remove();
        resetAppDefinition.remove();
        processAppDefinition.remove();
        currentAssignment.remove();
        currentAssignmentRequiredReset.remove();
    }

    /**
     * Returns all the i18n messages for an app for the current locale in a Map
     *
     * @param appDef
     * @return Map contains messageKey=message
     */
    public static Map<String, String> getAppMessages(AppDefinition appDef) {
        Map<String, String> messageMap = new HashMap<String, String>();
        String currentLocale = AppUtil.getAppLocale();
        if (currentLocale == null) {
            currentLocale = "en_US";
        }
        if (appDef != null) {
            MessageDao messageDao = (MessageDao) getApplicationContext().getBean("messageDao");
            Map<String, Message> messageList = messageDao.getCachedMessageList(currentLocale, appDef);
            for (Message message : messageList.values()) {
                String key = message.getMessageKey();
                String label = message.getMessage();
                messageMap.put(key, label);
            }
        }
        return messageMap;
    }

    /**
     * Replace a label with an app-specific message
     *
     * @param label
     * @return
     */
    public static String replaceAppMessage(String label) {
        Map<String, String> appMessages = getAppMessageFromStore();
        if (appMessages == null) {
            return label;
        }

        String messageKey = StringUtil.stripAllHtmlTag(label);
        String i18nMessageKey = "#i18n." + messageKey + "#";
        String translated;
        if (appMessages.containsKey(messageKey)) {
            translated = appMessages.get(messageKey);
        } else if (appMessages.containsKey(i18nMessageKey)) {
            translated = appMessages.get(i18nMessageKey);
        } else {
            return label;
        }
        return label.replace(messageKey, translated);
    }

    /**
     * Replace all app-specific messages in content
     *
     * @param content JSON string
     * @param escapeType text escape method for the value during replacement
     * @return replaced JSON string
     */
    public static String replaceAppMessages(String content, String escapeType) {
        return AppMessageReplacer.replaceAppMessages(content, escapeType);
    }

    private static final ThreadLocal threadLocalAppMessages = new ThreadLocal();

    public static Map<String, String> getAppMessageFromStore() {
        AppDefinition appDef = AppUtil.getCurrentAppDefinition();
        if (appDef != null) {
            if (!AppUtil.isAppMessagesSet()) {
                AppUtil.initAppMessages(appDef);
            }

            Map<String, Map<String, String>> appMessageStore = (Map<String, Map<String, String>>) threadLocalAppMessages.get();
            if (appMessageStore != null && appMessageStore.containsKey(appDef.getAppId()+":"+appDef.getVersion())) {
                return appMessageStore.get(appDef.getAppId()+":"+appDef.getVersion());
            }
        }
        return null;
    }

    public static void initAppMessages(AppDefinition appDef) {
        if (appDef == null) {
            return;
        }

        Map<String, Map<String, String>> appMessageStore = (Map<String, Map<String, String>>) threadLocalAppMessages.get();
        if (appMessageStore == null) {
            appMessageStore = new HashMap<String, Map<String, String>>();
        }

        Map<String, String> appMessages = AppUtil.getAppMessages(appDef);
        appMessageStore.put(appDef.getAppId()+":"+appDef.getVersion(), appMessages);

        threadLocalAppMessages.set(appMessageStore);
    }

    public static boolean isAppMessagesSet() {
        AppDefinition appDef = AppUtil.getCurrentAppDefinition();

        Map<String, Map<String, String>> appMessagesStore = (Map<String, Map<String, String>>) threadLocalAppMessages.get();

        return appDef != null && appMessagesStore != null && appMessagesStore.containsKey(appDef.getAppId()+":"+appDef.getVersion());
    }

    public static void clearAppMessages() {
        threadLocalAppMessages.remove();
    }

    public static HtmlEmail createEmail(String host, String port, String security, String username, String password, String form) throws EmailException {
        return createEmail(host, port, security, username, password, form, null, null, null);
    }

    public static HtmlEmail createEmail(String host, String port, String security, String username, String password, String form, String p12, String storepass, String alias) throws EmailException {
        //use system setting if host is empty
        if (host == null || host.isEmpty()) {
            SetupManager setupManager = (SetupManager)AppUtil.getApplicationContext().getBean("setupManager");
            host = setupManager.getSettingValue("smtpHost");
            port = setupManager.getSettingValue("smtpPort");
            security = setupManager.getSettingValue("smtpSecurity");
            username = setupManager.getSettingValue("smtpUsername");
            password = setupManager.getSettingValue("smtpPassword");
            form = setupManager.getSettingValue("smtpEmail");

            if (p12 == null || p12.isEmpty()) {
                p12 = setupManager.getSettingValue("smtpP12");
                storepass = SecurityUtil.decrypt(setupManager.getSettingValue("smtpStorepass"));
                alias = setupManager.getSettingValue("smtpIssuerAlias");
            }
        }

        if (host == null || host.isEmpty() || form == null || form.isEmpty()) {
            LogUtil.info(AppUtil.class.getName(), "SMTP is not configured!");
            return null;
        }

        HtmlEmail email = null;
        if (p12 != null && !p12.isEmpty() && storepass != null && !storepass.isEmpty() && alias != null && !alias.isEmpty()) {
            email = ((HtmlEmail) new DigitalSignedHtmlEmail(p12, storepass, alias, form));
        } else {
            email = new Base64HtmlEmail();
        }
        email.setHostName(host);
        if (port != null && port.length() != 0) {
            email.setSmtpPort(Integer.parseInt(port));
        }
        if (username != null && !username.isEmpty()) {
            if (password != null) {
                password = SecurityUtil.decrypt(password);
            }
            email.setAuthentication(username, password);
        }
        if(security!= null){
            if(security.equalsIgnoreCase("SSL") ){
                email.setSSLOnConnect(true);
                email.setSSLCheckServerIdentity(true);
                if (port != null && port.length() != 0) {
                    email.setSslSmtpPort(port);
                }
            }else if(security.equalsIgnoreCase("TLS")){
                email.setStartTLSEnabled(true);
                email.setSSLCheckServerIdentity(true);
            }
        }
        email.setFrom(StringUtil.encodeEmail(form));

        return email;
    }

    public static void emailAttachment(Map properties, WorkflowAssignment wfAssignment, AppDefinition appDef, final HtmlEmail email) {
        //handle file attachment
        allowMailMimeEncodeParametersProperty();
        String formDefId = (String) properties.get("formDefId");
        Object[] fields = null;
        if (properties.get("fields") instanceof Object[]){
            fields = (Object[]) properties.get("fields");
        }
        if (formDefId != null && !formDefId.isEmpty() && fields != null && fields.length > 0) {
            AppService appService = (AppService) AppUtil.getApplicationContext().getBean("appService");

            FormData formData = new FormData();
            String primaryKey = appService.getOriginProcessId(wfAssignment.getProcessId());
            formData.setPrimaryKeyValue(primaryKey);
            Form loadForm = appService.viewDataForm(appDef.getId(), appDef.getVersion().toString(), formDefId, null, null, null, formData, null, null);

            if (loadForm != null) {
                Set<String> inlineImages = new HashSet<String>();
                for (Object o : fields) {
                    Map mapping = (HashMap) o;
                    String fieldId = mapping.get("field").toString();
                    String embed = (String) mapping.get("embed");

                    try {
                        Element el = FormUtil.findElement(fieldId, loadForm, formData);
                        String value = FormUtil.getElementPropertyValue(el, formData);
                        if (value.contains("/web/client/app/") && value.contains("/form/download/")) {
                            value = retrieveFileNames(value, appDef.getAppId(), formDefId, primaryKey);
                        }
                        if (value != null && !value.isEmpty()) {
                            String values[] = value.split(";");
                            for (String v : values) {
                                if (!v.isEmpty()) {
                                    File file = FileUtil.getFile(v, loadForm, primaryKey);
                                    if (file != null && file.exists()) {
                                        FileDataSource fds = new FileDataSource(file);
                                        String name = MimeUtility.encodeText(file.getName(), "UTF-8", null);
                                        if (embed != null && "true".equalsIgnoreCase(embed)) {
                                            email.embed(fds, name, name.replaceAll("[^a-zA-Z0-9_.]", ""));
                                            inlineImages.add(file.getName());
                                        } else {
                                            email.attach(fds, name, "");
                                        }
                                    }
                                }
                            }
                        }
                    } catch (Exception e) {
                        LogUtil.info(EmailTool.class.getName(), "Attached file fail from field \"" + fieldId + "\" in form \"" + formDefId + "\"");
                    }
                }

                if (!inlineImages.isEmpty()) {
                    try {
                        Field htmlField = HtmlEmail.class.getDeclaredField("html");
                        htmlField.setAccessible(true);
                        String html = (String) htmlField.get(email);
                        if (html != null && !html.isEmpty()) {
                            html = replaceInlineFormImageToCid(html, appDef.getAppId(), formDefId, primaryKey, inlineImages);
                            email.setHtmlMsg(html);
                        }
                    } catch (Exception e) {
                        LogUtil.warn(AppUtil.class.getName(), "Not able to replace image in HTML to embed attachment content id.");
                    }
                }
            }
        }

        Object[] files = null;
        if (properties.get("files") instanceof Object[]){
            files = (Object[]) properties.get("files");
        }
        if (files != null && files.length > 0) {
            for (Object o : files) {
                Map mapping = (HashMap) o;
                String path = mapping.get("path").toString();
                String fileName = mapping.get("fileName").toString();
                String type = mapping.get("type").toString();
                String embed = (String) mapping.get("embed");

                try {
                    String name = MimeUtility.encodeText(fileName, "UTF-8", null);
                    if (embed != null && "true".equalsIgnoreCase(embed)) {
                        if ("system".equals(type)) {
                            File file = new File(fileName);
                            if (file.exists()) {
                                FileDataSource fds = new FileDataSource(file);
                                email.embed(fds, name, name);
                            }
                        } else {
                            URL u = new URL(path);
                            email.embed(new CustomURLDataSource(u), name, name);
                        }
                    } else {
                        if ("system".equals(type)) {
                            EmailAttachment attachment = new EmailAttachment();
                            attachment.setPath(path);
                            attachment.setName(name);
                            email.attach(attachment);
                        } else {
                            URL u = new URL(path);
                            email.attach(new CustomURLDataSource(u), name, "");
                        }
                    }
                } catch(Exception e){
                    LogUtil.error(AppUtil.class.getName(), e, "File attachment failed from path \"" + path + "\"");
                }
            }
        }
        attachIcal(email, properties, wfAssignment, appDef);
    }

    /**
     * Callback-free: sets the property and returns immediately, never invoking any plugin or
     * hash-variable code. Kept separate from emailAttachment/attachIcal so that a security-manager
     * whitelist entry for it cannot be walked past into unrelated, untrusted code further down
     * either caller's own body (both call into tenant-supplied HashVariablePlugins later).
     */
    private static void allowMailMimeEncodeParametersProperty() {
        System.setProperty("mail.mime.encodeparameters", "false");
    }

    /**
     * Callback-free counterpart to {@link #allowMailMimeEncodeParametersProperty()} for
     * attachIcal's ical4j timezone-cache property.
     */
    private static void configureIcal4jTimezoneCache() {
        System.setProperty("net.fortuna.ical4j.timezone.cache.impl", MapTimeZoneCache.class.getName());
    }

    /**
     * Gets the retry count configuration for email sending.
     * @param retryCountStr The number of retry attempts for failed email sending.
     * @return Retry count value.
     */
    public static int getEmailRetryCount(String retryCountStr){
        // If empty, uses the value set in System Settings
        if(retryCountStr == null || retryCountStr.isEmpty()){
            SetupManager setupManager = (SetupManager)AppUtil.getApplicationContext().getBean("setupManager");
            retryCountStr = setupManager.getSettingValue("retryCount");
        }
        // Parsing the string
        int retryCount = 0;
        if (retryCountStr != null && !retryCountStr.isEmpty()) {
            try {
                retryCount = Integer.parseInt(retryCountStr);
            } catch (Exception e) {
                LogUtil.debug(AppUtil.class.getName(), e.getLocalizedMessage());
            }
        }

        return retryCount;
    }

    /**
     * Gets the retry interval configuration for email sending.
     * @param retryIntervalStr The interval between retry attempts in seconds.
     * @return Retry interval value.
     */
    public static long getEmailRetryInterval(String retryIntervalStr){
        // If empty, uses the value set in System Settings
        if(retryIntervalStr == null || retryIntervalStr.isEmpty()){
            SetupManager setupManager = (SetupManager)AppUtil.getApplicationContext().getBean("setupManager");
            retryIntervalStr = setupManager.getSettingValue("retryInterval");
        }
        // Parsing the string
        long retryInterval = 10000;
        if (retryIntervalStr != null && !retryIntervalStr.isEmpty()) {
            try {
                retryInterval = Integer.parseInt(retryIntervalStr) * 1000l;
            } catch (Exception e) {
                LogUtil.debug(AppUtil.class.getName(), e.getLocalizedMessage());
            }
        }

        return retryInterval;
    }
    
    protected static String retrieveFileNames(String content, String appId, String formId, String primaryKey) {
        Set<String> values = new HashSet<String>();

        Pattern pattern = Pattern.compile("<img[^>]*src=\"[^\"]*/web/client/app/"+StringUtil.escapeRegex(appId)+"/form/download/"+StringUtil.escapeRegex(formId)+"/"+StringUtil.escapeRegex(primaryKey)+"/([^\"]*)\\.\"[^>]*>");
        Matcher matcher = pattern.matcher(content);
        while (matcher.find()) {
            String fileName = matcher.group(1);
            values.add(fileName);
        }

        return String.join(";", values);
    }

    protected static String replaceInlineFormImageToCid(String html, String appId, String formId, String primaryKey, Set<String> inlineImages) {
        for (String name : inlineImages) {
            if (!(html.contains("/web/client/app/") && html.contains("/form/download/"))) {
                break;
            }
            try {
                String escapedCid = MimeUtility.encodeText(name, "UTF-8", null).replaceAll("[^a-zA-Z0-9_.]", "");
                html = html.replaceAll("src=\"[^\"]*/web/client/app/"+StringUtil.escapeRegex(appId)+"/form/download/"+StringUtil.escapeRegex(formId)+"/"+StringUtil.escapeRegex(primaryKey)+"/"+StringUtil.escapeRegex(name)+"\\.\"", StringUtil.escapeRegex("src=\"cid:"+escapedCid+"\""));
            } catch (Exception e) {
                LogUtil.error(AppUtil.class.getName(), e, name);
            }
        }
        return html;
    }

    protected static void attachIcal(final HtmlEmail email, Map properties, WorkflowAssignment wfAssignment, AppDefinition appDef) {
        try {
            if ("true".equalsIgnoreCase((String) properties.get("icsAttachement"))) {
                configureIcal4jTimezoneCache();

                Calendar calendar = new Calendar();
                calendar.getProperties().add(Version.VERSION_2_0);
                calendar.getProperties().add(new ProdId("-//Joget DX//iCal4j 1.0//EN"));
                calendar.getProperties().add(CalScale.GREGORIAN);
                calendar.getProperties().add(Method.REQUEST);

                String eventName = (String) properties.get("icsEventName");
                if (eventName.isEmpty()) {
                    eventName = email.getSubject();
                }

                String startDateTime = AppUtil.processHashVariable((String) properties.get("icsDateStart"), wfAssignment, null, null, appDef);
                String endDateTime = AppUtil.processHashVariable((String) properties.get("icsDateEnd"), wfAssignment, null, null, appDef);
                String dateFormat = AppUtil.processHashVariable((String) properties.get("icsDateFormat"), wfAssignment, null, null, appDef);
                String timezoneString = AppUtil.processHashVariable((String) properties.get("icsTimezone"), wfAssignment, null, null, appDef);
                SimpleDateFormat sdFormat =  new SimpleDateFormat(dateFormat);

                boolean isAllDay = ("true".equalsIgnoreCase((String) properties.get("icsAllDay"))) || isFullDayTimeframe(startDateTime, endDateTime);

                //ignore timezone when it is fullday event
                net.fortuna.ical4j.model.TimeZone timezone = null;
                if (!isAllDay) {
                    String gmt = WorkflowUtil.getSystemSetupValue("systemTimeZone");
                    if (gmt != null && !gmt.isEmpty() && !isAllDay) {
                        TimeZone timeZone = TimeZone.getTimeZone(TimeZoneUtil.getTimeZoneByGMT(gmt));
                        sdFormat.setTimeZone(timeZone);
                    }

                    TimeZoneRegistry registry = TimeZoneRegistryFactory.getInstance().createRegistry();
                    try {
                        if (!timezoneString.isEmpty()) {
                            timezone = registry.getTimeZone(timezoneString);
                        }
                    } catch (Exception et) {}

                    try {
                        if (timezone == null) {
                            timezone = registry.getTimeZone(TimeZoneUtil.getServerTimeZoneID());
                        }
                    } catch (Exception et) {}
                    }

                java.util.Calendar startDate = new GregorianCalendar();
                if (timezone != null) {
                    startDate.setTimeZone(timezone);
                }
                startDate.setTime(sdFormat.parse(startDateTime));
                DateTime start = new DateTime(startDate.getTime());

                java.util.Calendar endDate = null;
                if (!endDateTime.isEmpty()) {
                    endDate = new GregorianCalendar();
                    if (timezone != null) {
                        endDate.setTimeZone(timezone);
                    }
                    endDate.setTime(sdFormat.parse(endDateTime));

                    if (isAllDay) {
                        if (endDate.get(java.util.Calendar.HOUR_OF_DAY) == 0 &&
                                endDate.get(java.util.Calendar.MINUTE) == 0) {
                            //minus 1 day
                            endDate.add(java.util.Calendar.DATE, -1);
                        }
                        //if start date & end date is same day
                        if (startDate.get(java.util.Calendar.DATE) == endDate.get(java.util.Calendar.DATE) &&
                            startDate.get(java.util.Calendar.MONTH) == endDate.get(java.util.Calendar.MONTH)&& 
                                startDate.get(java.util.Calendar.YEAR) == endDate.get(java.util.Calendar.YEAR)) {
                            endDate = null;
                        }
                    }
                }

                VEvent event;

                if (endDate != null) {
                    event = new VEvent();
                    event.getProperties().add(new Summary(eventName));

                    if (isAllDay) {
                        event.getProperties().add(new DtStart(new net.fortuna.ical4j.model.Date(startDate.getTime())));
                        event.getProperties().add(new DtEnd(new net.fortuna.ical4j.model.Date(endDate.getTime())));
                    } else {
                        DateTime end = new DateTime(endDate.getTime());

                        event.getProperties().add(new DtStart(start.toString(),timezone));
                        event.getProperties().add(new DtEnd(end.toString(),timezone));
                    }
                } else {
                    if (isAllDay) {
                        event = new VEvent(new net.fortuna.ical4j.model.Date(startDate.getTime()), eventName);
                    } else {
                        event = new VEvent(start, eventName);
                    }
                }

                UidGenerator ug = new FixedUidGenerator("joget-workflow");
                event.getProperties().add(ug.generateUid());

                String eventDesc = (String) properties.get("icsEventDesc");
                if (!eventDesc.isEmpty()) {
                    event.getProperties().add(new Description(eventDesc));
                }

                if (timezone != null) {
                    VTimeZone tz = timezone.getVTimeZone();
                    calendar.getComponents().add(tz);
                    event.getProperties().add(tz.getTimeZoneId());
                }

                String icsLocation = AppUtil.processHashVariable((String) properties.get("icsLocation"), wfAssignment, null, null, appDef);
                if (icsLocation != null && !icsLocation.isEmpty()) {
                    event.getProperties().add(new Location(icsLocation));
                }

                String icsOrganizerEmail = AppUtil.processHashVariable((String) properties.get("icsOrganizerEmail"), wfAssignment, null, null, appDef);
                if (icsOrganizerEmail != null && !icsOrganizerEmail.isEmpty()) {
                    event.getProperties().add(new Organizer("MAILTO:"+icsOrganizerEmail));
                } else {
                    event.getProperties().add(new Organizer("MAILTO:"+email.getFromAddress().getAddress()));
                }

                Object[] attendees = null;
                if (properties.get("icsAttendees") instanceof Object[]){
                    attendees = (Object[]) properties.get("icsAttendees");
                }
                if (attendees != null && attendees.length > 0) {
                    for (Object o : attendees) {
                        Map mapping = (HashMap) o;
                        String name = AppUtil.processHashVariable(mapping.get("name").toString(), wfAssignment, null, null, appDef);
                        String mailto = AppUtil.processHashVariable(mapping.get("email").toString(), wfAssignment, null, null, appDef);
                        String required = mapping.get("required").toString();

                        try {
                            Attendee att = new Attendee(URI.create("mailto:"+mailto));
                            if ("true".equals(required)) {
                                att.getParameters().add(Role.REQ_PARTICIPANT);
                            } else {
                                att.getParameters().add(Role.OPT_PARTICIPANT);
                            }
                            att.getParameters().add(new Cn(name));
                            event.getProperties().add(att);
                        } catch(Exception ex){
                            LogUtil.error(AppUtil.class.getName(), ex, "");
                        }
                    }
                }

                calendar.getComponents().add(event);

                email.attach(new ByteArrayDataSource(calendar.toString(), "text/calendar;charset=UTF-8;ENCODING=8BIT;method=REQUEST"), MimeUtility.encodeText("invite.ics"), "");
            }
        } catch (Exception e) {
            LogUtil.error(AppUtil.class.getName(), e, null);
        }
    }

    public static boolean isFullDayTimeframe(String startDate, String endDate) {
        return (startDate.endsWith("00:00") || startDate.toLowerCase().endsWith("12:00 am")) &&
                (endDate == null || endDate.isEmpty() || // no end date
                (endDate.endsWith("00:00") || endDate.toLowerCase().endsWith("12:00 am")) || //end date is start of second day
                (endDate.endsWith("23:59") || endDate.toLowerCase().endsWith("11:59 pm"))); //end date is end of the day
    }

    public static AppDefinition getAppDefinitionByProcess(String processDefId) {
        AppDefinition appDef = null;
        Map<String, AppDefinition> processAppDefMap = (Map<String, AppDefinition>) processAppDefinition.get();
        if (processAppDefMap == null) {
            processAppDefMap = new HashMap<String, AppDefinition>();
        }
        if (processAppDefMap.containsKey(processDefId)) {
            appDef = processAppDefMap.get(processDefId);
        } else {
            AppService appService = (AppService) AppUtil.getApplicationContext().getBean("appService");
            appDef = appService.getAppDefinitionWithProcessDefId(processDefId);
            processAppDefMap.put(processDefId, appDef);
            processAppDefinition.set(processAppDefMap);
        }
        return appDef;
    }

    public static boolean isEnterprise() {
        try {
            Class.forName("org.joget.apps.license.LicenseManager");
            return true;
        } catch (Exception e) {}

        return false;
    }

    public static String getClientIp(HttpServletRequest request) {

        String remoteAddr = "";

        if (request != null) {
            remoteAddr = request.getHeader("X-FORWARDED-FOR");
            if (remoteAddr == null || remoteAddr.isEmpty()) {
                remoteAddr = request.getRemoteAddr();
            }
        }

        return remoteAddr;
    }

    /**
     * Find the plugin class names used in the app definition that are not installed.
     * Same detection as findMissingPlugins, but returns the raw class names instead of marketplace links.
     *
     * @param appDef
     * @return sorted list of missing plugin class names
     */
    public static List<String> findMissingPluginClasses(AppDefinition appDef) {
        List<String> missingPlugins = findCustomPlugins(appDef, true, false, false);
        Collections.sort(missingPlugins);
        return missingPlugins;
    }

    /**
     * Find which builders use each of the given plugin classes, e.g. to show "Required for" of the missing plugins.
     * Scans each definition separately, covering the same sources as AppDevUtil.getConcatAppDef.
     *
     * @param appDef
     * @param pluginClasses the plugin class names to look for
     * @return map of plugin class name (in the given order) to the labels of the builders using it, sorted with
     * getBuilderLabelComparator. A class not found in any definition is labelled "Other".
     */
    public static Map<String, Set<String>> findPluginUsages(AppDefinition appDef, Collection<String> pluginClasses) {
        Map<String, Set<String>> usages = new LinkedHashMap<String, Set<String>>();
        if (pluginClasses == null || pluginClasses.isEmpty()) {
            return usages;
        }
        Comparator<String> labelComparator = getBuilderLabelComparator();
        for (String c : pluginClasses) {
            usages.put(c, new TreeSet<String>(labelComparator));
        }

        if (appDef == null) {
            appDef = AppUtil.getCurrentAppDefinition();
        }

        if (appDef != null) {
            if (appDef.getFormDefinitionList() != null) {
                String label = getBuilderLabel("fbuilder.title", "Form Builder");
                for (FormDefinition o : appDef.getFormDefinitionList()) {
                    addPluginUsages(o.getJson(), label, usages);
                }
            }
            if (appDef.getDatalistDefinitionList() != null) {
                String label = getBuilderLabel("dbuilder.title", "List Builder");
                for (DatalistDefinition o : appDef.getDatalistDefinitionList()) {
                    addPluginUsages(o.getJson(), label, usages);
                }
            }

            String uiLabel = getBuilderLabel("ubuilder.title", "UI Builder");
            if (appDef.getUserviewDefinitionList() != null) {
                for (UserviewDefinition o : appDef.getUserviewDefinitionList()) {
                    addPluginUsages(o.getJson(), uiLabel, usages);
                }
            }

            if (appDef.getBuilderDefinitionList() != null) {
                Map<String, CustomBuilder> builders = null;
                for (BuilderDefinition o : appDef.getBuilderDefinitionList()) {
                    //UI Builder pages are stored as builder definitions
                    if (UserviewService.TYPE.equals(o.getType())) {
                        addPluginUsages(o.getJson(), uiLabel, usages);
                    } else if (o.getJson() != null && o.getJson().contains("className")) {
                        if (builders == null) {
                            builders = CustomBuilderUtil.getBuilderList();
                        }
                        CustomBuilder builder = builders.get(o.getType());
                        String label = (builder != null) ? builder.getLabel() : null;
                        if (label == null || label.isEmpty()) {
                            //builder plugin not installed
                            label = getBuilderLabel("abuilder.pluginStatus.customBuilder", "Custom Builder") + " (" + o.getType() + ")";
                        }
                        addPluginUsages(o.getJson(), label, usages);
                    }
                }
            }

            try {
                PackageDefinition packageDef = appDef.getPackageDefinition();
                if (packageDef != null) {
                    String label = getBuilderLabel("pbuilder.title", "Process Builder");
                    if (packageDef.getPackageActivityPluginMap() != null) {
                        for (PackageActivityPlugin o : packageDef.getPackageActivityPluginMap().values()) {
                            addPluginUsage(o.getPluginName(), label, usages);
                            addPluginUsages(o.getPluginProperties(), label, usages);
                        }
                    }
                    if (packageDef.getPackageParticipantMap() != null) {
                        for (PackageParticipant o : packageDef.getPackageParticipantMap().values()) {
                            if (PackageParticipant.TYPE_PLUGIN.equals(o.getType())) {
                                addPluginUsage(o.getValue(), label, usages);
                            } else {
                                addPluginUsages(o.getValue(), label, usages);
                            }
                            addPluginUsages(o.getPluginProperties(), label, usages);
                        }
                    }
                }
            } catch (Exception e) {
                //process plugins will fallback to "Other", e.g. stale package cache
                LogUtil.debug(AppUtil.class.getName(), "Fail to find plugin usages in process of " + appDef.getAppId() + " : " + e.getMessage());
            }
        }

        String otherLabel = getBuilderLabel("abuilder.pluginStatus.other", "Other");
        for (Set<String> labels : usages.values()) {
            if (labels.isEmpty()) {
                labels.add(otherLabel);
            }
        }

        return usages;
    }

    /**
     * Add the label to the usages of every plugin class in the usages map that is found in the json
     */
    private static void addPluginUsages(String json, String label, Map<String, Set<String>> usages) {
        if (json == null || !json.contains("className")) {
            return;
        }
        Matcher matcher = PLUGIN_CLASS_NAME_PATTERN.matcher(json);
        while (matcher.find()) {
            addPluginUsage(matcher.group(2), label, usages);
        }
    }

    /**
     * Add the label to the usages of the plugin class, if it is in the usages map
     */
    private static void addPluginUsage(String className, String label, Map<String, Set<String>> usages) {
        if (className != null) {
            Set<String> labels = usages.get(className);
            if (labels != null) {
                labels.add(label);
            }
        }
    }

    /**
     * Get the i18n builder label, fallback to the default label when no message source is available
     */
    private static String getBuilderLabel(String key, String defaultLabel) {
        String label = ResourceBundleUtil.getMessage(key, defaultLabel);
        return (label != null && !label.isEmpty()) ? label : defaultLabel;
    }

    /**
     * Comparator to sort the builder labels of findPluginUsages: Form, List, UI and Process Builder first,
     * followed by the custom builders by name, and "Other" last
     *
     * @return
     */
    public static Comparator<String> getBuilderLabelComparator() {
        final List<String> order = Arrays.asList(
                getBuilderLabel("fbuilder.title", "Form Builder"),
                getBuilderLabel("dbuilder.title", "List Builder"),
                getBuilderLabel("ubuilder.title", "UI Builder"),
                getBuilderLabel("pbuilder.title", "Process Builder"));
        final String otherLabel = getBuilderLabel("abuilder.pluginStatus.other", "Other");

        return new Comparator<String>() {
            @Override
            public int compare(String label1, String label2) {
                int result = Integer.compare(getRank(label1), getRank(label2));
                if (result == 0) {
                    result = label1.compareToIgnoreCase(label2);
                }
                if (result == 0) {
                    result = label1.compareTo(label2);
                }
                return result;
            }

            private int getRank(String label) {
                int index = order.indexOf(label);
                if (index != -1) {
                    return index;
                }
                return otherLabel.equals(label) ? order.size() + 1 : order.size();
            }
        };
    }

    public static List<String> findMissingPlugins(AppDefinition appDef) {
        return findCustomPlugins(appDef, true, false, true);
    }
    
    /**
     * Find custom OSGI plugin from app definition
     * 
     * @param appDef
     * @param isMissing the plugin class can't match a plugin
     * @param isOsgi the plugin is an OSGI plugin
     * @param toMarketPlaceLink turn the plugin class name to marketplace link
     * @return 
     */
    public static List<String> findCustomPlugins(AppDefinition appDef, Boolean isMissing, Boolean isOsgi, Boolean toMarketPlaceLink) {
        List<String> foundPlugins = new ArrayList<String>();
        
        if (appDef == null) {
            appDef = AppUtil.getCurrentAppDefinition();
        }

        String concatAppDef = AppDevUtil.getConcatAppDef(appDef);

        // get plugins list
        PluginManager pluginManager = (PluginManager)AppUtil.getApplicationContext().getBean("pluginManager");
        Collection<Plugin> pluginList = pluginManager.list(null);
        Collection<Plugin> osgiPluginList = pluginManager.listOsgiPlugin(null);
        Set<String> plugins = new HashSet<String>();
        Set<String> osgiplugins = new HashSet<String>();

        // look for plugins used in any definition file
        for (Plugin plugin: pluginList) {
            String pluginClassName = ClassUtils.getUserClass(plugin).getName();
            plugins.add(pluginClassName);
        }
        for (Plugin plugin: osgiPluginList) {
            String pluginClassName = ClassUtils.getUserClass(plugin).getName();
            osgiplugins.add(pluginClassName);
        }
        
        //find "className": "" 
        Set<String> found = new HashSet<String>();
        Pattern pattern = Pattern.compile("([\"'])className\\1\\s*:\\s*\\1([^\"']+)\\1");
        Matcher matcher = pattern.matcher(concatAppDef);
        while (matcher.find()) {
            found.add(matcher.group(2));
        }

        //TODO: can't find missing hash variable plugin. there is no good way to detect a missing hash variable syntax

        found.remove("org.joget.apps.userview.model.Userview");
        found.remove("org.joget.apps.userview.model.UserviewCategory");
        found.remove("org.joget.apps.userview.model.UserviewSetting");
        found.remove("org.joget.apps.userview.model.UserviewPage");
        found.remove("org.joget.apps.userview.model.UserviewLayout");
        found.remove("org.joget.apps.userview.model.UserviewPermission");

        for (String p : found) {
            if (p.contains(".") &&
                    ((isOsgi && osgiplugins.contains(p)) || //exist but it is osgi
                    (isMissing && !plugins.contains(p) && !pluginManager.isPluginClassResolvable(p)))) { //not exist
                // Skip the Theme Builder check as the Theme Builder uses a combination of classname and themeID.
                if(!p.startsWith("org.joget.plugin.enterprise.BuilderTheme")){
                    foundPlugins.add(p);
                }
            }
        }
        
        if (toMarketPlaceLink) {
            foundPlugins = MarketplaceUtil.pluginClassToMarketplaceLink(foundPlugins);
            Collections.sort(foundPlugins);
        }
        
        return foundPlugins;
    }
        
    /**
     * Retrieve the app template config based on app id & version
     * @param appId
     * @param appVersion
     * @return
     */
    public static JSONObject getAppTemplateConfig(String appId, String appVersion) {
        AppService appService = (AppService) AppUtil.getApplicationContext().getBean("appService");
        if (appVersion == null || appVersion.isEmpty()) {
            Long version = appService.getPublishedVersion(appId);
            appVersion = (version != null)?version.toString():null;
        }
        AppDefinition appDef = appService.getAppDefinition(appId, appVersion);

        if (appDef != null) {
            return getAppTemplateConfig(appDef);
        }
        return new JSONObject();
    }

    /**
     * Retrieve the app template config based on app definition
     * @param appDef
     * @return
     */
    public static JSONObject getAppTemplateConfig(AppDefinition appDef) {
        JSONObject config = new JSONObject();

        try {
            if (appDef != null) {
                File json = AppResourceUtil.getFile(appDef.getAppId(), appDef.getVersion().toString(), "template.json");
                if (json != null && json.exists()) {
                    String content = FileUtils.readFileToString(json, StandardCharsets.UTF_8);
                    if (content != null && !content.isEmpty()) {
                        config = new JSONObject(content);
                    }
                }
            }
        } catch (Exception e) {
            LogUtil.error(AppUtil.class.getName(), e, "");
        }

        return config;
    }

    /**
     * Used to check is there any completed process in shark table
     */
    public static boolean hasNonArchivedProcessData() {
        WorkflowAssignmentDao workflowAssignmentDao = (WorkflowAssignmentDao)AppUtil.getApplicationContext().getBean("workflowAssignmentDao");
        SetupManager setupManager = (SetupManager)AppUtil.getApplicationContext().getBean("setupManager");
        
        return (workflowAssignmentDao.hasNonHistoryCompletedProcess() && setupManager.getSettingValue(WorkflowManager.ARCHIVE_SETTING) == null) || !isArchivedProcessDataModeEnabled();
    }

    /**
     * Used to check is archive process is enabled in system setting
     */
    public static boolean isArchivedProcessDataModeEnabled() {
        SetupManager setupManager = (SetupManager)AppUtil.getApplicationContext().getBean("setupManager");
        String mode = setupManager.getSettingValue("deleteProcessOnCompletion");
        return "archive".equalsIgnoreCase(mode);
    }

    /**
     * Used to retrieve the archiving process status percentage
     * negative value = paused
     * 100 = completed or no migration running
     */
    public static double getArchivedProcessStatus() {
        //not using setupManager due to the value is cached
        SetupDao setupDao = (SetupDao) WorkflowUtil.getApplicationContext().getBean("setupDao");
        Collection<Setting> result = setupDao.find("WHERE property like ?", new String[]{WorkflowManager.ARCHIVE_PREFIX}, null, null, null, null);

        if (!result.isEmpty()) {
            Setting status = null;
            Setting statusProgress = null;

            for (Setting s : result) {
                if (s.getProperty().equals(WorkflowManager.ARCHIVE_SETTING)) {
                    status = s;
                } else if (s.getProperty().equals(WorkflowManager.ARCHIVE_PROGRESS_SETTING)) {
                    statusProgress = s;
                }
            }

            if (status != null && statusProgress != null) {
                try {
                    JSONObject statusProgressObj = new JSONObject(statusProgress.getValue());

                    //check the date to see if the archive migration thread is still running, assume it is stopped if no update for 15mins
                    if (status.getValue().equals("STARTED")) {
                        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
                        if ((new Date()).getTime() - sdf.parse(statusProgressObj.getString("lastRun")).getTime() > (15 * 60 * 1000)) {
                            status.setValue("PAUSE");
                            setupDao.saveOrUpdate(status);
                        }
                    }

                    double percentage = 0;
                    double total = statusProgressObj.getDouble("total");
                    double completed = statusProgressObj.getDouble("completed");

                    if (total > completed) {
                        percentage = completed/total * 100;
                    } else {
                        percentage = 95;
                    }

                    if (percentage == 0) {
                        percentage = 1;
                    }

                    if (status.getValue().equals("PAUSE")) {
                        //make it negative value is the migration thread is not running
                        percentage = percentage * -1;
                    }

                    return percentage;
                } catch (Exception e) {
                    LogUtil.error(AppUtil.class.getName(), e, "");
                }
            }
        }
        return 100;
    }

    /**
     * Used to retrieve the delete all completed processes status percentage
     * negative value = paused
     * 0 = nothing running
     * 100 = completed 
     */
    public static double getDeleteAllCompletedProcessesStatus() {
        //not using setupManager due to the value is cached
        SetupDao setupDao = (SetupDao) WorkflowUtil.getApplicationContext().getBean("setupDao");
        Collection<Setting> result = setupDao.find("WHERE property like ?", new String[]{WorkflowManager.DELETE_ALL_COMPLETED_PREFIX}, null, null, null, null);
        
        if (!result.isEmpty()) {
            Setting status = null;
            Setting statusProgress = null;
            
            for (Setting s : result) {
                if (s.getProperty().equals(WorkflowManager.DELETE_ALL_COMPLETED_SETTING)) {
                    status = s;
                } else if (s.getProperty().equals(WorkflowManager.DELETE_ALL_COMPLETED_PROGRESS_SETTING)) {
                    statusProgress = s;
                }
            }
            
            if (status != null && statusProgress != null) {
            
                try {
                    JSONObject statusProgressObj = new JSONObject(statusProgress.getValue());

                    if (status.getValue().equals("COMPLETED")) {
                        return 100;
                    } else if (status.getValue().equals("ABORT")) {
                        return 0;
                    }

                    //check the date to see if the delete thread is still running, assume it is stopped if no update for 15mins
                    if (status.getValue().equals("STARTED")) {
                        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
                        if ((new Date()).getTime() - sdf.parse(statusProgressObj.getString("lastRun")).getTime() > (15 * 60 * 1000)) {
                            status.setValue("PAUSE");
                            setupDao.saveOrUpdate(status);
                        }
                    }

                    double percentage = 0;
                    double total = statusProgressObj.getDouble("total");
                    double completed = statusProgressObj.getDouble("completed");

                    if (total > completed) {
                        percentage = completed/total * 100;
                    } else {
                        percentage = 95;
                    }

                    if (percentage == 0) {
                        percentage = 1;
                    }

                    if (status.getValue().equals("PAUSE")) {
                        //make it negative value is the delete thread is not running
                        percentage = percentage * -1;
                    }

                    return percentage;
                } catch (Exception e) {
                    LogUtil.error(AppUtil.class.getName(), e, "");
                }
            }
        }
        return 0;
    }
    
    /**
     * Return a map of create app option plugins
     * 
     * @return
     */
    public static Map<String, Plugin> getCreateAppOptions() {
        Map<String, Plugin> options = new HashMap<String, Plugin>();

        PluginManager pluginManager = (PluginManager)AppUtil.getApplicationContext().getBean("pluginManager");
        Collection<Plugin> plugins = pluginManager.list(CreateAppOption.class);

        for (Plugin p : plugins) {
            if (((CreateAppOption) p).isAvailable()) {
                options.put(ClassUtils.getUserClass(p).getName(), p);
            }
        }

        return options;
    }

    /**
     * Execute create app option plugin, return errors if there is.
     * @param plugin
     * @param propertiesJson
     * @param appName
     * @param appId
     * 
     * @return
     */
    @Transactional
    public static Collection<String> executeCreateAppOptionPlugin(CreateAppOption plugin, String propertiesJson, String appId, String appName, HttpServletRequest request) {
        Collection<String> errors = null;

        if (plugin != null) {
            try {
                if (plugin instanceof PropertyEditable) {
                    ((PropertyEditable) plugin).setProperties(PropertyUtil.getPropertiesValueFromJson(propertiesJson));
                }
                errors = plugin.createAppDefinition(appId, appName, request);
            } catch (Exception e) {
                LogUtil.error(AppUtil.class.getName(), e, "Error create app using " + plugin.getClassName());
            }
        }

        return errors;
    }

    /**
     * Generate ID for IdGeneratorField and IdGeneratorTool. To be used in a plugin only.
     * @param envVariable getPropertyString("envVariable")
     * @param format getPropertyString("format")
     * @param isDistributedGeneration getPropertyString("isDistributedGeneration")
     * @param pluginName getName()
     * @return the generated ID
     */
    public static String idGenerator(String envVariable, String format, boolean isDistributedGeneration, String pluginName) {
        AppDefinition appDef = getCurrentAppDefinition();
        EnvironmentVariableDao environmentVariableDao = (EnvironmentVariableDao) getApplicationContext().getBean("environmentVariableDao");

        // check which generation method setting used
        long count;
        if (isDistributedGeneration) {
            count = DistributedIdGenerator.getInstance().nextId();
        } else {
            count = environmentVariableDao.getIncreasedCounter(envVariable, "Used for plugin: " + pluginName, appDef);
        }

        String value = format;
        Matcher m = Pattern.compile("(\\?+)").matcher(format);
        if (m.find()) {
            String pattern = m.group(1);
            String formatter = pattern.replaceAll("\\?", "0");
            pattern = pattern.replaceAll("\\?", "\\\\?");

            DecimalFormat myFormatter = new DecimalFormat(formatter);
            String runningNumber = myFormatter.format(count);
            value = value.replaceAll(pattern, StringUtil.escapeRegex(runningNumber));
        }
        return value;
    }

    /**
     * Check to retrieve JSON from multipart file in POST body if json is null or empty
     * @param json
     * @return
     */
    public static String getSubmittedJsonDefinition(String json) {
        if (json == null || json.isEmpty()) {
            // get json file in POST body
            MultipartFile jsonFile = null;
            try {
                jsonFile = FileStore.getFile("jsonFile");
            } catch (FileLimitException e) {
                LogUtil.warn(AppUtil.class.getName(), ResourceBundleUtil.getMessage("general.error.fileSizeTooLarge", new Object[]{FileStore.getFileSizeLimit()}));
            }

            if (jsonFile != null) {
                try {
                    json =  new String(jsonFile.getBytes(), "UTF-8");
                } catch (IOException e) {
                    LogUtil.error(AppUtil.class.getName(), e, "Fail to retrieve submitted JSON definition");
                }
            }
        }

        return json;
    }

    /**
     * Thrown when an XPDL is too large or too deeply nested to be converted within the thread stack size.
     */
    public static class XpdlTooLargeException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        private final String detail;

        public XpdlTooLargeException(String message, Throwable cause) {
            this(message, message, cause);
        }

        public XpdlTooLargeException(String message, String detail, Throwable cause) {
            super(message, cause);
            this.detail = detail;
        }

        public String getDetail() {
            return detail;
        }
    }

    /**
     * Converts XPDL (XML) to its Process Builder JSON form.
     * @param xpdl XPDL content
     * @return the XPDL as JSON
     * @throws XpdlTooLargeException if the XPDL is too large or too deeply nested for the thread stack
     */
    public static String xmlToJson(final String xpdl) {
        return convertXpdl(() -> U.xmlToJson(xpdl));
    }

    /**
     * Converts Process Builder JSON back to XPDL (XML).
     * @param xpdlJson XPDL as a JSON object
     * @return XPDL content
     * @throws XpdlTooLargeException if the XPDL is too large or too deeply nested for the thread stack
     */
    public static String jsonToXml(final JSONObject xpdlJson) {
        return convertXpdl(() -> U.jsonToXml(xpdlJson.toString()));
    }

    private static String convertXpdl(Supplier<String> conversion) {
        try {
            return conversion.get();
        } catch (StackOverflowError e) {
            throw xpdlTooLarge(e);
        }
    }

    public static XpdlTooLargeException xpdlTooLarge(StackOverflowError cause) {
        return new XpdlTooLargeException(
                ResourceBundleUtil.getMessage("pbuilder.xpdlTooComplex"),
                "The XPDL is nested too deeply to be converted with the current JVM thread stack size. Increase the thread stack size (for example -Xss4m) or reduce the nesting depth of the process definitions.",
                cause);
    }

    private static void logXpdlTooLarge(AppDefinition appDef) {
        LogUtil.warn(AppUtil.class.getName(), "The XPDL of " + appDef.getAppId() + " v" + appDef.getVersion() + " is nested too deeply to be converted within the thread stack size");
    }

    public static String getXpdlAndMappingJson(AppDefinition appDef) {
        JSONObject jsonDef = getXpdlAndMappingJsonObj(appDef);
        try {
            return jsonDef.toString();
        } catch (StackOverflowError e) {
            logXpdlTooLarge(appDef);
            throw xpdlTooLarge(e);
        }
    }

    public static JSONObject getXpdlAndMappingJsonObj(AppDefinition appDef) {
        return getXpdlAndMappingJsonObj(appDef, STALE_PACKAGE_CACHE_RETRY_LIMIT);
    }

    /**
     * Builds the process builder JSON from XPDL and package mapping metadata.
     * <p>
     * Package metadata can be replaced by a concurrent workflow deploy. In that case Hibernate may
     * throw {@link ObjectNotFoundException} from a cached package object. This method retries only
     * for those known stale package metadata cases and reloads the app definition between attempts.
     * </p>
     * <p>
     * Once retries are exhausted (or the failure is not a stale-cache case at all), the failure is
     * rethrown as an unchecked exception rather than swallowed: callers must not receive an
     * empty/partial JSON definition dressed up as a successful result, since that can be persisted
     * back over a perfectly good process design.
     * </p>
     * @param appDef App definition used to build the process builder JSON
     * @param stalePackageCacheRetries Number of stale package cache retries to allow
     * @return Process builder JSON definition
     */
    protected static JSONObject getXpdlAndMappingJsonObj(AppDefinition appDef, int stalePackageCacheRetries) {
        JSONObject jsonDef = new JSONObject();
        int attempts = Math.max(1, stalePackageCacheRetries + 1);

        for (int i = 0; i < attempts; i++) {
            try {
                String xpdl = getXpdlWithException(appDef);
                if (xpdl != null && !xpdl.isEmpty()) {
                    String xpdlJson = xmlToJson(xpdl);
                    jsonDef.put("xpdl", new JSONObject(xpdlJson));
                }

                PackageDefinition packageDefinition = appDef.getPackageDefinition();
                if (packageDefinition != null) {
                    Map<String, PackageActivityForm> activityFormMap = packageDefinition.getPackageActivityFormMap();
                    JSONObject activityForms = new JSONObject();
                    if (activityFormMap != null && !activityFormMap.isEmpty()) {
                        for (String k : activityFormMap.keySet()) {
                            JSONObject o = new JSONObject();
                            PackageActivityForm f = activityFormMap.get(k);

                            populateActivityForm(o, f);
                            activityForms.put(k, o);
                        }
                    }
                    jsonDef.put("activityForms", activityForms);

                    Map<String, PackageActivityPlugin> activityMap = packageDefinition.getPackageActivityPluginMap();
                    JSONObject activityPlugins = new JSONObject();
                    if (activityMap != null && !activityMap.isEmpty()) {
                        for (String k : activityMap.keySet()) {
                            JSONObject o = new JSONObject();
                            PackageActivityPlugin p = activityMap.get(k);

                            populateActivityPlugin(o, p);
                            activityPlugins.put(k, o);
                        }
                    }
                    jsonDef.put("activityPlugins", activityPlugins);

                    Map<String, PackageParticipant> participantMap = packageDefinition.getPackageParticipantMap();
                    JSONObject participants = new JSONObject();
                    if (participantMap != null && !participantMap.isEmpty()) {
                        for (String k : participantMap.keySet()) {
                            JSONObject o = new JSONObject();
                            PackageParticipant p = participantMap.get(k);

                            populateParticipant(o, p);
                            participants.put(k, o);
                        }
                    }
                    jsonDef.put("participants", participants);
                } else {
                    jsonDef.put("activityForms", new JSONObject());
                    jsonDef.put("activityPlugins", new JSONObject());
                    jsonDef.put("participants", new JSONObject());
                }

                return jsonDef;
            } catch (Exception e) {
                if (e instanceof XpdlTooLargeException) {
                    logXpdlTooLarge(appDef);
                    throw (XpdlTooLargeException) e;
                }
                if (i + 1 < attempts && isStalePackageCacheException(e)) {
                    // A package version switch can invalidate cached mapping rows while JSON is being built.
                    AppDefinition reloadedAppDef = reloadAppDefinitionAfterStalePackageCache(appDef, e);
                    if (reloadedAppDef != null) {
                        appDef = reloadedAppDef;
                        jsonDef = new JSONObject();
                        continue;
                    }
                }
                LogUtil.error(AppUtil.class.getName(), e, "");
                throw (e instanceof RuntimeException) ? (RuntimeException) e
                        : new IllegalStateException("Unable to build the process builder definition for " + appDef.getAppId() + "_" + appDef.getVersion(), e);
            }
        }

        // Every loop iteration above returns or throws; this satisfies the compiler only.
        throw new IllegalStateException("Unable to build the process builder definition for " + appDef.getAppId() + "_" + appDef.getVersion());
    }

    protected static String getXpdl(AppDefinition appDef) {
        try {
            return getXpdlWithException(appDef);
        } catch (Exception e) {
            LogUtil.error(AppUtil.class.getName(), e, "");
        }
        return null;
    }

    /**
     * Reads the XPDL content for an app definition and lets lookup exceptions bubble to callers.
     * <p>
     * {@link #getXpdl(AppDefinition)} keeps the legacy null-on-error behavior, while retry-aware
     * callers use this method so stale package cache exceptions can be detected.
     * </p>
     * <p>
     * The default XPDL is only ever substituted for a genuinely new app that has no
     * {@link PackageDefinition} at all. When a package definition exists but its deployed Shark
     * content cannot be read, that is package corruption or a cleanup bug, not a new app, so this
     * throws instead of silently handing back a blank/default design that could then be saved
     * over the real one.
     * </p>
     * @param appDef App definition whose package XPDL should be read
     * @return XPDL content, or the default package XPDL when no {@link PackageDefinition} exists
     * @throws Exception when the package lookup fails, the deployed package content for an
     *         existing package definition is missing, or the fallback resource read fails
     */
    protected static String getXpdlWithException(AppDefinition appDef) throws Exception {
        PackageDefinition packageDef = appDef.getPackageDefinition();
        if (packageDef == null) {
            return getDefaultXpdl(appDef);
        }

        WorkflowManager workflowManager = (WorkflowManager) AppUtil.getApplicationContext().getBean("workflowManager");
        byte[] content = workflowManager.getPackageContent(packageDef.getId(), packageDef.getVersion().toString());
        if (content == null || content.length == 0) {
            throw new IllegalStateException("Workflow package content is unavailable for " + packageDef.getId() + "#" + packageDef.getVersion() + "; refusing to substitute a blank or default process design for an existing package definition.");
        }
        return new String(content, "UTF-8");
    }

    /**
     * Reads the bundled default XPDL template for a brand new app with no deployed package.
     * @param appDef App definition supplying the package ID/name substituted into the template
     * @return the default XPDL content, or null if the template resource could not be found
     * @throws IOException if the template resource could not be read
     */
    private static String getDefaultXpdl(AppDefinition appDef) throws IOException {
        InputStream input = null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            // get resource input stream
            String url = "/org/joget/apps/app/model/default.xpdl";

            PluginManager pluginManager = (PluginManager) AppUtil.getApplicationContext().getBean("pluginManager");
            input = pluginManager.getPluginResource(DefaultFormBinder.class.getName(), url);
            if (input == null) {
                return null;
            }
            // write output
            byte[] bbuf = new byte[65536];
            int length;
            while ((length = input.read(bbuf)) != -1) {
                out.write(bbuf, 0, length);
            }
            // form xpdl
            String xpdl = new String(out.toByteArray(), "UTF-8");

            // replace package ID and name
            xpdl = xpdl.replace("${packageId}", StringUtil.escapeString(appDef.getId(), StringUtil.TYPE_XML, null));
            xpdl = xpdl.replace("${packageName}", StringUtil.escapeString(appDef.getName(), StringUtil.TYPE_XML, null));
            return xpdl;
        } finally {
            if (input != null) {
                input.close();
            }
        }
    }

    /**
     * Determines whether an exception is a stale Hibernate reference to package metadata.
     * @param e Exception raised while reading package metadata
     * @return true when the exception is an ObjectNotFoundException for package metadata
     */
    protected static boolean isStalePackageCacheException(Exception e) {
        if (!(e instanceof ObjectNotFoundException) || e.getMessage() == null) {
            return false;
        }
        String message = e.getMessage();
        return message.contains("PackageDefinition")
                || message.contains("PackageActivityForm")
                || message.contains("PackageActivityPlugin")
                || message.contains("PackageParticipant");
    }

    /**
     * Clears package caches and reloads the app definition after a stale package metadata lookup.
     * @param appDef App definition that produced the stale package metadata exception
     * @param e Original stale package metadata exception
     * @return Reloaded app definition, or null when reload fails
     */
    protected static AppDefinition reloadAppDefinitionAfterStalePackageCache(AppDefinition appDef, Exception e) {
        try {
            LogUtil.warn(AppUtil.class.getName(), "Stale package definition cache detected for app " + appDef.getAppId() + " v" + appDef.getVersion() + ": " + e.getMessage());
            PackageDefinitionDao packageDefinitionDao = (PackageDefinitionDao) AppUtil.getApplicationContext().getBean("packageDefinitionDao");
            packageDefinitionDao.clearPackageDefinitionCaches(appDef, true);
            AppService appService = (AppService) AppUtil.getApplicationContext().getBean("appService");
            AppUtil.resetAppDefinition();
            return appService.loadAppDefinition(appDef.getAppId(), appDef.getVersion().toString());
        } catch (Exception retryException) {
            LogUtil.error(AppUtil.class.getName(), retryException, "Failed to reload app definition after stale package cache");
        }
        return null;
    }

    protected static void populateActivityForm(JSONObject o, PackageActivityForm f) throws JSONException {
        o.put("formId", f.getFormId());
        o.put("formUrl", f.getFormUrl());
        o.put("formIFrameStyle", f.getFormIFrameStyle());
        o.put("disableSaveAsDraft", f.getDisableSaveAsDraft());
        o.put("autoContinue", f.isAutoContinue());
        o.put("type", (f.getType() != null)?f.getType():PackageActivityForm.ACTIVITY_FORM_TYPE_SINGLE);
    }

    protected static void populateActivityPlugin(JSONObject o, PackageActivityPlugin p) throws JSONException {
        o.put("className", p.getPluginName());
        o.put("properties", PropertyUtil.parsePluginProperties(p.getPluginProperties()));
    }

    protected static void populateParticipant(JSONObject o, PackageParticipant p) throws JSONException {
        o.put("type", p.getType());
        o.put("value", p.getValue() != null ? p.getValue() : "");
        o.put("properties", PropertyUtil.parsePluginProperties(p.getPluginProperties()));
    }

    /**
     * Retrieve the HTML to inject based on UiHtmlInjectorPlugin plugin and its URL patterns
     * @return
     */
    public static String getInjectionHtml() {
        StringBuilder sb = new StringBuilder();
        PluginManager pluginManager = (PluginManager) AppUtil.getApplicationContext().getBean("pluginManager");
        Collection<Plugin> injectors = pluginManager.list(UiHtmlInjectorPlugin.class);

        if (injectors != null && !injectors.isEmpty()) {
            HttpServletRequest request = WorkflowUtil.getHttpServletRequest();

            //the URL cloud be empty due to jsp:incldue
            String url = (String) request.getAttribute("jakarta.servlet.forward.request_uri");
            if (url == null) {
                url = request.getRequestURI();
            }
            url = url.replaceFirst("^"+request.getContextPath(), "");

            boolean isAjaxThemeLoading = "true".equalsIgnoreCase(request.getHeader("ajax-theme-loading"));

            Map<String, Boolean> urlMatchResult = new HashMap<>();
            AntPathMatcher matcher = new AntPathMatcher();
            for (Plugin i : injectors) {
                try {
                    UiHtmlInjectorPlugin injector = (UiHtmlInjectorPlugin) i;
                    String[] patterns = injector.getInjectUrlPatterns();

                    //load all patterns and find matched injectors 
                    if (patterns != null) {
                        for (String p : patterns) {
                            Boolean match = false;

                            //check the url pattern is match with the current request
                            if (urlMatchResult.containsKey(p)) {
                                match = urlMatchResult.get(p);
                            } else {
                                match = matcher.match(p, url);

                                //store the result for later use
                                urlMatchResult.put(p, match);
                            }

                            //if match, add the html to the injection
                            if (match) {
                                //get plugin again to set the system properties
                                if (injector instanceof SystemConfigurablePlugin) {
                                    injector = (UiHtmlInjectorPlugin) pluginManager.getPlugin(ClassUtils.getUserClass(injector).getName());
                                }

                                boolean includeAjax = injector.isIncludeForAjaxThemePageSwitching();
                                if (includeAjax
                                        || !isAjaxThemeLoading) {
                                    sb.append("<div data-injected-html=\"")
                                            .append(StringUtil.escapeString(injector.getName(), StringUtil.TYPE_HTML))
                                            .append("\">")
                                            .append(injector.getHtml(request))
                                            .append("</div>\n");
                                }
                                break;
                            }
                        }
                    }
                } catch (Exception e) {
                    LogUtil.error(AppUtil.class.getName(), e, i.getName());
                }
            }
        }

        return sb.toString();
    }
    
    /**
     * Whether the username is one of the app's delegated designers: a user listed in, or a member of a group listed in,
     * the app's "Delegate app designer" settings. Read fresh on every call (no session memoization and no per-request
     * designer elevation), so it is safe where the caller has no request of its own, such as a WebSocket callback.
     */
    public static boolean isAppDesignerAssignedTo(AppDefinition appDef, String username) {
        if (appDef == null || username == null || username.isEmpty()) {
            return false;
        }
        Collection<String> adminUserSet = new HashSet<>();
        Properties props = AppDevUtil.getAppDevProperties(appDef);
        String roleAdmin = props.getProperty(WorkflowUserManager.ROLE_ADMIN);
        String roleAdminGroup = props.getProperty(EnhancedWorkflowUserManager.ROLE_ADMIN_GROUP);
        if ((roleAdmin != null && !roleAdmin.isEmpty()) || (roleAdminGroup != null && !roleAdminGroup.isEmpty())) {
            String[] adminUsers = StringUtils.tokenizeToStringArray(roleAdmin, ";,", true, true);
            if (adminUsers != null && adminUsers.length > 0) {
                adminUserSet.addAll(Arrays.asList(adminUsers));
            }
            String[] adminGroups = StringUtils.tokenizeToStringArray(roleAdminGroup, ";,", true, true);
            if (adminGroups != null && adminGroups.length > 0) {
                UserDao userDao = (UserDao)AppUtil.getApplicationContext().getBean("userDao");
                for (String groupId: adminGroups) {
                    Collection<User> groupUsers = userDao.getUsers(null, null, null, null, groupId, null, "1", null, null, null, null);
                    for (User user: groupUsers) {
                        adminUserSet.add(user.getUsername());
                    }
                }
            }
            return adminUserSet.contains(username);
        }
        return false;
    }

    /**    
     * Check the user can edit the app by user role. Either admin, app creator or app designer
     * 
     * @param appDef
     * @return 
     */
    public static boolean isAppEditableByCurrentUser(AppDefinition appDef) {
        return isAppEditableByCurrentUser(appDef, WorkflowUtil.isCurrentUserInRole(WorkflowUtil.ROLE_ADMIN), WorkflowUtil.isCurrentUserInRole(WorkflowUtil.ROLE_APP_CREATOR));
    }
    
    /**
     * How long, in milliseconds, a memoized "app editable by current user" decision may be
     * honoured. Read from {@link #SYSTEM_PROPERTY_USER_EDITABLE_APPS_CACHE_TTL} on every call so a
     * deployment (or a test) can change it without a restart. Falls back to
     * {@link #DEFAULT_USER_EDITABLE_APPS_CACHE_TTL} when unset or unparseable, and clamps a
     * negative value to 0 (no memoization) rather than treating it as "never expires".
     * @return
     */
    static long getUserEditableAppsCacheTtl() {
        String config = System.getProperty(SYSTEM_PROPERTY_USER_EDITABLE_APPS_CACHE_TTL);
        if (config != null && !config.trim().isEmpty()) {
            try {
                long ttl = Long.parseLong(config.trim());
                return (ttl < 0) ? 0 : ttl;
            } catch (NumberFormatException e) {
                LogUtil.warn(AppUtil.class.getName(), "Invalid " + SYSTEM_PROPERTY_USER_EDITABLE_APPS_CACHE_TTL
                        + " value \"" + config + "\", using the default of " + DEFAULT_USER_EDITABLE_APPS_CACHE_TTL + "ms");
            }
        }
        return DEFAULT_USER_EDITABLE_APPS_CACHE_TTL;
    }

    /**
     * True when a "app editable by current user" cache populated at cachedAt is no longer usable.
     *
     * <p>Fails closed - ie. reports expired - on anything it cannot make sense of: a missing or
     * non-Long attribute (a session that predates this attribute, or was deserialized oddly), and
     * a timestamp in the future (the wall clock moved backwards, so the real age is unknowable).
     * A TTL of 0 always reports expired, which turns the memoization off.</p>
     *
     * @param cachedAt the raw session attribute value, may be null
     * @param now
     * @return
     */
    static boolean isUserEditableAppsCacheExpired(Object cachedAt, long now) {
        if (!(cachedAt instanceof Long)) {
            return true;
        }
        long populatedAt = (Long) cachedAt;
        if (now < populatedAt) {
            return true;
        }
        return (now - populatedAt) >= getUserEditableAppsCacheTtl();
    }

    /**
     * Check the user can edit the app by user role. Either admin, app creator or app designer
     *
     * <p>The decision is memoized per app in the caller's own HttpSession. The memoization is
     * bounded by {@link #getUserEditableAppsCacheTtl()} - see
     * {@link #SYSTEM_PROPERTY_USER_EDITABLE_APPS_CACHE_TTL} - because this method is also used as
     * an authorization control on data returning APIs, where an unbounded per session cache would
     * keep honouring a "Delegate app designer" assignment that has since been revoked.</p>
     *
     * @param appDef
     * @return
     */
    public static boolean isAppEditableByCurrentUser(AppDefinition appDef, Boolean isAdmin, Boolean isAppCreator) {
        // get http session
        HttpSession session = null;
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        if (request != null) {
            session = request.getSession();
        }
        if (session != null) {
            String username = WorkflowUtil.getCurrentUsername();
            
            // get nonce map from session
            Map<String, Boolean> editableAppMap = (Map)session.getAttribute(SESSION_ATTRIBUTE_USER_EDITABLE_APPS);
            String cachedUser = (String) session.getAttribute(SESSION_ATTRIBUTE_USER_EDITABLE_APPS_USERNAME);
            long now = System.currentTimeMillis();
            if (editableAppMap == null || !username.equals(cachedUser)) {
                editableAppMap = Collections.synchronizedMap(new LinkedHashMap<String, Boolean>());
                session.setAttribute(SESSION_ATTRIBUTE_USER_EDITABLE_APPS, editableAppMap);
                session.setAttribute(SESSION_ATTRIBUTE_USER_EDITABLE_APPS_USERNAME, username);
                session.setAttribute(SESSION_ATTRIBUTE_USER_EDITABLE_APPS_TIME, now);
            } else if (isUserEditableAppsCacheExpired(session.getAttribute(SESSION_ATTRIBUTE_USER_EDITABLE_APPS_TIME), now)) {
                //the memoized decisions are derived from the app's "Delegate app designer" user and
                //group assignments, and used to be discarded only when the session's username
                //changed - so revoking an assignment left the user authorized for the rest of their
                //session. Drop the whole map once it is older than the TTL and let the checks below
                //re-evaluate the assignments, which bounds how long a revocation goes unnoticed
                //while keeping the memoization for the burst of checks a single page render makes.
                editableAppMap.clear();
                session.setAttribute(SESSION_ATTRIBUTE_USER_EDITABLE_APPS_TIME, now);
            }

            if (editableAppMap.containsKey(appDef.getAppId())) {
                return editableAppMap.get(appDef.getAppId());
            } else {
                Boolean result = false;
                if (isAdmin) { 
                    result = true; //user is admin
                } else if (isAppCreator 
                        && username.equals(appDef.getCreatedBy())) {
                    result = true; //App created by current user
                } else {
                    // check for custom app designer role assignments
                    result = isAppDesignerAssignedTo(appDef, username);
                }
                
                editableAppMap.put(appDef.getAppId(), result);
                session.setAttribute(SESSION_ATTRIBUTE_USER_EDITABLE_APPS, editableAppMap);

                return result;
            }
        }
        return false;
    }
}
