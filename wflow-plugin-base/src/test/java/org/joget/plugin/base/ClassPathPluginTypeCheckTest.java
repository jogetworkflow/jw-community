package org.joget.plugin.base;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Plugin class names reach the class path lookup from request URLs (/web/json/plugin/{name}/service),
 * so a class that is not a plugin must be neither initialized nor instantiated.
 */
public class ClassPathPluginTypeCheckTest {

    // set by NotAPlugin; kept here because reading a NotAPlugin field would itself initialize it
    static boolean notAPluginInitialized = false;
    static boolean notAPluginConstructed = false;

    public static class NotAPlugin {
        static {
            notAPluginInitialized = true;
        }

        public NotAPlugin() {
            notAPluginConstructed = true;
        }
    }

    @Test
    public void aClassThatIsNotAPluginIsNeitherInitializedNorInstantiated() {
        String name = ClassPathPluginTypeCheckTest.class.getName() + "$NotAPlugin";
        assertNull(PluginManager.instantiateClassPathPlugin(name, ClassPathPluginTypeCheckTest.class.getClassLoader()));
        assertFalse("static initializer must not run", notAPluginInitialized);
        assertFalse("constructor must not run", notAPluginConstructed);
        assertNull(PluginManager.instantiateClassPathPlugin("java.lang.Object", ClassPathPluginTypeCheckTest.class.getClassLoader()));
    }

    @Test
    public void aRealPluginIsInstantiated() {
        Plugin plugin = PluginManager.instantiateClassPathPlugin(SampleApplicationPlugin.class.getName(), ClassPathPluginTypeCheckTest.class.getClassLoader());
        assertNotNull(plugin);
        assertTrue(plugin instanceof SampleApplicationPlugin);
    }

    @Test
    public void aMissingClassGivesNull() {
        assertNull(PluginManager.instantiateClassPathPlugin("org.joget.NoSuchClass", ClassPathPluginTypeCheckTest.class.getClassLoader()));
    }
}
