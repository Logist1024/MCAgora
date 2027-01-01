package dev.mcagora.special;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.cache.DataCache;
import dev.mcagora.cache.Views.AccountView;
import dev.mcagora.db.Database;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.economy.Ledger;
import dev.mcagora.economy.Wallet;
import dev.mcagora.market.DeliveryService;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Money;
import dev.mcagora.util.Result;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * 特殊物品购买/发放（§6.2/§8.9）：限量数量在事务内扣减（UPDATE … AND sold+?<=limit，
 * 0 行 = 售罄），并发购买不得超卖；扣款与待投递同事务（发货统一模式）；
 * 管理员发放走同一扣减通道（活动奖励也消耗限量额度）。
 */
public final class SpecialItemService {

    private final DataCache cache;
    private final WriteQueue queue;
    private final Supplier<SpecialCatalog> catalog;
    /** 物品字节由上层（主线程）编码后经此传入——为保持事务原子性，购买请求先带 bytes。 */
    public interface ItemEncoder {
        /**
         * 主线程语义由调用方保证；编码<b>单件模板</b>（amount=1），数量由
         * {@link DeliveryService#enqueue} 的 quantity 字段表示（2026-12-24 修复多件只发 1 件）。
         */
        byte[] encode(SpecialCatalog.Entry entry);
        String itemName(SpecialCatalog.Entry entry);
    }

    private final ItemEncoder encoder;

    public SpecialItemService(Database db, WriteQueue queue, Supplier<SpecialCatalog> catalog,
                              ItemEncoder encoder) {
        this(db, queue, catalog, encoder, null);
    }

    public SpecialItemService(Database db, WriteQueue queue, Supplier<SpecialCatalog> catalog,
                              ItemEncoder encoder, DataCache cache) {
        this.cache = cache;
        this.queue = queue;
        this.catalog = catalog;
        this.encoder = encoder;
    }

    public record BuyResult(long costCents, int remaining, String operationId, long pendingId) {}
    private record Purchase(String itemId, int quantity, BuyResult result) {}

    public static void install(Connection c) throws SQLException {
        try (var s = c.createStatement()) {
            s.execute("""
                    CREATE TABLE special_receipts(
                      owner TEXT NOT NULL REFERENCES players(uuid), op_id TEXT NOT NULL,
                      item_id TEXT NOT NULL, quantity INTEGER NOT NULL CHECK(quantity>0),
                      cost_cents INTEGER NOT NULL CHECK(cost_cents>=0),
                      remaining INTEGER NOT NULL CHECK(remaining>=0),
                      pending_id INTEGER NOT NULL UNIQUE CHECK(pending_id>0), created_at INTEGER NOT NULL,
                      PRIMARY KEY(owner,op_id)
                    ) STRICT
                    """);
        }
    }

    public CompletableFuture<Result<BuyResult>> receipt(UUID owner, String operationId) {
        return queue.submit(c -> {
            var found = lookup(c, owner, operationId);
            return found == null ? Result.fail("market.receipt-missing") : Result.success(found.result());
        });
    }

    private static Purchase lookup(Connection c, UUID owner, String op) throws SQLException {
        try (var ps = c.prepareStatement("""
                SELECT item_id,quantity,cost_cents,remaining,pending_id FROM special_receipts
                WHERE owner=? AND op_id=?
                """)) {
            ps.setString(1, Ids.fmt(owner));
            ps.setString(2, op);
            try (var rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new Purchase(rs.getString(1), rs.getInt(2),
                        new BuyResult(rs.getLong(3), rs.getInt(4), op, rs.getLong(5)));
            }
        }
    }

    private static BuyResult recordReceipt(Connection c, UUID owner, String itemId, int qty,
                                            BuyResult result, long now) throws SQLException {
        try (var ps = c.prepareStatement("""
                INSERT INTO special_receipts(owner,op_id,item_id,quantity,cost_cents,remaining,pending_id,created_at)
                VALUES (?,?,?,?,?,?,?,?)
                """)) {
            ps.setString(1, Ids.fmt(owner));
            ps.setString(2, result.operationId());
            ps.setString(3, itemId);
            ps.setInt(4, qty);
            ps.setLong(5, result.costCents());
            ps.setInt(6, result.remaining());
            ps.setLong(7, result.pendingId());
            ps.setLong(8, now);
            if (ps.executeUpdate() != 1) throw new SQLException("未写入特殊物品凭证");
        }
        return result;
    }

