package dev.mcagora;

import dev.mcagora.guild.GuildRules;
import dev.mcagora.support.TestEnv;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** §3.3/§8.1：邀请制、5 分钟过期、已有公会无效、被踢 24h 全服冷却（可关）。 */
class InviteCooldownTest {

    @Test
    void inviteAcceptFlowAndPermissions() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t = 1000L;
            UUID leader = TestEnv.uuid(1), officer = TestEnv.uuid(2), member = TestEnv.uuid(3),
                    outsider = TestEnv.uuid(4);
            env.seed(leader, "l", t);
            env.seed(officer, "o", t);
            env.seed(member, "m", t);
            env.seed(outsider, "x", t);
            var g = TestEnv.awaitOk(env.guilds.create("admin", "公会", "G1", leader, t));
            TestEnv.awaitOk(env.guilds.invite(g.value.id(), leader, officer, t));
            TestEnv.awaitOk(env.guilds.accept(officer, null, t));

            // 成员没有邀请权限
            var noPerm = env.guilds.invite(g.value.id(), member, outsider, t).get();
            assertFalse(noPerm.ok);
            assertEquals("guild.invite-no-perm", noPerm.code);

            // 干部可以邀请（先升职）
            TestEnv.awaitOk(env.guilds.promote(g.value.id(), leader, officer, t));
            TestEnv.awaitOk(env.guilds.invite(g.value.id(), officer, outsider, t));

            // 重复邀请被拒
            var dup = env.guilds.invite(g.value.id(), leader, outsider, t).get();
            assertFalse(dup.ok);
            assertEquals("guild.invite-duplicate", dup.code);

