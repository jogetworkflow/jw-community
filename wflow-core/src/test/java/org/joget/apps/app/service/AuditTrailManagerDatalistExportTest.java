package org.joget.apps.app.service;

import org.joget.apps.app.model.AuditTrail;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Datalist exports recorded by a list (List Builder, Export, audit trail) are stored in the audit
 * trail table, not only passed to audit trail plugins.
 */
public class AuditTrailManagerDatalistExportTest {

    private static AuditTrail trail(String clazz, String method) {
        AuditTrail auditTrail = new AuditTrail();
        auditTrail.setClazz(clazz);
        auditTrail.setMethod(method);
        return auditTrail;
    }

    @Test
    public void datalistExportIsStored() {
        AuditTrailManagerImpl manager = new AuditTrailManagerImpl();
        assertTrue(manager.dbLog(trail("org.joget.apps.datalist.table.DataListTableTemplate", "export")));
        assertFalse(manager.dbLog(trail("org.joget.apps.datalist.table.DataListTableTemplate", "render")), "only exports");
        assertFalse(manager.dbLog(trail("org.joget.plugin.example.Tool", "export")), "not other classes");
        assertTrue(manager.dbLog(trail("org.joget.apps.app.service.AppServiceImpl", "anything")), "unchanged");
    }
}
