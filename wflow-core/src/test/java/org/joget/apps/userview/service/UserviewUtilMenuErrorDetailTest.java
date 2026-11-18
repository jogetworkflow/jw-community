package org.joget.apps.userview.service;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A page (menu) render error shows its root cause only to the app's designers; everyone else gets
 * only the generic error page (null detail).
 */
public class UserviewUtilMenuErrorDetailTest {

    private static Throwable failure() {
        return new RuntimeException("wrapper", new NullPointerException("packageDef is null"));
    }

    @Test
    public void designerGetsRootCause() {
        assertEquals("java.lang.NullPointerException: packageDef is null", UserviewUtil.getMenuErrorDetail(failure(), true));
    }

    @Test
    public void othersGetNothing() {
        assertNull(UserviewUtil.getMenuErrorDetail(failure(), false));
    }

    @Test
    public void noRequestContextGetsNothing() {
        assertNull(UserviewUtil.getMenuErrorDetail(failure()));
    }
}
