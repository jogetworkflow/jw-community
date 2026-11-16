package org.joget.security.bridge;

/**
 * Impostor of the security bridge that wflow-security-agent.jar injects into the bootstrap class
 * path. It sits on the ordinary test classpath, where plugin or webapp code could also place a
 * class of this name; {@code SecurityManagerLocator} must never pick it up.
 */
public final class JogetSecurityBridge {

    public static final SecurityManager IMPOSTOR = new SecurityManager() {
    };

    private JogetSecurityBridge() {
    }

    public static SecurityManager securityManager() {
        return IMPOSTOR;
    }
}
