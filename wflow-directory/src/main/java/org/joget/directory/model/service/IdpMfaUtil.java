package org.joget.directory.model.service;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.lang.StringEscapeUtils;
import org.joget.commons.util.LogUtil;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.savedrequest.SavedRequest;
import org.springframework.util.ClassUtils;

public class IdpMfaUtil {

    /**
     * Request attribute that marks a login which gives the user a session but is not the login form, such as a
     * password change or a confirmed session. Only server code can set it, so a client cannot fake it.
     */
    public static final String REQUEST_ATTRIBUTE_SESSION_LOGIN = IdpMfaUtil.class.getName() + ".SESSION_LOGIN";

    /**
     * Marks the request as a login that gives the user a session, so the forced MFA setup applies to it too.
     * Call it before authenticating, and only for a user who is not logged in yet.
     *
     * @param request the current request; ignored if null
     */
    public static void markSessionLogin(HttpServletRequest request) {
        if (request != null) {
            request.setAttribute(REQUEST_ATTRIBUTE_SESSION_LOGIN, Boolean.TRUE);
        }
    }

    /**
     * Checks if the request was marked with {@link #markSessionLogin(HttpServletRequest)}.
     *
     * @param request the current request; may be null
     * @return true if the request was marked
     */
    public static boolean isSessionLogin(HttpServletRequest request) {
        return request != null && Boolean.TRUE.equals(request.getAttribute(REQUEST_ATTRIBUTE_SESSION_LOGIN));
    }

    /**
     * Gets the callback URL of the IdP plugin. The callback URL has a fixed syntax and this method should be used to
     * obtain it.
     *
     * @param request    the request made to obtain the callback
     * @param pluginUuid the UUID string to identify the plugin
     * @return a string representing the callback URL
     */
    public static String getIdpCallbackUrl(HttpServletRequest request, String pluginUuid) {
        String callbackUrl = request.getScheme() + "://" + request.getServerName();
        if (request.getServerPort() != 80 && request.getServerPort() != 443) {
            callbackUrl += ":" + request.getServerPort();
        }
        callbackUrl += request.getContextPath() + "/web/idp/callback/" + pluginUuid;
        return callbackUrl;
    }

    /**
     * Gets the redirect URL from {@link HttpServletRequest} and {@link HttpServletResponse} objects.
     *
     * @param request  the request to obtain the redirect URL
     * @param response the response to obtain the redirect URL
     * @return the redirect URL
     */
    public static String getRedirectUrl(HttpServletRequest request, HttpServletResponse response) {
        String savedUrl;
        SavedRequest savedRequest = new HttpSessionRequestCache().getRequest(request, response);
        if (savedRequest != null) {
            savedUrl = savedRequest.getRedirectUrl();
        } else {
            savedUrl = request.getContextPath();
        }

        if (savedUrl.contains("/web/ulogin") || savedUrl.contains("/web/embed/ulogin")) {
            String url = request.getContextPath() + "/web/";

            if (savedUrl.contains("/web/ulogin")) {
                savedUrl = savedUrl.substring(savedUrl.indexOf("/web/ulogin"));
                savedUrl = savedUrl.replace("/web/ulogin/", "");
            } else {
                savedUrl = savedUrl.substring(savedUrl.indexOf("/web/embed/ulogin"));
                savedUrl = savedUrl.replace("/web/embed/ulogin/", "");
                url += "embed/";
            }
            url += "ulogin/";

            String[] urlKey = savedUrl.split("/");
            String appId = urlKey[0];
            String userviewId = urlKey[1];
            String key = null;
            String menuId = null;
            if (urlKey.length > 2) {
                key = urlKey[2];

                if (urlKey.length > 3) {
                    menuId = urlKey[3];
                }
            }

            url += StringEscapeUtils.escapeHtml(appId) + "/" + StringEscapeUtils.escapeHtml(userviewId) + "/";
            if (key != null) {
                url += StringEscapeUtils.escapeHtml(key);
            }
            if (menuId != null) {
                url += "/" + StringEscapeUtils.escapeHtml(menuId);
            }
            return url;
        }
        return savedUrl;
    }

    /**
     * Get the IdentityProviderManager bean registered in Spring
     *
     * @return a IdentityProviderManager Spring bean
     */
    public static IdentityProviderManager getIdpManager() {
        try {
            return (IdentityProviderManager) DirectoryUtil.getApplicationContext().getBean("identityProviderManager");
        } catch (NoSuchBeanDefinitionException e) {
            LogUtil.debug(IdpMfaUtil.class.getName(), e.getMessage());
            return null;
        }
    }

    /**
     * Get the MfaManager bean registered in Spring
     *
     * @return a MfaManager Spring bean
     */
    public static MfaManager getMfaManager() {
        try {
            return (MfaManager) DirectoryUtil.getApplicationContext().getBean("mfaManager");
        } catch (NoSuchBeanDefinitionException e) {
            LogUtil.debug(IdpMfaUtil.class.getName(), e.getMessage());
            return null;
        }
    }

    /**
     * Get the class name of the plugin.<br>
     * This method is introduced due to Joget multi-tenancy, which uses Aspect and messes with the class name.
     *
     * @param o the object to get the class name
     * @return the actual class name of the object
     */
    public static String getClassName(Object o) {
        return ClassUtils.getUserClass(o).getName();
    }
}
