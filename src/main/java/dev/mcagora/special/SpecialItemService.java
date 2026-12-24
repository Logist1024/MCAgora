package dev.mcagora.special;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.db.Database;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.economy.Ledger;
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

    private final Database db;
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
        this.db = db;
        this.queue = queue;
        this.catalog = catalog;
        this.encoder = encoder;
    }

    public record BuyResult(long costCents, int remaining) {}

    /**
     * 购买（商店"特殊物品"分类 / 网页商店）。调用方保证在主线程（物品编码约束）；
     * HTTP 路径请先经主线程编码后调用 {@link #buyEncoded}。
     */
    public CompletableFuture<Result<BuyResult>> buy(UUID buyer, String itemId, int qty, long now) {
        SpecialCatalog.Entry entry = catalog.get().entry(itemId);
        if (entry == null || qty < 1) {
            return CompletableFuture.completedFuture(Result.fail("special.unknown-item", itemId));
        }
        byte[] bytes = encoder.encode(entry);
        return buyEncoded(buyer, itemId, qty, bytes, encoder.itemName(entry), now);
    }

    /** 预编码购买（网页路径：主线程编码后由 HTTP 线程调用）。 */
    public CompletableFuture<Result<BuyResult>> buyEncoded(UUID buyer, String itemId, int qty,
                                                           byte[] bytes, String name, long now) {
        SpecialCatalog.Entry entry = catalog.get().entry(itemId);
        if (entry == null || qty < 1) {
            return CompletableFuture.completedFuture(Result.fail("special.unknown-item", itemId));
        }
        long cost = entry.priceCents() * qty;
        return queue.submitTx(conn -> {
            if (!Ledger.accountExists(conn, buyer)) {
                return Result.fail("market.no-account");
            }
            int remaining = consumeStock(conn, entry, qty, now, "buy:" + Ids.fmt(buyer));
            if (remaining < 0) {
                return Result.fail("special.sold-out", entry.id());
            }
            if (!Ledger.tryWithdraw(conn, buyer, cost)) {
                return Result.fail("market.insufficient", Money.format(cost));
            }
            DeliveryService.enqueue(conn, buyer, bytes, name, qty,
                    DeliveryService.REASON_SHOP + "/SPECIAL", now);
            AuditLog.write(conn, now, Ids.fmt(buyer), AuditLog.SPECIAL_BUY, cost,
                    entry.id(), "qty=" + qty + " remaining=" + remaining);
            return Result.success(new BuyResult(cost, remaining));
        });
    }

    /** 管理员发放（活动奖励；限量品同样扣额度，写审计）。 */
    public CompletableFuture<Result<BuyResult>> giveAdmin(UUID target, String itemId, int qty,
                                                          String actor, long now) {
        SpecialCatalog.Entry entry = catalog.get().entry(itemId);
        if (entry == null || qty < 1) {
            return CompletableFuture.completedFuture(Result.fail("special.unknown-item", itemId));
        }
        byte[] bytes = encoder.encode(entry);
        String name = encoder.itemName(entry);
        return queue.submitTx(conn -> {
            if (!Ledger.accountExists(conn, target)) {
                return Result.fail("guild.target-unknown");
            }
            int remaining = consumeStock(conn, entry, qty, now, "admin:" + actor);
            if (remaining < 0) {
                return Result.fail("special.sold-out", entry.id());
            }
            DeliveryService.enqueue(conn, target, bytes, name, qty,
                    DeliveryService.REASON_SHOP + "/SPECIAL_GIVE", now);
            AuditLog.write(conn, now, actor, AuditLog.SPECIAL_GIVE, null,
                    entry.id(), "to=" + Ids.fmt(target) + " qty=" + qty
                            + " remaining=" + remaining);
            return Result.success(new BuyResult(0, remaining));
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
        }).thenApply(r -> r.ok ? r.value : 0);
    }
}
