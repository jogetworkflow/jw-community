package org.joget.apps.app.service;

import bsh.EvalError;
import bsh.Interpreter;
import bsh.TargetError;
import com.google.gson.Gson;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.collections4.map.LRUMap;
import org.joget.apps.app.dao.PluginDefaultPropertiesDao;
import org.joget.apps.app.lib.RulesDecisionPlugin;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.PluginDefaultProperties;
import org.joget.commons.util.CsvUtil;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.SecurityUtil;
import org.joget.commons.util.StringUtil;
import org.joget.plugin.base.Plugin;
import org.joget.plugin.base.PluginManager;
import org.joget.plugin.property.model.PropertyEditable;
import org.joget.plugin.property.service.PropertyUtil;
import org.joget.workflow.model.WorkflowAssignment;
import org.springframework.beans.BeansException;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.stereotype.Service;
import org.springframework.util.ClassUtils;

/**
 * Utility class to retrieve plugin propertise value and i18n message 
 * 
 */
@Service
public class AppPluginUtil implements ApplicationContextAware {

    static ApplicationContext appContext;

    /**
     * Utility method to retrieve the ApplicationContext of the system
     * @return 
     */
    public static ApplicationContext getApplicationContext() {
        return appContext;
    }

    public void setApplicationContext(ApplicationContext context) throws BeansException {
        appContext = context;
    }
    
    public static PluginDefaultProperties getPluginDefaultProperties(String id, AppDefinition appDef) {
        if (appDef != null) {
            //use dao to retrieve as there is cache implementation for it
            PluginDefaultPropertiesDao dao = (PluginDefaultPropertiesDao) appContext.getBean("pluginDefaultPropertiesDao");
            return dao.loadById(id, appDef);
        }
        return null;
    }
    
    /**
     * Method to retrieve the final plugin properties value by passing the configured properties to override the default plugin properties in an App 
     * @param plugin
     * @param properties
     * @param appDef
     * @return 
     */
    public static Map getDefaultProperties(Plugin plugin, String properties, AppDefinition appDef) {
        return getDefaultProperties(plugin, properties, appDef, null);
    }

    /**
     * Method to retrieve the final plugin properties value by passing the configured properties to override the default plugin properties in an App.
     * Options to pass in WorkflowAssignment object for Hash Variable parsing.
     * @param plugin
     * @param properties
     * @param appDef
     * @param assignment
     * @return 
     */
    public static Map getDefaultProperties(Plugin plugin, String properties, AppDefinition appDef, WorkflowAssignment assignment) {
        
        Map propertyMap = new HashMap();

        try {
            propertyMap = PropertyUtil.getPropertiesValueFromJson(properties);
        } catch (Exception e) {
            LogUtil.error(AppPluginUtil.class.getName(), e, "Error @ getDefaultProperties");
        }
        
        propertyMap = getDefaultProperties(plugin, propertyMap, appDef, assignment);

        return propertyMap;
    }
    
    /**
     * Method to retrieve the final plugin properties value by passing the configured properties to override the default plugin properties in an App.
     * Options to pass in WorkflowAssignment object for Hash Variable parsing.
     * @param plugin
     * @param propertyMap
     * @param appDef
     * @param assignment
     * @return 
     */
    public static Map getDefaultProperties(Plugin plugin, Map propertyMap, AppDefinition appDef, WorkflowAssignment assignment) {
        AppUtil.setCurrentAssignment(assignment, true); // set the assignment for HashVariableSupportedMapImpl
        
        if (propertyMap == null) {
            propertyMap = new HashMap();
        }

        try {
            PluginDefaultProperties pluginDefaultProperties = getPluginDefaultProperties(ClassUtils.getUserClass(plugin).getName(), appDef);

            if (pluginDefaultProperties != null && pluginDefaultProperties.getPluginProperties() != null && pluginDefaultProperties.getPluginProperties().trim().length() > 0) {
                Map defaultPropertyMap = new HashMap();

                String json = pluginDefaultProperties.getPluginProperties();
                defaultPropertyMap = PropertyUtil.getPropertiesValueFromJson(json);

                Map tempPropertyMap = new HashMap(propertyMap);
                for (Object s : defaultPropertyMap.keySet()) {
                    String key = (String) s;
                    Object defaultValue = defaultPropertyMap.get(key);
                    Object value = propertyMap.get(key);

                    if (value != null && value instanceof String) {
                        value = SecurityUtil.decrypt(value.toString().trim());
                        if (value.toString().isEmpty()) { // set value to null if empty
                            value = null;
                        }
                    }

                    if (value == null && defaultValue != null) {
                        tempPropertyMap.put(key, defaultValue);
                    }
                }
                propertyMap = tempPropertyMap;
            }
        } catch (Exception e) {
            LogUtil.error(AppPluginUtil.class.getName(), e, "Error @ getDefaultProperties");
        }
        
        propertyMap = PropertyUtil.getHashVariableSupportedMap(propertyMap);

        return propertyMap;
    }
    
