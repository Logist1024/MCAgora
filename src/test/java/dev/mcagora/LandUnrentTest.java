package dev.mcagora;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.land.ChunkMath;
import dev.mcagora.support.TestEnv;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 决策 D-044：主动退租——剩余整天数（paid_until_day − 今天）× 日租，退回公会资金池；删租约、写审计。 */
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
