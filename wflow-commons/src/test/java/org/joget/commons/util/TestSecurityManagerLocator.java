package org.joget.commons.util;

import org.joget.security.bridge.JogetSecurityBridge;
import org.junit.Assert;
import org.junit.Test;

public class TestSecurityManagerLocator {

    @Test
    public void testFallsBackToSystemSecurityManagerWithoutAgentBridge() {
        Assert.assertSame(System.getSecurityManager(), SecurityManagerLocator.current());
    }

    @Test
    public void testIgnoresBridgeClassNotDefinedByBootstrapLoader() throws Exception {
        Class<?> impostor = Class.forName(SecurityManagerLocator.BRIDGE_CLASS_NAME);
        Assert.assertNotNull("precondition: the impostor must be visible from the ordinary classpath",
                impostor.getClassLoader());
        Assert.assertNotSame(JogetSecurityBridge.IMPOSTOR, SecurityManagerLocator.current());
    }
}
