package org.joget.apps.datalist.service;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * A failing list binder's root-cause message (often a database error naming hosts, users or
 * tables) is only shown to users who can design the app; everyone else gets the generic message.
 */
public class DataListUtilBinderErrorMessageTest {

    private static final String GENERIC = "Error generating the List";
    private static final String DETAIL = "Access denied for user 'user'@'db.internal' (using password: YES)";

    private static Throwable binderFailure() {
        return new RuntimeException(new RuntimeException("wrapper", new SQLException(DETAIL)));
    }

    @Test
    public void nonDesignerGetsGenericMessage() {
        assertEquals(GENERIC, DataListUtil.getBinderErrorMessage(binderFailure(), GENERIC, false));
    }

    @Test
    public void designerGetsRootCause() {
        assertEquals(DETAIL, DataListUtil.getBinderErrorMessage(binderFailure(), GENERIC, true));
    }

    @Test
    public void noRequestContextMeansNoDetail() {
        // outside a request (no current app / user) the detail is never shown
        assertFalse(DataListUtil.canCurrentUserViewErrorDetail());
        assertEquals(GENERIC, DataListUtil.getBinderErrorMessage(binderFailure(), GENERIC));
    }
}
