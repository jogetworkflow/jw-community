package org.joget.apps.datalist.service;

import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.model.DatalistDefinition;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.workflow.security.EnhancedWorkflowUserManager;
import org.joget.directory.model.service.DirectoryManager;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.joget.workflow.util.WorkflowUtil;
import org.springframework.context.ApplicationContext;
import jakarta.servlet.http.HttpServletRequest;
import org.joget.apps.datalist.lib.StaleCacheDataListBinder;
import org.joget.apps.datalist.model.DataListBinder;
import org.joget.apps.datalist.model.DataListBinderDefault;
import org.joget.apps.datalist.model.DataListFilterQueryObject;
import org.joget.apps.datalist.model.DataListInboxBinder;
import org.joget.commons.util.LogUtil;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

public class DataListUtil {

    // removes spaces, tabs, CR & LF from a column; the characters are literals because char()/chr() differ between databases.
    // only ASCII whitespace is removed so that the SQL literals & the Java pattern match the same characters on any database
    // charset; other whitespace such as U+00A0 & U+3000 is kept
    private static final String IGNORE_WHITESPACE_PREFIX = "replace(replace(replace(replace(";
    private static final String IGNORE_WHITESPACE_SUFFIX = ", ' ', ''), '\t', ''), '\r', ''), '\n', '')";
    private static final Pattern IGNORE_WHITESPACE_PATTERN = Pattern.compile("[ \\t\\r\\n]");

    /**
     * Wraps a column in a filter condition so that the database ignores the same whitespace as {@link #removeWhitespace}.
     *
     * @param column the column name or expression
     * @return the column expression with spaces, tabs, carriage returns and line feeds removed
     */
    public static String ignoreWhitespaceColumn(String column) {
        return IGNORE_WHITESPACE_PREFIX + column + IGNORE_WHITESPACE_SUFFIX;
    }

    /**
     * Checks whether a filter condition compares the column with whitespace ignored, for binders that filter in memory
     * instead of running the condition on a database.
     *
     * @param query the filter condition
     * @param column the column name or expression
     * @return true if the condition contains the column wrapped by {@link #ignoreWhitespaceColumn}
     */
    public static boolean isIgnoreWhitespaceColumn(String query, String column) {
        return query != null && column != null && !column.isEmpty() && query.contains(ignoreWhitespaceColumn(column));
    }

    /**
     * Removes the same whitespace as {@link #ignoreWhitespaceColumn} removes on the database side.
     *
     * @param value the value
     * @return the value without spaces, tabs, carriage returns and line feeds, or null if the value is null
     */
    public static String removeWhitespace(String value) {
        return (value != null) ? IGNORE_WHITESPACE_PATTERN.matcher(value).replaceAll("") : null;
    }

    /**
     * Returns a hash as required for {@link StaleCacheDataListBinder} to be used as a unique identifier.
     *
     * <p>This implementation should be sufficient for most List Binders that only construct queries based on its
     * properties.
     *
     * @return a hash String
     */
    public static String getStaleCacheKey(AppDefinition appDef, DataListBinder binder, Object[] additionalParams) {
        String appId = "";
        if (appDef != null) {
            appId = appDef.getId();
        }

        DataListFilterQueryObject inboxFilter = null;
        if (binder instanceof DataListInboxBinder) {
            inboxFilter = ((DataListBinderDefault) binder).buildInboxCondition();
        }

        Object[] arr = new Object[]{appId, binder.getProperties(), inboxFilter, additionalParams};
        int hash = getHash(arr);
        return String.valueOf(hash);
    }

    /**
     * Returns a hash of an object that contains nested Arrays, Maps, and Iterables.
     *
     * <p>Note: This method uses Java's {@link Object#hashCode} implementation. Therefore, in order for an object to be
     * properly and accurately hashed, they should have a concrete implementation of the {@code hashCode()} method.
     *
     * @param o the object that contains supported nested types
     * @return a hash code of the object
     */
    public static int getHash(Object o) {
        return getHashInternal(o, null);
    }

