package org.joget.commons.spring.model;

import java.lang.ref.WeakReference;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import javax.sql.DataSource;
import org.hibernate.HibernateException;
import org.hibernate.Session;
import org.hibernate.cfg.Environment;
import org.hibernate.engine.jdbc.connections.spi.ConnectionProvider;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.engine.spi.SessionImplementor;
import org.hibernate.resource.jdbc.internal.LogicalConnectionProvidedImpl;
import org.hibernate.resource.jdbc.spi.LogicalConnectionImplementor;
import org.joget.commons.util.LogUtil;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.orm.jpa.hibernate.SpringSessionContext;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Spring's session context, with a transaction's session kept connected while the transaction is
 * suspended and after it resumes.
 * <p>
 * Spring opens a transaction's session on a connection it supplies. When the transaction is
 * suspended for an inner one (PROPAGATION_REQUIRES_NEW), Spring disconnects that session, and on
 * resume only binds it to the thread again. A session on a supplied connection cannot fetch one by
 * itself, and still reports itself connected, so from the suspension on every statement through
 * it failed on a missing connection: lazy state of the outer transaction's objects read inside
 * the inner one, and everything the outer transaction did after it. Spring keeps the supplied
 * connection for the transaction all the while, so here the session is given it back as soon as
 * Spring has taken it away.
 * </p>
 */
public class ResumableSpringSessionContext extends SpringSessionContext {

    private final SessionFactoryImplementor sessionFactory;

    // The session this thread last looked at, so that the transaction's synchronizations are
    // only searched when the thread's session changes, not on every call.
    private final ThreadLocal<WeakReference<Session>> lastSession = new ThreadLocal<>();

    public ResumableSpringSessionContext(SessionFactoryImplementor sessionFactory) {
        super(sessionFactory);
        this.sessionFactory = sessionFactory;
    }

    @Override
    public Session currentSession() throws HibernateException {
        Session session = super.currentSession();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            WeakReference<Session> last = lastSession.get();
            if (last == null || last.get() != session) {
                if (session instanceof SessionImplementor && !isRegistered(session)) {
                    TransactionSynchronizationManager.registerSynchronization(
                            new KeepConnected((SessionImplementor) session, sessionFactory));
                }
                lastSession.set(new WeakReference<>(session));
            }
        }
        return session;
    }

    private static boolean isRegistered(Session session) {
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            if (synchronization instanceof KeepConnected && ((KeepConnected) synchronization).session == session) {
                return true;
            }
        }
        return false;
    }

    /** As Spring's own lookup, which is not accessible from here. */
    private static DataSource determineDataSource(SessionFactoryImplementor sessionFactory) {
        Map<String, Object> properties = sessionFactory.getProperties();
        if (properties != null && properties.get(Environment.JAKARTA_NON_JTA_DATASOURCE) instanceof DataSource) {
            return (DataSource) properties.get(Environment.JAKARTA_NON_JTA_DATASOURCE);
        }
        try {
            ConnectionProvider provider = sessionFactory.getServiceRegistry().getService(ConnectionProvider.class);
            return provider != null ? provider.unwrap(DataSource.class) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Registered with the transaction a session belongs to. Runs after Spring's own session and
     * connection synchronizations, which disconnect the session on suspend and bind the session
     * and the connection holder again on resume.
     */
    private static final class KeepConnected implements TransactionSynchronization {

        final SessionImplementor session;
        private final SessionFactoryImplementor sessionFactory;
        // the connection Spring supplied the session with, which Spring holds until the transaction ends
        private Connection supplied;

        KeepConnected(SessionImplementor session, SessionFactoryImplementor sessionFactory) {
            this.session = session;
            this.sessionFactory = sessionFactory;
            LogicalConnectionImplementor connection = session.getJdbcCoordinator().getLogicalConnection();
            if (connection instanceof LogicalConnectionProvidedImpl && connection.isOpen() && connection.isPhysicallyConnected()) {
                supplied = connection.getPhysicalConnection();
            }
        }

        @Override
        public int getOrder() {
            return DataSourceUtils.CONNECTION_SYNCHRONIZATION_ORDER + 100;
        }

        @Override
        public void suspend() {
            reconnect(false);
        }

        @Override
        public void resume() {
            reconnect(true);
        }

        /**
         * Gives the session its connection back if Spring took it away. Sessions that fetch their
         * own connection are left alone.
         * @param fetch true to ask Spring for the transaction's connection if the supplied one is
         * not usable any more; only valid while the transaction is the thread's current one
         */
        private void reconnect(boolean fetch) {
            try {
                if (!session.isOpen()) {
                    return;
                }
                LogicalConnectionImplementor connection = session.getJdbcCoordinator().getLogicalConnection();
                if (!(connection instanceof LogicalConnectionProvidedImpl) || !connection.isOpen() || connection.isPhysicallyConnected()) {
                    return;
                }
                Connection usable = supplied != null && !isClosed(supplied) ? supplied : null;
                if (usable == null && fetch) {
                    DataSource dataSource = determineDataSource(sessionFactory);
                    usable = dataSource != null ? DataSourceUtils.getConnection(dataSource) : null;
                    supplied = usable;
                }
                if (usable != null) {
                    connection.manualReconnect(usable);
                }
            } catch (RuntimeException e) {
                // the transaction then fails on its next statement through the session, as it did before
                LogUtil.error(ResumableSpringSessionContext.class.getName(), e, "Could not reconnect the session of a suspended transaction");
            }
        }

        private static boolean isClosed(Connection connection) {
            try {
                return connection.isClosed();
            } catch (SQLException e) {
                return true;
            }
        }
    }
}
