package dev.mcagora.economy;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.cache.DataCache;
import dev.mcagora.cache.Views.AccountView;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Result;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 单一钱包。balance_cents 始终表示可用；冻结与退款都须追溯原操作，不接受任意补款。 */
public final class Wallet {
    public record Balance(long availableCents, long frozenCents) {}
    public enum Kind { CREDIT, DEBIT, FREEZE, RELEASE, REFUND }
    public record Receipt(String opId, Kind kind, long amountCents, String source, long feeCents,
                          String originalId, Balance after, long createdAt) {}
    public record Entry(long time, String source, long deltaCents, long feeCents, String opId) {}

    private final WriteQueue queue;
    private final DataCache cache;

    Wallet(WriteQueue queue, DataCache cache) {
        this.queue = queue;
        this.cache = cache;
    }

    /** 由 schema 迁移在同一事务中执行一次。拒绝 SQLite 将超界整数隐式提升为浮点数。 */
    public static void install(Connection c) throws SQLException {
        try (var s = c.createStatement()) {
            s.execute("""
                    ALTER TABLE players ADD COLUMN frozen_cents INTEGER NOT NULL DEFAULT 0
                    CHECK(typeof(balance_cents)='integer' AND typeof(frozen_cents)='integer'
                      AND frozen_cents >= 0 AND balance_cents <= 9223372036854775807 - frozen_cents)
                    """);
            s.execute("""
                    CREATE TABLE wallet_ops(
                      owner TEXT NOT NULL REFERENCES players(uuid), op_id TEXT NOT NULL,
                      kind TEXT NOT NULL CHECK(kind IN ('CREDIT','DEBIT','FREEZE','RELEASE','REFUND')),
                      amount_cents INTEGER NOT NULL CHECK(amount_cents>0), source TEXT NOT NULL,
                      fee_cents INTEGER NOT NULL CHECK(fee_cents>=0), original_id TEXT,
                      available_after INTEGER NOT NULL CHECK(available_after>=0),
                      frozen_after INTEGER NOT NULL CHECK(frozen_after>=0), created_at INTEGER NOT NULL,
                      PRIMARY KEY(owner, op_id), FOREIGN KEY(owner, original_id) REFERENCES wallet_ops(owner, op_id)
                    ) STRICT
                    """);
            s.execute("CREATE INDEX idx_wallet_original ON wallet_ops(owner, original_id)");
            s.execute("CREATE INDEX idx_wallet_history ON wallet_ops(owner, created_at)");
            s.execute("CREATE INDEX idx_audit_actor_time ON audit_log(actor, time)");
            s.execute("CREATE INDEX idx_audit_target_time ON audit_log(target, time)");
        }
    }

    /** 不存在的账户与零余额区分开。 */
    public static Balance balance(Connection c, UUID owner) throws SQLException {
        try (var ps = c.prepareStatement("SELECT balance_cents, frozen_cents FROM players WHERE uuid=?")) {
            ps.setString(1, Ids.fmt(owner));
            try (var rs = ps.executeQuery()) {
                return rs.next() ? new Balance(rs.getLong(1), rs.getLong(2)) : null;
            }
        }
    }

    public CompletableFuture<Result<Balance>> balance(UUID owner) {
        return queue.submit(c -> {
            var b = balance(c, owner);
            return b == null ? Result.fail("wallet.no-account") : Result.success(b);
        });
    }

    public static Receipt receipt(Connection c, UUID owner, String opId) throws SQLException {
        try (var ps = c.prepareStatement("""
                SELECT kind, amount_cents, source, fee_cents, original_id, available_after, frozen_after, created_at
                FROM wallet_ops WHERE owner=? AND op_id=?
                """)) {
            ps.setString(1, Ids.fmt(owner));
            ps.setString(2, opId);
            try (var rs = ps.executeQuery()) {
                return !rs.next() ? null : new Receipt(opId, Kind.valueOf(rs.getString(1)), rs.getLong(2),
                        rs.getString(3), rs.getLong(4), rs.getString(5), new Balance(rs.getLong(6), rs.getLong(7)),
                        rs.getLong(8));
            }
        }
    }

