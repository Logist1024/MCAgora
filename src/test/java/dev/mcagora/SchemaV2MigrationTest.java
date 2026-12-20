package dev.mcagora;

import dev.mcagora.db.Database;
import dev.mcagora.db.Schema;
import dev.mcagora.support.TestEnv;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** §12.2/P1 约束 5：Schema 只增不改；带着 v1 旧数据升级到 v2（land_leases），旧数据完好。 */
class SchemaV2MigrationTest {

    @Test
    void upgradeFromV1DataToV2KeepsOldData() throws Exception {
        Path file = Files.createTempFile("mcagora-v1up-", ".db");
        Files.deleteIfExists(file);
        try {
            // 1) 手工建 v1 库并写入旧数据（模拟 Phase 1 生产库）
            try (Database v1Db = Database.open(file, 1);
                 Connection c = v1Db.writeConnection()) {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE schema_version(version INTEGER PRIMARY KEY, applied_at INTEGER NOT NULL)");
                    st.execute("INSERT INTO schema_version(version, applied_at) VALUES(1, 1000)");
                    for (String ddl : Schema.migrationDdl(1)) {
                        st.execute(ddl);
                    }
                    st.execute("INSERT INTO players(uuid, name, balance_cents, last_seen, created_at) "
                            + "VALUES('aaa00000000000000000000000000001', 'oldplayer', 555, 111, 111)");
                    st.execute("INSERT INTO guilds(name, tag, fund_cents, officer_fee_permille, "
                            + "member_fee_permille, leader_uuid, created_at) "
                            + "VALUES('旧公会', 'OLD', 999, 2, 5, 'aaa00000000000000000000000000001', 111)");
                    st.execute("INSERT INTO guild_members(guild_id, uuid, role, joined_at) "
                            + "VALUES(1, 'aaa00000000000000000000000000001', 'LEADER', 111)");
                    st.execute("INSERT INTO audit_log(time, actor, action) VALUES(111, 'console', 'GADMIN_RELOAD')");
                }
            }
            // 2) 打开并迁移到最新版（v2）
            try (TestEnv env = TestEnv.open(file,
                    new dev.mcagora.guild.GuildRules(2, 12, 2, 5, 30, 5,
                            5 * 60_000L, true, 24 * 3_600_000L, 30, 7,
                            new java.math.BigDecimal("0.002"), new java.math.BigDecimal("0.005")))) {
                try (Statement st = env.db.writeConnection().createStatement();
                     ResultSet rs = st.executeQuery("SELECT MAX(version) FROM schema_version")) {
                    assertTrue(rs.next());
                    assertEquals(Schema.versions().stream().mapToInt(Integer::intValue).max().orElse(0),
                            rs.getInt(1), "应升级到当前最新版");
                }
                // 旧数据完好
                try (Statement st = env.db.writeConnection().createStatement();
                     ResultSet rs = st.executeQuery(
                             "SELECT balance_cents FROM players WHERE uuid='aaa00000000000000000000000000001'")) {
                    assertTrue(rs.next());
                    assertEquals(555, rs.getLong(1));
                }
                try (Statement st = env.db.writeConnection().createStatement();
                     ResultSet rs = st.executeQuery("SELECT fund_cents FROM guilds WHERE id=1")) {
                    assertTrue(rs.next());
                    assertEquals(999, rs.getLong(1));
                }
                // 新表可用：租一块地（复用旧公会 1）
                env.addFunds(java.util.UUID.fromString(
                        "aaa00000-0000-0000-0000-000000000001"), 100_000);
                TestEnv.awaitOk(env.guilds.donate(1, java.util.UUID.fromString(
                        "aaa00000-0000-0000-0000-000000000001"), 100_000, 0));
                var rent = TestEnv.awaitOk(env.land.rent(1,
                        java.util.UUID.fromString("aaa00000-0000-0000-0000-000000000001"),
                        100, 100, 2, false, TestEnv.millis("2026-12-10T10:00")));
                assertTrue(rent.ok);
                assertEquals("2026-12-11", env.land.lease(rent.value.plotKey()).paidUntilDay());
                // 幂等：再迁移不报错、版本不变
                Schema.migrate(env.db, 1L);
                try (Statement st = env.db.writeConnection().createStatement();
                     ResultSet rs = st.executeQuery("SELECT MAX(version) FROM schema_version")) {
                    assertTrue(rs.next());
                    assertEquals(Schema.versions().stream().mapToInt(Integer::intValue).max().orElse(0),
                            rs.getInt(1));
                }
            }
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(file.resolveSibling(file.getFileName() + "-wal"));
            Files.deleteIfExists(file.resolveSibling(file.getFileName() + "-shm"));
        }
    }

    @Test
    void migrationRegistryOnlyGrows() {
        // v1 不可动（P1 约束 5）：v1 DDL 逐字节保留（8 表 + 2 索引 = 10 条语句）
        assertEquals(10, Schema.migrationDdl(1).length, "v1 语句数量不得变化");
        assertTrue(Schema.versions().contains(1));
        assertTrue(Schema.versions().contains(2));
    }
}