    /**
     * Method to get a message from a plugin messages bundle
     * @param key
     * @param pluginName
     * @param translationPath
     * @return 
     */
    public static String getMessage(String key, String pluginName, String translationPath){
        if (appContext != null) {
            PluginManager pluginManager = (PluginManager) appContext.getBean("pluginManager");
            return pluginManager.getMessage(key, pluginName, translationPath);
        } else {
            return key;
        }
    }
    
    /**
     * Method to get rule editor script
     * @param plugin
     * @param request
     * @param response
     * @return 
     */
    public static String getRuleEditorScript(HttpServletRequest request, HttpServletResponse response) {
        return AppUtil.readPluginResource(RulesDecisionPlugin.class.getName(), "/properties/app/rulesEditor.js", null, false, null);
    }
    
    /**
     * Utility method of RulesDecisionPlugin to replace variable in a value
     * @param value
     * @param variables
     * @return 
     */
    public static String getVariable(String value, Map<String, String> variables) {
        if (value != null && value.contains("${") && value.contains("}")) {
            Pattern pattern = Pattern.compile("\\$\\{[^\\}]+\\}");
            Matcher matcher = pattern.matcher(value);
            while (matcher.find()) {
                String found = matcher.group();
                String variableKey = found.substring(2, found.length() -1);
                if (variables.containsKey(variableKey)) {
                    value = value.replaceAll(StringUtil.escapeRegex(found), StringUtil.escapeRegex((String)variables.get(variableKey)));
                }
            }
        } else if (value != null && variables.containsKey(value.trim())) {
            value = variables.get(value.trim());
        }
        return value;
    }
    
    public static Object executeScript(String script, Map properties) {
        try {
            return executeScript(script, properties, false);
        } catch (Exception e) {
            LogUtil.error(AppPluginUtil.class.getName(), null, "Error executing script: " + describeScriptError(e));
            return null;
        }
    }

    public static Object executeScript(String script, Map properties, boolean throwException) throws RuntimeException {
        return executeScript(script, properties, throwException, true);
    }
    
    public static Object executeScript(String script, Map properties, boolean throwException, boolean transformScript) throws RuntimeException {
        Object result = null;
        if (transformScript) {
            try {
                script = BeanshellTransformer.doTransform(script);
            } catch (Exception e) {
                LogUtil.error(AppPluginUtil.class.getName(), null, "Error transforming script, falling back to initial script: " + describeScriptError(e));
                if (throwException) {
                    throw new RuntimeException("Error executing script");
                }
            }
        }
        try {
            Interpreter interpreter = new Interpreter();
            interpreter.setClassLoader(AppPluginUtil.class.getClassLoader());
            for (Object key : properties.keySet()) {
                interpreter.set(key.toString(), properties.get(key));
            }
            // the script may already hold decrypted secrets from hash variables, so only its size is logged
            LogUtil.debug(AppPluginUtil.class.getName(), "Executing script (" + (script != null ? script.length() : 0) + " characters)");
            result = interpreter.eval(script);
            return result;
        } catch (EvalError e) {
            LogUtil.error(AppPluginUtil.class.getName(), null, "Error executing script, line number: " + e.getErrorLineNumber() + ", " + describeScriptError(e));
            if (throwException) {
                throw new RuntimeException("Error executing script");
            }
        } catch (Exception e) {
            LogUtil.error(AppPluginUtil.class.getName(), null, "Error executing script: " + describeScriptError(e));
            if (throwException) {
                throw new RuntimeException("Error executing script");
            }
        }
        return null;
    }