    public CompletableFuture<Result<Receipt>> receipt(UUID owner, String opId) {
        return queue.submit(c -> {
            var r = receipt(c, owner, opId);
            return r == null ? Result.fail("wallet.not-found") : Result.success(r);
        });
    }

    /** 调用方须在自己的交易事务中先去重；钱包重放只保证资金不重复变动，不授权再次发货。 */
    public static Result<Receipt> debit(Connection c, UUID owner, String opId, long cents,
                                         String source, long now) throws SQLException {
        return post(c, owner, opId, Kind.DEBIT, cents, source, 0, null, now);
    }

    public static Result<Receipt> credit(Connection c, UUID owner, String opId, long cents,
                                          String source, long now) throws SQLException {
        return credit(c, owner, opId, cents, source, now, 0);
    }

    /** 实收与手续费分列：netCents 已扣费，不得再次减去 feeCents。 */
    public static Result<Receipt> credit(Connection c, UUID owner, String opId, long netCents,
                                          String source, long now, long feeCents) throws SQLException {
        return post(c, owner, opId, Kind.CREDIT, netCents, source, feeCents, null, now);
    }

    public CompletableFuture<Result<Receipt>> credit(UUID owner, String opId, long cents, String source, long now) {
        return submit(owner, c -> credit(c, owner, opId, cents, source, now));
    }

    public CompletableFuture<Result<Receipt>> debit(UUID owner, String opId, long cents, String source, long now) {
        return submit(owner, c -> debit(c, owner, opId, cents, source, now));
    }

    public CompletableFuture<Result<Receipt>> freeze(UUID owner, String opId, long cents, String source, long now) {
        return submit(owner, c -> post(c, owner, opId, Kind.FREEZE, cents, source, 0, null, now));
    }

    public CompletableFuture<Result<Receipt>> release(UUID owner, String opId, String freezeId, long cents, long now) {
        return submit(owner, c -> post(c, owner, opId, Kind.RELEASE, cents, "RELEASE", 0, freezeId, now));
    }

    /** 仅供已确认可退款的服务调用；不向玩家开放任意订单退款，也不据超时自动退款。 */
    public CompletableFuture<Result<Receipt>> refund(UUID owner, String opId, String debitId, long cents, long now) {
        return submit(owner, c -> post(c, owner, opId, Kind.REFUND, cents, "REFUND", 0, debitId, now));
    }

    private CompletableFuture<Result<Receipt>> submit(UUID owner, WriteQueue.DbJob<Receipt> job) {
        AccountView[] patch = new AccountView[1];
        return queue.submitTx(() -> cache.putAccount(patch[0]), c -> {
            var result = job.run(c);
            // 重放返回的是历史余额，缓存一定从本次事务中的当前值构造。
            if (result.ok) patch[0] = Ledger.snapshot(c, owner);
            return result;
        });
    }

