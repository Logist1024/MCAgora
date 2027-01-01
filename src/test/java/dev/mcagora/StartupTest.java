package dev.mcagora;

import dev.mcagora.support.TestEnv;
import dev.mcagora.util.Result;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/** 真队列与临时 SQLite，不实例化 Bukkit 服务器。 */
class StartupTest {
    @Test
    void thrownJobIsAFailedResult() throws Exception {
        try (var env = TestEnv.create()) {
            var failed = env.queue.joinNow(c -> { throw new SQLException("模拟迁移中断"); });
            assertFalse(failed.ok);
            assertEquals("error.internal", failed.code);
        }
    }

    @Test
    void failedMigrationStopsBeforeWarmupAndActivation() throws Exception {
        try (var env = TestEnv.create()) {
            var failure = assertThrows(IllegalStateException.class, () -> Startup.start(env.queue,
                    c -> { throw new SQLException("模拟迁移中断"); },
                    () -> fail("迁移失败后不应预热"), () -> fail("迁移失败后不应装配")));
            assertTrue(failure.getMessage().contains("Schema 迁移失败"));
            assertThrows(IllegalStateException.class, () -> Startup.start(env.queue,
                    c -> Result.success(null), () -> Startup.require(Result.fail("error.internal"), "启动恢复"),
                    () -> fail("恢复失败后不应装配")));
        }
    }

    @Test
    void failedWarmupMustStopAssembly() throws Exception {
        try (var env = TestEnv.create()) {
            assertTrue(env.queue.joinNow(c -> {
                try (var s = c.createStatement()) {
                    s.execute("DROP TABLE guild_invites");
                    s.execute("DROP TABLE land_leases");
                    s.execute("DROP TABLE market_listings");
                }
                return Result.success(null);
            }).ok);
            assertAll(() -> assertThrows(IllegalStateException.class, env.guilds::loadCacheNow),
                    () -> assertThrows(IllegalStateException.class, env.land::loadCacheNow),
                    () -> assertThrows(IllegalStateException.class, env.market::loadCacheNow));
        }
    }

    @Test
    void committedDataMustNotBeRetriedWhenPatchFails() throws Exception {
        try (var env = TestEnv.create()) {
            var result = env.queue.submitTx(() -> { throw new IllegalStateException("模拟缓存失败"); }, c -> {
                try (var s = c.createStatement()) {
                    s.execute("CREATE TABLE committed (n INTEGER)");
                }
                return Result.success(123);
            }).get(5, TimeUnit.SECONDS);
            assertTrue(env.queue.joinNow(c -> {
                try (var s = c.createStatement()) { s.executeQuery("SELECT n FROM committed").close(); }
                return Result.success(null);
            }).ok);
            assertTrue(result.ok, "提交后失败不能触发补偿或重复扣款");
            assertEquals(123, result.value);
        }
    }

    @Test
    void deferredConstraintAtCommitCanRollBackAndKeepQueueUsable() throws Exception {
        try (var env = TestEnv.create()) {
            assertTrue(env.queue.joinNow(c -> {
                try (var s = c.createStatement()) {
                    s.execute("CREATE TABLE parents(id INTEGER PRIMARY KEY)");
                    s.execute("CREATE TABLE children(pid INTEGER REFERENCES parents(id) DEFERRABLE INITIALLY DEFERRED)");
                }
                return Result.success(null);
            }).ok);
            var patched = new AtomicBoolean();
            var failed = env.queue.submitTx(() -> patched.set(true), c -> {
                try (var s = c.createStatement()) { s.execute("INSERT INTO children VALUES(123)"); }
                return Result.success(null);
            }).get(5, TimeUnit.SECONDS);
            assertEquals("error.internal", failed.code);
            assertFalse(patched.get());
            var later = env.queue.submitTx(c -> {
                try (var s = c.createStatement()) {
                    s.execute("INSERT INTO parents VALUES(123)");
                    try (var rs = s.executeQuery("SELECT COUNT(*) FROM children")) {
                        rs.next();
                        return Result.success(rs.getInt(1));
                    }
                }
            });
            assertEquals(0, TestEnv.awaitOk(later).value);
        }
    }

    @Test
    void brokenConnectionStopsLaterWritesInsteadOfBlindCompensation() throws Exception {
        try (var env = TestEnv.create()) {
            var attempted = new AtomicBoolean();
            var failed = env.queue.submitTx(c -> {
                c.close();
                return Result.success(null);
            });
            var later = env.queue.submitTx(c -> {
                attempted.set(true);
                return Result.success(null);
            });
            assertEquals("error.uncertain", failed.get(5, TimeUnit.SECONDS).code);
            assertEquals("error.uncertain", later.get(5, TimeUnit.SECONDS).code);
            assertFalse(attempted.get());
        }
    }

    @Test
    void closeDrainsAcceptedWritesAndRejectsLateSubmissions() throws Exception {
        try (var env = TestEnv.create()) {
            var started = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var completed = new AtomicBoolean();
            var first = env.queue.submit(c -> {
                started.countDown();
                return Result.success(release.await(5, TimeUnit.SECONDS));
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var second = env.queue.submitTx(c -> {
                try (var s = c.createStatement()) { s.execute("CREATE TABLE drained (n INTEGER)"); }
                completed.set(true);
                return Result.success(null);
            });
            var interrupted = new AtomicBoolean();
            var closer = Thread.startVirtualThread(() -> {
                Thread.currentThread().interrupt();
                env.queue.close();
                interrupted.set(Thread.currentThread().isInterrupted());
            });
            release.countDown();
            closer.join(5000);
            assertTrue(interrupted.get());
            assertTrue(first.isDone() && second.isDone() && completed.get());
            assertTrue(first.join().value && second.join().ok);
            assertFalse(env.queue.submit(c -> { fail("停服后不允许写入"); return Result.success(null); }).join().ok);
        }
    }
}
