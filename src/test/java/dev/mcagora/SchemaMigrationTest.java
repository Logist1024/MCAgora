package dev.mcagora;

import dev.mcagora.db.Database;
import dev.mcagora.db.Schema;
import dev.mcagora.support.TestEnv;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** §12.2：schema_version 迁移表；重复迁移幂等；业务表齐全；CHECK 约束生效。 */
class SchemaMigrationTest {

    @Test
    void freshMigrateCreatesAllTables() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            try (Statement st = env.db.writeConnection().createStatement()) {
                for (String table : new String[]{"players", "guilds", "guild_members",
                        "guild_invites", "kick_cooldowns", "audit_log", "guild_notify",
                        "schema_version"}) {
                    try (ResultSet rs = st.executeQuery(
                            "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='" + table + "'")) {
                        assertTrue(rs.next() && rs.getInt(1) == 1, "missing table " + table);
                    }
                }
            }
            // 幂等：再次迁移不报错、版本不变（跟随当前最新版本；P2→v2、P3→v3…）
            Schema.migrate(env.db, 1L);
            try (Statement st = env.db.writeConnection().createStatement();
                 ResultSet rs = st.executeQuery("SELECT MAX(version) FROM schema_version")) {
                assertTrue(rs.next());
                assertEquals(Schema.versions().stream().mapToInt(Integer::intValue).max().orElse(0),
                        rs.getInt(1));
            }
        }
    }

    @Test
    void negativeBalanceRejectedAtDbLevel() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            var u = TestEnv.uuid(1);
            env.seed(u, "A", 0);
            // 直接 UPDATE 负数被 CHECK 拦截（兜底防线）
            assertThrows(Exception.class, () -> {
                try (Statement st = env.db.writeConnection().createStatement()) {
                    st.execute("UPDATE players SET balance_cents = -1 WHERE uuid = '" + TestEnv.u(1) + "'");
                }
            });
        }
    }

    @Test
    void onePersonOneGuildEnforcedByUniqueIndex() throws Exception {
        try (TestEnv env = TestEnv.create()) {
            long t = 1000L;
            env.seed(TestEnv.uuid(1), "leader", t);
            env.seed(TestEnv.uuid(2), "other", t);
            var g1 = TestEnv.awaitOk(env.guilds.create("admin", "测试公会", "TEST", TestEnv.uuid(1), t));
            var g2 = TestEnv.awaitOk(env.guilds.create("admin", "第二公会", "SECG", TestEnv.uuid(2), t));
            // 玩家1 已在公会1，直接往公会2 插成员行应触发全局唯一索引（一人一公会兜底）
            assertThrows(Exception.class, () -> env.db.writeConnection().createStatement().execute(
                    "INSERT INTO guild_members(guild_id, uuid, role, joined_at) VALUES("
                            + g2.value.id() + ", '" + TestEnv.u(1) + "', 'MEMBER', " + t + ")"));
            // 主键 (guild_id, uuid) 兜底：同公会重复加入也被拦
            assertThrows(Exception.class, () -> env.db.writeConnection().createStatement().execute(
                    "INSERT INTO guild_members(guild_id, uuid, role, joined_at) VALUES("
                            + g1.value.id() + ", '" + TestEnv.u(1) + "', 'MEMBER', " + t + ")"));
        }
    }
}
