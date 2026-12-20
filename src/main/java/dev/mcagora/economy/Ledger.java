package dev.mcagora.economy;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.cache.DataCache;
import dev.mcagora.cache.Views.AccountView;
import dev.mcagora.db.Database;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Money;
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

    private final Database db;
    private final WriteQueue queue;
    private final DataCache cache;
    private final Logger logger;

    public Ledger(Database db, WriteQueue queue, DataCache cache, Logger logger) {
        this.db = db;
        this.queue = queue;
        this.cache = cache;
        this.logger = logger;
    }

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
                "UPDATE players SET balance_cents = balance_cents + ? WHERE uuid = ?")) {
            ps.setLong(1, delta);
            ps.setString(2, Ids.fmt(uuid));
            if (ps.executeUpdate() != 1) {
                throw new SQLException("addBalance affected 0 rows for " + uuid);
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
        return queue.submitTx(conn -> {
            long balance = touchAccount(conn, uuid, name, now);
            return Result.success(balance);
        }).thenApply(r -> {
            if (r.ok) patchAccountCache(uuid, name, now);
            return r;
        });
    }

    /** 金币物品存入余额（§4.4）：加余额 + 审计。失败码由调用方传入。 */
    public CompletableFuture<Result<Long>> deposit(UUID uuid, long cents, long now,
                                                   String auditTarget, String detail, String failCode) {
        return queue.submitTx(conn -> {
            if (!accountExists(conn, uuid)) return Result.fail(failCode);
            addBalance(conn, uuid, cents);
            AuditLog.write(conn, now, Ids.fmt(uuid), AuditLog.BALANCE_DEPOSIT,
                    cents, auditTarget, detail);
            long balance = balanceOf(conn, uuid);
            return Result.success(balance);
        }).thenApply(r -> {
            if (r.ok) bumpBalanceCache(uuid, r.value);
            return r;
        });
    }

    /** 提现扣款（§4.4）：余额足够才扣 + 审计。 */
    public CompletableFuture<Result<Long>> withdraw(UUID uuid, long cents, long now,
                                                    String auditTarget, String detail, String failCode) {
        return queue.submitTx(conn -> {
            if (!tryWithdraw(conn, uuid, cents)) {
                // 模板占位符顺序：%balance%（当前）→ %amount%（本次所需）
                return Result.fail(failCode, Money.format(balanceOf(conn, uuid)), Money.format(cents));
            }
            AuditLog.write(conn, now, Ids.fmt(uuid), AuditLog.BALANCE_WITHDRAW,
                    cents, auditTarget, detail);
            long balance = balanceOf(conn, uuid);
            return Result.success(balance);
        }).thenApply(r -> {
            if (r.ok) bumpBalanceCache(uuid, r.value);
            return r;
        });
    }

    /** 提现发放失败时的补偿：退回余额（不再重复审计为收入，detail 里注明补偿）。 */
    public CompletableFuture<Result<Long>> refund(UUID uuid, long cents, long now, String detail) {
        return queue.submitTx(conn -> {
            if (!accountExists(conn, uuid)) return Result.fail("error.internal");
            addBalance(conn, uuid, cents);
            AuditLog.write(conn, now, Ids.fmt(uuid), AuditLog.BALANCE_WITHDRAW + "_REFUND",
                    cents, Ids.fmt(uuid), detail);
            return Result.success(balanceOf(conn, uuid));
        }).thenApply(r -> {
            if (r.ok) bumpBalanceCache(uuid, r.value);
            return r;
        });
    }

    // ---------- 缓存补丁（提交成功后在队列线程执行） ----------

    private void patchAccountCache(UUID uuid, String name, long now) {
        AccountView old = cache.account(uuid);
        long balance = old == null ? 0L : old.balanceCents();
        cache.putAccount(new AccountView(uuid, name, balance, now));
    }

    private void bumpBalanceCache(UUID uuid, long newBalance) {
        AccountView old = cache.account(uuid);
        if (old == null) {
            // 尚无缓存（极端情况）：由启动全量加载兜底，这里仅记录。
            logger.warning("[cache] account not cached: " + uuid);
        } else {
            cache.putAccount(new AccountView(uuid, old.name(), newBalance, old.lastSeen()));
        }
    }
}
