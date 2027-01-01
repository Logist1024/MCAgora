package dev.mcagora;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.land.ChunkMath;
import dev.mcagora.land.LandRules;
import dev.mcagora.land.LandService;
import dev.mcagora.support.TestEnv;
import dev.mcagora.util.Result;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 主动退租：仅将剩余整天的分段实付金额退回公会资金池；删租约、写审计。 */
class LandUnrentTest {

    private static final long RENT_TIME = TestEnv.millis("2026-12-05T12:00");

    /** 建会 + 会长充值 + 租 (1000,1000) 6 天普通（30.00）；返回 {guildId, plotKey}。 */
    private long[] setup(TestEnv env, long fundCents) throws Exception {
        env.seed(TestEnv.uuid(1), "leader", 0);
        env.seed(TestEnv.uuid(2), "officer", 0);
        var g = TestEnv.awaitOk(env.guilds.create("admin", "测试公会", "TG", TestEnv.uuid(1), 0));
        int gid = g.value.id();
        TestEnv.awaitOk(env.guilds.invite(gid, TestEnv.uuid(1), TestEnv.uuid(2), 0));
        TestEnv.awaitOk(env.guilds.accept(TestEnv.uuid(2), gid, 0));
        env.addFunds(TestEnv.uuid(1), fundCents);
        TestEnv.awaitOk(env.guilds.donate(gid, TestEnv.uuid(1), fundCents, 0));
        var r = TestEnv.awaitOk(env.land.rent(gid, TestEnv.uuid(1), 1000, 1000, 6, false, RENT_TIME));
        return new long[]{gid, r.value.plotKey()};
    }

