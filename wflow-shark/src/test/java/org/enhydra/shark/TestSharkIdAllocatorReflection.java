package org.enhydra.shark;

import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * The private Shark/DODS id-allocator members {@link SharkIdAllocatorReflection} opens once for the
 * id-allocator advice. Pinned here so a Shark change that renames or retypes one fails the build
 * rather than a workflow call at runtime ("couldn't allocate an Id").
 */
public class TestSharkIdAllocatorReflection {

    @Test
    public void testHandlesResolveOnceAndStayAccessible() throws Exception {
        SharkIdAllocatorReflection.init();
        Object handles = handlesSlot();
        Assertions.assertNotNull(handles, "init() must publish the handles");
        SharkIdAllocatorReflection.init();
        Assertions.assertSame(handles, handlesSlot(), "handles must be resolved once and reused, not looked up per allocation");

        Map<String, AccessibleObject> members = members(handles);
        Assertions.assertEquals(8, members.size());
        for (Map.Entry<String, AccessibleObject> e : members.entrySet()) {
            Assertions.assertNotNull(e.getValue(), e.getKey());
            Assertions.assertTrue(isAccessible(e.getValue()), e.getKey() + " must already be accessible");
        }
    }

    @Test
    public void testHandlesMatchSharkSignatures() throws Exception {
        SharkIdAllocatorReflection.init();
        Map<String, AccessibleObject> members = members(handlesSlot());

        for (String name : new String[]{"counterMax", "counterCurrent", "counterNext"}) {
            Field f = (Field) members.get(name);
            Assertions.assertEquals("org.enhydra.shark.utilities.dods.DODSUtilities", f.getDeclaringClass().getName());
            Assertions.assertTrue(Map.class.isAssignableFrom(f.getType()), name + " must be a Map");
            Assertions.assertTrue(Modifier.isStatic(f.getModifiers()), name + " must be static");
        }
        for (String name : new String[]{"allocNext", "allocMax"}) {
            Field f = (Field) members.get(name);
            Assertions.assertEquals("com.lutris.appserver.server.sql.standard.StandardObjectIdAllocator", f.getDeclaringClass().getName());
            Assertions.assertTrue(Map.class.isAssignableFrom(f.getType()), name + " must be a Map");
        }
        Assertions.assertEquals(String.class, ((Field) members.get("allocOidMinValue")).getType());
        for (String name : new String[]{"allocUpdateCache", "dodsUpdateCaches"}) {
            Assertions.assertArrayEquals(new Class[]{String.class}, ((Method) members.get(name)).getParameterTypes(), name);
        }
    }

    private static Object handlesSlot() throws Exception {
        Field slot = SharkIdAllocatorReflection.class.getDeclaredField("handles");
        slot.setAccessible(true);
        return slot.get(null);
    }

    private static Map<String, AccessibleObject> members(Object handles) throws Exception {
        Map<String, AccessibleObject> members = new HashMap<String, AccessibleObject>();
        for (Field f : handles.getClass().getDeclaredFields()) {
            if (AccessibleObject.class.isAssignableFrom(f.getType())) {
                f.setAccessible(true);
                members.put(f.getName(), (AccessibleObject) f.get(handles));
            }
        }
        return members;
    }

    @SuppressWarnings("deprecation")
    private static boolean isAccessible(AccessibleObject member) {
        return member.isAccessible();
    }
}
