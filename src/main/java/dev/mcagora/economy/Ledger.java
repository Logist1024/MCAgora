package dev.mcagora.economy;

import dev.mcagora.cache.DataCache;
import dev.mcagora.cache.Views.AccountView;
import dev.mcagora.db.Database;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Result;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

/**
 * 玩家账户账本：余额（分）读写。所有变更走写队列事务并同步写审计日志。
 */
public final class Ledger {

    private final WriteQueue queue;
    private final DataCache cache;
    private final Wallet wallet;

    public Ledger(Database db, WriteQueue queue, DataCache cache, Logger logger) {
        this.queue = queue;
        this.cache = cache;
        this.wallet = new Wallet(queue, cache);
    }

    public Wallet wallet() { return wallet; }

    // ---------- 事务内静态工具（供 GuildService 等复用） ----------

    /** 确保账户存在并更新名字/last_seen；返回当前余额。 */
    public static long touchAccount(Connection c, UUID uuid, String name, long now) throws SQLException {
        upsertAccount(c, uuid, name, now);
        return balanceOf(c, uuid);
    }

    public static void upsertAccount(Connection c, UUID uuid, String name, long now) throws SQLException {
        String u = Ids.fmt(uuid);
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO players(uuid, name, balance_cents, last_seen, created_at) VALUES(?, ?, 0, ?, ?) "
                        + "ON CONFLICT(uuid) DO UPDATE SET name = excluded.name, last_seen = excluded.last_seen")) {
            ps.setString(1, u);
            ps.setString(2, name);
            ps.setLong(3, now);
            ps.setLong(4, now);
            ps.executeUpdate();
        }
    }

    public static long balanceOf(Connection c, UUID uuid) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT balance_cents FROM players WHERE uuid = ?")) {
            ps.setString(1, Ids.fmt(uuid));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    public static String nameOf(Connection c, UUID uuid) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM players WHERE uuid = ?")) {
            ps.setString(1, Ids.fmt(uuid));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    public static boolean accountExists(Connection c, UUID uuid) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM players WHERE uuid = ?")) {
            ps.setString(1, Ids.fmt(uuid));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** 加余额（delta > 0），需要审计时由调用方在其后写 audit。 */
    public static void addBalance(Connection c, UUID uuid, long delta) throws SQLException {
        if (delta <= 0) throw new IllegalArgumentException("delta must be positive");
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE players SET balance_cents = balance_cents + ? WHERE uuid = ? "
                        + "AND balance_cents <= ? - frozen_cents")) {
            ps.setLong(1, delta);
            ps.setString(2, Ids.fmt(uuid));
            ps.setLong(3, Long.MAX_VALUE - delta);
            if (ps.executeUpdate() != 1) {
                throw new SQLException("账户不存在或钱包总额超出上限");
            }
        }
    }

    /** 扣余额（余额不足返回 false），杜绝负余额（CHECK + WHERE 双保险）。 */
    public static boolean tryWithdraw(Connection c, UUID uuid, long cents) throws SQLException {
        if (cents <= 0) throw new IllegalArgumentException("cents must be positive");
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE players SET balance_cents = balance_cents - ? "
                        + "WHERE uuid = ? AND balance_cents >= ?")) {
            ps.setLong(1, cents);
            ps.setString(2, Ids.fmt(uuid));
            ps.setLong(3, cents);
            return ps.executeUpdate() == 1;
        }
    }

    // ---------- 队列操作 ----------

    /** 加入/退出/定时刷新：upsert 账户并回填缓存。 */
    public CompletableFuture<Result<Long>> touch(UUID uuid, String name, long now) {
        AccountView[] patch = new AccountView[1];
        return queue.submitTx(() -> cache.putAccount(patch[0]), conn -> {
            upsertAccount(conn, uuid, name, now);
            patch[0] = snapshot(conn, uuid);
            return Result.success(patch[0].balanceCents());
        });
    }

    public static AccountView snapshot(Connection c, UUID uuid) throws SQLException {
        try (var ps = c.prepareStatement("SELECT name, balance_cents, last_seen FROM players WHERE uuid=?")) {
            ps.setString(1, Ids.fmt(uuid));
            try (var rs = ps.executeQuery()) {
                if (!rs.next()) throw new SQLException("钱包账户不存在");
                return new AccountView(uuid, rs.getString(1), rs.getLong(2), rs.getLong(3));
            }
        }
    }
}
