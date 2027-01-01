package dev.mcagora.shop;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.cache.DataCache;
import dev.mcagora.cache.Views.AccountView;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.economy.Wallet;
import dev.mcagora.market.DeliveryService;
import dev.mcagora.market.ListingView;
import dev.mcagora.market.MarketService;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Result;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.IntSupplier;

/** 已由服务端定价和编码的交易。对外只返回凭证；不接受客户端上传的物品模板。 */
public final class TradeService {
    public enum Kind { BUY, SELL, LIST }
    public enum State { APPLYING, DONE, REJECTED, RETURNED, REVIEW }
    public record Selection(int slot, int amount, byte[] bytes, String name) {
        public Selection { bytes = bytes.clone(); }
        @Override public byte[] bytes() { return bytes.clone(); }
        public boolean matches(Selection other) {
            return other != null && slot == other.slot && amount == other.amount && Arrays.equals(bytes, other.bytes);
        }
    }
    public record Order(UUID owner, UUID id, Kind kind, Selection item, int quantity, long unitCents,
                        boolean requireHand) {
        public long total() { return Math.multiplyExact(unitCents, quantity); }
        boolean valid() {
            if (owner == null || id == null || kind == null || item == null || item.bytes.length == 0
                    || item.name == null || quantity < 1 || quantity > 512 || unitCents < 1
                    || unitCents > Long.MAX_VALUE / quantity) return false;
            return kind == Kind.BUY ? item.slot == -1 && item.amount == 1
                    : item.slot >= 0 && item.slot < 36 && quantity <= item.amount;
        }
        boolean matches(Order other) {
            return kind == other.kind && item.matches(other.item) && quantity == other.quantity
                    && unitCents == other.unitCents;
        }
    }
    /** reference：BUY 对应 pending id，LIST 对应挂单号。removed=null 表示未知，不能据此补发。 */
    public record Receipt(UUID id, Kind kind, State state, int quantity, long totalCents, long reference,
                          long balance, Integer removed, String error) {}

    @FunctionalInterface
    public interface Inventory {
        /** 仅确认未动时返回失败；执行中异常以异常完成表示结果未知。 */
        CompletableFuture<Result<Void>> remove(Order order);
    }

    private final WriteQueue queue;
    private final MarketService market;
    private final DataCache cache;
    private final Inventory inventory;
    private final Clock clock;
    private final IntSupplier capacity;

    public TradeService(WriteQueue queue, MarketService market, DataCache cache, Inventory inventory,
                        Clock clock, IntSupplier capacity) {
        this.queue = queue;
        this.market = market;
        this.cache = cache;
        this.inventory = inventory;
        this.clock = clock;
        this.capacity = capacity;
    }

    public CompletableFuture<Result<Integer>> recover() {
        return queue.submitTx(c -> Result.success(TradeStore.recover(c, clock.millis())));
    }

    public CompletableFuture<Result<Receipt>> receipt(UUID owner, UUID id) {
        return queue.submit(c -> {
            var row = TradeStore.read(c, owner, id);
            if (row != null) return Result.success(row.receipt());
            // 特殊品复用购买入口和查询格式，不把限量余额当作钱包余额。
            try (var ps = c.prepareStatement("""
                    SELECT s.quantity,s.cost_cents,s.pending_id,w.available_after
                    FROM special_receipts s JOIN wallet_ops w
                    ON s.owner=w.owner AND w.op_id='special:'||s.op_id
                    WHERE s.owner=? AND s.op_id=?""")) {
                ps.setString(1, Ids.fmt(owner));
                ps.setString(2, id.toString());
                try (var rs = ps.executeQuery()) {
                    if (!rs.next()) return Result.fail("market.receipt-missing");
                    return Result.success(new Receipt(id, Kind.BUY, State.DONE, rs.getInt(1), rs.getLong(2),
                            rs.getLong(3), rs.getLong(4), 0, null));
                }
            }
        });
    }

    /** 外部超时/取消不解除内部续接。只有成功插入凭证的首次调用可以触碰背包。 */
    public CompletableFuture<Result<Receipt>> execute(Order order) {
        if (order == null || !order.valid()) return CompletableFuture.completedFuture(Result.fail("asset.invalid"));
        Patch patch = new Patch(order.owner());
        return queue.<Receipt>submitTx(patch, c -> {
            var prev = TradeStore.read(c, order.owner(), order.id());
            if (prev != null) return order.matches(prev.order()) ? Result.success(prev.receipt())
                    : Result.fail("asset.conflict");
            if (Wallet.receipt(c, order.owner, "trade:" + order.id) != null
                    || Wallet.receipt(c, order.owner, "special:" + order.id) != null) return Result.fail("asset.conflict");
            if (Wallet.balance(c, order.owner()) == null) return Result.fail("wallet.no-account");
            long now = clock.millis();
            TradeStore.insert(c, order, now);
            if (order.kind() != Kind.BUY) return Result.success(null);
            var paid = Wallet.debit(c, order.owner(), "trade:" + order.id(), order.total(), AuditLog.SHOP_BUY, now);
            if (!paid.ok) return Result.fail(paid.code, paid.args);
            long ref = DeliveryService.enqueue(c, order.owner(), order.item.bytes(), order.item.name(),
                    order.quantity, DeliveryService.REASON_SHOP, now);
            patch.balance = paid.value.after().availableCents();
            return done(c, order, ref, patch.balance, 0, now);
        }).thenCompose(r -> {
            if (!r.ok || r.value != null) return CompletableFuture.completedFuture(r);
            CompletableFuture<Result<Void>> change;
            try {
                change = inventory.remove(order);
            } catch (RuntimeException ex) {
                change = CompletableFuture.failedFuture(ex);
            }
            return change.handle((outcome, failure) -> failure == null ? outcome : null)
                    .thenCompose(outcome -> {
                        if (outcome == null) return stop(order, State.REVIEW, "asset.review", null);
                        if (!outcome.ok) return stop(order, State.REJECTED, outcome.code, 0);
                        return settleRemoved(order);
                    });
        }).copy();
    }

