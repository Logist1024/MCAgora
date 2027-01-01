package dev.mcagora.backup;

import dev.mcagora.db.Database;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.support.TestEnv;
import dev.mcagora.util.Result;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class BackupTest {
    @Test void busyCheckpointDoesNotCreateFalseBackupAndCopyCanReopen(@TempDir Path root) throws Exception {
        var file = root.resolve("test.db");
        long at = TestEnv.millis("2026-12-20T04:00");
        try (var db = Database.open(file, 1); var queue = new WriteQueue(db, TestEnv.LOG)) {
            assertTrue(queue.joinNow(c -> {
                try (var s = c.createStatement()) {
                    s.execute("PRAGMA busy_timeout=20");
                    s.execute("CREATE TABLE sample(n INTEGER)");
                    s.execute("INSERT INTO sample VALUES(1)");
                }
                return Result.success(null);
            }).ok);
            try (var statement = db.readConnection().createStatement();
                 var pinned = statement.executeQuery("SELECT * FROM sample")) {
                assertTrue(pinned.next());
                assertTrue(queue.joinNow(c -> {
                    try (var s = c.createStatement()) { s.execute("INSERT INTO sample VALUES(2)"); }
                    return Result.success(null);
                }).ok);
                assertFalse(queue.joinNow(c -> Result.success(BackupService.snapshot(db, file, 1, at, TestEnv.ZONE))).ok);
            }
            var old = queue.joinNow(c -> Result.success(BackupService.snapshot(db, file, 1, at, TestEnv.ZONE)));
            assertTrue(old.ok);
            assertEquals("mcagora-20261220-040000-000.db", old.value.getFileName().toString());
            var manual = Files.createFile(old.value.resolveSibling("mcagora-manual.db"));
            var copy = queue.joinNow(c -> Result.success(BackupService.snapshot(db, file, 1, at + 1, TestEnv.ZONE)));
            assertTrue(copy.ok);
            assertFalse(Files.exists(old.value));
            assertTrue(Files.exists(manual));
            try (var reopened = Database.open(copy.value, 1);
                 var statement = reopened.readConnection().createStatement();
                 var rows = statement.executeQuery("SELECT sum(n) FROM sample")) {
                assertTrue(rows.next());
                assertEquals(3, rows.getInt(1));
            }
        }
    }
}
