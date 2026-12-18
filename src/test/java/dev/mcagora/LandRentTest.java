package dev.mcagora;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.guild.Role;
import dev.mcagora.land.GridMath;
import dev.mcagora.land.LeaseView;
import dev.mcagora.support.TestEnv;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** §5.2/§8.8：租地权限、上限、预付上限、并发争租、资金不足原子拒绝、动态预警线（D-009）。 */
class LandRentTest {

    private static final long NOW = TestEnv.millis("2026-12-10T12:00");
    private static final String TODAY = "2026-12-10";

    /** 建会：leader=u1, officer=u2, member=u3；往资金池充 cents。 */
    private record GuildSetup(int guildId) {}

    private GuildSetup setupGuild(TestEnv env, long fundCents) throws Exception {
        env.seed(TestEnv.uuid(1), "leader", 0);
        env.seed(TestEnv.uuid(2), "officer", 0);
        env.seed(TestEnv.uuid(3), "member", 0);
        var g = TestEnv.awaitOk(env.guilds.create("admin", "测试公会", "TG", TestEnv.uuid(1), 0));
        int gid = g.value.id();
        // u2/u3 邀请入会（§3.3 邀请制），u2 升干部
        TestEnv.awaitOk(env.guilds.invite(gid, TestEnv.uuid(1), TestEnv.uuid(2), 0));
        TestEnv.awaitOk(env.guilds.accept(TestEnv.uuid(2), gid, 0));
        TestEnv.awaitOk(env.guilds.invite(gid, TestEnv.uuid(1), TestEnv.uuid(3), 0));
        TestEnv.awaitOk(env.guilds.accept(TestEnv.uuid(3), gid, 0));
        TestEnv.awaitOk(env.guilds.promote(gid, TestEnv.uuid(1), TestEnv.uuid(2), 0));
        if (fundCents > 0) {
            env.addFunds(TestEnv.uuid(1), fundCents);
            TestEnv.awaitOk(env.guilds.donate(gid, TestEnv.uuid(1), fundCents, 0));
        }
        return new GuildSetup(gid);
    }