    private static int getHashInternal(Object o, Set<Object> visited) {
        int hash = 1;
        if (o == null) {
            return 0;
        }

        // check if o is visited to prevent cyclic references
        if (visited == null) {
            visited = new HashSet<>();
        }
        if (visited.contains(o)) {
            // return the object's native hashcode to denote it is found cyclically
            return o.hashCode();
        }
        visited.add(o);

        // use prime multiplication for better hash code distribution
        if (o.getClass().isArray()) {
            Class<?> componentType = o.getClass().getComponentType();
            if (componentType.isPrimitive()) {
                // Handle primitive arrays
                if (o instanceof int[]) {
                    for (int i : (int[]) o) {
                        hash = 31 * hash + Integer.hashCode(i);
                    }
                } else if (o instanceof long[]) {
                    for (long l : (long[]) o) {
                        hash = 31 * hash + Long.hashCode(l);
                    }
                } else if (o instanceof double[]) {
                    for (double d : (double[]) o) {
                        hash = 31 * hash + Double.hashCode(d);
                    }
                } else if (o instanceof char[]) {
                    for (char c : (char[]) o) {
                        hash = 31 * hash + Character.hashCode(c);
                    }
                } else if (o instanceof boolean[]) {
                    for (boolean b : (boolean[]) o) {
                        hash = 31 * hash + Boolean.hashCode(b);
                    }
                } else if (o instanceof byte[]) {
                    for (byte b : (byte[]) o) {
                        hash = 31 * hash + Byte.hashCode(b);
                    }
                } else if (o instanceof short[]) {
                    for (short s : (short[]) o) {
                        hash = 31 * hash + Short.hashCode(s);
                    }
                } else if (o instanceof float[]) {
                    for (float f : (float[]) o) {
                        hash = 31 * hash + Float.hashCode(f);
                    }
                }
            } else {
                // Handle object arrays
                for (Object arrObj : (Object[]) o) {
                    hash = 31 * hash + getHashInternal(arrObj, visited);
                }
            }
        } else if (o instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) {
                hash = 31 * hash + (31 * getHashInternal(e.getKey(), visited) + getHashInternal(e.getValue(), visited));
            }
        } else if (o instanceof Iterable) {
            for (Object iterObj : (Iterable<?>) o) {
                hash = 31 * hash + getHashInternal(iterObj, visited);
            }
        } else {
            hash = o.hashCode();
        }
        return hash;
    }

    /**
     * Ensures that the JSON's ID is equal to the definition's ID.
     *
     * <p>If not equal, updates the JSON with the definition's ID.
     *
     * @param definition the object to validate
     */
    public static void validateDefinitionIdWithJson(DatalistDefinition definition) {
        Objects.requireNonNull(definition, "DatalistDefinition cannot be null");
        Objects.requireNonNull(definition.getJson(), "DatalistDefinition JSON cannot be null");

        JSONObject jsonObject = new JSONObject(definition.getJson());
        jsonObject.put("id", definition.getId());

        definition.setJson(jsonObject.toString());
    }

    /**
     * Returns the message shown in a list when its binder fails to retrieve the rows. The
     * underlying error (often a database message) is shown only to users who can design the
     * current app, e.g. in the builder preview; everyone else gets the generic message, and the
     * detail stays in the server log.
     *
     * @param error the binder failure
     * @param genericMessage the message for users who cannot design the current app
     * @return the message to show
     */
    public static String getBinderErrorMessage(Throwable error, String genericMessage) {
        return getBinderErrorMessage(error, genericMessage, canCurrentUserViewErrorDetail());
    }

    static String getBinderErrorMessage(Throwable error, String genericMessage, boolean showDetail) {
        if (showDetail && error != null) {
            Throwable cause = error;
            while (cause.getCause() != null && cause.getCause() != cause) {
                cause = cause.getCause();
            }
            String message = cause.getMessage();
            return (message != null && !message.trim().isEmpty()) ? message : cause.getClass().getName();
        }
        return genericMessage;
    }

    /**
     * Whether the current user can design the current app, and so may see the detail of an
     * error (e.g. a database message) when a list or page fails to render: a real system
     * administrator, a user holding ROLE_ADMIN in the directory (who can design every app, also
     * on deployments with a separate ROLE_SYSADMIN), or the creator / a delegated designer of this
     * specific app.
     *
     * The request's ROLE_ADMIN is not trusted here, because a designer of any one app is granted
     * it per request (and the session memo of AppUtil.isAppEditableByCurrentUser can keep such a
     * decision); the roles are read from the directory instead. No session is created: without
     * an existing session or a logged-in user the answer is false.
     * @return
     */
    public static boolean canCurrentUserViewErrorDetail() {
        try {
            AppDefinition appDef = AppUtil.getCurrentAppDefinition();
            HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
            if (appDef == null || request == null || request.getSession(false) == null) {
                return false;
            }
            ApplicationContext ac = AppUtil.getApplicationContext();
            WorkflowUserManager workflowUserManager = (WorkflowUserManager) ac.getBean("workflowUserManager");
            String username = workflowUserManager.getCurrentUsername();
            if (username == null || username.isEmpty() || WorkflowUserManager.ROLE_ANONYMOUS.equals(username)) {
                return false;
            }
            DirectoryManager directoryManager = (DirectoryManager) ac.getBean("directoryManager");
            return EnhancedWorkflowUserManager.isRealSystemAdminOrDirectoryAdmin(workflowUserManager, directoryManager)
                    || EnhancedWorkflowUserManager.isDelegatedDesignerOrCreator(appDef, username, directoryManager);
        } catch (Exception e) {
            LogUtil.debug(DataListUtil.class.getName(), "Unable to check app designer access: " + e.getMessage());
            return false;
        }
    }
}
