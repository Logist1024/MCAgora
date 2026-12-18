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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * §5.5 租约时间线逐行对照（决策 D-004/D-005）：
 * 预付期最后一天 = D0；D-2/D-1 提醒；D1 00:00 自动扣费（成功滚动/失败进宽限）；
 * D1~D3 宽限逐日重试；D4 00:00 宽限满释放。停机多日补跑且幂等。
 * 场景统一：2026-12-05 租 6 天（预付 120.00，D0 = 12-10）；fundCents 为租地前资金池总额，
 * 租后余额 = fundCents − 12000。
 */
class LandSettlementTest {

    private static final long RENT_TIME = TestEnv.millis("2026-12-05T12:00");
    private static final int PLOT_DAY_CENTS = 2000;

    private record Setup(int guildId, int plot, long fundAfterRent) {}

    /** 建会 + 会长 u1 充值 fundCents + 租 (10,10) 6 天；返回租后资金池余额。 */
    private Setup setup(TestEnv env, long fundCents) throws Exception {
        env.seed(TestEnv.uuid(1), "leader", 0);
        var g = TestEnv.awaitOk(env.guilds.create("admin", "测试公会", "TG", TestEnv.uuid(1), 0));
        env.addFunds(TestEnv.uuid(1), fundCents);
        TestEnv.awaitOk(env.guilds.donate(g.value.id(), TestEnv.uuid(1), fundCents, 0));
        var r = TestEnv.awaitOk(env.land.rent(g.value.id(), TestEnv.uuid(1), 10, 10, 6, false, RENT_TIME));
        return new Setup(g.value.id(), r.value.plotId(), fundCents - 12_000);
    }