    /**
     * Describes a script failure for the log: the exception class, its message and the class and
     * message of its cause (for a TargetError, the exception the script code threw). BeanShell
     * quotes the script source in its messages (for example "inline evaluation of: ``...''"), and
     * the script may already hold secrets decrypted from hash variables, so every quoted part of a
     * message is masked, each message is cut to a bounded length, and neither the throwable nor its
     * stack trace is logged.
     */
    static String describeScriptError(Throwable e) {
        if (e == null) {
            return "";
        }
        String description = describeThrowable(e);
        Throwable cause = e.getCause();
        if (cause == null && e instanceof TargetError) {
            cause = ((TargetError) e).getTarget();
        }
        if (cause != null && cause != e) {
            description += " caused by " + describeThrowable(cause);
        }
        return description;
    }

    private static final int MAX_LOGGED_SCRIPT_ERROR_MESSAGE = 300;
    private static final java.util.regex.Pattern QUOTED_SCRIPT_ERROR_TEXT = java.util.regex.Pattern.compile(
            "(?s)``.*''|``.*$|\"(?:[^\"\\\\]|\\\\.)*(?:\"|$)|'(?:[^'\\\\]|\\\\.)*(?:'|$)");

    private static String describeThrowable(Throwable t) {
        String message;
        try {
            message = t.getMessage();
        } catch (RuntimeException e) {
            message = null;
        }
        if (message == null || message.trim().isEmpty()) {
            return t.getClass().getName();
        }
        return t.getClass().getName() + ": " + maskQuotedText(message);
    }

    /**
     * Masks quoted text in a script error message (BeanShell's ``...'' source quotes, "..." and
     * '...' literals), removes line breaks and cuts the result to a bounded length.
     */
    static String maskQuotedText(String message) {
        if (message == null) {
            return "";
        }
        String masked = QUOTED_SCRIPT_ERROR_TEXT.matcher(message).replaceAll("[quoted text removed]");
        masked = masked.replaceAll("[\\r\\n\\t]+", " ").trim();
        if (masked.length() > MAX_LOGGED_SCRIPT_ERROR_MESSAGE) {
            masked = masked.substring(0, MAX_LOGGED_SCRIPT_ERROR_MESSAGE) + "...";
        }
        return masked;
    }
    
    // least recently used (LRU) cache to hold generated styles
    static Map<String, Map<String, String>> styleCache = Collections.synchronizedMap(new LRUMap<>(1000));

    static String generateStyleCacheKey(Map properties, String prefix) {
        return generateStyleCacheKey(properties, prefix, false);
    }
    
    static String generateStyleCacheKey(Map properties, String prefix, Boolean isInnerAttr) {
        String cacheKey = prefix + "::";
        for (Object keyObj: properties.keySet()) {
            String key = keyObj.toString();
            
            // should only cache style related value, else when no prefix, it parsed all hash variable unnecessary
            //If it is inner attribute of style & attributes, then it should always go through all
            if (isInnerAttr || (key.startsWith(prefix+"css-") || key.startsWith(prefix+"attr-") || key.startsWith(prefix+"style-"))) { 
                Object val = properties.get(keyObj);
                String strVal = "";
                if (val != null) {
                    if (val.getClass().isArray()) {
                        // expand array
                        for (Object el: (Object[])val) {
                            if (el instanceof Map) {
                                // recurse into map                            
                                strVal += generateStyleCacheKey((Map)el, prefix, true);                            
                            } else {
                                strVal += el.toString();
                            }
                        }
                    } else if (val instanceof Map) {
                        // recurse into map 
                        strVal = generateStyleCacheKey((Map)val, prefix, true);
                    } else {
                        strVal = val.toString();
                    }
                }
                cacheKey += key + "="+ strVal + ";";
            }
        }
        
        String hashedCacheKey = StringUtil.md5Base16Utf8(cacheKey); // hash to minimize memory usage
        return hashedCacheKey;
    }

