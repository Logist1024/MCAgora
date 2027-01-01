package dev.mcagora;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.land.LeaseView;
import dev.mcagora.land.LandService.SettlementReport;
import dev.mcagora.support.TestEnv;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * §5.5 租约时间线逐行对照（决策 D-004/D-005；价格按 D-041 普通 5.00/天）：
 * 预付期最后一天 = D0；D-2/D-1 提醒；D1 00:00 自动扣费（成功滚动/失败进宽限）；
 * D1~D3 宽限逐日重试；D4 00:00 宽限满释放（决策 D-043：直接删租约，不清容器）。
 * 场景统一：2026-12-05 租 6 天（预付 30.00，D0 = 12-10）。
 */
class LandSettlementTest {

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

    private Setup setup2(TestEnv env, long fundCents) throws Exception {
        env.seed(TestEnv.uuid(4), "leader2", 0);
        var g = TestEnv.awaitOk(env.guilds.create("admin", "第二公会", "T2", TestEnv.uuid(4), 0));
        env.addFunds(TestEnv.uuid(4), fundCents);
        TestEnv.awaitOk(env.guilds.donate(g.value.id(), TestEnv.uuid(4), fundCents, 0));
        var r = TestEnv.awaitOk(env.land.rent(g.value.id(), TestEnv.uuid(4), 2000, 2000, 6, false, RENT_TIME));
        return new Setup(g.value.id(), r.value.plotKey(), fundCents - RENT6);
    }

    private SettlementReport settle(TestEnv env, String day, String time) throws Exception {
        return env.land.settleAll(TestEnv.millis(day + "T" + time)).get(10, TimeUnit.SECONDS);
    }

    private long fund(TestEnv env, int guildId) {
        return env.cache.guild(guildId).fundCents();
    }

    private long auditCount(TestEnv env, String action, String targetPrefix) throws Exception {
        return env.queue.joinNow(conn -> {
            try (var ps = conn.prepareStatement(
                    "SELECT COUNT(*) FROM audit_log WHERE action=? AND target LIKE ?")) {
                ps.setString(1, action);
                ps.setString(2, targetPrefix + "%");
                try (var rs = ps.executeQuery()) {
                    return dev.mcagora.util.Result.success(rs.next() ? rs.getLong(1) : 0L);
                }
            }
        }).value;
    }

    private java.util.List<String> noticeKinds(SettlementReport r) {
        return r.notices().stream().map(n -> n.kind() + n.day()).toList();
    }