    @Test
    void memberCannotRentOfficerCan() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var gs = setupGuild(env, 200_000); // 2000 金币
            // 普通成员无权限
            var m = env.land.rent(gs.guildId(), TestEnv.uuid(3), 5, 5, 7, false, NOW);
            assertEquals("land.no-perm", m.get(5, TimeUnit.SECONDS).code);
            // 干部代付可以（§3.4）
            var o = TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(2), 5, 5, 7, false, NOW));
            assertEquals(GridMath.plotId(5, 5), o.value.plotId());
            // 会长可以
            var l = TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(1), 6, 5, 7, false, NOW));
            assertEquals(GridMath.plotId(6, 5), l.value.plotId());
        }
    }

    @Test
    void rentDeductsFundAndWritesAudit() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var gs = setupGuild(env, 100_000);
            var r = TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(2), 10, 10, 3, false, NOW));
            assertEquals(6000, r.value.paidCents()); // 3 × 20.00 = 60.00
            // 资金池扣减
            assertEquals(94000, env.cache.guild(gs.guildId()).fundCents());
            // 租约字段
            LeaseView v = env.land.lease(r.value.plotId());
            assertEquals(LeaseView.TIER_NORMAL, v.tier());
            assertTrue(v.autoRenew());
            assertEquals("2026-12-12", v.paidUntilDay()); // 12-10 起 3 天
            assertEquals(TODAY, v.lastSettledDay());
            assertEquals(LeaseView.ACTIVE, v.state());
            // 审计
            long rows = env.queue.joinNow(conn -> {
                try (var st = conn.createStatement();
                     var rs = st.executeQuery(
                             "SELECT COUNT(*) FROM audit_log WHERE action='" + AuditLog.LAND_RENT + "'")) {
                    return dev.mcagora.util.Result.success(rs.next() ? rs.getLong(1) : 0L);
                }
            }).value;
            assertEquals(1, rows);
        }
    }

    @Test
    void plotLimitsNormalThreePremiumOne() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var gs = setupGuild(env, 1_000_000);
            for (int i = 0; i < 3; i++) {
                TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(2), i, 0, 1, false, NOW));
            }
            var over = env.land.rent(gs.guildId(), TestEnv.uuid(2), 3, 0, 1, false, NOW);
            assertEquals("land.limit-normal", over.get(5, TimeUnit.SECONDS).code);
            TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(2), 0, 1, 1, true, NOW));
            var overP = env.land.rent(gs.guildId(), TestEnv.uuid(2), 1, 1, 1, true, NOW);
            assertEquals("land.limit-premium", overP.get(5, TimeUnit.SECONDS).code);
            // 已占用
            var taken = env.land.rent(gs.guildId(), TestEnv.uuid(2), 0, 0, 1, false, NOW);
            assertEquals("land.plot-taken", taken.get(5, TimeUnit.SECONDS).code);
        }
    }

    @Test
    void prepaidDaysBounded() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var gs = setupGuild(env, 1_000_000);
            assertEquals("land.days-invalid",
                    env.land.rent(gs.guildId(), TestEnv.uuid(2), 0, 0, 0, false, NOW).get(5, TimeUnit.SECONDS).code);
            assertEquals("land.days-invalid",
                    env.land.rent(gs.guildId(), TestEnv.uuid(2), 0, 0, 31, false, NOW).get(5, TimeUnit.SECONDS).code);
            var ok = TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(2), 0, 0, 30, false, NOW));
            assertEquals("2027-01-08", ok.value.paidUntilDay()); // 12-10 + 29 天
        }
    }

    @Test
    void insufficientFundRejectedAtomically() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var gs = setupGuild(env, 5_000); // 50 金币 < 7 天租金 140
            var r = env.land.rent(gs.guildId(), TestEnv.uuid(2), 20, 20, 7, false, NOW);
            assertEquals("land.fund-insufficient", r.get(5, TimeUnit.SECONDS).code);
            // 无部分状态：无租约、资金未动
            assertNull(env.land.lease(GridMath.plotId(20, 20)));
            assertEquals(5000, env.cache.guild(gs.guildId()).fundCents());
        }
    }

    @Test
    void twoGuildsRacingSamePlotExactlyOneWins() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var g1 = setupGuild(env, 100_000);
            // 第二个公会
            env.seed(TestEnv.uuid(4), "leader2", 0);
            env.seed(TestEnv.uuid(5), "officer2", 0);
            var g2 = TestEnv.awaitOk(env.guilds.create("admin", "第二公会", "T2", TestEnv.uuid(4), 0));
            int g2id = g2.value.id();
            TestEnv.awaitOk(env.guilds.invite(g2id, TestEnv.uuid(4), TestEnv.uuid(5), 0));
            TestEnv.awaitOk(env.guilds.accept(TestEnv.uuid(5), g2id, 0));
            TestEnv.awaitOk(env.guilds.promote(g2id, TestEnv.uuid(4), TestEnv.uuid(5), 0));
            env.addFunds(TestEnv.uuid(4), 100_000);
            TestEnv.awaitOk(env.guilds.donate(g2id, TestEnv.uuid(4), 100_000, 0));

            int cx = 30, cz = 30;
            // 两个请求同时入队（串行队列保证顺序执行，唯一约束兜底）
            CompletableFuture<dev.mcagora.util.Result<dev.mcagora.land.LandService.RentResult>> f1 =
                    env.land.rent(g1.guildId(), TestEnv.uuid(2), cx, cz, 5, false, NOW);
            CompletableFuture<dev.mcagora.util.Result<dev.mcagora.land.LandService.RentResult>> f2 =
                    env.land.rent(g2id, TestEnv.uuid(5), cx, cz, 5, false, NOW);
            var r1 = f1.get(5, TimeUnit.SECONDS);
            var r2 = f2.get(5, TimeUnit.SECONDS);
            int wins = (r1.ok ? 1 : 0) + (r2.ok ? 1 : 0);
            assertEquals(1, wins, "同一地块两公会争租必须恰好成功一个");
            int winnerGuild = r1.ok ? g1.guildId() : g2id;
            assertEquals(winnerGuild, env.land.lease(GridMath.plotId(cx, cz)).guildId());
            // 失败方的资金未动（原子拒绝）
            int loserGuild = r1.ok ? g2id : g1.guildId();
            long loserFund = env.cache.guild(loserGuild).fundCents();
            assertEquals(100_000, loserFund);
        }
    }

    @Test
    void dynamicWarnLineThreeDaysRent() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var gs = setupGuild(env, 100_000);
            assertEquals(0, env.land.dailyRentOfGuild(gs.guildId()));
            TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(1), 0, 0, 1, false, NOW));
            assertEquals(2000, env.land.dailyRentOfGuild(gs.guildId()));
            TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(1), 1, 0, 1, false, NOW));
            TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(1), 2, 0, 1, false, NOW));
            TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(1), 0, 1, 1, true, NOW));
            assertEquals(3L * 2000 + 6000, env.land.dailyRentOfGuild(gs.guildId()));
            // 预警线 = 3 × 日租金总额（决策 D-009）
            long warn = env.landRules.warnMultiplierDays() * env.land.dailyRentOfGuild(gs.guildId());
            assertEquals(3L * 12000, warn);
        }
    }

    @Test
    void releasedPlotRentableAgainByOtherGuild() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var g1 = setupGuild(env, 10_000); // 只够租金不足续费
            var r = TestEnv.awaitOk(env.land.rent(g1.guildId(), TestEnv.uuid(1), 40, 40, 1, false, NOW));
            int plot = r.value.plotId();
            // 解散公会 → 释放 → 对账完成 → 地块回自由池
            TestEnv.awaitOk(env.guilds.dissolve(g1.guildId(), "admin", true, NOW));
            var report = env.land.settleAll(NOW).get(5, TimeUnit.SECONDS);
            assertTrue(report.plotsToClear().contains(plot), "解散后日结应释放地块");
            TestEnv.awaitOk(env.land.completeRelease(plot, NOW));
            assertNull(env.land.lease(plot));
            // 另一公会可租
            env.seed(TestEnv.uuid(6), "leader3", 0);
            var g3 = TestEnv.awaitOk(env.guilds.create("admin", "第三公会", "T3", TestEnv.uuid(6), 0));
            env.addFunds(TestEnv.uuid(6), 100_000);
            TestEnv.awaitOk(env.guilds.donate(g3.value.id(), TestEnv.uuid(6), 100_000, 0));
            TestEnv.awaitOk(env.land.rent(g3.value.id(), TestEnv.uuid(6), 40, 40, 1, false, NOW));
        }
    }
}