    public static Map<String, String> generateAttrAndStyles(Map<String, Object> properties, String prefix) {
        
        if (prefix == null) {
            prefix = ""; 
        }
                
        // lookup from LRU cache
        String cacheKey = generateStyleCacheKey(properties, prefix);
        Map<String, String> result = styleCache.get(cacheKey);
        if (result != null) {
            return result;
        }

        result = new HashMap<>();
        
        String desktopStyle = "";
        String tabletStyle = "";
        String mobileStyle = "";
        String hoverDesktopStyle = "";
        String hoverTabletStyle = "";
        String hoverMobileStyle = "";
        String cssClass = "";
        String attr = ""; 
        
        for (String key : properties.keySet()) {
            if ((key.startsWith(prefix+"css-") 
                        || key.startsWith(prefix+"attr-")
                        || key.startsWith(prefix+"style-hover-mobile-")
                        || key.startsWith(prefix+"style-hover-tablet-")
                        || key.startsWith(prefix+"style-hover-")
                        || key.startsWith(prefix+"style-mobile-")
                        || key.startsWith(prefix+"style-tablet-")
                        || key.startsWith(prefix+"style-"))
                     && !key.endsWith("-compiled") && !key.endsWith("-inherit")
                     && !properties.get(key).toString().isEmpty()) {
                
                String value = "";
                if (!(properties.get(key) instanceof String)) {
                    //to support userview ajax event
                    try {
                        Gson gson = new Gson();
                        value = gson.toJson(properties.get(key));
                    } catch (Exception e) {
                        LogUtil.error(AppPluginUtil.class.getName(), e, "");
                    }
                    if (value.equals("[]") || value.equals("{}")) {
                        continue;
                    }
                } else {
                    value =  properties.get(key).toString();
                }
                if (key.contains("style") && key.endsWith("-background-image")) {
                    value = "url('"+value+"')";
                }

                if (key.startsWith(prefix+"css-")) {
                    if (!value.equalsIgnoreCase("true")) {
                        cssClass += " " + value;
                    } else {
                        cssClass += " " + key.replace(prefix+"css-", "");
                    }
                } else if (key.startsWith(prefix+"attr-")) {
                    attr += " " + key.replace(prefix+"attr-", "") + "=\"" + StringUtil.escapeString(value, StringUtil.TYPE_HTML, null) + "\"";
                } else if (key.startsWith(prefix+"style-hover-mobile-")) {
                    hoverMobileStyle += generateStyle(value, key, prefix+"style-hover-mobile-");
                } else if (key.startsWith(prefix+"style-hover-tablet-")) {
                    hoverTabletStyle += generateStyle(value, key, prefix+"style-hover-tablet-");
                } else if (key.startsWith(prefix+"style-hover-")) {
                    hoverDesktopStyle += generateStyle(value, key, prefix+"style-hover-");
                } else if (key.startsWith(prefix+"style-mobile-")) {
                    mobileStyle += generateStyle(value, key, prefix+"style-mobile-");
                } else if (key.startsWith(prefix+"style-tablet-")) {
                    tabletStyle += generateStyle(value, key, prefix+"style-tablet-");
                } else if (key.startsWith(prefix+"style-")) {
                    desktopStyle += generateStyle(value, key, prefix+"style-");
                }
            }
        }
        
        result.put("desktopStyle", desktopStyle);
        result.put("tabletStyle", tabletStyle);
        result.put("mobileStyle", mobileStyle);
        result.put("hoverDesktopStyle", hoverDesktopStyle);
        result.put("hoverTabletStyle", hoverTabletStyle);
        result.put("hoverMobileStyle", hoverMobileStyle);
        result.put("cssClass", cssClass);
        result.put("attr", attr);
        
        // save into cache
        styleCache.put(cacheKey, result);
        
        return result;
    }
    
    public static String generateStyle(String value, String key, String prefix) {
        if (key.equals(prefix + "custom")) {
            String[] values = value.split(";");
            String temp = "";
            for (String v : values) {
                if (!v.isEmpty()) {
                    if (!v.contains("!important")) {
                        v += " !important";
                    }
                    temp += v + ";";
                }
            }
            return temp;
        } else {
            return key.replace(prefix, "") + ":" + value + " !important;";
        }
    }
}