    /**
     * 购买（商店"特殊物品"分类 / 网页商店）。调用方保证在主线程（物品编码约束）；
     * HTTP 路径请先经主线程编码后调用 {@link #buyEncoded}。
     */
    public CompletableFuture<Result<BuyResult>> buy(UUID buyer, String itemId, int qty, long now) {
        SpecialCatalog.Entry entry = catalog.get().entry(itemId);
        if (entry == null) {
            return CompletableFuture.completedFuture(Result.fail("special.unknown-item", itemId));
        }
        if (qty < 1 || qty > 512) return CompletableFuture.completedFuture(Result.fail("market.invalid-input"));
        byte[] bytes = encoder.encode(entry);
        return buyEncoded(buyer, itemId, qty, bytes, encoder.itemName(entry), now);
    }

    /** 预编码购买（网页路径：主线程编码后由 HTTP 线程调用）。 */
    public CompletableFuture<Result<BuyResult>> buyEncoded(UUID buyer, String itemId, int qty,
                                                           byte[] bytes, String name, long now) {
        return buyEncoded(buyer, itemId, qty, bytes, name, now, UUID.randomUUID().toString());
    }

    /** 相同买家、操作号、商品及数量重放原凭证，不重复占库存、扣款或发货。 */
    public CompletableFuture<Result<BuyResult>> buyEncoded(UUID buyer, String itemId, int qty,
                                                           byte[] bytes, String name, long now, String operationId) {
        if (operationId == null || operationId.isBlank() || operationId.length() > 128
                || operationId.chars().anyMatch(Character::isISOControl) || qty < 1 || qty > 512) {
            return CompletableFuture.completedFuture(Result.fail("market.invalid-input"));
        }
        SpecialCatalog.Entry entry = catalog.get().entry(itemId);
        byte[] template = bytes == null ? null : bytes.clone();
        AccountView[] patch = new AccountView[1];
        return queue.submitTx(() -> {
            if (patch[0] != null) cache.putAccount(patch[0]);
        }, conn -> {
            Purchase previous = lookup(conn, buyer, operationId);
            if (previous != null) {
                if (!previous.itemId().equals(itemId) || previous.quantity() != qty || previous.result().costCents() == 0) {
                    return Result.fail("market.operation-conflict");
                }
                return Result.success(previous.result());
            }
            if (entry == null || !entry.equals(catalog.get().entry(itemId))) {
                return Result.fail("special.unknown-item", itemId);
            }
            if (entry.priceCents() <= 0 || entry.priceCents() > Long.MAX_VALUE / qty
                    || template == null || template.length == 0 || name == null) {
                return Result.fail("market.invalid-input");
            }
            long cost = entry.priceCents() * qty;
            if (!Ledger.accountExists(conn, buyer)) {
                return Result.fail("market.no-account");
            }
            String walletOp = "special:" + operationId;
            if (Wallet.receipt(conn, buyer, walletOp) != null) return Result.fail("market.operation-conflict");
            int remaining = consumeStock(conn, entry, qty, now, "buy:" + Ids.fmt(buyer));
            if (remaining < 0) {
                return Result.fail("special.sold-out", entry.id());
            }
            var debit = Wallet.debit(conn, buyer, walletOp, cost, AuditLog.SPECIAL_BUY, now);
            if (!debit.ok) {
                return "wallet.insufficient".equals(debit.code) ? Result.fail("market.insufficient", Money.format(cost))
                        : Result.fail(debit.code, debit.args);
            }
            long pendingId = DeliveryService.enqueue(conn, buyer, template, name, qty,
                    DeliveryService.REASON_SHOP + "/SPECIAL", now);
            AuditLog.write(conn, now, Ids.fmt(buyer), AuditLog.SPECIAL_BUY, cost,
                    entry.id(), "qty=" + qty + " remaining=" + remaining + " op=" + operationId + " pending=" + pendingId);
            if (cache != null) patch[0] = Ledger.snapshot(conn, buyer);
            return Result.success(recordReceipt(conn, buyer, itemId, qty,
                    new BuyResult(cost, remaining, operationId, pendingId), now));
        });
    }

