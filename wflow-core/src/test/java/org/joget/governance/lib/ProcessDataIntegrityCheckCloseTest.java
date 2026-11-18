package org.joget.governance.lib;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.joget.governance.model.GovHealthCheckResult;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The process data integrity check must return its pooled connection even when closing a result
 * set fails (previously one shared try in the finally block skipped con.close()).
 */
public class ProcessDataIntegrityCheckCloseTest {

    @Test
    public void connectionClosedWhenResultSetCloseFails() throws Exception {
        DataSource ds = mock(DataSource.class);
        Connection con = mock(Connection.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        when(ds.getConnection()).thenReturn(con);
        when(con.prepareStatement(anyString())).thenReturn(ps);
        when(ps.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(false);
        doThrow(new SQLException("rs.close failure")).when(rs).close();

        new ProcessDataIntegrityCheck().checkOid(new GovHealthCheckResult(), ds);

        verify(ps, atLeastOnce()).close();
        verify(con).close();
    }

    @Test
    public void connectionClosedWhenQueryFails() throws Exception {
        DataSource ds = mock(DataSource.class);
        Connection con = mock(Connection.class);
        when(ds.getConnection()).thenReturn(con);
        when(con.prepareStatement(anyString())).thenThrow(new SQLException("prepare failure"));

        new ProcessDataIntegrityCheck().checkOid(new GovHealthCheckResult(), ds);

        verify(con).close();
    }
}
