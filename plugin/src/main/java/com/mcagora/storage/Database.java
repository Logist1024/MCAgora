package com.mcagora.storage;

import java.util.logging.Logger;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.logging.Level;

/**
 * SQLite 存储门面（§11.2）：
 *
 * <ul>
 *   <li>WAL 模式（journal_mode=wal + synchronous=NORMAL + busy_timeout）；</li>
 *   <li>写：{@link WriteQueue} 单写连接 + 串行队列 + 事务包裹；</li>
 *   <li>读：独立读连接 + 同步锁（WAL 下读写互不阻塞，小规模场景足够）；</li>
 *   <li>Schema 于启动时幂等建表。</li>
 * </ul>
 */
public final class Database {

    private final Logger logger;
    private final File dbFile;
    private Connection readConnection;
    private Connection writeConnection;
    private final Object readLock = new Object();
    private WriteQueue writeQueue;

    public Database(Logger logger, File dbFile) {
        this.logger = logger;
        this.dbFile = dbFile;
    }

    /** 打开数据库：加载驱动、开 WAL、建 Schema、启动写队列。任一步失败抛异常（插件禁用自身）。 */
    public void open() throws SQLException {
        if (!dbFile.getParentFile().exists() && !dbFile.getParentFile().mkdirs()) {
            throw new SQLException("无法创建数据库目录: " + dbFile.getParentFile());
        }
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            throw new SQLException("sqlite-jdbc 驱动缺失", e);
        }
        String url = "jdbc:sqlite:" + dbFile.getAbsolutePath();

        // 写连接（归串行队列独占）
        writeConnection = WriteQueue.open(url);
        applyPragmas(writeConnection);

        // WAL 必须在无事务时设置，并验证结果
        try (Statement st = writeConnection.createStatement(); ResultSet rs = st.executeQuery("PRAGMA journal_mode=WAL")) {
            String mode = rs.next() ? rs.getString(1) : "null";
            if (!"wal".equalsIgnoreCase(mode)) {
                throw new SQLException("WAL 开启失败: journal_mode=" + mode);
            }
        }

        // 读连接
        readConnection = WriteQueue.open(url);
        applyPragmas(readConnection);

        // Schema（幂等）
        initSchema(writeConnection);

