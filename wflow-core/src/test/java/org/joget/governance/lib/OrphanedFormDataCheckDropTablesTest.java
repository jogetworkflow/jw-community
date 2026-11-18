package org.joget.governance.lib;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashSet;
import java.util.Set;
import javax.sql.DataSource;
import org.joget.apps.form.dao.FormDataDao;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The orphaned form data "fix it" action must always return its pooled connection, including when
 * creating the statement fails (previously an NPE in the finally block skipped con.close()).
 */
public class OrphanedFormDataCheckDropTablesTest {

    private static Set<String> tables(String... names) {
        Set<String> s = new LinkedHashSet<>();
        for (String n : names) {
            s.add(n);
        }
        return s;
    }

    @Test
    public void connectionClosedWhenCreateStatementFails() throws Exception {
        DataSource ds = mock(DataSource.class);
        Connection con = mock(Connection.class);
        when(ds.getConnection()).thenReturn(con);
        when(con.createStatement()).thenThrow(new SQLException("createStatement failure"));

        try {
            new OrphanedFormDataCheck().dropTables(ds, mock(FormDataDao.class), tables("orphan"));
            fail("expected the SQLException to propagate");
        } catch (SQLException expected) {
            // the action reports this as a failure
        }
        verify(con).close();
    }

    @Test
    public void dropsTablesAndClosesResources() throws Exception {
        DataSource ds = mock(DataSource.class);
        Connection con = mock(Connection.class);
        Statement st = mock(Statement.class);
        FormDataDao dao = mock(FormDataDao.class);
        when(ds.getConnection()).thenReturn(con);
        when(con.createStatement()).thenReturn(st);

        assertTrue(new OrphanedFormDataCheck().dropTables(ds, dao, tables("a", "b")));
        verify(st).execute("DROP TABLE app_fd_a");
        verify(st).execute("DROP TABLE app_fd_b");
        verify(dao).clearFormTableCache("a");
        verify(dao).clearFormTableCache("b");
        verify(st).close();
        verify(con).close();
    }

    @Test
    public void failedDropReportedAndResourcesClosed() throws Exception {
        DataSource ds = mock(DataSource.class);
        Connection con = mock(Connection.class);
        Statement st = mock(Statement.class);
        when(ds.getConnection()).thenReturn(con);
        when(con.createStatement()).thenReturn(st);
        doThrow(new SQLException("drop failure")).when(st).execute(anyString());

        assertFalse(new OrphanedFormDataCheck().dropTables(ds, mock(FormDataDao.class), tables("a")));
        verify(st).close();
        verify(con).close();
    }
}
