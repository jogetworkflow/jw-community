package org.joget.apps.form.service;

import java.io.File;
import java.net.URLDecoder;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Archive entries extracted during app and data import must stay inside their target directory, also
 * when the entry name only becomes a traversal after URL decoding.
 */
public class FileUtilInsideDirectoryTest {

    @Test
    public void entriesInsideTheDirectoryAreAccepted() throws Exception {
        File dir = Files.createTempDirectory("inside").toFile();
        try {
            assertTrue(FileUtil.isInsideDirectory(dir, new File(dir, "a.txt")));
            assertTrue(FileUtil.isInsideDirectory(dir, new File(dir, "sub/b.txt")));
            assertTrue(FileUtil.isInsideDirectory(dir, new File(dir, "sub/../c.txt")));
        } finally {
            dir.delete();
        }
    }

    @Test
    public void traversalOutOfTheDirectoryIsRejected() throws Exception {
        File dir = Files.createTempDirectory("inside").toFile();
        try {
            assertFalse(FileUtil.isInsideDirectory(dir, new File(dir, "../escape.txt")));
            assertFalse(FileUtil.isInsideDirectory(dir, new File(dir, URLDecoder.decode("%2e%2e%2fescape.txt", "UTF-8"))));
            assertFalse(FileUtil.isInsideDirectory(dir, new File(dir.getPath() + "-sibling", "x.txt")));
            assertFalse(FileUtil.isInsideDirectory(dir, dir));
        } finally {
            dir.delete();
        }
    }
}