        writeQueue = new WriteQueue(logger, writeConnection);
        writeQueue.start();
        logger.info("SQLite 就绪: " + dbFile.getAbsolutePath() + " (WAL, 串行写队列已启动)");
    }

    private void applyPragmas(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA synchronous=NORMAL"); // WAL 推荐档：安全且快
            st.execute("PRAGMA busy_timeout=5000");
            st.execute("PRAGMA foreign_keys=ON");
        }
    }

    /** 提交写事务（异步）。 */
    public <T> CompletableFuture<T> submit(String label, Transaction<T> body) {
        return writeQueue.submit(label, body);
    }

    /** 提交独占裸操作（异步，无事务包裹；PRAGMA/备份用）。 */
    public <T> CompletableFuture<T> submitRaw(String label, Transaction<T> body) {
        return writeQueue.submitRaw(label, body);
    }

    /** 提交写事务并同步等待（命令路径）。 */
    public <T> T submitSync(String label, Transaction<T> body) throws SQLException {
        return writeQueue.submitSync(label, body);
    }

    /**
     * 读操作：独立读连接 + 同步锁（WAL 下不阻塞写队列）。
     */
    public <T> T read(SqlFunction<T> query) throws SQLException {
        synchronized (readLock) {
            if (readConnection == null || readConnection.isClosed()) {
                throw new SQLException("读连接不可用");
            }
            return query.apply(readConnection);
        }
    }

    /** 备份前 checkpoint：合并 WAL（§11.8）。经写队列独占裸操作执行（无事务包裹，PRAGMA 要求）。 */
    public void checkpoint() throws SQLException {
        writeQueue.submitSync("wal-checkpoint", conn -> {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
                return rs.next() ? rs.getInt(1) : -1; // busy 标志：0=成功
            }
        });
    }

    /** 数据库文件（备份拷贝源）。 */
    public File file() {
        return dbFile;
    }

    public WriteQueue writeQueue() {
        return writeQueue;
    }

    /** 关闭：写队列排空 → 关闭读/写两个连接。 */
    public void close() {
        if (writeQueue != null) {
            writeQueue.shutdown(15);
        }
        closeQuietly(readConnection);
        closeQuietly(writeConnection);
        logger.info("SQLite 已关闭");
    }

    private void closeQuietly(Connection conn) {
        if (conn != null) {
            try {
                conn.close();
            } catch (SQLException e) {
                logger.log(Level.WARNING, "关闭连接失败", e);
            }
        }
    }

    // ------------------------------------------------------------------
    // Schema（P1：账户/公会/成员/邀请/踢人冷却/审计/元数据）
    // ------------------------------------------------------------------
    private static final String[] SCHEMA = {
            """
            CREATE TABLE IF NOT EXISTS player_accounts (
                uuid         TEXT PRIMARY KEY,
                name         TEXT NOT NULL,
                balance_cents INTEGER NOT NULL DEFAULT 0,
                created_at   INTEGER NOT NULL,
                updated_at   INTEGER NOT NULL
            )""",
            """
            CREATE TABLE IF NOT EXISTS guilds (
                id                INTEGER PRIMARY KEY AUTOINCREMENT,
                name              TEXT NOT NULL COLLATE NOCASE UNIQUE,
                tag               TEXT NOT NULL COLLATE NOCASE UNIQUE,
                leader_uuid       TEXT NOT NULL,
                leader_name       TEXT NOT NULL,
                treasury_cents    INTEGER NOT NULL DEFAULT 0,
                officer_rate_milli INTEGER NOT NULL DEFAULT 2,
                member_rate_milli INTEGER NOT NULL DEFAULT 5,
                auto_renew        INTEGER NOT NULL DEFAULT 1,
                dissolved         INTEGER NOT NULL DEFAULT 0,
                treasury_warn_date TEXT,
                created_at        INTEGER NOT NULL
            )""",
            """
            CREATE TABLE IF NOT EXISTS guild_members (
                uuid      TEXT PRIMARY KEY,
                guild_id  INTEGER NOT NULL REFERENCES guilds(id),
                role      INTEGER NOT NULL,
                joined_at INTEGER NOT NULL,
                last_seen INTEGER NOT NULL
            )""",
            """
            CREATE TABLE IF NOT EXISTS guild_invites (
                id           INTEGER PRIMARY KEY AUTOINCREMENT,
                guild_id     INTEGER NOT NULL REFERENCES guilds(id),
                inviter_uuid TEXT NOT NULL,
                invitee_uuid TEXT NOT NULL,
                guild_name   TEXT NOT NULL,
                created_at   INTEGER NOT NULL,
                expires_at   INTEGER NOT NULL
            )""",
            """
            CREATE TABLE IF NOT EXISTS kick_cooldowns (
                uuid  TEXT PRIMARY KEY,
                until INTEGER NOT NULL
            )""",
            """
            CREATE TABLE IF NOT EXISTS audit_log (
                id     INTEGER PRIMARY KEY AUTOINCREMENT,
                time   INTEGER NOT NULL,
                actor  TEXT NOT NULL,
                action TEXT NOT NULL,
                amount INTEGER,
                target TEXT,
                detail TEXT
            )""",
            """
            CREATE TABLE IF NOT EXISTS meta (
                key   TEXT PRIMARY KEY,
                value TEXT
            )""",
            "CREATE INDEX IF NOT EXISTS idx_members_guild ON guild_members(guild_id)",
            "CREATE INDEX IF NOT EXISTS idx_invites_invitee ON guild_invites(invitee_uuid, expires_at)",
            "CREATE INDEX IF NOT EXISTS idx_audit_time ON audit_log(time)",
            "CREATE INDEX IF NOT EXISTS idx_audit_action ON audit_log(action)"
    };

    private void initSchema(Connection conn) throws SQLException {
        conn.setAutoCommit(true);
        try (Statement st = conn.createStatement()) {
            for (String ddl : SCHEMA) {
                st.execute(ddl);
            }
        }
        logger.info("Schema 就绪: " + SCHEMA.length + " 条 DDL（含索引）幂等执行完成");
    }
}
