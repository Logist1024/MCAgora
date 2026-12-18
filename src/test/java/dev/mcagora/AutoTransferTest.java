package dev.mcagora;

import dev.mcagora.guild.Role;
import dev.mcagora.support.TestEnv;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** §3.5：会长连续 30 天未上线自动移交（职位最高 + 最近在线；无干部则交给最近在线的普通成员）。 */
class AutoTransferTest {

    private static final long DAY = 86_400_000L;

    @Test
    void transferToMostRecentOfficerAfter30Days() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t0 = 1_000_000L;
            UUID leader = TestEnv.uuid(1), offA = TestEnv.uuid(2), offB = TestEnv.uuid(3);
            env.seed(leader, "leader", t0);
            env.seed(offA, "offA", t0);
            env.seed(offB, "offB", t0);
            var g = TestEnv.awaitOk(env.guilds.create("admin", "公会", "G1", leader, t0));
            for (UUID u : new UUID[]{offA, offB}) {
                TestEnv.awaitOk(env.guilds.invite(g.value.id(), leader, u, t0));
                TestEnv.awaitOk(env.guilds.accept(u, null, t0));
            }
            TestEnv.awaitOk(env.guilds.promote(g.value.id(), leader, offA, t0));
            TestEnv.awaitOk(env.guilds.promote(g.value.id(), leader, offB, t0));

            // 两个干部都不在线；offB 最后在线更晚 → 选 offB
            env.seed(offA, "offA", t0 + 5 * DAY);
            env.seed(offB, "offB", t0 + 10 * DAY);

            var notices = env.guilds.autoTransferDue(t0 + 30 * DAY + 1000L, 30 * DAY).get();
            assertEquals(1, notices.size());
            assertEquals("公会", notices.get(0).guildName());

            var snap = env.cache.guild(g.value.id());
            assertEquals(offB, snap.leaderUuid());
            assertEquals(Role.LEADER, snap.roleOf(offB));
            assertEquals(Role.MEMBER, snap.roleOf(leader));

            // 移交后 leader last_seen 是旧的，但新会长刚上线 → 30 天内不再触发
            var again = env.guilds.autoTransferDue(t0 + 31 * DAY, 30 * DAY).get();
            assertTrue(again.isEmpty());
        }
    }

    @Test
    void fallbackToMostRecentMemberWhenNoOfficer() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t0 = 1_000_000L;
            UUID leader = TestEnv.uuid(1), m1 = TestEnv.uuid(2), m2 = TestEnv.uuid(3);
            env.seed(leader, "leader", t0);
            env.seed(m1, "m1", t0);
            env.seed(m2, "m2", t0);
            var g = TestEnv.awaitOk(env.guilds.create("admin", "公会", "G1", leader, t0));
            for (UUID u : new UUID[]{m1, m2}) {
                TestEnv.awaitOk(env.guilds.invite(g.value.id(), leader, u, t0));
                TestEnv.awaitOk(env.guilds.accept(u, null, t0));
            }
            env.seed(m1, "m1", t0 + 1 * DAY);
            env.seed(m2, "m2", t0 + 20 * DAY);

            var notices = env.guilds.autoTransferDue(t0 + 31 * DAY, 30 * DAY).get();
            assertEquals(1, notices.size());
            // 无干部 → 最近在线的普通成员 m2
            assertEquals(m2, env.cache.guild(g.value.id()).leaderUuid());
        }
    }

    @Test
    void recentlyActiveLeaderNotTransferred() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t0 = 1_000_000L;
            UUID leader = TestEnv.uuid(1), m1 = TestEnv.uuid(2);
            env.seed(leader, "leader", t0 + 29 * DAY); // 会长 29 天前在线
            env.seed(m1, "m1", t0 + 29 * DAY);
            var g = TestEnv.awaitOk(env.guilds.create("admin", "公会", "G1", leader, t0));
            TestEnv.awaitOk(env.guilds.invite(g.value.id(), leader, m1, t0));
            TestEnv.awaitOk(env.guilds.accept(m1, null, t0));

            List<?> notices = env.guilds.autoTransferDue(t0 + 30 * DAY, 30 * DAY).get();
            assertTrue(notices.isEmpty());
            assertEquals(leader, env.cache.guild(g.value.id()).leaderUuid());
        }
    }
}
