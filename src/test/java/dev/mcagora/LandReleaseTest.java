package dev.mcagora;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.land.ChunkMath;
import dev.mcagora.support.TestEnv;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 释放（决策 D-043：直接删租约、不清容器）+ 启动对账 + 解散收回。
 * 所有释放路径只删除 land_leases 行，绝不触碰主世界容器。
 */
class LandReleaseTest {

    private static final long RENT_TIME = TestEnv.millis("2026-12-05T12:00");
    private static final int RENT6 = 3000; // 6 × 5.00

    private record Setup(int guildId, long plot, long fundAfterRent) {}

    private Setup setup(TestEnv env, long fundCents) throws Exception {
        env.seed(TestEnv.uuid(1), "leader", 0);
        var g = TestEnv.awaitOk(env.guilds.create("admin", "测试公会", "TG", TestEnv.uuid(1), 0));
        env.addFunds(TestEnv.uuid(1), fundCents);
        TestEnv.awaitOk(env.guilds.donate(g.value.id(), TestEnv.uuid(1), fundCents, 0));
        var r = TestEnv.awaitOk(env.land.rent(g.value.id(), TestEnv.uuid(1), 1000, 1000, 6, false, RENT_TIME));
        return new Setup(g.value.id(), r.value.plotKey(), fundCents - RENT6);
    }

