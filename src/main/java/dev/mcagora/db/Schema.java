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
        // v2：Phase 2 领地租约（§5，决策 D-002/D-005/D-006）。
        // plot_id 主键天然保证"一地块至多一条租约"，两公会争租同一地块由唯一冲突兜底；
        // 只增不改：v1 各表原样保留。
        MIGRATIONS.put(2, new String[]{
            """
            CREATE TABLE land_leases(
              plot_id INTEGER PRIMARY KEY,
              cx INTEGER NOT NULL,
              cz INTEGER NOT NULL,
              guild_id INTEGER NOT NULL,
              tier TEXT NOT NULL CHECK(tier IN ('NORMAL','PREMIUM')),
              auto_renew INTEGER NOT NULL DEFAULT 1 CHECK(auto_renew IN (0,1)),
              paid_until_day TEXT NOT NULL,
              grace_until_day TEXT,
              state TEXT NOT NULL DEFAULT 'ACTIVE'
                CHECK(state IN ('ACTIVE','GRACE','RELEASING')),
              last_settled_day TEXT NOT NULL,
              rented_at INTEGER NOT NULL,
              updated_at INTEGER NOT NULL
            )
            """,
            "CREATE INDEX idx_land_leases_guild ON land_leases(guild_id)",
            "CREATE INDEX idx_land_leases_state ON land_leases(state)"
        });
        // v3：Phase 3 商店/市场/任务/邮箱（§4/§8.3~8.7）。
        // item_bytes 为主线程序列化后的不透明字节（ItemCodec），领域层不解析；
        // pending_deliveries 为"发货统一模式"的待投递记录（扣款与投递记录同事务落库）。
        MIGRATIONS.put(3, new String[]{
            """
            CREATE TABLE market_listings(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              seller_uuid TEXT NOT NULL,
              item_bytes BLOB NOT NULL,
              item_name TEXT NOT NULL,
              unit_price_cents INTEGER NOT NULL CHECK(unit_price_cents > 0),
              quantity INTEGER NOT NULL CHECK(quantity > 0),
              created_at INTEGER NOT NULL,
              expire_at INTEGER NOT NULL,
              status TEXT NOT NULL DEFAULT 'ACTIVE'
                CHECK(status IN ('ACTIVE','SOLD','CANCELLED','EXPIRED')),
              buyer_uuid TEXT,
              sold_at INTEGER
            )
            """,
            "CREATE INDEX idx_listings_seller ON market_listings(seller_uuid, status)",
            "CREATE INDEX idx_listings_active ON market_listings(status, expire_at)",
            """
            CREATE TABLE mail_items(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              owner_uuid TEXT NOT NULL,
              item_bytes BLOB NOT NULL,
              item_name TEXT NOT NULL,
              quantity INTEGER NOT NULL,
              reason TEXT NOT NULL,
              created_at INTEGER NOT NULL
            )
            """,
            "CREATE INDEX idx_mail_owner ON mail_items(owner_uuid)",
            """
            CREATE TABLE market_escrow(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              owner_uuid TEXT NOT NULL,
              item_bytes BLOB NOT NULL,
              item_name TEXT NOT NULL,
              quantity INTEGER NOT NULL,
              reason TEXT NOT NULL,
              created_at INTEGER NOT NULL
            )
            """,
            "CREATE INDEX idx_escrow_owner ON market_escrow(owner_uuid)",
            """
            CREATE TABLE pending_deliveries(
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              target_uuid TEXT NOT NULL,
              item_bytes BLOB NOT NULL,
              item_name TEXT NOT NULL,
              quantity INTEGER NOT NULL,
              reason TEXT NOT NULL,
              created_at INTEGER NOT NULL,
              delivered INTEGER NOT NULL DEFAULT 0 CHECK(delivered IN (0,1))
            )
            """,
            "CREATE INDEX idx_pending_undelivered ON pending_deliveries(delivered, created_at)",
            """
            CREATE TABLE player_tasks(
              uuid TEXT NOT NULL,
              day TEXT NOT NULL,
              slot INTEGER NOT NULL CHECK(slot IN (0,1,2)),
              type TEXT NOT NULL CHECK(type IN ('GATHER','KILL','TRADE')),
              target INTEGER NOT NULL,
              progress INTEGER NOT NULL DEFAULT 0,
              reward_cents INTEGER NOT NULL,
              completed_at INTEGER,
              PRIMARY KEY(uuid, day, slot)
            )
            """,
            """
            CREATE TABLE player_daily(
              uuid TEXT NOT NULL,
              day TEXT NOT NULL,
              checkin_streak INTEGER NOT NULL DEFAULT 0,
              checkin_at INTEGER,
              online_seconds INTEGER NOT NULL DEFAULT 0,
              online_reward_paid INTEGER NOT NULL DEFAULT 0,
              all_bonus_paid INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(uuid, day)
            )
            """,
            """
            CREATE TABLE trade_partners(
              uuid TEXT NOT NULL,
              day TEXT NOT NULL,
              partner TEXT NOT NULL,
              PRIMARY KEY(uuid, day, partner)
            )
            """
        });
        // v4：Phase 4 特殊物品限量 + 网页 token（§6/§7/§11.4）。
        // web_tokens 只存 SHA-256 哈希，明文永不落库（§11.4）。
        MIGRATIONS.put(4, new String[]{
            """
            CREATE TABLE special_stock(
              item_id TEXT PRIMARY KEY,
              sold INTEGER NOT NULL DEFAULT 0 CHECK(sold >= 0)
            )
            """,
            """
            CREATE TABLE web_tokens(
              uuid TEXT PRIMARY KEY,
              token_hash TEXT NOT NULL,
              created_at INTEGER NOT NULL,
              expires_at INTEGER NOT NULL,
              revoked INTEGER NOT NULL DEFAULT 0 CHECK(revoked IN (0,1))
            )
            """
        });
        // v5 的各表由拥有它们的存储层创建，仍与版本标记在同一迁移事务内。
        MIGRATIONS.put(5, new String[]{"CREATE INDEX idx_audit_action_time ON audit_log(action,time)"});
    }

    private Schema() {}

    /** 迁移 DDL 只读访问（测试用：模拟"带着 v1 旧数据升级"场景）。 */
    public static String[] migrationDdl(int version) {
        String[] ddl = MIGRATIONS.get(version);
        if (ddl == null) throw new IllegalArgumentException("unknown migration: " + version);
        return ddl.clone();
    }

    public static java.util.Set<Integer> versions() {
        return java.util.Collections.unmodifiableSet(MIGRATIONS.keySet());
    }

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
            if (current > 5) throw new SQLException("数据库版本高于此插件支持的 v5，已停止加载");
            for (Map.Entry<Integer, String[]> e : MIGRATIONS.entrySet()) {
                if (e.getKey() <= current) continue;
                try (Statement st = c.createStatement()) {
                    for (String ddl : e.getValue()) {
                        st.execute(ddl);
                    }
                }
                if (e.getKey() == 5) {
                    dev.mcagora.economy.Wallet.install(c);
                    dev.mcagora.land.LeaseCosts.install(c);
                    dev.mcagora.market.DeliveryService.install(c);
                    dev.mcagora.market.MarketService.install(c);
                    dev.mcagora.shop.TradeStore.install(c);
                    dev.mcagora.application.LocationAudit.install(c);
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