    /** 独立第二公会（避免普通地块 3 块上限干扰）。 */
    private Setup setup2(TestEnv env, long fundCents) throws Exception {
        env.seed(TestEnv.uuid(4), "leader2", 0);
        var g = TestEnv.awaitOk(env.guilds.create("admin", "第二公会", "T2", TestEnv.uuid(4), 0));
        env.addFunds(TestEnv.uuid(4), fundCents);
        TestEnv.awaitOk(env.guilds.donate(g.value.id(), TestEnv.uuid(4), fundCents, 0));
        var r = TestEnv.awaitOk(env.land.rent(g.value.id(), TestEnv.uuid(4), 30, 30, 6, false, RENT_TIME));
        return new Setup(g.value.id(), r.value.plotId(), fundCents - 12_000);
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

    // ---------- D-2/D-1 提醒（自动模式；预付期内不扣费） ----------

    @Test
    void remindersAtDminus2AndDminus1Only() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 100_000);
            assertEquals(88_000, fund(env, s.guildId()));
            var r8 = settle(env, "2026-12-08", "00:05"); // D-2
            assertTrue(noticeKinds(r8).contains("LAND_EXPIRE_2:" + s.plot() + "2026-12-08"),
                    "D-2 应有到期提醒，实际=" + noticeKinds(r8));
            var r9 = settle(env, "2026-12-09", "00:05"); // D-1
            assertTrue(noticeKinds(r9).contains("LAND_EXPIRE_1:" + s.plot() + "2026-12-09"));
            // 预付期内资金不变
            assertEquals(88_000, fund(env, s.guildId()));
            // 同日重跑：不重复提醒、不推进
            var rAgain = settle(env, "2026-12-09", "12:00");
            assertTrue(rAgain.notices().isEmpty(), "同日重复结算不得重复提醒");
            assertEquals(0, rAgain.leasesProcessed());
        }
    }

    // ---------- D1 00:00 自动续费成功 → 滚动续 1 天；预付期内不重复扣 ----------

    @Test
    void autoRenewRollsOnSuccess() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 100_000);
            var r = settle(env, "2026-12-11", "00:05"); // D1
            assertEquals(86_000, fund(env, s.guildId()), "D1 应扣 1 天租金 20.00");
            LeaseView v = env.land.lease(s.plot());
            assertEquals("2026-12-11", v.paidUntilDay(), "成功滚动续 1 天");
            assertEquals(LeaseView.ACTIVE, v.state());
            settle(env, "2026-12-12", "00:05");
            settle(env, "2026-12-13", "00:05");
            assertEquals(82_000, fund(env, s.guildId()));
            assertEquals("2026-12-13", env.land.lease(s.plot()).paidUntilDay());
            var sameDay = settle(env, "2026-12-13", "08:00");
            assertEquals(0, sameDay.leasesProcessed());
            assertEquals(82_000, fund(env, s.guildId()));
            assertEquals(3, auditCount(env, AuditLog.LAND_RENEW_AUTO, "guild:"),
                    "D1/D2/D3 各一次滚动扣费审计");
        }
    }

    // ---------- §5.5 全表：D1 失败进宽限 → D1~D3 重试失败 → D4 释放；宽限期他人不可抢租 ----------

    @Test
    void fullTimelineFailGraceRetryFailRelease() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 12_000); // 租后资金池 = 0，续费必失败
            var d1 = settle(env, "2026-12-11", "00:05");
            assertEquals(0, fund(env, s.guildId()), "扣费失败资金不动");
            LeaseView v = env.land.lease(s.plot());
            assertEquals(LeaseView.GRACE, v.state());
            assertEquals("2026-12-13", v.graceUntilDay(), "宽限 = paid_until(D0)+3 天");
            assertTrue(noticeKinds(d1).contains("LAND_GRACE:" + s.plot() + "2026-12-11"));
            assertEquals(1, auditCount(env, AuditLog.LAND_RENEW_AUTO_FAIL, "plot:" + s.plot()));
            assertEquals(1, auditCount(env, AuditLog.LAND_GRACE_ENTER, "plot:" + s.plot()));
            // D2、D3：每日重试仍失败
            settle(env, "2026-12-12", "00:05");
            settle(env, "2026-12-13", "00:05");
            assertEquals(LeaseView.GRACE, env.land.lease(s.plot()).state());
            assertEquals(3, auditCount(env, AuditLog.LAND_RENEW_AUTO_FAIL, "plot:" + s.plot()),
                    "D1/D2/D3 三次重试失败");
            // 宽限期内（GRACE 状态）他人不能租该地块
            env.seed(TestEnv.uuid(2), "rival", RENT_TIME);
            var g2 = TestEnv.awaitOk(env.guilds.create("admin", "对手公会", "RIV", TestEnv.uuid(2), RENT_TIME));
            env.addFunds(TestEnv.uuid(2), 100_000);
            TestEnv.awaitOk(env.guilds.donate(g2.value.id(), TestEnv.uuid(2), 100_000, RENT_TIME));
            assertEquals("land.plot-taken",
                    env.land.rent(g2.value.id(), TestEnv.uuid(2), 10, 10, 1, false,
                            TestEnv.millis("2026-12-12T12:00")).get(5, TimeUnit.SECONDS).code);
            // D4：宽限期满 → 释放
            var d4 = settle(env, "2026-12-14", "00:05");
            assertTrue(d4.plotsToClear().contains(s.plot()), "D4 应发起释放");
            assertTrue(noticeKinds(d4).contains("LAND_RELEASE:" + s.plot() + "2026-12-14"));
            assertEquals(LeaseView.RELEASING, env.land.lease(s.plot()).state());
            // 容器清完 → 删行 → 地块回自由池 → 对手可租
            TestEnv.awaitOk(env.land.completeRelease(s.plot(), TestEnv.millis("2026-12-14T00:10")));
            assertNull(env.land.lease(s.plot()));
            TestEnv.awaitOk(env.land.rent(g2.value.id(), TestEnv.uuid(2), 10, 10, 1, false,
                    TestEnv.millis("2026-12-14T12:00")));
        }
    }

    // ---------- 宽限重试成功 → 立即恢复租约（§5.5 D1~D3 任一日成功行） ----------

    @Test
    void graceRetrySuccessRestoresLease() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 12_000); // 租后 0
            settle(env, "2026-12-11", "00:05"); // D1 失败进宽限
            env.addFunds(TestEnv.uuid(1), 10_000);
            TestEnv.awaitOk(env.guilds.donate(s.guildId(), TestEnv.uuid(1), 10_000,
                    TestEnv.millis("2026-12-11T20:00")));
            // D2 00:00 重试成功 → 恢复
            var d2 = settle(env, "2026-12-12", "00:05");
            assertEquals(8_000, fund(env, s.guildId()));
            LeaseView v = env.land.lease(s.plot());
            assertEquals(LeaseView.ACTIVE, v.state());
            assertEquals("2026-12-12", v.paidUntilDay(), "重试成功滚动续 1 天");
            assertNull(v.graceUntilDay());
            assertTrue(d2.plotsToClear().isEmpty());
            settle(env, "2026-12-13", "00:05");
            assertEquals("2026-12-13", env.land.lease(s.plot()).paidUntilDay());
            assertEquals(6_000, fund(env, s.guildId()));
        }
    }

    // ---------- 手动模式（决策 D-004）：届满进宽限 → 手动续租恢复 / 错过则释放 ----------

    @Test
    void manualModeGraceAndManualRenew() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 50_000); // 租后 38_000
            TestEnv.awaitOk(env.land.setAuto(s.guildId(), TestEnv.uuid(1), s.plot(), false,
                    TestEnv.millis("2026-12-06T09:00")));
            assertFalse(env.land.lease(s.plot()).autoRenew());
            // D1：无自动扣费，直接进宽限期
            var d1 = settle(env, "2026-12-11", "00:05");
            assertEquals(38_000, fund(env, s.guildId()), "手动模式不自动扣费");
            assertEquals(LeaseView.GRACE, env.land.lease(s.plot()).state());
            assertEquals(0, auditCount(env, AuditLog.LAND_RENEW_AUTO_FAIL, "plot:" + s.plot()));
            assertEquals(1, auditCount(env, AuditLog.LAND_GRACE_ENTER, "plot:" + s.plot()));
            // 宽限期内手动续租 → 恢复（从当天重新预付）
            TestEnv.awaitOk(env.land.renew(s.guildId(), TestEnv.uuid(1), s.plot(), 5,
                    TestEnv.millis("2026-12-12T15:00")));
            assertEquals(28_000, fund(env, s.guildId()));
            LeaseView v = env.land.lease(s.plot());
            assertEquals(LeaseView.ACTIVE, v.state());
            assertEquals("2026-12-16", v.paidUntilDay());
            assertNull(v.graceUntilDay());
            // D4 不再释放
            var d4 = settle(env, "2026-12-14", "00:05");
            assertTrue(d4.plotsToClear().isEmpty());
            // 对照组：宽限内不续 → D4 释放
            Setup s2 = setup2(env, 12_000); // 租后 0
            TestEnv.awaitOk(env.land.setAuto(s2.guildId(), TestEnv.uuid(4), s2.plot(), false,
                    TestEnv.millis("2026-12-06T09:00")));
            settle(env, "2026-12-11", "00:05");
            var d4b = settle(env, "2026-12-14", "00:05");
            assertTrue(d4b.plotsToClear().contains(s2.plot()));
        }
    }

    // ---------- 停机多日补跑（按日顺序 + 幂等） ----------

    @Test
    void downtimeCatchUpIsSequentialAndIdempotent() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 100_000); // 租后 88_000，paid_until=12-10
            // 停机 12-06 ~ 12-14，12-15 起服补跑：补扣 12-11~12-15 共 5 天
            var r = settle(env, "2026-12-15", "00:05");
            assertEquals(78_000, fund(env, s.guildId()), "补跑应按日顺序补扣 5 天租金");
            assertEquals("2026-12-15", env.land.lease(s.plot()).paidUntilDay());
            assertTrue(r.leasesProcessed() >= 1);
            // 提醒标记按各自日期落库（跨日补跑去重仍有效）
            assertTrue(r.notices().stream().anyMatch(n ->
                            n.kind().equals("LAND_EXPIRE_2:" + s.plot()) && n.day().equals("2026-12-08")),
                    "补跑须按日顺序补发 D-2 提醒标记");
            assertTrue(r.notices().stream().anyMatch(n ->
                            n.kind().equals("LAND_EXPIRE_1:" + s.plot()) && n.day().equals("2026-12-09")));
            // 幂等：同日重跑无状态变化
            var r2 = settle(env, "2026-12-15", "08:00");
            assertEquals(0, r2.leasesProcessed());
            assertTrue(r2.notices().isEmpty());
            assertTrue(r2.plotsToClear().isEmpty());
            assertEquals(78_000, fund(env, s.guildId()));
            assertEquals("2026-12-15", env.land.lease(s.plot()).paidUntilDay());
        }
    }

    @Test
    void downtimeCatchUpWithGraceReleaseInOneCall() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 12_000); // 租后 0，续费必失败
            // 停机 12-11 ~ 12-14，12-15 一次结算走完全程
            var r = settle(env, "2026-12-15", "00:05");
            assertEquals(LeaseView.RELEASING, env.land.lease(s.plot()).state());
            assertTrue(r.plotsToClear().contains(s.plot()), "停机宽限满应一次性补释放");
            assertEquals(0, fund(env, s.guildId()), "全程扣费失败资金不动");
            assertEquals(3, auditCount(env, AuditLog.LAND_RENEW_AUTO_FAIL, "plot:" + s.plot()));
            assertEquals(1, auditCount(env, AuditLog.LAND_GRACE_ENTER, "plot:" + s.plot()));
            assertNotNull(env.land.lease(s.plot()));
        }
    }

    // ---------- 释放请求只发一次 + completeRelease 幂等 ----------

    @Test
    void releaseRequestEmittedExactlyOnce() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            Setup s = setup(env, 12_000);
            settle(env, "2026-12-14", "00:05");
            var again = settle(env, "2026-12-14", "12:00");
            assertTrue(again.plotsToClear().isEmpty(), "RELEASING 租约不得重复发起清容器");
            assertTrue(again.notices().isEmpty());
            TestEnv.awaitOk(env.land.completeRelease(s.plot(), TestEnv.millis("2026-12-14T12:01")));
            TestEnv.awaitOk(env.land.completeRelease(s.plot(), TestEnv.millis("2026-12-14T12:02")));
            assertNull(env.land.lease(s.plot()));
        }
    }
}