    /** 解散 → releaseByGuild 立即删除租约（无 RELEASING 中间态、不清容器）。 */
    @Test
    void dissolveRevokesAllPlots() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 60_000);
            var r2 = TestEnv.awaitOk(env.land.rent(s.guildId(), TestEnv.uuid(1), 1001, 1000, 6, false, RENT_TIME));
            TestEnv.awaitOk(env.guilds.dissolve(s.guildId(), TestEnv.uuid(1).toString(), false, RENT_TIME));
            var plots = env.land.releaseByGuild(s.guildId(), TestEnv.uuid(1).toString(),
                    TestEnv.millis("2026-12-05T13:00")).get(5, TimeUnit.SECONDS);
            assertEquals(2, plots.size());
            assertTrue(plots.contains(s.plot()));
            assertTrue(plots.contains(r2.value.plotKey()));
            assertNull(env.land.lease(s.plot()), "解散释放应直接删租约");
            assertNull(env.land.lease(r2.value.plotKey()));
            assertEquals(0, env.land.leasesOfGuild(s.guildId()).size());
        }
    }

    /** 日结兜底：解散后即使不调 releaseByGuild，下次日结也会释放（直接删行）。 */
    @Test
    void settleReleasesLeasesOfDissolvedGuildEvenIfSettledToday() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 60_000);
            var day = TestEnv.millis("2026-12-05T12:05");
            env.land.settleAll(day).get(5, TimeUnit.SECONDS);
            TestEnv.awaitOk(env.guilds.dissolve(s.guildId(), "admin", true, day));
            var report = env.land.settleAll(day).get(5, TimeUnit.SECONDS);
            assertTrue(report.releasedPlots().contains(s.plot()),
                    "解散公会的租约必须释放（不受结算锚点限制）");
            assertNull(env.land.lease(s.plot()));
        }
    }

    /** 启动对账（D-043）：旧版本遗留的 RELEASING 中间态直接删行（不清容器）。 */
    @Test
    void bootReconcileDeletesLegacyReleasingRow() throws Exception {
        java.nio.file.Path file;
        try (TestEnv env = TestEnv.create()) {
            file = env.dbFile;
            env.deleteOnClose = false;
            Setup s = setup(env, 12_000);
            // 模拟旧库残留：把租约打成 RELEASING（本新版本不再产生该中间态）
            env.queue.joinNow(conn -> {
                try (var ps = conn.prepareStatement(
                        "UPDATE land_leases SET state='RELEASING' WHERE plot_id=?")) {
                    ps.setLong(1, s.plot());
                    ps.executeUpdate();
                }
                return dev.mcagora.util.Result.success(null);
            });
            assertEquals("RELEASING", readState(env, s.plot()));
        }
        java.nio.file.Path copy = file.resolveSibling("mcagora-reboot-copy.db");
        java.nio.file.Files.copy(file, copy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        try (TestEnv env2 = TestEnv.open(copy,
                new dev.mcagora.guild.GuildRules(2, 12, 2, 5, 30, 5,
                        5 * 60_000L, true, 24 * 3_600_000L, 30, 7,
                        new java.math.BigDecimal("0.002"), new java.math.BigDecimal("0.005")))) {
            var plots = env2.land.reconcileOnBoot(TestEnv.millis("2026-12-14T08:00"))
                    .get(5, TimeUnit.SECONDS);
            assertEquals(1, plots.size());
            assertEquals(ChunkMath.keyOf(1000, 1000), plots.get(0));
            assertNull(env2.land.lease(ChunkMath.keyOf(1000, 1000)));
        } finally {
            java.nio.file.Files.deleteIfExists(copy);
            java.nio.file.Files.deleteIfExists(copy.resolveSibling(copy.getFileName() + "-wal"));
            java.nio.file.Files.deleteIfExists(copy.resolveSibling(copy.getFileName() + "-shm"));
        }
    }

    private static String readState(TestEnv env, long plotKey) throws Exception {
        return env.queue.joinNow(conn -> {
            try (var ps = conn.prepareStatement("SELECT state FROM land_leases WHERE plot_id=?")) {
                ps.setLong(1, plotKey);
                try (var rs = ps.executeQuery()) {
                    return dev.mcagora.util.Result.success(rs.next() ? rs.getString(1) : null);
                }
            }
        }).value;
    }

    /** 启动对账兜底：解散但未收回（releaseByGuild 未及调用）→ 对账补释放。 */
    @Test
    void bootReconcileCatchesDissolvedGuildLeases() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 60_000);
            TestEnv.awaitOk(env.guilds.dissolve(s.guildId(), "admin", true, RENT_TIME));
            var plots = env.land.reconcileOnBoot(TestEnv.millis("2026-12-05T14:00"))
                    .get(5, TimeUnit.SECONDS);
            assertTrue(plots.contains(s.plot()));
            assertNull(env.land.lease(s.plot()));
        }
    }

    /** 释放审计完整：LAND_RELEASE 与 LAND_RELEASE_DONE 各一条。 */
    @Test
    void releaseAuditTrail() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 12_000);
            TestEnv.awaitOk(env.land.releaseByAdmin(s.plot(), "admin",
                    TestEnv.millis("2026-12-14T00:10")));
            assertEquals(1, auditCount(env, AuditLog.LAND_RELEASE));
            assertEquals(1, auditCount(env, AuditLog.LAND_RELEASE_DONE));
        }
    }

    private long auditCount(TestEnv env, String action) throws Exception {
        return env.queue.joinNow(conn -> {
            try (var ps = conn.prepareStatement("SELECT COUNT(*) FROM audit_log WHERE action=?")) {
                ps.setString(1, action);
                try (var rs = ps.executeQuery()) {
                    return dev.mcagora.util.Result.success(rs.next() ? rs.getLong(1) : 0L);
                }
            }
        }).value;
    }

    // ---------- 管理员强制释放通知（D-033） ----------

    @Test
    void adminReleaseReturnsReleaseNotice() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 12_000);
            long now = TestEnv.millis("2026-12-05T13:00");
            var r = TestEnv.awaitOk(env.land.releaseByAdmin(s.plot(), "admin", now)).value;
            assertEquals(s.plot(), r.plotKey());
            assertEquals(1, r.notices().size(), "强制释放应带回 1 条释放通知");
            dev.mcagora.land.LandService.LandNotice n = r.notices().get(0);
            assertEquals(s.guildId(), n.guildId());
            assertEquals(s.plot(), n.plotKey());
            assertEquals(dev.mcagora.land.LandService.NOTIFY_RELEASE + s.plot(), n.kind());
            assertEquals(TestEnv.day(now), n.day());
            assertNull(env.land.lease(s.plot()), "强制释放直接删租约");
            assertEquals("land.notify-release",
                    dev.mcagora.land.LandNotifier.renderNotice(n.kind(), n.plotKey(), null, 0).key());
            var none = env.land.releaseByAdmin(s.plot(), "admin", now + 60_000)
                    .get(5, TimeUnit.SECONDS);
            assertFalse(none.ok, "已释放区块不能再释放");
        }
    }

    /** 命令层真的把通知派发出去：释放成功后立即派发，且不再调用清容器流程。 */
    @Test
    void gadminLandReleaseDispatchesNotice() throws Exception {
        String src = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src", "main", "java", "dev", "mcagora", "command", "GAdminCommand.java"));
        int at = src.indexOf("private void landRelease(");
        assertTrue(at >= 0, "扫描器自检失败：landRelease 方法已改名");
        String body = src.substring(at, src.indexOf("private void landList(", at));
        int call = body.indexOf("releaseByAdmin(");
        int dispatch = body.indexOf("LandNotifier.dispatch(plugin, r.value.notices())");
        assertTrue(call >= 0 && dispatch > call, "管理员强制释放后没有把释放通知派发给公会成员");
        assertFalse(body.contains("clearAndComplete("), "释放不再清容器（决策 D-043）");
    }
}
