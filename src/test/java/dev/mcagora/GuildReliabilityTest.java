package dev.mcagora;

import dev.mcagora.economy.Ledger;
import dev.mcagora.guild.GuildService;
import dev.mcagora.support.TestEnv;
import dev.mcagora.util.Result;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 写队列和 SQLite 的隔离回归；不依赖真实服务器时钟或公会数据。 */
class GuildReliabilityTest {
    private static final long NOW = TestEnv.millis("2026-12-20T12:00");
    private static final long DAY = 86_400_000L;
    private static final UUID LEADER = TestEnv.uuid(1), MEMBER = TestEnv.uuid(2);

    private int createGuild(TestEnv env) throws Exception {
        env.seed(LEADER, "leader", NOW);
        env.seed(MEMBER, "member", NOW);
        int id = TestEnv.awaitOk(env.guilds.create("admin", "测试公会", "G1", LEADER, NOW)).value.id();
        TestEnv.awaitOk(env.guilds.invite(id, LEADER, MEMBER, NOW));
        TestEnv.awaitOk(env.guilds.accept(MEMBER, id, NOW));
        return id;
    }

    private void setup(TestEnv env, String... sql) throws Exception {
        assertTrue(env.queue.joinNow(c -> {
            try (var st = c.createStatement()) {
                for (String statement : sql) st.execute(statement);
            }
            return Result.success(null);
        }).ok);
    }

    @Test
    void dissolveRollbackKeepsBalanceFundAndMembers() throws Exception {
        try (var env = TestEnv.create()) {
            int id = createGuild(env);
            env.addFunds(LEADER, 12_000);
            TestEnv.awaitOk(env.guilds.donate(id, LEADER, 12_000, NOW));
            var before = env.cache.guild(id);
            assertEquals(12_000, before.fundCents());
            assertEquals(0, env.balanceOf(LEADER));
            setup(env, """
                    CREATE TEMP TRIGGER reject_dissolve BEFORE UPDATE OF dissolved ON guilds
                    WHEN NEW.dissolved = 1 BEGIN SELECT RAISE(ABORT, 'M1 dissolve'); END
                    """);
            var result = env.guilds.dissolve(id, LEADER.toString(), false, NOW).get(5, TimeUnit.SECONDS);
            assertEquals("error.internal", result.code);
            var balance = env.queue.joinNow(c -> Result.success(Ledger.balanceOf(c, LEADER)));
            assertTrue(balance.ok);
            assertEquals(0, balance.value);
            var snapshot = env.queue.joinNow(c -> Result.success(GuildService.snapshotOf(c, id)));
            assertTrue(snapshot.ok);
            assertEquals(before, snapshot.value);
            assertEquals(before, env.cache.guild(id));
            assertEquals(balance.value, env.balanceOf(LEADER), "回滚后会长缓存必须等于库内余额");
            TestEnv.awaitOk(env.guilds.setFee(id, LEADER, true, 1, NOW));
            assertEquals(0, env.balanceOf(LEADER), "下一笔提交不能发布旧补丁");
            env.guilds.loadCacheNow();
            assertEquals(0, env.balanceOf(LEADER));
            assertEquals(12_000, env.cache.guild(id).fundCents());
        }
    }

    @Test
    void commitFailureDoesNotPublishDonation() throws Exception {
        try (var env = TestEnv.create()) {
            int id = createGuild(env);
            env.addFunds(LEADER, 1_000);
            // 外键在 COMMIT 才检查：业务 SQL 全部成功仍不能发布缓存。
            setup(env, "CREATE TEMP TABLE parent(id INTEGER PRIMARY KEY)",
                    "CREATE TEMP TABLE child(id INTEGER REFERENCES parent(id) DEFERRABLE INITIALLY DEFERRED)",
                    """
                    CREATE TEMP TRIGGER reject_commit AFTER INSERT ON audit_log
                    WHEN NEW.action='FUND_DONATE' BEGIN INSERT INTO child VALUES(1); END
                    """);
            var result = env.guilds.donate(id, LEADER, 500, NOW).get(5, TimeUnit.SECONDS);
            assertEquals("error.internal", result.code);
            assertEquals(0, env.cache.guild(id).fundCents());
            assertEquals(1_000, env.balanceOf(LEADER));
            setup(env, "DROP TRIGGER reject_commit");
            TestEnv.awaitOk(env.guilds.donate(id, LEADER, 100, NOW));
            assertEquals(100, env.cache.guild(id).fundCents());
            assertEquals(900, env.balanceOf(LEADER));
        }
    }

    @Test
    void kickAuditFailureDoesNotPublishCooldown() throws Exception {
        try (var env = TestEnv.create()) {
            int id = createGuild(env);
            setup(env, """
                    CREATE TEMP TRIGGER reject_kick BEFORE INSERT ON audit_log
                    WHEN NEW.action='GUILD_KICK' BEGIN SELECT RAISE(ABORT, 'M1 kick'); END
                    """);
            assertEquals("error.internal", env.guilds.kick(id, LEADER, MEMBER, NOW).get(5, TimeUnit.SECONDS).code);
            assertNotNull(env.cache.guild(id).member(MEMBER));
            assertNull(env.cache.kickCooldown(MEMBER));
        }
    }