            TestEnv.awaitOk(env.guilds.accept(outsider, null, t));
            // 会长 + 干部 + 被邀请的局外人 = 3（member 全程未入会，仅验证其无邀请权限）
            assertEquals(3, env.cache.guild(g.value.id()).memberCount());
        }
    }

    @Test
    void inviteExpiresAfterFiveMinutes() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t0 = 1_000_000L;
            UUID leader = TestEnv.uuid(1), invitee = TestEnv.uuid(2);
            env.seed(leader, "l", t0);
            env.seed(invitee, "i", t0);
            var g = TestEnv.awaitOk(env.guilds.create("admin", "公会", "G1", leader, t0));
            TestEnv.awaitOk(env.guilds.invite(g.value.id(), leader, invitee, t0));

            // 4 分 59 秒仍有效
            TestEnv.awaitOk(env.guilds.accept(invitee, null, t0 + 4 * 60_000L + 59_000L));
            // 退会后重新邀请：过期（6 分钟后）接受失败
            TestEnv.awaitOk(env.guilds.leave(g.value.id(), invitee, t0 + 5 * 60_000L));
            TestEnv.awaitOk(env.guilds.invite(g.value.id(), leader, invitee, t0 + 5 * 60_000L + 1000L));
            var expired = env.guilds.accept(invitee, null, t0 + 11 * 60_000L + 1001L).get();
            assertFalse(expired.ok);
            assertEquals("guild.invite-expired", expired.code);
        }
    }

    @Test
    void inviteInvalidWhenTargetInGuild() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t = 1000L;
            UUID l1 = TestEnv.uuid(1), m1 = TestEnv.uuid(2), l2 = TestEnv.uuid(3);
            env.seed(l1, "l1", t);
            env.seed(m1, "m1", t);
            env.seed(l2, "l2", t);
            var g1 = TestEnv.awaitOk(env.guilds.create("admin", "公会一", "G1", l1, t));
            var g2 = TestEnv.awaitOk(env.guilds.create("admin", "公会二", "G2", l2, t));
            TestEnv.awaitOk(env.guilds.invite(g1.value.id(), l1, m1, t));
            TestEnv.awaitOk(env.guilds.accept(m1, null, t));
            // 对方已有公会 → 邀请无效
            var r = env.guilds.invite(g2.value.id(), l2, m1, t).get();
            assertFalse(r.ok);
            assertEquals("guild.invite-target-in-guild", r.code);
            assertEquals("公会一", r.args[0]);
        }
    }

    @Test
    void kickCooldownBlocksAllGuildsFor24h() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t = 1000L;
            UUID l1 = TestEnv.uuid(1), l2 = TestEnv.uuid(3), kicked = TestEnv.uuid(2);
            env.seed(l1, "l1", t);
            env.seed(kicked, "k", t);
            env.seed(l2, "l2", t);
            var g1 = TestEnv.awaitOk(env.guilds.create("admin", "公会一", "G1", l1, t));
            var g2 = TestEnv.awaitOk(env.guilds.create("admin", "公会二", "G2", l2, t));
            TestEnv.awaitOk(env.guilds.invite(g1.value.id(), l1, kicked, t));
            TestEnv.awaitOk(env.guilds.accept(kicked, null, t));

            // 踢出（会长踢普通成员）
            TestEnv.awaitOk(env.guilds.kick(g1.value.id(), l1, kicked, t));
            assertEquals(1, env.cache.guild(g1.value.id()).memberCount());

            // 24h 内任何公会都不能邀请
            var blocked = env.guilds.invite(g2.value.id(), l2, kicked, t + 3600_000L).get();
            assertFalse(blocked.ok);
            assertEquals("guild.invite-target-cooldown", blocked.code);

            // 24h 后恢复
            TestEnv.awaitOk(env.guilds.invite(g2.value.id(), l2, kicked,
                    t + 24 * 3600_000L + 1000L));
        }
    }

    @Test
    void officerCanOnlyKickMembers() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t = 1000L;
            UUID leader = TestEnv.uuid(1), officer = TestEnv.uuid(2), member = TestEnv.uuid(3);
            env.seed(leader, "l", t);
            env.seed(officer, "o", t);
            env.seed(member, "m", t);
            var g = TestEnv.awaitOk(env.guilds.create("admin", "公会", "G1", leader, t));
            for (UUID u : new UUID[]{officer, member}) {
                TestEnv.awaitOk(env.guilds.invite(g.value.id(), leader, u, t));
                TestEnv.awaitOk(env.guilds.accept(u, null, t));
            }
            TestEnv.awaitOk(env.guilds.promote(g.value.id(), leader, officer, t));

            // 干部踢干部 → 拒绝
            var no = env.guilds.kick(g.value.id(), officer, officer, t).get();
            assertFalse(no.ok); // 自己
            var no2 = env.guilds.kick(g.value.id(), officer, leader, t).get();
            assertFalse(no2.ok); // 干部踢会长
            // 干部踢普通成员 → 允许
            TestEnv.awaitOk(env.guilds.kick(g.value.id(), officer, member, t));
            // 会长踢干部 → 允许
            TestEnv.awaitOk(env.guilds.kick(g.value.id(), leader, officer, t));
        }
    }

    @Test
    void cooldownDisabledByConfig() throws Exception {
        GuildRules noCooldown = new GuildRules(2, 12, 2, 5, 30, 5,
                5 * 60_000L, false, 24 * 3_600_000L, 30, 7,
                new BigDecimal("0.002"), new BigDecimal("0.005"));
        try (TestEnv env = TestEnv.create(noCooldown)) {
            long t = 1000L;
            UUID l1 = TestEnv.uuid(1), l2 = TestEnv.uuid(3), kicked = TestEnv.uuid(2);
            env.seed(l1, "l1", t);
            env.seed(kicked, "k", t);
            env.seed(l2, "l2", t);
            var g1 = TestEnv.awaitOk(env.guilds.create("admin", "公会一", "G1", l1, t));
            var g2 = TestEnv.awaitOk(env.guilds.create("admin", "公会二", "G2", l2, t));
            TestEnv.awaitOk(env.guilds.invite(g1.value.id(), l1, kicked, t));
            TestEnv.awaitOk(env.guilds.accept(kicked, null, t));
            TestEnv.awaitOk(env.guilds.kick(g1.value.id(), l1, kicked, t));
            // 冷却关闭 → 立即可被邀请
            TestEnv.awaitOk(env.guilds.invite(g2.value.id(), l2, kicked, t + 1000L));
            assertTrue(env.cache.kickCooldown(kicked) == null);
        }
    }
}
