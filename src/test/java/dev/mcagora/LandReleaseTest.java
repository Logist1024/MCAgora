package dev.mcagora;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.land.LeaseView;
import dev.mcagora.support.TestEnv;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** §5.5 释放两阶段（D-006）+ 启动对账 + 解散收回（D-007）+ 容器清理请求单次性。 */
class LandReleaseTest {

    private static final long RENT_TIME = TestEnv.millis("2026-12-05T12:00");

    private record Setup(int guildId, int plot, long fundAfterRent) {}

    private Setup setup(TestEnv env, long fundCents) throws Exception {
        env.seed(TestEnv.uuid(1), "leader", 0);
        var g = TestEnv.awaitOk(env.guilds.create("admin", "测试公会", "TG", TestEnv.uuid(1), 0));
        env.addFunds(TestEnv.uuid(1), fundCents);
        TestEnv.awaitOk(env.guilds.donate(g.value.id(), TestEnv.uuid(1), fundCents, 0));
        var r = TestEnv.awaitOk(env.land.rent(g.value.id(), TestEnv.uuid(1), 10, 10, 6, false, RENT_TIME));
        return new Setup(g.value.id(), r.value.plotId(), fundCents - 12_000);
    }

    /** 解散 → releaseByGuild 立即收回（命令层直调路径）→ completeRelease 回自由池。 */
    @Test
    void dissolveRevokesAllPlots() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 60_000);
            // 再租一块（不同公会才不受上限限制 → 用同一公会上限内：普通 2 块）
            var r2 = TestEnv.awaitOk(env.land.rent(s.guildId(), TestEnv.uuid(1), 11, 10, 6, false, RENT_TIME));
            // 会长发起解散（二次确认语义由命令层处理，服务层直调）
            TestEnv.awaitOk(env.guilds.dissolve(s.guildId(), TestEnv.uuid(1).toString(), false, RENT_TIME));
            var plots = env.land.releaseByGuild(s.guildId(), TestEnv.uuid(1).toString(),
                    TestEnv.millis("2026-12-05T13:00")).get(5, TimeUnit.SECONDS);
            assertEquals(2, plots.size());
            assertTrue(plots.contains(s.plot()));
            assertTrue(plots.contains(r2.value.plotId()));
            assertEquals(LeaseView.RELEASING, env.land.lease(s.plot()).state());
            // 完成释放（模拟主线程清容器后）
            for (int p : plots) {
                TestEnv.awaitOk(env.land.completeRelease(p, TestEnv.millis("2026-12-05T13:01")));
            }
            assertNull(env.land.lease(s.plot()));
            assertNull(env.land.lease(r2.value.plotId()));
            assertEquals(0, env.land.leasesOfGuild(s.guildId()).size());
        }
    }

    /** 日结兜底：解散后即使不调 releaseByGuild，下次日结也会释放（D-007 第二层）。 */
    @Test
    void settleReleasesLeasesOfDissolvedGuildEvenIfSettledToday() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 60_000);
            var day = TestEnv.millis("2026-12-05T12:05");
            env.land.settleAll(day).get(5, TimeUnit.SECONDS); // 当日已结算（锚点推进）
            TestEnv.awaitOk(env.guilds.dissolve(s.guildId(), "admin", true, day));
            // 锚点 == today，此前版本的跳过逻辑会漏释放；现在必须仍释放
            var report = env.land.settleAll(day).get(5, TimeUnit.SECONDS);
            assertTrue(report.plotsToClear().contains(s.plot()),
                    "解散公会的租约必须释放（不受结算锚点限制）");
        }
    }

    /** 启动对账（D-006/D-007 第三层）：RELEASING 中间态"重启"后重新进入清容器流程。
     *  以"备份文件恢复"方式重开（拷贝库文件，等价于重启后同一份数据）。 */
    @Test
    void bootReconcileResumesInterruptedRelease() throws Exception {
        java.nio.file.Path file;
        try (TestEnv env = TestEnv.create()) {
            file = env.dbFile;
            env.deleteOnClose = false; // 保留库文件供"重启"拷贝
            Setup s = setup(env, 12_000);
            // 走到释放（RELEASING），但 completeRelease 未执行（模拟容器清理中途崩溃停服）
            env.land.settleAll(TestEnv.millis("2026-12-14T00:05")).get(5, TimeUnit.SECONDS);
            assertEquals(LeaseView.RELEASING, env.land.lease(s.plot()).state());
        }
        java.nio.file.Path copy = file.resolveSibling("mcagora-reboot-copy.db");
        java.nio.file.Files.copy(file, copy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        try (TestEnv env2 = TestEnv.open(copy,
                new dev.mcagora.guild.GuildRules(2, 12, 2, 5, 30, 5,
                        5 * 60_000L, true, 24 * 3_600_000L, 30, 7,
                        new java.math.BigDecimal("0.002"), new java.math.BigDecimal("0.005")))) {
            // 启动对账应把 RELEASING 地块带回清理流程
            var plots = env2.land.reconcileOnBoot(TestEnv.millis("2026-12-14T08:00"))
                    .get(5, TimeUnit.SECONDS);
            assertEquals(1, plots.size());
            assertEquals(10 * 62 + 10, plots.get(0)); // plot_id = cz*62+cx
            // 清容器完成后删行（幂等重放也安全）
            TestEnv.awaitOk(env2.land.completeRelease(plots.get(0), TestEnv.millis("2026-12-14T08:01")));
            TestEnv.awaitOk(env2.land.completeRelease(plots.get(0), TestEnv.millis("2026-12-14T08:02")));
            assertNull(env2.land.lease(plots.get(0)));
        } finally {
            java.nio.file.Files.deleteIfExists(copy);
            java.nio.file.Files.deleteIfExists(copy.resolveSibling(copy.getFileName() + "-wal"));
            java.nio.file.Files.deleteIfExists(copy.resolveSibling(copy.getFileName() + "-shm"));
        }
    }

    /** 启动对账兜底：解散但未收回（releaseByGuild 未及调用）→ 对账补释放。 */
    @Test
    void bootReconcileCatchesDissolvedGuildLeases() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 60_000);
            TestEnv.awaitOk(env.guilds.dissolve(s.guildId(), "admin", true, RENT_TIME));
            // 不调 releaseByGuild，直接对账
            var plots = env.land.reconcileOnBoot(TestEnv.millis("2026-12-05T14:00"))
                    .get(5, TimeUnit.SECONDS);
            assertTrue(plots.contains(s.plot()));
            assertEquals(LeaseView.RELEASING, env.land.lease(s.plot()).state());
        }
    }

    /** 释放审计完整：LAND_RELEASE（标记）与 LAND_RELEASE_DONE（删行）各一条。 */
    @Test
    void releaseAuditTrail() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 12_000);
            env.land.settleAll(TestEnv.millis("2026-12-14T00:05")).get(5, TimeUnit.SECONDS);
            TestEnv.awaitOk(env.land.completeRelease(s.plot(), TestEnv.millis("2026-12-14T00:10")));
            long release = env.queue.joinNow(conn -> {
                try (var ps = conn.prepareStatement(
                        "SELECT COUNT(*) FROM audit_log WHERE action=?")) {
                    ps.setString(1, AuditLog.LAND_RELEASE);
                    try (var rs = ps.executeQuery()) {
                        return dev.mcagora.util.Result.success(rs.next() ? rs.getLong(1) : 0L);
                    }
                }
            }).value;
            long done = env.queue.joinNow(conn -> {
                try (var ps = conn.prepareStatement(
                        "SELECT COUNT(*) FROM audit_log WHERE action=?")) {
                    ps.setString(1, AuditLog.LAND_RELEASE_DONE);
                    try (var rs = ps.executeQuery()) {
                        return dev.mcagora.util.Result.success(rs.next() ? rs.getLong(1) : 0L);
                    }
                }
            }).value;
            assertEquals(1, release);
            assertEquals(1, done);
        }
    }

    // ---------- 管理员强制释放通知（D-033） ----------

    /** D-033：强制释放与日结释放同一通知——结果带回该地块的释放通知，由命令层发给公会在线成员。 */
    @Test
    void adminReleaseReturnsReleaseNotice() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 12_000);
            long now = TestEnv.millis("2026-12-05T13:00");
            var r = TestEnv.awaitOk(env.land.releaseByAdmin(s.plot(), "admin", now)).value;
            assertEquals(s.plot(), r.plotId());
            assertEquals(1, r.notices().size(), "强制释放应带回 1 条释放通知");
            dev.mcagora.land.LandService.LandNotice n = r.notices().get(0);
            assertEquals(s.guildId(), n.guildId());
            assertEquals(s.plot(), n.plotId());
            assertEquals(dev.mcagora.land.LandService.NOTIFY_RELEASE + s.plot(), n.kind());
            assertEquals(TestEnv.day(now), n.day());
            assertEquals(LeaseView.RELEASING, env.land.lease(s.plot()).state());
            // 通知可渲染为与日结释放相同的文案
            assertEquals("land.notify-release",
                    dev.mcagora.land.LandNotifier.renderNotice(n.kind(), n.plotId(), null, 0).key());
            // 释放中的地块不能重复发起；没有租约的地块失败——都不带通知
            var again = env.land.releaseByAdmin(s.plot(), "admin", now + 60_000)
                    .get(5, TimeUnit.SECONDS);
            assertFalse(again.ok);
            var none = env.land.releaseByAdmin(5000, "admin", now + 60_000)
                    .get(5, TimeUnit.SECONDS);
            assertFalse(none.ok);
        }
    }

    /** 命令层真的把通知派发出去：释放成功后、清容器之前，在主线程回调里派发（原先通知生成后被丢弃）。 */
    @Test
    void gadminLandReleaseDispatchesNotice() throws Exception {
        String src = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src", "main", "java", "dev", "mcagora", "command", "GAdminCommand.java"));
        int at = src.indexOf("private void landRelease(");
        assertTrue(at >= 0, "扫描器自检失败：landRelease 方法已改名");
        String body = src.substring(at, src.indexOf("private void landList(", at));
        int call = body.indexOf("releaseByAdmin(");
        int clear = body.indexOf("clearAndComplete(");
        int dispatch = body.indexOf("LandNotifier.dispatch(plugin, r.value.notices())");
        assertTrue(call >= 0 && clear > call, "扫描器自检失败：landRelease 结构已变");
        assertTrue(dispatch > call && dispatch < clear,
                "管理员强制释放后没有把释放通知派发给公会成员");
    }
}
