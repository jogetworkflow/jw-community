package org.joget.commons.util;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * Returns the SecurityManager that platform permission checks (e.g. {@link HostPermission}) must
 * run against.
 *
 * <p>Up to Java 21 this is simply {@link System#getSecurityManager()}. From Java 24 the JDK can no
 * longer install a SecurityManager, so the multi-tenant policy is held by the security bridge that
 * {@code wflow-security-agent.jar} injects into the bootstrap class path, and this falls back to
 * it. The bridge is resolved through the bootstrap class loader only, so a class of the same name
 * shipped in a webapp jar or plugin bundle is never picked up.
 *
 * <p>Deliberately a getter rather than a {@code check(..)} helper: callers invoke
 * {@code checkPermission} themselves, so no frame of this class is on the stack while the policy
 * inspects who the caller is.
 */
public final class SecurityManagerLocator {

    public static final String BRIDGE_CLASS_NAME = "org.joget.security.bridge.JogetSecurityBridge";

    // Resolved once: the bridge can only be injected by a -javaagent before main() runs, so it is
    // either present by the time this class initializes or never.
    private static final MethodHandle BRIDGE_SECURITY_MANAGER_GETTER = findBridgeGetter();
    private static final MethodHandle BRIDGE_FAIL_CLOSED = findBridgeFailClosed();

    private SecurityManagerLocator() {
    }

    /**
     * Whether the Java 24+ security agent has failed closed: a hook required for tenant isolation was
     * lost after startup. Callers that gate tenant-affecting work (e.g. activating a plugin bundle)
     * must refuse when this is true. Always false when the JDK's own SecurityManager dispatches the
     * policy (Java 17-23) or no agent is present.
     */
    public static boolean isSecurityDispatchFailClosed() {
        if (BRIDGE_FAIL_CLOSED == null) {
            return false;
        }
        try {
            return (boolean) BRIDGE_FAIL_CLOSED.invokeExact();
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    public static SecurityManager current() {
        SecurityManager sm = System.getSecurityManager();
        if (sm != null || BRIDGE_SECURITY_MANAGER_GETTER == null) {
            return sm;
        }
        try {
            return (SecurityManager) BRIDGE_SECURITY_MANAGER_GETTER.invokeExact();
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    private static MethodHandle findBridgeFailClosed() {
        try {
            Class<?> bridge = Class.forName(BRIDGE_CLASS_NAME, true, null);
            return MethodHandles.publicLookup().findStatic(bridge, "isFailClosed",
                    MethodType.methodType(boolean.class));
        } catch (ClassNotFoundException e) {
            return null;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Incompatible " + BRIDGE_CLASS_NAME + " on the bootstrap class path", e);
        }
    }

    private static MethodHandle findBridgeGetter() {
        Class<?> bridge;
        try {
            bridge = Class.forName(BRIDGE_CLASS_NAME, true, null);
        } catch (ClassNotFoundException e) {
            return null;
        }
        try {
            return MethodHandles.publicLookup().findStatic(bridge, "securityManager",
                    MethodType.methodType(SecurityManager.class));
        } catch (ReflectiveOperationException e) {
            // A bridge is present but unusable (agent/webapp version mismatch). Failing here is
            // deliberate: falling back to "no SecurityManager" would silently skip every check.
            throw new IllegalStateException("Incompatible " + BRIDGE_CLASS_NAME + " on the bootstrap class path", e);
        }
    }
}
