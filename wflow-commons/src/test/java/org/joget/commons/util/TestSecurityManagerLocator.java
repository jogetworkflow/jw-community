package org.joget.commons.util;

import org.joget.security.bridge.JogetSecurityBridge;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public class TestSecurityManagerLocator {

    @Test
    public void testFallsBackToSystemSecurityManagerWithoutAgentBridge() {
        Assertions.assertSame(System.getSecurityManager(), SecurityManagerLocator.current());
    }

    @Test
    public void testIgnoresBridgeClassNotDefinedByBootstrapLoader() throws Exception {
        Class<?> impostor = Class.forName(SecurityManagerLocator.BRIDGE_CLASS_NAME);
        Assertions.assertNotNull(impostor.getClassLoader(),
                "precondition: the impostor must be visible from the ordinary classpath");
        Assertions.assertNotSame(JogetSecurityBridge.IMPOSTOR, SecurityManagerLocator.current());
    }
}