    @Test
    void dormantGuildDoesNotRotateLeaders() throws Exception {
        try (var env = TestEnv.create()) {
            int id = createGuild(env);
            List<UUID> leaders = new ArrayList<>();
            int notices = 0;
            for (int i = 0; i < 3; i++) {
                notices += env.guilds.autoTransferDue(NOW + 31 * DAY + i * 60_000L, 30 * DAY)
                        .get(5, TimeUnit.SECONDS).size();
                leaders.add(env.cache.guild(id).leaderUuid());
            }
            assertEquals(List.of(LEADER, LEADER, LEADER), leaders);
            assertEquals(0, notices);
            var actual = env.queue.joinNow(c -> Result.success(GuildService.snapshotOf(c, id)));
            assertTrue(actual.ok);
            assertEquals(LEADER, actual.value.leaderUuid());
        }
    }

    @Test
    void dormantOfficerCannotOutrankActiveMember() throws Exception {
        try (var env = TestEnv.create()) {
            int id = createGuild(env);
            TestEnv.awaitOk(env.guilds.promote(id, LEADER, MEMBER, NOW));
            UUID active = TestEnv.uuid(3);
            env.seed(active, "active", NOW + DAY);
            TestEnv.awaitOk(env.guilds.invite(id, LEADER, active, NOW + DAY));
            TestEnv.awaitOk(env.guilds.accept(active, id, NOW + DAY));
            assertEquals(1, env.guilds.autoTransferDue(NOW + 30 * DAY, 30 * DAY).get(5, TimeUnit.SECONDS).size());
            assertEquals(active, env.cache.guild(id).leaderUuid());
        }
    }

    @Test
    void donationRechecksMembershipAmountAndOverflow() throws Exception {
        try (var env = TestEnv.create()) {
            int id = createGuild(env);
            env.addFunds(MEMBER, 500);
            assertEquals("guild.deposit-invalid", env.guilds.donate(id, MEMBER, -1, NOW).get().code);
            assertEquals("guild.deposit-invalid", env.guilds.donate(id, MEMBER, 0, NOW).get().code);
            setup(env, "UPDATE guilds SET fund_cents = 9223372036854775807");
            env.guilds.loadCacheNow(NOW);
            assertEquals("guild.deposit-invalid", env.guilds.donate(id, MEMBER, 1, NOW).get().code);
            var refund = env.queue.submitTx(c -> {
                GuildService.creditFund(c, id, 1, NOW, "server", "TEST", "overflow");
                return Result.success(null);
            }).get(5, TimeUnit.SECONDS);
            assertEquals("error.internal", refund.code);
            TestEnv.awaitOk(env.guilds.leave(id, MEMBER, NOW));
            assertEquals("guild.not-in", env.guilds.donate(id, MEMBER, 1, NOW).get().code);
            assertEquals(Long.MAX_VALUE, env.cache.guild(id).fundCents());
            assertEquals(500, env.balanceOf(MEMBER));
        }
    }

    @Test
    void failedTransferBatchDoesNotPublishAnyLeadershipChange() throws Exception {
        try (var env = TestEnv.create()) {
            int first = createGuild(env);
            UUID other = TestEnv.uuid(3), next = TestEnv.uuid(4);
            env.seed(other, "other", NOW);
            env.seed(next, "next", NOW);
            int second = TestEnv.awaitOk(env.guilds.create("admin", "第二公会", "G2", other, NOW)).value.id();
            TestEnv.awaitOk(env.guilds.invite(second, other, next, NOW));
            TestEnv.awaitOk(env.guilds.accept(next, second, NOW));
            env.seed(MEMBER, "member", NOW + 20 * DAY);
            env.seed(next, "next", NOW + 20 * DAY);
            setup(env, """
                    CREATE TEMP TRIGGER reject_second BEFORE INSERT ON audit_log
                    WHEN NEW.action='LEADER_AUTOTRANSFER'
                      AND EXISTS (SELECT 1 FROM audit_log WHERE action='LEADER_AUTOTRANSFER')
                    BEGIN SELECT RAISE(ABORT, 'M1 transfer batch'); END
                    """);
            assertThrows(ExecutionException.class, () ->
                    env.guilds.autoTransferDue(NOW + 31 * DAY, 30 * DAY).get(5, TimeUnit.SECONDS));
            assertEquals(LEADER, env.cache.guild(first).leaderUuid());
            assertEquals(other, env.cache.guild(second).leaderUuid());
            setup(env, "DROP TRIGGER reject_second");
            assertEquals(2, env.guilds.autoTransferDue(NOW + 31 * DAY, 30 * DAY).get(5, TimeUnit.SECONDS).size());
            assertEquals(MEMBER, env.cache.guild(first).leaderUuid());
            assertEquals(next, env.cache.guild(second).leaderUuid());
        }
    }

    @Test
    void cacheWarmupFailureIsVisibleAndPreservesOldSnapshot() throws Exception {
        try (var env = TestEnv.create()) {
            int id = createGuild(env);
            var before = env.cache.guild(id);
            setup(env, "CREATE TEMP TABLE guilds(bad_column TEXT)");
            assertThrows(IllegalStateException.class, env.guilds::loadCacheNow);
            assertEquals(before, env.cache.guild(id));
        }
    }

    @Test
    void dissolveRevokesInvitationsForNonMembers() throws Exception {
        try (var env = TestEnv.create()) {
            int id = createGuild(env);
            UUID invitee = TestEnv.uuid(3);
            env.seed(invitee, "invitee", NOW);
            TestEnv.awaitOk(env.guilds.invite(id, LEADER, invitee, NOW));
            assertEquals(1, env.cache.invitesOf(invitee).size());
            TestEnv.awaitOk(env.guilds.dissolve(id, LEADER.toString(), false, NOW));
            assertTrue(env.cache.invitesOf(invitee).isEmpty());
        }
    }
}
