package dev.mcagora.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Schema 版本迁移（§12.2：预留 schema 版本表）。
 * 每个 migration 按 version 升序应用一次；已应用版本记录在 schema_version。
 */
public final class Schema {

    /** v1：Phase 1 全部表（§3、§11.7）。 */
    private static final Map<Integer, String[]> MIGRATIONS = new LinkedHashMap<>();

    static {
        MIGRATIONS.put(1, new String[]{
            """
            CREATE TABLE players(
              uuid TEXT PRIMARY KEY,
              name TEXT NOT NULL,
              balance_cents INTEGER NOT NULL DEFAULT 0,
              last_seen INTEGER NOT NULL,
              created_at INTEGER NOT NULL,
              CHECK(balance_cents >= 0)
            )
            """,
            """
            CREATE TABLE guilds(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              name TEXT NOT NULL COLLATE NOCASE UNIQUE,
              tag TEXT NOT NULL COLLATE NOCASE UNIQUE,
              fund_cents INTEGER NOT NULL DEFAULT 0,
              officer_fee_permille INTEGER NOT NULL DEFAULT 2,
              member_fee_permille INTEGER NOT NULL DEFAULT 5,
              leader_uuid TEXT NOT NULL,
              created_at INTEGER NOT NULL,
              dissolved INTEGER NOT NULL DEFAULT 0,
              CHECK(fund_cents >= 0)
            )
            """,
            """
            CREATE TABLE guild_members(
              guild_id INTEGER NOT NULL REFERENCES guilds(id) ON DELETE CASCADE,
              uuid TEXT NOT NULL,
              role TEXT NOT NULL CHECK(role IN ('LEADER','OFFICER','MEMBER')),
              joined_at INTEGER NOT NULL,
              PRIMARY KEY(guild_id, uuid)
            )
            """,
            "CREATE UNIQUE INDEX idx_guild_members_uuid ON guild_members(uuid)",
            """
            CREATE TABLE guild_invites(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              guild_id INTEGER NOT NULL REFERENCES guilds(id) ON DELETE CASCADE,
              invitee_uuid TEXT NOT NULL,
              inviter_uuid TEXT NOT NULL,
              created_at INTEGER NOT NULL,
              expires_at INTEGER NOT NULL,
              status TEXT NOT NULL DEFAULT 'PENDING'
                CHECK(status IN ('PENDING','ACCEPTED','DECLINED','EXPIRED','REVOKED'))
            )
            """,
            "CREATE INDEX idx_invites_invitee ON guild_invites(invitee_uuid, status)",
            """
            CREATE TABLE kick_cooldowns(
              uuid TEXT PRIMARY KEY,
              kicked_at INTEGER NOT NULL
            )
            """,
            """
            CREATE TABLE audit_log(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              time INTEGER NOT NULL,
              actor TEXT NOT NULL,
              action TEXT NOT NULL,
              amount_cents INTEGER,
              target TEXT,
              detail TEXT
            )
            """,
            "CREATE INDEX idx_audit_time ON audit_log(time)",
            """
            CREATE TABLE guild_notify(
              guild_id INTEGER NOT NULL,
              kind TEXT NOT NULL,
              day TEXT NOT NULL,
              PRIMARY KEY(guild_id, kind, day)
            )
            """
        });
    }

    private Schema() {}

    /** 在写队列线程调用（启动阶段同步执行）。 */
    public static void migrate(Database db, long nowMillis) throws SQLException {
        Connection c = db.writeConnection();
        boolean oldAuto = c.getAutoCommit();
        c.setAutoCommit(false);
        try {
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE IF NOT EXISTS schema_version("
                        + "version INTEGER PRIMARY KEY, applied_at INTEGER NOT NULL)");
            }
            int current = currentVersion(c);
            for (Map.Entry<Integer, String[]> e : MIGRATIONS.entrySet()) {
                if (e.getKey() <= current) continue;
                try (Statement st = c.createStatement()) {
                    for (String ddl : e.getValue()) {
                        st.execute(ddl);
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO schema_version(version, applied_at) VALUES(?,?)")) {
                    ps.setInt(1, e.getKey());
                    ps.setLong(2, nowMillis);
                    ps.executeUpdate();
                }
            }
            c.commit();
        } catch (Throwable t) {
            try { c.rollback(); } catch (SQLException e2) { /* 记录首因 */ }
            throw t;
        } finally {
            c.setAutoCommit(oldAuto);
        }
    }

    private static int currentVersion(Connection c) throws SQLException {
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COALESCE(MAX(version),0) FROM schema_version")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }
}
