package org.joget.plugin.base;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The per-profile plugin cache must not be reachable from a PluginManager subclass outside this
 * package (e.g. a tenant plugin), or it could insert unwoven plugin objects that platform code then
 * invokes directly.
 */
public class TestPluginManagerCacheAccess {

    @Test
    public void testGetCacheIsPackagePrivate() throws Exception {
        Method getCache = PluginManager.class.getDeclaredMethod("getCache");
        int mod = getCache.getModifiers();
        assertTrue(Modifier.isStatic(mod));
        assertFalse(Modifier.isPublic(mod), "getCache() must not be public");
        assertFalse(Modifier.isProtected(mod), "getCache() must not be protected");
        assertFalse(Modifier.isPrivate(mod));
    }
}
