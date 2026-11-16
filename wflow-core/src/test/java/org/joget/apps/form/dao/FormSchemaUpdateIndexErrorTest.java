package org.joget.apps.form.dao;

import java.sql.SQLSyntaxErrorException;
import java.util.Arrays;
import java.util.Collections;
import org.hibernate.tool.schema.spi.CommandAcceptanceException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1980: a form-table DDL error that only concerns an index must not count as a failed schema
 * update. MySQL rejects an index on a form field's TEXT column (error 1170) on every attempt, so
 * counting it marked the table and rebuilt its session factory once per retry interval for as
 * long as the table was used. A failed "add column" must still count, so it is retried.
 *
 * <p>The messages are the ones Hibernate 7.4 wraps each failed statement in, taken from a live run.</p>
 */
public class FormSchemaUpdateIndexErrorTest {

    private static CommandAcceptanceException ddlError(String ddl) {
        return new CommandAcceptanceException("Error executing DDL \"" + ddl + "\" via JDBC [BLOB/TEXT column 'c_name' used in key specification without a key length]",
                new SQLSyntaxErrorException("BLOB/TEXT column 'c_name' used in key specification without a key length", "42000", 1170));
    }

    private static final CommandAcceptanceException CREATE_INDEX =
            ddlError("create index idx_app_fd_j_crm_account_c_accountName on app_fd_j_crm_account (c_accountName)");
    private static final CommandAcceptanceException ADD_COLUMN =
            ddlError("alter table app_fd_j_crm_account add column c_newField longtext");

    @Test
    public void createIndexStatementIsAnIndexError() {
        assertTrue(FormDataDaoImpl.isIndexDdlError(CREATE_INDEX));
        assertTrue(FormDataDaoImpl.isIndexDdlError(ddlError("CREATE INDEX idx_a ON app_fd_a (c_a)")));
    }

    @Test
    public void otherStatementsAndExceptionsAreNotIndexErrors() {
        assertFalse(FormDataDaoImpl.isIndexDdlError(ADD_COLUMN));
        assertFalse(FormDataDaoImpl.isIndexDdlError(ddlError("create table app_fd_a (id varchar(255) not null, primary key (id))")));
        assertFalse(FormDataDaoImpl.isIndexDdlError(ddlError("create unique index uk_a on app_fd_a (c_a)")));
        assertFalse(FormDataDaoImpl.isIndexDdlError(new RuntimeException("Error executing DDL \"create index idx_a on app_fd_a (c_a)\"")));
        assertFalse(FormDataDaoImpl.isIndexDdlError(new CommandAcceptanceException(null)));
    }

    @Test
    public void indexOnlyErrorsDoNotCountAsAFailedSchemaUpdate() {
        FormDataDaoImpl dao = new FormDataDaoImpl();
        assertFalse(dao.logSchemaErrors(Collections.singletonList(CREATE_INDEX), "Error updating schema for [app_fd_j_crm_account]"));
        assertFalse(dao.logSchemaErrors(Arrays.asList(CREATE_INDEX, CREATE_INDEX), "Error updating schema for [app_fd_j_crm_account]"));
    }

    @Test
    public void anyNonIndexErrorStillCountsAsAFailedSchemaUpdate() {
        FormDataDaoImpl dao = new FormDataDaoImpl();
        assertTrue(dao.logSchemaErrors(Collections.singletonList(ADD_COLUMN), "Error updating schema for [app_fd_j_crm_account]"));
        assertTrue(dao.logSchemaErrors(Arrays.asList(CREATE_INDEX, ADD_COLUMN), "Error updating schema for [app_fd_j_crm_account]"));
    }

    @Test
    public void noErrorsIsNotAFailure() {
        FormDataDaoImpl dao = new FormDataDaoImpl();
        assertFalse(dao.logSchemaErrors(Collections.emptyList(), "Error updating schema for [app_fd_a]"));
        assertFalse(dao.logSchemaErrors(null, "Error updating schema for [app_fd_a]"));
    }
}
