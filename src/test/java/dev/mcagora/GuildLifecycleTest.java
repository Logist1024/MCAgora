package dev.mcagora;

import dev.mcagora.guild.Role;
import dev.mcagora.support.TestEnv;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 公会生命周期：创建唯一性、升降职上限、转让、退会限制、解散退还（§3.2~§3.8）。 */
class GuildLifecycleTest {

    @Test
    void createNameTagUniqueCaseInsensitive() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t = 1000L;
            for (int i = 1; i <= 3; i++) env.seed(TestEnv.uuid(i), "p" + i, t);
            TestEnv.awaitOk(env.guilds.create("admin", "星辰", "STAR", TestEnv.uuid(1), t));
            // 名字不区分大小写唯一
            var dup1 = env.guilds.create("admin", "星辰", "MOON", TestEnv.uuid(2), t).get();
            assertFalse(dup1.ok);
            // 标签不区分大小写唯一
            var dup2 = env.guilds.create("admin", "月亮", "star", TestEnv.uuid(2), t).get();
            assertFalse(dup2.ok);
            // 会长已在公会
            var dup3 = env.guilds.create("admin", "月亮", "MOON", TestEnv.uuid(1), t).get();
            assertFalse(dup3.ok);
            assertEquals("guild.leader-in-guild", dup3.code);
        }
    }

    @Test
    void promoteOfficerCapFive() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t = 1000L;
            UUID leader = TestEnv.uuid(1);
            env.seed(leader, "leader", t);
            var g = TestEnv.awaitOk(env.guilds.create("admin", "测试", "TEST", leader, t));
            for (int i = 2; i <= 7; i++) {
                env.seed(TestEnv.uuid(i), "m" + i, t);
                TestEnv.awaitOk(env.guilds.invite(g.value.id(), leader, TestEnv.uuid(i), t));
                TestEnv.awaitOk(env.guilds.accept(TestEnv.uuid(i), null, t));
            }
            // 5 名干部上限（成员 2~6），第 6 个（成员 7）应失败
            for (int i = 2; i <= 6; i++) {
                TestEnv.awaitOk(env.guilds.promote(g.value.id(), leader, TestEnv.uuid(i), t));
            }
            var fail = env.guilds.promote(g.value.id(), leader, TestEnv.uuid(7), t).get();
            assertFalse(fail.ok);
            assertEquals("guild.promote-officer-full", fail.code);

            // 降职后再升成功
            TestEnv.awaitOk(env.guilds.demote(g.value.id(), leader, TestEnv.uuid(2), t));
            TestEnv.awaitOk(env.guilds.promote(g.value.id(), leader, TestEnv.uuid(7), t));
        }
    }

    @Test
    void onlyLeaderPromotesAndTransfers() throws Exception {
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

            // 干部尝试升职 → 拒绝
            var noPerm = env.guilds.promote(g.value.id(), officer, member, t).get();
            assertFalse(noPerm.ok);
            assertEquals("guild.promote-no-perm", noPerm.code);

            // 干部尝试转让 → 拒绝
            var noTransfer = env.guilds.transfer(g.value.id(), officer.toString(), member,
                    false, "GUILD_TRANSFER", t).get();
            assertFalse(noTransfer.ok);

            // 转让后：新会长是 LEADER，原会长变 MEMBER
            TestEnv.awaitOk(env.guilds.transfer(g.value.id(), leader.toString(), officer,
                    false, "GUILD_TRANSFER", t));
            var snap = env.cache.guild(g.value.id());
            assertEquals(Role.LEADER, snap.roleOf(officer));
            assertEquals(Role.MEMBER, snap.roleOf(leader));
            assertEquals(officer, snap.leaderUuid());
        }
    }

    @Test
    void leaderCannotLeave() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t = 1000L;
            UUID leader = TestEnv.uuid(1);
            env.seed(leader, "leader", t);
            var g = TestEnv.awaitOk(env.guilds.create("admin", "公会", "G1", leader, t));
            var r = env.guilds.leave(g.value.id(), leader, t).get();
            assertFalse(r.ok);
            assertEquals("guild.leave-leader", r.code);
        }
    }

    @Test
    void dissolveRefundsFundToIncumbentLeader() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t = 1000L;
            UUID oldLeader = TestEnv.uuid(1), newLeader = TestEnv.uuid(2);
            env.seed(oldLeader, "old", t);
            env.seed(newLeader, "new", t);
            var g = TestEnv.awaitOk(env.guilds.create("admin", "公会", "G1", oldLeader, t));
            TestEnv.awaitOk(env.guilds.invite(g.value.id(), oldLeader, newLeader, t));
            TestEnv.awaitOk(env.guilds.accept(newLeader, null, t));

            // 捐献 10.00 入池
            env.addFunds(oldLeader, 1000L);
            TestEnv.awaitOk(env.guilds.donate(g.value.id(), oldLeader, 1000L, t));
            assertEquals(1000L, env.cache.guild(g.value.id()).fundCents());
            assertEquals(0L, env.balanceOf(oldLeader));

            // 转让给 newLeader（§3.7：退还给"解散生效时刻的现任会长"）
            TestEnv.awaitOk(env.guilds.transfer(g.value.id(), oldLeader.toString(), newLeader,
                    false, "GUILD_TRANSFER", t));

            var stale = env.guilds.dissolve(g.value.id(), oldLeader.toString(), false, t).get();
            assertEquals("guild.dissolve-no-perm", stale.code, "转让后旧会长不能沿用解散确认");
            var d = TestEnv.awaitOk(env.guilds.dissolve(g.value.id(), newLeader.toString(), false, t));
            assertEquals(1000L, d.value.fundCents());
            assertEquals(newLeader, d.value.leaderUuid());
            assertEquals(1000L, env.balanceOf(newLeader));
            assertEquals(0L, env.balanceOf(oldLeader));
            assertNull(env.cache.guild(g.value.id()));
        }
    }

    @Test
    void fundDonateGoesToPoolNotWithdrawable() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t = 1000L;
            UUID leader = TestEnv.uuid(1);
            env.seed(leader, "leader", t);
            var g = TestEnv.awaitOk(env.guilds.create("admin", "公会", "G1", leader, t));
            env.addFunds(leader, 500L);

            var d = TestEnv.awaitOk(env.guilds.donate(g.value.id(), leader, 500L, t));
            assertEquals(500L, d.value.newFundCents());
            assertEquals(0L, d.value.newBalanceCents());

            // 存入即属公会、不可提取：不存在任何"从资金池取回"的服务方法（编译期保证），
            // 这里验证唯一出口是解散退还。
            assertNotNull(env.cache.guild(g.value.id()));
            assertEquals(500L, env.cache.guild(g.value.id()).fundCents());

            // 余额不足捐献失败
            var fail = env.guilds.donate(g.value.id(), leader, 1L, t).get();
            assertFalse(fail.ok);
            assertEquals("guild.deposit-insufficient", fail.code);
            assertTrue(fail.args.length > 0);
        }
    }

    @Test
    void feeSetOnlyByLeader() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t = 1000L;
            UUID leader = TestEnv.uuid(1), member = TestEnv.uuid(2);
            env.seed(leader, "l", t);
            env.seed(member, "m", t);
            var g = TestEnv.awaitOk(env.guilds.create("admin", "公会", "G1", leader, t));
            TestEnv.awaitOk(env.guilds.invite(g.value.id(), leader, member, t));
            TestEnv.awaitOk(env.guilds.accept(member, null, t));

            // 成员设置费率 → 拒绝
            var no = env.guilds.setFee(g.value.id(), member, true, 10, t).get();
            assertFalse(no.ok);
            assertEquals("guild.fee-no-perm", no.code);

            // 新公会默认：干部 0.2% / 成员 0.5%（§8.2）
            assertEquals(2, env.cache.guild(g.value.id()).officerFeePermille());
            assertEquals(5, env.cache.guild(g.value.id()).memberFeePermille());
            // 会长设置干部 3% 成员 0（permille 30 / 0）
            TestEnv.awaitOk(env.guilds.setFee(g.value.id(), leader, true, 30, t));
            TestEnv.awaitOk(env.guilds.setFee(g.value.id(), leader, false, 0, t));
            var snap = env.cache.guild(g.value.id());
            assertEquals(30, snap.officerFeePermille());
            assertEquals(0, snap.memberFeePermille());
        }
    }

    @Test
    void feeRejectsOutOfRangeAtServiceLayer() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t = 1000L;
            UUID leader = TestEnv.uuid(1);
            env.seed(leader, "leader", t);
            var g = TestEnv.awaitOk(env.guilds.create("admin", "公会", "G1", leader, t));
            // 网页 API 曾绕过游戏内命令的 0~50‰ 校验直接调用 setFee；服务层必须兜底。
            var over = env.guilds.setFee(g.value.id(), leader, true, 51, t).get();
            assertFalse(over.ok);
            assertEquals("guild.fee-invalid", over.code);
            var negative = env.guilds.setFee(g.value.id(), leader, false, -1, t).get();
            assertFalse(negative.ok);
            assertEquals("guild.fee-invalid", negative.code);
            var snap = env.cache.guild(g.value.id());
            assertEquals(2, snap.officerFeePermille(), "非法费率不得改动库内/缓存值");
            assertEquals(5, snap.memberFeePermille());
            // 边界 0 与 50 仍允许
            TestEnv.awaitOk(env.guilds.setFee(g.value.id(), leader, true, 50, t));
            TestEnv.awaitOk(env.guilds.setFee(g.value.id(), leader, false, 0, t));
            assertEquals(50, env.cache.guild(g.value.id()).officerFeePermille());
            assertEquals(0, env.cache.guild(g.value.id()).memberFeePermille());
        }
    }

    // ---------- 解散释放名字/标签 + 资金池清零（D-032） ----------

    /** D-032：解散后资金池在行上清零；名字与标签被释放，新公会可以重新使用（不区分大小写）。 */
    @Test
    void dissolveReleasesNameTagAndZeroesFund() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t = 1000L;
            UUID first = TestEnv.uuid(1), second = TestEnv.uuid(2);
            env.seed(first, "first", t);
            env.seed(second, "second", t);
            var g = TestEnv.awaitOk(env.guilds.create("admin", "星辰", "STAR", first, t));
            env.addFunds(first, 700L);
            TestEnv.awaitOk(env.guilds.donate(g.value.id(), first, 700L, t));

            TestEnv.awaitOk(env.guilds.dissolve(g.value.id(), first.toString(), false, t + 1));

            // 资金池已全额退还给会长（700），行上余额清零
            assertEquals(700L, env.balanceOf(first));
            assertEquals(0L, guildNumber(env, g.value.id(), "fund_cents"));
            assertEquals(1L, guildNumber(env, g.value.id(), "dissolved"));
            // 已解散的旧行改用占位名，不再占着原名
            assertEquals("星辰#" + g.value.id(), guildText(env, g.value.id(), "name"));
            assertEquals("STAR#" + g.value.id(), guildText(env, g.value.id(), "tag"));
            // 名字、标签已释放：预检不再提示占用，新公会可以用原名、原标签
            assertFalse(env.guilds.nameOrTagTaken("星辰", "STAR").get());
            var again = TestEnv.awaitOk(env.guilds.create("admin", "星辰", "star", second, t + 2));
            assertTrue(again.value.id() != g.value.id(), "应是另一家公会");
            assertEquals("星辰", env.cache.guild(again.value.id()).name());
            assertNull(env.cache.guild(g.value.id()));
        }
    }

    /** 老版本解散的公会行没改占位名、还占着唯一键：新公会用到这个名字/标签时它让位（D-032）。 */
    @Test
    void createFreesNameHeldByLegacyDissolvedRow() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t = 1000L;
            UUID a = TestEnv.uuid(1), b = TestEnv.uuid(2), c = TestEnv.uuid(3);
            env.seed(a, "a", t);
            env.seed(b, "b", t);
            env.seed(c, "c", t);
            var legacy = TestEnv.awaitOk(env.guilds.create("admin", "TestGuild", "TG", a, t));
            int legacyId = legacy.value.id();
            // 模拟老版本留下的已解散行：只打标记、没有占位名（测试服上的历史数据就是这样）
            env.queue.joinNow(conn -> {
                try (var ps = conn.prepareStatement("UPDATE guilds SET dissolved=1 WHERE id=?")) {
                    ps.setInt(1, legacyId);
                    ps.executeUpdate();
                }
                return dev.mcagora.util.Result.success(null);
            });
            env.cache.removeGuild(legacyId);

            // 标签被旧解散行占着 → 新公会照常建成
            var byTag = TestEnv.awaitOk(env.guilds.create("admin", "新公会", "TG", b, t + 1));
            assertEquals("TG", env.cache.guild(byTag.value.id()).tag());
            // 名字被旧解散行占着（大小写不同）→ 同样建成
            var byName = TestEnv.awaitOk(env.guilds.create("admin", "TESTGUILD", "NG", c, t + 2));
            assertEquals("TESTGUILD", env.cache.guild(byName.value.id()).name());
            // 旧解散行最终改用占位名
            assertTrue(guildText(env, legacyId, "name").startsWith("TestGuild#"));
            assertTrue(guildText(env, legacyId, "tag").startsWith("TG#"));
        }
    }

    /** 占位名万一撞上现存公会名（有人恰好取了"原名#编号"）：追加字符避开，解散不会因此失败。 */
    @Test
    void dissolveSurvivesTombstoneCollision() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t = 1000L;
            UUID u1 = TestEnv.uuid(1), u2 = TestEnv.uuid(2);
            env.seed(u1, "u1", t);
            env.seed(u2, "u2", t);
            var keeper = TestEnv.awaitOk(env.guilds.create("admin", "旧会#2", "K1", u1, t));
            var gone = TestEnv.awaitOk(env.guilds.create("admin", "旧会", "G1", u2, t));
            // 第二家公会的编号是 2，它的占位名"旧会#2"恰好是 keeper 的名字
            assertEquals(2, gone.value.id());
            TestEnv.awaitOk(env.guilds.dissolve(gone.value.id(), u2.toString(), false, t + 1));
            assertEquals("旧会#2#", guildText(env, gone.value.id(), "name"));
            // 现存公会不受影响
            assertEquals("旧会#2", env.cache.guild(keeper.value.id()).name());
            assertEquals("旧会#2", guildText(env, keeper.value.id(), "name"));
        }
    }

    private static long guildNumber(TestEnv env, int guildId, String column) throws Exception {
        return env.queue.joinNow(conn -> {
            try (var ps = conn.prepareStatement("SELECT " + column + " FROM guilds WHERE id=?")) {
                ps.setInt(1, guildId);
                try (var rs = ps.executeQuery()) {
                    return dev.mcagora.util.Result.success(rs.next() ? rs.getLong(1) : -1L);
                }
            }
        }).value;
    }

    private static String guildText(TestEnv env, int guildId, String column) throws Exception {
        return env.queue.joinNow(conn -> {
            try (var ps = conn.prepareStatement("SELECT " + column + " FROM guilds WHERE id=?")) {
                ps.setInt(1, guildId);
                try (var rs = ps.executeQuery()) {
                    return dev.mcagora.util.Result.success(rs.next() ? rs.getString(1) : null);
                }
            }
        }).value;
    }
}
