package dev.mcagora;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.guild.Role;
import dev.mcagora.land.ChunkMath;
import dev.mcagora.land.LeaseView;
import dev.mcagora.support.TestEnv;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * §5.2/§8.8（决策 D-039~D-042）：区块租地权限、价格 5/15 元、数量 0=不限、预付上限、
 * 并发争租、资金不足原子拒绝、动态预警线（D-009）。坐标统一远离出生点（避免禁租圈）。
 */
class LandRentTest {

    private static final long NOW = TestEnv.millis("2026-12-10T12:00");
    private static final String TODAY = "2026-12-10";

    private record GuildSetup(int guildId) {}

    private GuildSetup setupGuild(TestEnv env, long fundCents) throws Exception {
        env.seed(TestEnv.uuid(1), "leader", 0);
        env.seed(TestEnv.uuid(2), "officer", 0);
        env.seed(TestEnv.uuid(3), "member", 0);
        var g = TestEnv.awaitOk(env.guilds.create("admin", "测试公会", "TG", TestEnv.uuid(1), 0));
        int gid = g.value.id();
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
            var gs = setupGuild(env, 200_000);
            var m = env.land.rent(gs.guildId(), TestEnv.uuid(3), 1000, 1000, 7, false, NOW);
            assertEquals("land.no-perm", m.get(5, TimeUnit.SECONDS).code);
            var o = TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(2), 1000, 1000, 7, false, NOW));
            assertEquals(ChunkMath.keyOf(1000, 1000), o.value.plotKey());
            var l = TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(1), 1001, 1000, 7, false, NOW));
            assertEquals(ChunkMath.keyOf(1001, 1000), l.value.plotKey());
        }
    }

    @Test
    void rentDeductsFundAndWritesAudit() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var gs = setupGuild(env, 100_000);
            var r = TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(2), 1000, 1000, 3, false, NOW));
            assertEquals(1500, r.value.paidCents()); // 3 × 5.00 = 15.00
            assertEquals(98_500, env.cache.guild(gs.guildId()).fundCents());
            LeaseView v = env.land.lease(r.value.plotKey());
            assertEquals(LeaseView.TIER_NORMAL, v.tier());
            assertTrue(v.autoRenew());
            assertEquals("2026-12-12", v.paidUntilDay());
            assertEquals(TODAY, v.lastSettledDay());
            assertEquals(LeaseView.ACTIVE, v.state());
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
    void premiumRentPriceIsFifteenPerDay() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var gs = setupGuild(env, 100_000);
            var r = TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(2), 2000, 2000, 2, true, NOW));
            assertEquals(3000, r.value.paidCents()); // 2 × 15.00
            assertEquals(LeaseView.TIER_PREMIUM, env.land.lease(r.value.plotKey()).tier());
        }
    }

    @Test
    void zeroLimitsMeanUnlimited() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var gs = setupGuild(env, 1_000_000);
            for (int i = 0; i < 6; i++) {
                TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(2), 1000 + i, 1000, 1, false, NOW));
            }
            for (int i = 0; i < 3; i++) {
                TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(2), 1000 + i, 1001, 1, true, NOW));
            }
            assertEquals(9, env.land.leasesOfGuild(gs.guildId()).size(), "0 = 不限，可随意租");
            // 已占用仍拦截
            var taken = env.land.rent(gs.guildId(), TestEnv.uuid(2), 1000, 1000, 1, false, NOW);
            assertEquals("land.plot-taken", taken.get(5, TimeUnit.SECONDS).code);
        }
    }

    @Test
    void prepaidDaysBounded() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var gs = setupGuild(env, 1_000_000);
            assertEquals("land.days-invalid",
                    env.land.rent(gs.guildId(), TestEnv.uuid(2), 1000, 1000, 0, false, NOW).get(5, TimeUnit.SECONDS).code);
            assertEquals("land.days-invalid",
                    env.land.rent(gs.guildId(), TestEnv.uuid(2), 1000, 1000, 31, false, NOW).get(5, TimeUnit.SECONDS).code);
            var ok = TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(2), 1000, 1000, 30, false, NOW));
            assertEquals("2027-01-08", ok.value.paidUntilDay());
        }
    }

    @Test
    void insufficientFundRejectedAtomically() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var gs = setupGuild(env, 5_000); // 50 金币 < 7 天高级租金 105.00
            var r = env.land.rent(gs.guildId(), TestEnv.uuid(2), 2000, 2000, 7, true, NOW);
            assertEquals("land.fund-insufficient", r.get(5, TimeUnit.SECONDS).code);
            assertNull(env.land.lease(ChunkMath.keyOf(2000, 2000)));
            assertEquals(5000, env.cache.guild(gs.guildId()).fundCents());
        }
    }

    @Test
    void twoGuildsRacingSamePlotExactlyOneWins() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var g1 = setupGuild(env, 100_000);
            env.seed(TestEnv.uuid(4), "leader2", 0);
            env.seed(TestEnv.uuid(5), "officer2", 0);
            var g2 = TestEnv.awaitOk(env.guilds.create("admin", "第二公会", "T2", TestEnv.uuid(4), 0));
            int g2id = g2.value.id();
            TestEnv.awaitOk(env.guilds.invite(g2id, TestEnv.uuid(4), TestEnv.uuid(5), 0));
            TestEnv.awaitOk(env.guilds.accept(TestEnv.uuid(5), g2id, 0));
            TestEnv.awaitOk(env.guilds.promote(g2id, TestEnv.uuid(4), TestEnv.uuid(5), 0));
            env.addFunds(TestEnv.uuid(4), 100_000);
            TestEnv.awaitOk(env.guilds.donate(g2id, TestEnv.uuid(4), 100_000, 0));

            int cx = 3000, cz = 3000;
            CompletableFuture<dev.mcagora.util.Result<dev.mcagora.land.LandService.RentResult>> f1 =
                    env.land.rent(g1.guildId(), TestEnv.uuid(2), cx, cz, 5, false, NOW);
            CompletableFuture<dev.mcagora.util.Result<dev.mcagora.land.LandService.RentResult>> f2 =
                    env.land.rent(g2id, TestEnv.uuid(5), cx, cz, 5, false, NOW);
            var r1 = f1.get(5, TimeUnit.SECONDS);
            var r2 = f2.get(5, TimeUnit.SECONDS);
            int wins = (r1.ok ? 1 : 0) + (r2.ok ? 1 : 0);
            assertEquals(1, wins, "同一区块两公会争租必须恰好成功一个");
            int winnerGuild = r1.ok ? g1.guildId() : g2id;
            assertEquals(winnerGuild, env.land.lease(ChunkMath.keyOf(cx, cz)).guildId());
            int loserGuild = r1.ok ? g2id : g1.guildId();
            assertEquals(100_000, env.cache.guild(loserGuild).fundCents());
        }
    }

    @Test
    void dynamicWarnLineThreeDaysRent() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var gs = setupGuild(env, 100_000);
            assertEquals(0, env.land.dailyRentOfGuild(gs.guildId()));
            TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(1), 1000, 1000, 1, false, NOW));
            assertEquals(500, env.land.dailyRentOfGuild(gs.guildId()));
            TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(1), 1001, 1000, 1, false, NOW));
            TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(1), 1002, 1000, 1, false, NOW));
            TestEnv.awaitOk(env.land.rent(gs.guildId(), TestEnv.uuid(1), 1000, 1001, 1, true, NOW));
            assertEquals(3L * 500 + 1500, env.land.dailyRentOfGuild(gs.guildId()));
            long warn = env.landRules.warnMultiplierDays() * env.land.dailyRentOfGuild(gs.guildId());
            assertEquals(3L * 3000, warn);
        }
    }

    @Test
    void releasedPlotRentableAgainByOtherGuild() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var g1 = setupGuild(env, 10_000);
            var r = TestEnv.awaitOk(env.land.rent(g1.guildId(), TestEnv.uuid(1), 4000, 4000, 1, false, NOW));
            long plot = r.value.plotKey();
            TestEnv.awaitOk(env.guilds.dissolve(g1.guildId(), "admin", true, NOW));
            var report = env.land.settleAll(NOW).get(5, TimeUnit.SECONDS);
            assertTrue(report.releasedPlots().contains(plot), "解散后日结应直接释放区块");
            assertNull(env.land.lease(plot), "释放直接删租约（不清容器）");
            env.seed(TestEnv.uuid(6), "leader3", 0);
            var g3 = TestEnv.awaitOk(env.guilds.create("admin", "第三公会", "T3", TestEnv.uuid(6), 0));
            env.addFunds(TestEnv.uuid(6), 100_000);
            TestEnv.awaitOk(env.guilds.donate(g3.value.id(), TestEnv.uuid(6), 100_000, 0));
            TestEnv.awaitOk(env.land.rent(g3.value.id(), TestEnv.uuid(6), 4000, 4000, 1, false, NOW));
        }
    }
}