    @Test
    void unrentRefundsRemainingDaysToFundPool() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long[] s = setup(env, 100_000);
            int gid = (int) s[0];
            long plot = s[1];
            assertEquals(97_000, env.cache.guild(gid).fundCents());
            // 同日退租：paid_until=12-10，今天=12-05 → 剩余 5 天 × 5.00 = 25.00
            var r = TestEnv.awaitOk(env.land.unrent(gid, TestEnv.uuid(1), plot,
                    TestEnv.millis("2026-12-05T15:00"))).value;
            assertEquals(5, r.refundDays());
            assertEquals(2500, r.refundCents());
            assertEquals(99_500, env.cache.guild(gid).fundCents(), "退款已退回公会资金池");
            assertNull(env.land.lease(plot), "退租删除租约");
            long unrentAudit = env.queue.joinNow(conn -> {
                try (var ps = conn.prepareStatement(
                        "SELECT COUNT(*) FROM audit_log WHERE action=?")) {
                    ps.setString(1, AuditLog.LAND_UNRENT);
                    try (var rs = ps.executeQuery()) {
                        return dev.mcagora.util.Result.success(rs.next() ? rs.getLong(1) : 0L);
                    }
                }
            }).value;
            assertEquals(1, unrentAudit);
        }
    }

    @Test
    void priceIncreaseCannotMintRefund() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long[] s = setup(env, 10_000);
            int gid = (int) s[0];
            LandService repriced = repriced(env);
            var r = TestEnv.awaitOk(repriced.unrent(gid, TestEnv.uuid(1), s[1], RENT_TIME)).value;
            assertEquals(2500, r.refundCents());
            assertFund(env, gid, 9500);
            assertEquals("land.plot-free", repriced.unrent(gid, TestEnv.uuid(1), s[1], RENT_TIME)
                    .get(5, TimeUnit.SECONDS).code);
            assertFund(env, gid, 9500);
            var audit = env.queue.joinNow(c -> {
                try (var ps = c.prepareStatement("SELECT id, amount_cents, target FROM audit_log WHERE action=?")) {
                    ps.setString(1, AuditLog.LAND_UNRENT);
                    try (var rs = ps.executeQuery()) {
                        return Result.success(rs.next() && rs.getLong(1) > 0 && rs.getLong(2) == 2500
                                && ("guild:" + gid).equals(rs.getString(3)) && !rs.next());
                    }
                }
            });
            assertTrue(audit.ok && audit.value, "重复退租只有一条对应退款凭证");
        }
    }

    private static LandService repriced(TestEnv env) throws Exception {
        var rules = new LandRules("world", 0, 0, 16, 128, 1000, 1500, 0, 0, 30, 3, true, 3, true);
        var land = new LandService(env.db, env.queue, () -> rules, () -> TestEnv.ZONE, env.cache::putGuild);
        land.loadCacheNow();
        return land;
    }

    private static void assertFund(TestEnv env, int guildId, long cents) throws Exception {
        assertEquals(cents, env.cache.guild(guildId).fundCents());
        var stored = env.queue.joinNow(conn -> {
            try (var ps = conn.prepareStatement("SELECT fund_cents FROM guilds WHERE id=?")) {
                ps.setInt(1, guildId);
                try (var rs = ps.executeQuery()) {
                    return Result.success(rs.next() ? rs.getLong(1) : -1L);
                }
            }
        });
        assertTrue(stored.ok);
        assertEquals(cents, stored.value);
    }

    @Test
    void renewalCostsSurviveRestartAndAnotherReprice() throws Exception {
        var first = TestEnv.create();
        long[] s;
        try (first) {
            s = setup(first, 10_000);
            TestEnv.awaitOk(repriced(first).renew((int) s[0], TestEnv.uuid(1), s[1], 2, RENT_TIME));
            assertFund(first, (int) s[0], 5000);
            first.deleteOnClose = false;
        }
        try (var env = TestEnv.open(first.dbFile, first.rules)) {
            int gid = (int) s[0];
            // 12-09、10 按原价 5.00，11、12 按续租价 10.00，重启后配置又恢复为 5.00。
            var r = TestEnv.awaitOk(env.land.unrent(gid, TestEnv.uuid(1), s[1],
                    TestEnv.millis("2026-12-08T23:59"))).value;
            assertEquals(4, r.refundDays());
            assertEquals(3000, r.refundCents());
            assertFund(env, gid, 8000);
        }
    }

    @Test
    void missingPrepaidEvidenceKeepsLeaseUntilRemainingDaysCovered() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long[] s = setup(env, 10_000);
            int gid = (int) s[0];
            // 模拟从 v4 升级：已有租约的历史实付成本未知，不按新费率猜测。
            assertTrue(env.queue.joinNow(c -> {
                try (var ps = c.createStatement()) {
                    return Result.success(ps.executeUpdate("DELETE FROM land_lease_costs") == 1);
                }
            }).value);
            var land = repriced(env);
            TestEnv.awaitOk(land.renew(gid, TestEnv.uuid(1), s[1], 2, RENT_TIME));
            var lease = land.lease(s[1]);
            assertEquals("land.refund-review", land.unrent(gid, TestEnv.uuid(1), s[1], RENT_TIME)
                    .get(5, TimeUnit.SECONDS).code);
            assertEquals(lease, land.lease(s[1]));
            assertFund(env, gid, 5000);
            var r = TestEnv.awaitOk(land.unrent(gid, TestEnv.uuid(1), s[1],
                    TestEnv.millis("2026-12-10T00:00"))).value;
            assertEquals(2000, r.refundCents());
            assertFund(env, gid, 7000);
        }
    }

    @Test
    void failedRefundRollsBackCostsAndReleasingDoesNotLeakOldPrice() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long[] s = setup(env, 10_000);
            int gid = (int) s[0];
            var oldLease = env.land.lease(s[1]);
            assertTrue(env.queue.joinNow(c -> {
                try (var stmt = c.createStatement()) {
                    stmt.execute("""
                            CREATE TEMP TRIGGER reject_refund AFTER DELETE ON land_leases
                            BEGIN SELECT RAISE(ABORT, 'M1: reject lease removal'); END
                            """);
                }
                return Result.success(null);
            }).ok);
            assertEquals("error.internal", env.land.unrent(gid, TestEnv.uuid(1), s[1], RENT_TIME)
                    .get(5, TimeUnit.SECONDS).code);
            assertEquals(oldLease, env.land.lease(s[1]));
            assertFund(env, gid, 7000);
            assertTrue(env.queue.joinNow(c -> {
                try (var stmt = c.createStatement()) {
                    stmt.execute("DROP TRIGGER reject_refund");
                }
                return Result.success(null);
            }).ok);
            var land = repriced(env);
            assertEquals(2500, TestEnv.awaitOk(land.unrent(gid, TestEnv.uuid(1), s[1], RENT_TIME)).value.refundCents());
            TestEnv.awaitOk(land.rent(gid, TestEnv.uuid(1), 1000, 1000, 6, false, RENT_TIME));
            assertEquals(5000, TestEnv.awaitOk(land.unrent(gid, TestEnv.uuid(1), s[1], RENT_TIME)).value.refundCents());
            assertFund(env, gid, 8500);
        }
    }

    @Test
    void unrentLastDayRefundsZero() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long[] s = setup(env, 100_000);
            int gid = (int) s[0];
            long plot = s[1];
            // 到期当天退租：paid_until == 今天 → 0 天
            var r = TestEnv.awaitOk(env.land.unrent(gid, TestEnv.uuid(1), plot,
                    TestEnv.millis("2026-12-10T09:00"))).value;
            assertEquals(0, r.refundDays());
            assertEquals(0, r.refundCents());
            assertNull(env.land.lease(plot));
        }
    }

    @Test
    void memberCannotUnrent() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long[] s = setup(env, 100_000);
            int gid = (int) s[0];
            long plot = s[1];
            assertEquals("land.no-perm",
                    env.land.unrent(gid, TestEnv.uuid(3), plot, RENT_TIME)
                            .get(5, TimeUnit.SECONDS).code);
        }
    }

    @Test
    void unrentFreeChunkFails() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long[] s = setup(env, 100_000);
            int gid = (int) s[0];
            assertEquals("land.plot-free",
                    env.land.unrent(gid, TestEnv.uuid(1), ChunkMath.keyOf(2000, 2000), RENT_TIME)
                            .get(5, TimeUnit.SECONDS).code);
        }
    }
}
