package org.joget.apps.form.service;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Ids that resolve to the same upload folder as another id ("victim/" and "victim", "a//b" and "a/b",
 * and on Windows "victim." or "victim ") are detected, so a grid binder can refuse to give a new row
 * one; ordinary and nested ids are not flagged.
 */
public class FileUtilPrimaryKeyAliasTest {

    @Test
    public void aliasingIdsAreDetected() {
        for (String id : new String[]{"victim/", "/victim", "a//b", "victim.", "victim ", " victim", "INV/2026/0001/", "a/ /b", "a\\\\b",
                "victimRow%2F", "victi%6DRow", "victimRow%252F", "cafe\u0301"}) {
            assertTrue(id, FileUtil.isAliasingPrimaryKey(id));
        }
    }

    @Test
    public void ordinaryIdsAreNotFlagged() {
        for (String id : new String[]{"0b2c3d4e-1111-2222-3333-444455556666", "INV/2026/0001", "a.b", "file name", "v1.2-final", "", null}) {
            assertFalse(String.valueOf(id), FileUtil.isAliasingPrimaryKey(id));
        }
    }
}
