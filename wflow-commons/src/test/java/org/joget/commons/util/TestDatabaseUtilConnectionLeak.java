package org.joget.commons.util;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression coverage for issue #2280's collateral finding: {@code
 * DatabaseUtil.checkAndFixMySqlDbCollation(Connection)} used to leak its connection --
 * {@code DynamicDataSource.getConnection()} passes it {@code super.getConnection()} and keeps no
 * other reference, and the original method body never closed it.
 *
 * Uses a {@link java.lang.reflect.Proxy}-based fake {@link Connection} whose {@code
 * createStatement()} throws, to prove {@code close()} still fires even when the internal check
 * fails partway through -- exactly the path a real DB hiccup (auth failure, connection drop
 * mid-query) would take.
 */
public class TestDatabaseUtilConnectionLeak {

    private Connection fakeConnectionThatThrowsOnCreateStatement(AtomicBoolean closed) {
        InvocationHandler handler = (proxy, method, args) -> {
            switch (method.getName()) {
                case "createStatement":
                    throw new SQLException("simulated: connection unusable");
                case "close":
                    closed.set(true);
                    return null;
                case "isClosed":
                    return closed.get();
                case "toString":
                    return "FakeConnection";
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == args[0];
                default:
                    return defaultReturnValue(method);
            }
        };
        return (Connection) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{Connection.class}, handler);
    }

    private static Object defaultReturnValue(Method method) {
        Class<?> rt = method.getReturnType();
        if (rt == boolean.class) {
            return false;
        }
        return null;
    }

    /**
     * Load-bearing: on the pre-fix method (no try/finally around the internal check), this
     * connection is never closed because createStatement() throws before any code path that would
     * close it is reached. Passes only when checkAndFixMySqlDbCollation(Connection) itself
     * unconditionally closes the connection it was given.
     */
    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testConnectionClosedEvenWhenCollationCheckThrows() {
        AtomicBoolean closed = new AtomicBoolean(false);
        Connection fake = fakeConnectionThatThrowsOnCreateStatement(closed);

        // checkAndFixMySqlDbCollation swallows internal exceptions (logs and returns) -- it must
        // not propagate the simulated failure, but it must still close the connection.
        DatabaseUtil.checkAndFixMySqlDbCollation(fake);

        assertTrue(closed.get(), "checkAndFixMySqlDbCollation must close the connection it was given even when "
                + "the internal collation check throws");
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testNullConnectionDoesNotThrow() {
        // Defensive: a null connection (e.g. a getConnection() call that itself returned null)
        // must not NPE inside the finally-close path.
        DatabaseUtil.checkAndFixMySqlDbCollation(null);
    }

    /**
     * {@code wflow.collationChecking} is a
     * pre-existing, documented escape hatch ("provide option to disable the checking from
     * JAVA_OPTS") that short-circuits with an early {@code return} BEFORE the connection is ever
     * touched. The connection-leak fix must close the connection on every path, including this
     * one -- an implementation that puts the "checking disabled" early-return outside its own
     * try/finally (rather than inside it, as checkAndFixMySqlDbCollation
     * does) reintroduces the exact leak this fix exists to close, specifically for any
     * deployment that sets this property, which is a real, likely-used production configuration
     * lever, not a hypothetical edge case.
     */
    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testConnectionClosedEvenWhenCollationCheckingDisabled() {
        String previous = System.getProperty(DatabaseUtil.COLLATION_CHECKING);
        try {
            System.setProperty(DatabaseUtil.COLLATION_CHECKING, "false");
            AtomicBoolean closed = new AtomicBoolean(false);
            Connection fake = fakeConnectionThatThrowsOnCreateStatement(closed);

            DatabaseUtil.checkAndFixMySqlDbCollation(fake);

            assertTrue(closed.get(),
                    "checkAndFixMySqlDbCollation must close the connection it was given even when "
                    + "wflow.collationChecking=false short-circuits the whole check via an early return");
        } finally {
            if (previous == null) {
                System.clearProperty(DatabaseUtil.COLLATION_CHECKING);
            } else {
                System.setProperty(DatabaseUtil.COLLATION_CHECKING, previous);
            }
        }
    }
}