    @Test
    void failedLoadOrReconciliationIsVisibleAndKeepsGoodCache() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 10_000);
            var before = env.land.lease(s.plot());
            assertTrue(env.queue.joinNow(c -> {
                try (var stmt = c.createStatement()) {
                    stmt.execute("ALTER TABLE land_leases RENAME TO unavailable_leases");
                }
                return dev.mcagora.util.Result.success(null);
            }).ok);
            assertThrows(IllegalStateException.class, env.land::loadCacheNow);
            assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> env.land.reconcileOnBoot(RENT_TIME).get(5, TimeUnit.SECONDS));
            assertEquals(before, env.land.lease(s.plot()));
            assertEquals(java.util.List.of(before), env.land.leasesOfGuild(s.guildId()));
        }
    }

    @Test
    void rollbackCannotPublishPatchesOnNextCommit() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup first = setup(env, 10_000);
            Setup second = setup2(env, 10_000);
            assertTrue(first.plot() < second.plot()); // settleAll 按 plot_id 逐条收集补丁
            var before = env.land.lease(first.plot());
            assertTrue(env.queue.joinNow(c -> {
                try (var s = c.createStatement()) {
                    s.execute("""
                            CREATE TEMP TRIGGER reject_second BEFORE UPDATE ON land_leases
                            WHEN NEW.plot_id=%d
                            BEGIN SELECT RAISE(ABORT, 'M1: reject second plot'); END
                            """.formatted(second.plot()));
                }
                return dev.mcagora.util.Result.success(null);
            }).ok);
            var failed = env.land.settleAll(TestEnv.millis("2026-12-11T00:05"));
            failed.handle((report, error) -> null).get(5, TimeUnit.SECONDS);
            assertEquals(0, auditCount(env, AuditLog.LAND_RENEW_AUTO, "guild:"));
            assertEquals(before, env.land.lease(first.plot()));
            assertTrue(env.land.markLoginNotice(first.guildId(), TestEnv.uuid(1), RENT_TIME)
                    .get(5, TimeUnit.SECONDS));
            assertEquals(before, env.land.lease(first.plot()), "不能发布上一笔回滚的租约补丁");
            assertEquals(7000, fund(env, first.guildId()));
            assertTrue(failed.isCompletedExceptionally(), "日结失败不应报告空成功");
        }
    }

    @Test
    void remindersAtDminus2AndDminus1Only() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 100_000);
            assertEquals(97_000, fund(env, s.guildId()));
            var r8 = settle(env, "2026-12-08", "00:05");
            assertTrue(noticeKinds(r8).contains("LAND_EXPIRE_2:" + s.plot() + "2026-12-08"));
            var r9 = settle(env, "2026-12-09", "00:05");
            assertTrue(noticeKinds(r9).contains("LAND_EXPIRE_1:" + s.plot() + "2026-12-09"));
            assertEquals(97_000, fund(env, s.guildId()));
            var rAgain = settle(env, "2026-12-09", "12:00");
            assertTrue(rAgain.notices().isEmpty());
            assertEquals(0, rAgain.leasesProcessed());
        }
    }

    @Test
    void autoRenewRollsOnSuccess() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 100_000);
            var r = settle(env, "2026-12-11", "00:05");
            assertEquals(96_500, fund(env, s.guildId()), "D1 应扣 1 天租金 5.00");
            LeaseView v = env.land.lease(s.plot());
            assertEquals("2026-12-11", v.paidUntilDay());
            assertEquals(LeaseView.ACTIVE, v.state());
            settle(env, "2026-12-12", "00:05");
            settle(env, "2026-12-13", "00:05");
            assertEquals(95_500, fund(env, s.guildId()));
            assertEquals("2026-12-13", env.land.lease(s.plot()).paidUntilDay());
            var sameDay = settle(env, "2026-12-13", "08:00");
            assertEquals(0, sameDay.leasesProcessed());
            assertEquals(95_500, fund(env, s.guildId()));
            assertEquals(3, auditCount(env, AuditLog.LAND_RENEW_AUTO, "guild:"));
        }
    }

    @Test
    void fullTimelineFailGraceRetryFailRelease() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, RENT6); // 租后 = 0，续费必失败
            var d1 = settle(env, "2026-12-11", "00:05");
            assertEquals(0, fund(env, s.guildId()));
            LeaseView v = env.land.lease(s.plot());
            assertEquals(LeaseView.GRACE, v.state());
            assertEquals("2026-12-13", v.graceUntilDay());
            assertTrue(noticeKinds(d1).contains("LAND_GRACE:" + s.plot() + "2026-12-11"));
            assertEquals(1, auditCount(env, AuditLog.LAND_RENEW_AUTO_FAIL, "plot:" + s.plot()));
            assertEquals(1, auditCount(env, AuditLog.LAND_GRACE_ENTER, "plot:" + s.plot()));
            settle(env, "2026-12-12", "00:05");
            settle(env, "2026-12-13", "00:05");
            assertEquals(LeaseView.GRACE, env.land.lease(s.plot()).state());
            assertEquals(3, auditCount(env, AuditLog.LAND_RENEW_AUTO_FAIL, "plot:" + s.plot()));
            // 宽限期内他人不能租该区块
            env.seed(TestEnv.uuid(2), "rival", RENT_TIME);
            var g2 = TestEnv.awaitOk(env.guilds.create("admin", "对手公会", "RIV", TestEnv.uuid(2), RENT_TIME));
            env.addFunds(TestEnv.uuid(2), 100_000);
            TestEnv.awaitOk(env.guilds.donate(g2.value.id(), TestEnv.uuid(2), 100_000, RENT_TIME));
            assertEquals("land.plot-taken",
                    env.land.rent(g2.value.id(), TestEnv.uuid(2), 1000, 1000, 1, false,
                            TestEnv.millis("2026-12-12T12:00")).get(5, TimeUnit.SECONDS).code);
            // D4：宽限满 → 直接释放
            var d4 = settle(env, "2026-12-14", "00:05");
            assertTrue(d4.releasedPlots().contains(s.plot()), "D4 应释放区块");
            assertTrue(noticeKinds(d4).contains("LAND_RELEASE:" + s.plot() + "2026-12-14"));
            assertNull(env.land.lease(s.plot()), "释放直接删租约（不清容器）");
            // 对手可立即租
            TestEnv.awaitOk(env.land.rent(g2.value.id(), TestEnv.uuid(2), 1000, 1000, 1, false,
                    TestEnv.millis("2026-12-14T12:00")));
        }
    }

    @Test
    void graceRetrySuccessRestoresLease() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, RENT6); // 0
            settle(env, "2026-12-11", "00:05");
            env.addFunds(TestEnv.uuid(1), 10_000);
            TestEnv.awaitOk(env.guilds.donate(s.guildId(), TestEnv.uuid(1), 10_000,
                    TestEnv.millis("2026-12-11T20:00")));
            var d2 = settle(env, "2026-12-12", "00:05");
            assertEquals(9_500, fund(env, s.guildId()));
            LeaseView v = env.land.lease(s.plot());
            assertEquals(LeaseView.ACTIVE, v.state());
            assertEquals("2026-12-12", v.paidUntilDay());
            assertNull(v.graceUntilDay());
            assertTrue(d2.releasedPlots().isEmpty());
            settle(env, "2026-12-13", "00:05");
            assertEquals("2026-12-13", env.land.lease(s.plot()).paidUntilDay());
            assertEquals(9_000, fund(env, s.guildId()));
        }
    }

    @Test
    void manualModeGraceAndManualRenew() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 50_000); // 租后 47_000
            TestEnv.awaitOk(env.land.setAuto(s.guildId(), TestEnv.uuid(1), s.plot(), false,
                    TestEnv.millis("2026-12-06T09:00")));
            assertFalse(env.land.lease(s.plot()).autoRenew());
            var d1 = settle(env, "2026-12-11", "00:05");
            assertEquals(47_000, fund(env, s.guildId()), "手动模式不自动扣费");
            assertEquals(LeaseView.GRACE, env.land.lease(s.plot()).state());
            assertEquals(0, auditCount(env, AuditLog.LAND_RENEW_AUTO_FAIL, "plot:" + s.plot()));
            assertEquals(1, auditCount(env, AuditLog.LAND_GRACE_ENTER, "plot:" + s.plot()));
            TestEnv.awaitOk(env.land.renew(s.guildId(), TestEnv.uuid(1), s.plot(), 5,
                    TestEnv.millis("2026-12-12T15:00")));
            assertEquals(44_500, fund(env, s.guildId()));
            LeaseView v = env.land.lease(s.plot());
            assertEquals(LeaseView.ACTIVE, v.state());
            assertEquals("2026-12-16", v.paidUntilDay());
            assertNull(v.graceUntilDay());
            var d4 = settle(env, "2026-12-14", "00:05");
            assertTrue(d4.releasedPlots().isEmpty());
            // 对照组：宽限内不续 → D4 释放
            Setup s2 = setup2(env, RENT6); // 0
            TestEnv.awaitOk(env.land.setAuto(s2.guildId(), TestEnv.uuid(4), s2.plot(), false,
                    TestEnv.millis("2026-12-06T09:00")));
            settle(env, "2026-12-11", "00:05");
            var d4b = settle(env, "2026-12-14", "00:05");
            assertTrue(d4b.releasedPlots().contains(s2.plot()));
        }
    }

    @Test
    void downtimeCatchUpIsSequentialAndIdempotent() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 100_000); // 97_000，paid_until=12-10
            var r = settle(env, "2026-12-15", "00:05");
            assertEquals(94_500, fund(env, s.guildId()), "补跑应按日顺序补扣 5 天租金");
            assertEquals("2026-12-15", env.land.lease(s.plot()).paidUntilDay());
            assertTrue(r.leasesProcessed() >= 1);
            assertTrue(r.notices().stream().anyMatch(n ->
                            n.kind().equals("LAND_EXPIRE_2:" + s.plot()) && n.day().equals("2026-12-08")));
            assertTrue(r.notices().stream().anyMatch(n ->
                            n.kind().equals("LAND_EXPIRE_1:" + s.plot()) && n.day().equals("2026-12-09")));
            var r2 = settle(env, "2026-12-15", "08:00");
            assertEquals(0, r2.leasesProcessed());
            assertTrue(r2.notices().isEmpty());
            assertTrue(r2.releasedPlots().isEmpty());
            assertEquals(94_500, fund(env, s.guildId()));
            assertEquals("2026-12-15", env.land.lease(s.plot()).paidUntilDay());
        }
    }

    @Test
    void catchUpChargesFirstDaysEvenWhenLeaseExpiresInSameBatch() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, RENT6 + 500);
            var report = settle(env, "2026-12-16", "00:05");
            assertTrue(report.releasedPlots().contains(s.plot()));
            assertEquals(1, auditCount(env, AuditLog.LAND_RENEW_AUTO, "guild:"));
            assertEquals(0, fund(env, s.guildId()));
            env.guilds.loadCacheNow();
            assertEquals(0, fund(env, s.guildId()));
        }
    }

    @Test
    void downtimeCatchUpWithGraceReleaseInOneCall() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, RENT6); // 0，续费必失败
            var r = settle(env, "2026-12-15", "00:05");
            assertNull(env.land.lease(s.plot()), "停机宽限满应一次性补释放");
            assertTrue(r.releasedPlots().contains(s.plot()));
            assertEquals(0, fund(env, s.guildId()));
            assertEquals(3, auditCount(env, AuditLog.LAND_RENEW_AUTO_FAIL, "plot:" + s.plot()));
            assertEquals(1, auditCount(env, AuditLog.LAND_GRACE_ENTER, "plot:" + s.plot()));
        }
    }

    @Test
    void releaseRequestEmittedExactlyOnce() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, RENT6);
            settle(env, "2026-12-14", "00:05");
            assertNull(env.land.lease(s.plot()));
            var again = settle(env, "2026-12-14", "12:00");
            assertTrue(again.releasedPlots().isEmpty(), "已释放区块不得重复释放");
            assertTrue(again.notices().isEmpty());
        }
    }
}