    private static Result<Receipt> post(Connection c, UUID owner, String opId, Kind kind, long amount,
                                         String source, long fee, String original, long now) throws SQLException {
        if (c.getAutoCommit()) throw new SQLException("钱包操作需要调用方事务");
        boolean reversal = kind == Kind.REFUND || kind == Kind.RELEASE;
        if (!validKey(opId) || !validKey(source) || amount <= 0 || fee < 0 || fee > Long.MAX_VALUE - amount
                || (reversal && !validKey(original))) return Result.fail("wallet.invalid");
        var previous = receipt(c, owner, opId);
        if (previous != null) {
            if (previous.kind != kind || previous.amountCents != amount || previous.feeCents != fee
                    || !previous.source.equals(source) || !java.util.Objects.equals(previous.originalId, original)) {
                return Result.fail("wallet.conflict");
            }
            return Result.success(previous);
        }
        var before = balance(c, owner);
        if (before == null) return Result.fail("wallet.no-account");
        if (reversal) {
            var parent = receipt(c, owner, original);
            if (parent == null || parent.kind != (kind == Kind.REFUND ? Kind.DEBIT : Kind.FREEZE)) {
                return Result.fail("wallet.not-found");
            }
            try (var ps = c.prepareStatement(
                    "SELECT COALESCE(SUM(amount_cents),0) FROM wallet_ops WHERE owner=? AND original_id=?")) {
                ps.setString(1, Ids.fmt(owner));
                ps.setString(2, original);
                try (var rs = ps.executeQuery()) {
                    if (!rs.next() || amount > parent.amountCents - rs.getLong(1)) return Result.fail("wallet.excess");
                }
            }
        }
        long available = before.availableCents, frozen = before.frozenCents;
        switch (kind) {
            case CREDIT, REFUND -> {
                if (amount > Long.MAX_VALUE - frozen - available) return Result.fail("wallet.overflow");
                available += amount;
            }
            case FREEZE, DEBIT -> {
                if (amount > available) return Result.fail("wallet.insufficient");
                available -= amount;
                if (kind == Kind.FREEZE) frozen += amount;
            }
            case RELEASE -> {
                if (amount > frozen) return Result.fail("wallet.insufficient");
                frozen -= amount;
                available += amount;
            }
        }
        try (var ps = c.prepareStatement("UPDATE players SET balance_cents=?, frozen_cents=? WHERE uuid=?")) {
            ps.setLong(1, available);
            ps.setLong(2, frozen);
            ps.setString(3, Ids.fmt(owner));
            if (ps.executeUpdate() != 1) throw new SQLException("钱包账户已变化");
        }
        try (var ps = c.prepareStatement("""
                INSERT INTO wallet_ops(owner, op_id, kind, amount_cents, source, fee_cents,
                                       original_id, available_after, frozen_after, created_at)
                VALUES(?,?,?,?,?,?,?,?,?,?)
                """)) {
            ps.setString(1, Ids.fmt(owner));
            ps.setString(2, opId);
            ps.setString(3, kind.name());
            ps.setLong(4, amount);
            ps.setString(5, source);
            ps.setLong(6, fee);
            ps.setString(7, original);
            ps.setLong(8, available);
            ps.setLong(9, frozen);
            ps.setLong(10, now);
            ps.executeUpdate();
        }
        AuditLog.write(c, now, Ids.fmt(owner), "WALLET_" + kind.name(), amount, opId, source);
        return Result.success(new Receipt(opId, kind, amount, source, fee, original, new Balance(available, frozen), now));
    }

    private static boolean validKey(String key) {
        return key != null && !key.isBlank() && key.length() <= 160 && key.chars().noneMatch(Character::isISOControl);
    }

    /** 旧任务与公会继续经 Ledger 入账，按唯一审计行合并；不可把业务审计和钱包凭证重复统计。 */
    public CompletableFuture<Result<List<Entry>>> history(UUID owner, int limit) {
        return queue.submit(c -> {
            if (limit < 1 || limit > 100) return Result.fail("wallet.invalid");
            List<Entry> out = new ArrayList<>();
            try (var ps = c.prepareStatement("""
                    SELECT created_at AS time, CASE WHEN kind='FREEZE' THEN kind ELSE source END,
                        CASE WHEN kind IN ('DEBIT','FREEZE') THEN -amount_cents ELSE amount_cents END,
                        fee_cents, op_id, rowid AS seq FROM wallet_ops WHERE owner=?
                    UNION ALL
                    SELECT time, action, CASE WHEN action='FUND_DONATE' THEN -amount_cents ELSE amount_cents END,
                        0, 'audit:' || id, id FROM audit_log WHERE amount_cents IS NOT NULL AND (
                        (actor=? AND action IN ('CHECKIN','FUND_DONATE')) OR
                        (target=? AND action IN ('TASK_REWARD','TASK_BONUS','ONLINE_REWARD','GUILD_DISSOLVE_REFUND')))
                    ORDER BY time DESC, seq DESC LIMIT ?
                    """)) {
                for (int i = 1; i <= 3; i++) ps.setString(i, Ids.fmt(owner));
                ps.setInt(4, limit);
                try (var rs = ps.executeQuery()) {
                    while (rs.next()) out.add(new Entry(rs.getLong(1), rs.getString(2), rs.getLong(3),
                            rs.getLong(4), rs.getString(5)));
                }
            }
            return Result.success(List.copyOf(out));
        });
    }
}
