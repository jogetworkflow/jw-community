package org.joget.logs;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.websocket.HandshakeResponse;
import jakarta.websocket.server.HandshakeRequest;
import jakarta.websocket.server.ServerEndpointConfig;
import org.apache.commons.lang3.reflect.FieldUtils;
import org.joget.commons.util.DynamicDataSourceManager;
import org.joget.commons.util.HostManager;
import org.joget.commons.util.LogUtil;

public class ServletAwareConfigurator extends ServerEndpointConfig.Configurator {

    /** User property holding the tenant profile the handshake resolved (null on a single-tenant install). */
    public static final String HANDSHAKE_PROFILE = ServletAwareConfigurator.class.getName() + ".profile";

    @Override
    public void modifyHandshake(ServerEndpointConfig config, HandshakeRequest request, HandshakeResponse response) {
        HttpServletRequest httpservletRequest = getField(request, HttpServletRequest.class);
        String hostname = (httpservletRequest != null) ? httpservletRequest.getServerName() : null;
        HostManager.setCurrentProfile(null);
        HostManager.setCurrentHost(hostname);
        DynamicDataSourceManager.getCurrentProfile();

        // the endpoint's callbacks run without the HTTP request, so they read the tenant and user from here
        // only when resolved: the container's user property map may refuse a null value
        String profile = HostManager.getCurrentProfile();
        if (profile != null) {
            config.getUserProperties().put(HANDSHAKE_PROFILE, profile);
        }
        Object httpSession = request.getHttpSession();
        if (httpSession != null) {
            config.getUserProperties().put(HttpSession.class.getName(), httpSession);
        }
    }

    private static < I, F > F getField(I instance, Class < F > fieldType) {
        F field = null;
        try {
            // for tomcat (org.apache.tomcat.websocket.server.WsHandshakeRequest) and websphere
            field = (F)FieldUtils.readField(instance, "request", true);
        } catch (Exception e) {
            LogUtil.debug(ServletAwareConfigurator.class.getName(), "Cannot get request from " + instance);
        }
        if (field == null) {
            try {
                // for jboss (io.undertow.websockets.jsr.handshake.ExchangeHandshakeRequest)
                Object exchange = FieldUtils.readField(instance, "exchange", true);
                if (exchange != null) {
                    field = (F)FieldUtils.readField(exchange, "request", true);
                }
            } catch (Exception e) {
                LogUtil.debug(ServletAwareConfigurator.class.getName(), "Cannot get request from " + instance);
            }            
        }
        
        return field;
    }
}
