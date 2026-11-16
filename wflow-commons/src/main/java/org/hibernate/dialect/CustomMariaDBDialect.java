package org.hibernate.dialect;

import java.util.Locale;
import org.hibernate.boot.model.TypeContributions;
import org.hibernate.engine.jdbc.dialect.spi.DialectResolutionInfo;
import org.hibernate.service.ServiceRegistry;

public class CustomMariaDBDialect extends MariaDBDialect {
    // Joget's com.mysql.jdbc.Driver hands connections to the MariaDB driver, so this dialect also
    // serves MySQL servers. Every MariaDB-only feature MariaDBDialect turns on is gated here:
    // MySQL gets what MySQLDialect would give it, and MariaDB below 10.5, which has no
    // "ALTER TABLE IF EXISTS" or "INSERT ... RETURNING", gets what Hibernate 6.6 gave it.
    private final boolean mariaDbServer;

    public CustomMariaDBDialect(DialectResolutionInfo info) {
        super(info);
        String name = info.getDatabaseName();
        mariaDbServer = name != null && name.toLowerCase(Locale.ROOT).contains("mariadb");
    }

    @Override
    public boolean supportsIfExistsAfterAlterTable() {
        return mariaDbServer && getVersion().isSameOrAfter(10, 5) && super.supportsIfExistsAfterAlterTable();
    }

    @Override
    public boolean supportsIfExistsBeforeIndexName() {
        return mariaDbServer && super.supportsIfExistsBeforeIndexName();
    }

    @Override
    public boolean supportsIfExistsBeforeConstraintName() {
        return mariaDbServer && super.supportsIfExistsBeforeConstraintName();
    }

    @Override
    public boolean supportsInsertReturning() {
        return mariaDbServer && getVersion().isSameOrAfter(10, 5) && super.supportsInsertReturning();
    }

    @Override
    protected void registerColumnTypes(TypeContributions typeContributions, ServiceRegistry serviceRegistry) {
        super.registerColumnTypes(typeContributions, serviceRegistry);
        CustomMySQLDialect.registerColumnTypesCustom(this, typeContributions, serviceRegistry);
    }
}