    /** 管理员发放（活动奖励；限量品同样扣额度，写审计）。 */
    public CompletableFuture<Result<BuyResult>> giveAdmin(UUID target, String itemId, int qty,
                                                          String actor, long now) {
        SpecialCatalog.Entry entry = catalog.get().entry(itemId);
        if (entry == null) {
            return CompletableFuture.completedFuture(Result.fail("special.unknown-item", itemId));
        }
        if (qty < 1 || qty > 512) return CompletableFuture.completedFuture(Result.fail("market.invalid-input"));
        byte[] bytes = encoder.encode(entry);
        String name = encoder.itemName(entry);
        if (bytes == null || bytes.length == 0 || name == null) {
            return CompletableFuture.completedFuture(Result.fail("market.invalid-input"));
        }
        String operationId = UUID.randomUUID().toString();
        return queue.submitTx(conn -> {
            if (!entry.equals(catalog.get().entry(itemId))) return Result.fail("special.unknown-item", itemId);
            if (!Ledger.accountExists(conn, target)) {
                return Result.fail("guild.target-unknown");
            }
            int remaining = consumeStock(conn, entry, qty, now, "admin:" + actor);
            if (remaining < 0) {
                return Result.fail("special.sold-out", entry.id());
            }
            long pendingId = DeliveryService.enqueue(conn, target, bytes, name, qty,
                    DeliveryService.REASON_SHOP + "/SPECIAL_GIVE", now);
            AuditLog.write(conn, now, actor, AuditLog.SPECIAL_GIVE, null,
                    entry.id(), "to=" + Ids.fmt(target) + " qty=" + qty
                            + " remaining=" + remaining + " op=" + operationId + " pending=" + pendingId);
            return Result.success(recordReceipt(conn, target, itemId, qty,
                    new BuyResult(0, remaining, operationId, pendingId), now));
        });
    }

    /** 限量扣减（事务内）：-1 = 售罄；0 表示不限量。 */
    private static int consumeStock(Connection c, SpecialCatalog.Entry entry, int qty,
                                    long now, String actor) throws SQLException {
        if (entry.limited() <= 0) {
            return 0;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT OR IGNORE INTO special_stock(item_id, sold) VALUES(?,0)")) {
            ps.setString(1, entry.id());
            ps.executeUpdate();
        }
        int sold;
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE special_stock SET sold = sold + ? WHERE item_id=? AND sold+? <= ?")) {
            ps.setInt(1, qty);
            ps.setString(2, entry.id());
            ps.setInt(3, qty);
            ps.setInt(4, entry.limited());
            if (ps.executeUpdate() != 1) {
                AuditLog.write(c, now, actor, AuditLog.SPECIAL_BUY, null,
                        entry.id(), "SOLD_OUT qty=" + qty);
                return -1;
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT sold FROM special_stock WHERE item_id=?")) {
            ps.setString(1, entry.id());
            try (ResultSet rs = ps.executeQuery()) {
                sold = rs.next() ? rs.getInt(1) : 0;
            }
        }
        return entry.limited() - sold;
    }

    /** 剩余量查询（读连接，队列线程）。 */
    public CompletableFuture<Integer> remainingAsync(String itemId) {
        SpecialCatalog.Entry entry = catalog.get().entry(itemId);
        if (entry == null || entry.limited() <= 0) {
            return CompletableFuture.completedFuture(Integer.MAX_VALUE);
        }
        return queue.submit(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT sold FROM special_stock WHERE item_id=?")) {
                ps.setString(1, itemId);
                try (ResultSet rs = ps.executeQuery()) {
                    int sold = rs.next() ? rs.getInt(1) : 0;
                    return Result.success(entry.limited() - sold);
                }
            }
        }).thenApply(r -> {
            if (!r.ok) throw new IllegalStateException("限量库存读取失败: " + r.code);
            return r.value;
        });
    }
}