    private CompletableFuture<Result<Receipt>> settleRemoved(Order order) {
        Patch patch = new Patch(order.owner);
        return queue.<Receipt>submitTx(patch, c -> {
            long now = clock.millis();
            long ref = 0;
            long balance;
            if (order.kind == Kind.SELL) {
                var paid = Wallet.credit(c, order.owner, "trade:" + order.id, order.total(), AuditLog.SHOP_SELL, now);
                if (!paid.ok) return Result.fail(paid.code, paid.args);
                patch.balance = balance = paid.value.after().availableCents();
            } else {
                var listed = market.listInTx(c, order.owner, order.item.bytes(), order.item.name,
                        order.quantity, order.unitCents, now);
                if (!listed.ok) return Result.fail(listed.code, listed.args);
                patch.listing = listed.value;
                ref = listed.value.id();
                balance = Wallet.balance(c, order.owner).availableCents();
            }
            return done(c, order, ref, balance, order.quantity, now);
        }).thenCompose(r -> {
            if (r.ok) return CompletableFuture.completedFuture(r);
            if ("error.uncertain".equals(r.code)) return stop(order, State.REVIEW, r.code, order.quantity);
            return stop(order, State.RETURNED, r.code, order.quantity);
        });
    }

    private Result<Receipt> done(Connection c, Order order, long ref, long balance, int removed, long now)
            throws SQLException {
        if (order.kind != Kind.LIST) {
            AuditLog.write(c, now, Ids.fmt(order.owner), order.kind == Kind.BUY ? AuditLog.SHOP_BUY : AuditLog.SHOP_SELL,
                    order.total(), order.id.toString(), "qty=" + order.quantity + " ref=" + ref);
        }
        return Result.success(TradeStore.transition(c, order, State.APPLYING, State.DONE, ref, balance,
                removed, null, now));
    }

    /** 确认扣物且主交易未提交才允许退回；先核状态，变更与回邮位于同一事务。 */
    private CompletableFuture<Result<Receipt>> stop(Order order, State state, String error, Integer removed) {
        return queue.<Receipt>submitTx(c -> {
            var row = TradeStore.read(c, order.owner, order.id);
            if (row == null) return Result.fail("asset.review", order.id);
            if (row.receipt().state != State.APPLYING) return Result.success(row.receipt());
            return Result.success(close(c, order, State.APPLYING, state, error, removed));
        }).thenCompose(r -> {
            if (r.ok) return CompletableFuture.completedFuture(r);
            if (state != State.REVIEW) return stop(order, State.REVIEW, "asset.review", removed);
            return CompletableFuture.completedFuture(Result.fail("asset.review", order.id));
        });
    }

    /** 仅供线下核对工具：确认真实移除件数后按原模板退回。无玩家/HTTP 入口。 */
    public CompletableFuture<Result<Receipt>> resolve(UUID owner, UUID id, int verifiedRemoved,
                                                       String operator, String evidence) {
        return queue.submitTx(c -> {
            var row = TradeStore.read(c, owner, id);
            if (row == null || row.receipt().state != State.REVIEW || operator == null || operator.isBlank()
                    || evidence == null || evidence.isBlank() || verifiedRemoved < 0
                    || verifiedRemoved > row.order().quantity || (row.receipt().removed != null
                    && row.receipt().removed != verifiedRemoved)) return Result.fail("asset.invalid");
            AuditLog.write(c, clock.millis(), operator, "TRADE_RESOLVE", null, id.toString(), evidence);
            return Result.success(close(c, row.order(), State.REVIEW,
                    verifiedRemoved == 0 ? State.REJECTED : State.RETURNED, "asset.changed", verifiedRemoved));
        });
    }

    private Receipt close(Connection c, Order order, State from, State to, String error, Integer removed)
            throws SQLException {
        long now = clock.millis();
        var receipt = TradeStore.transition(c, order, from, to, 0, 0, removed, error, now);
        if (to == State.RETURNED) {
            String destination = DeliveryService.toMailOrEscrow(c, order.owner, order.item.bytes(),
                    order.item.name, removed, "TRADE_RETURN", now, capacity.getAsInt());
            AuditLog.write(c, now, Ids.fmt(order.owner), "TRADE_DESTINATION", null, order.id.toString(), destination);
        }
        return receipt;
    }

    private final class Patch implements Runnable {
        private final UUID owner;
        private Long balance;
        private ListingView listing;
        Patch(UUID owner) { this.owner = owner; }
        @Override public void run() {
            if (listing != null) market.publishListing(listing);
            AccountView old = cache.account(owner);
            if (old != null && balance != null) cache.putAccount(new AccountView(owner, old.name(), balance, old.lastSeen()));
        }
    }
}
