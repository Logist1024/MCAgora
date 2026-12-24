package dev.mcagora.market;

import dev.mcagora.audit.AuditLog;
import dev.mcagora.cache.DataCache;
import dev.mcagora.cache.Views.AccountView;
import dev.mcagora.cache.Views.GuildSnapshot;
import dev.mcagora.db.Database;
import dev.mcagora.db.WriteQueue;
import dev.mcagora.economy.Ledger;
import dev.mcagora.economy.TradeFeeMath;
import dev.mcagora.task.TaskService;
import dev.mcagora.util.Ids;
import dev.mcagora.util.Money;
import dev.mcagora.util.Result;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 玩家市场 = 拍卖行挂单（§4.3/§8.5）：上架免费、每人 10 单、48 小时过期/取消后经统一投递退还、
 * 成交同事务（校验→扣买家→计税→卖家实得即时入账→公会抽成入池→买家发货记录），
 * 并驱动交易类任务进度（TaskService.progressTrade，对手方当日去重）。
 * 基础税 = round2(成交额×market.base-tax)（默认 5%）入服务器回收；公会抽成经 FundPoolApi（真实实现）入卖家公会资金池。
 */
public final class MarketService {

    /** buyerTasks/sellerTasks：本次成交让买家/卖家"刚刚完成"的任务（供上层发聊天提示，D-034）。 */
    public record BuyResult(long listingId, long paidCents, long sellerNetCents,
                            long baseTaxCents, long guildFeeCents,
                            UUID seller, String sellerName,
                            TaskService.ProgressOutcome buyerTasks,
                            TaskService.ProgressOutcome sellerTasks) {}
    public record ListResult(long listingId, long expireAt) {}

    private final Database db;
    private final WriteQueue queue;
    private final DataCache cache;
    private final Supplier<MarketRules> rules;
    private final RealFundPool fundPool;
    /** 成交后驱动交易任务（买家/卖家双向进度）；P3 装配时注入，测试中可为 null。 */
    private final TradeProgressHook tradeHook;

    /** 交易任务回调（事务内调用）：arguments (conn, buyer, seller, now)；返回双方本次刚完成的任务。 */
    public interface TradeProgressHook {
        TaskService.TradeOutcome onTrade(Connection conn, UUID buyer, UUID seller, long now)
                throws SQLException;
    }

    /** ACTIVE 挂单缓存（仅队列线程 COMMIT 后更新）。 */
    private final Map<Long, ListingView> active = new ConcurrentHashMap<>();
    /** 待应用公会快照补丁（成交抽成入池后回填，仅队列线程访问）。 */
    private final List<GuildSnapshot> pendingGuildSnaps = new ArrayList<>();
    /** 待应用账号余额补丁（成交后回填，仅队列线程访问）。 */
    private final Map<UUID, Long> balancePatches = new ConcurrentHashMap<>();

    public MarketService(Database db, WriteQueue queue, DataCache cache,
                         Supplier<MarketRules> rules, RealFundPool fundPool,
                         TradeProgressHook tradeHook) {
        this.db = db;
        this.queue = queue;
        this.cache = cache;
        this.rules = rules;
        this.fundPool = fundPool;
        this.tradeHook = tradeHook;
    }

    // ---------- 启动加载 / 缓存 ----------

    public void loadCacheNow() throws Exception {
        queue.joinNow(conn -> {
            active.clear();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT l.id, l.seller_uuid, IFNULL(p.name,'?'), l.item_bytes, l.item_name, "
                            + "l.unit_price_cents, l.quantity, l.created_at, l.expire_at "
                            + "FROM market_listings l LEFT JOIN players p ON p.uuid=l.seller_uuid "
                            + "WHERE l.status='ACTIVE'")) {
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        ListingView v = readView(rs);
                        active.put(v.id(), v);
                    }
                }
            }
            return Result.success(null);
        });
    }

    public List<ListingView> activeListings() {
        List<ListingView> list = new ArrayList<>(active.values());
        list.sort(java.util.Comparator.comparingLong(ListingView::id));
        return list;
    }

    public List<ListingView> listingsOf(UUID seller) {
        List<ListingView> list = new ArrayList<>();
        for (ListingView v : active.values()) {
            if (v.seller().equals(seller)) list.add(v);
        }
        list.sort(java.util.Comparator.comparingLong(ListingView::id));
        return list;
    }

    // ---------- 上架（免费；托管未清空不可上架，§4.6） ----------

    public CompletableFuture<Result<ListResult>> list(UUID seller, byte[] itemBytes,
                                                      String itemName, int quantity,
                                                      long unitPriceCents, long now) {
        MarketRules r = rules.get();
        if (quantity < 1 || unitPriceCents <= 0) {
            return CompletableFuture.completedFuture(Result.fail("market.invalid-input"));
        }
        long expireAt = now + r.listingHours() * 3_600_000L;
        return submitMarketTx(conn -> {
            if (DeliveryService.hasEscrow(conn, seller)) {
                return Result.fail("market.escrow-block");
            }
            int count = 0;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*) FROM market_listings WHERE seller_uuid=? AND status='ACTIVE'")) {
                ps.setString(1, Ids.fmt(seller));
                try (ResultSet rs = ps.executeQuery()) {
                    count = rs.next() ? rs.getInt(1) : 0;
                }
            }
            if (count >= r.maxListingsPerPlayer()) {
                return Result.fail("market.list-limit", r.maxListingsPerPlayer());
            }
            long id;
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO market_listings(seller_uuid, item_bytes, item_name, "
                            + "unit_price_cents, quantity, created_at, expire_at) "
                            + "VALUES(?,?,?,?,?,?,?)")) {
                ps.setString(1, Ids.fmt(seller));
                ps.setBytes(2, itemBytes);
                ps.setString(3, itemName);
                ps.setLong(4, unitPriceCents);
                ps.setInt(5, quantity);
                ps.setLong(6, now);
                ps.setLong(7, expireAt);
                ps.executeUpdate();
                id = lastId(conn);
            }
            AuditLog.write(conn, now, Ids.fmt(seller), AuditLog.MARKET_LIST, unitPriceCents,
                    "listing:" + id, itemName + " x" + quantity);
            active.put(id, new ListingView(id, seller, nameOf(conn, seller), itemBytes,
                    itemName, unitPriceCents, quantity, now, expireAt));
            return Result.success(new ListResult(id, expireAt));
        });
    }

    // ---------- 取消（免费；物品经统一投递退还：在线优先背包，否则邮箱/托管） ----------

    public CompletableFuture<Result<Void>> cancel(UUID actor, long listingId, long now) {
        return submitMarketTx(conn -> {
            ListingRow row = listingRow(conn, listingId);
            if (row == null || !"ACTIVE".equals(row.status)) return Result.fail("market.not-active");
            if (!Ids.fmt(actor).equals(row.sellerUuid)) return Result.fail("market.not-owner");
            markStatus(conn, listingId, "CANCELLED", null, 0);
            AuditLog.write(conn, now, Ids.fmt(actor), AuditLog.MARKET_CANCEL, null,
                    "listing:" + listingId, row.itemName() + " x" + row.quantity);
            DeliveryService.enqueue(conn, Ids.parse(row.sellerUuid), row.itemBytes,
                    row.itemName, row.quantity, DeliveryService.REASON_MARKET_RETURN, now);
            active.remove(listingId);
            return Result.success(null);
        });
    }

    // ---------- 购买（成交同事务，§4.3/§8.2/§3.8） ----------

    public CompletableFuture<Result<BuyResult>> buy(UUID buyer, long listingId, long now) {
        return submitMarketTx(conn -> {
            ListingRow row = listingRow(conn, listingId);
            if (row == null || !"ACTIVE".equals(row.status)) return Result.fail("market.not-active");
            if (row.expireAt <= now) return Result.fail("market.expired");
            if (Ids.fmt(buyer).equals(row.sellerUuid)) return Result.fail("market.self-buy");
            if (!Ledger.accountExists(conn, buyer)) return Result.fail("market.no-account");
            UUID seller = Ids.parse(row.sellerUuid);
            long total = (long) row.unitPriceCents * row.quantity;

            int feePermille = RealFundPool.sellerFeePermille(conn, row.sellerUuid);
            TradeFeeMath.Breakdown breakdown = TradeFeeMath.compute(total,
                    rules.get().baseTaxPermille(), feePermille);
            if (!Ledger.tryWithdraw(conn, buyer, total)) {
                return Result.fail("market.insufficient", Money.format(total));
            }
            markStatus(conn, listingId, "SOLD", Ids.fmt(buyer), now);
            // 卖家实得即时入账（离线一致，§4.3）
            Ledger.addBalance(conn, seller, breakdown.sellerNetCents());
            AuditLog.write(conn, now, Ids.fmt(buyer), AuditLog.MARKET_BUY, total,
                    "listing:" + listingId, row.itemName() + " x" + row.quantity);
            AuditLog.write(conn, now, "server", AuditLog.MARKET_SOLD, breakdown.sellerNetCents(),
                    Ids.fmt(seller), "listing=" + listingId + " gross=" + total
                            + " baseTax=" + breakdown.baseTaxCents()
                            + " guildFee=" + breakdown.guildFeeCents());
            if (breakdown.baseTaxCents() > 0) {
                AuditLog.write(conn, now, "server", AuditLog.BASE_TAX, breakdown.baseTaxCents(),
                        "listing:" + listingId, "seller=" + row.sellerUuid);
            }
            if (breakdown.guildFeeCents() > 0) {
                fundPool.chargeSellerFee(conn, row.sellerUuid, total, now);
                int gid = RealFundPool.guildIdOfMember(conn, row.sellerUuid);
                if (gid >= 0) {
                    GuildSnapshot snap = dev.mcagora.guild.GuildService.snapshotOf(conn, gid);
                    if (snap != null) pendingGuildSnaps.add(snap);
                }
            }
            // 买家发货（统一模式：扣款与待投递同事务）
            DeliveryService.enqueue(conn, buyer, row.itemBytes, row.itemName, row.quantity,
                    DeliveryService.REASON_MARKET_PURCHASE, now);
            // 交易类任务进度（买家/卖家双向；对手方当日去重、自买无成交）
            TaskService.TradeOutcome tradeTasks = tradeHook == null ? null : tradeHook.onTrade(conn, buyer, seller, now);
            if (tradeTasks == null) tradeTasks = TaskService.TradeOutcome.NONE;
            // 余额补丁在提交后回填（缓存只在 COMMIT 成功后更新）
            balancePatches.put(buyer, Ledger.balanceOf(conn, buyer));
            balancePatches.put(seller, Ledger.balanceOf(conn, seller));
            active.remove(listingId);
            return Result.success(new BuyResult(listingId, total, breakdown.sellerNetCents(),
                    breakdown.baseTaxCents(), breakdown.guildFeeCents(),
                    seller, nameOf(conn, seller), tradeTasks.buyer(), tradeTasks.seller()));
        });
    }

    // ---------- 过期下架清扫（48 小时，§8.5） ----------

    /** 下架过期挂单并经统一投递退还卖家；返回过期数量。 */
    public CompletableFuture<Integer> sweepExpired(long now) {
        return submitMarketTx(conn -> {
            List<ListingRow> expired = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT id, seller_uuid, item_bytes, item_name, quantity FROM market_listings "
                            + "WHERE status='ACTIVE' AND expire_at<=?")) {
                ps.setLong(1, now);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        expired.add(new ListingRow(rs.getLong(1), rs.getString(2), rs.getBytes(3),
                                rs.getString(4), rs.getInt(5), 0, 0, "ACTIVE", now, 0, 0));
                    }
                }
            }
            int count = 0;
            for (ListingRow row : expired) {
                markStatus(conn, row.id, "EXPIRED", null, 0);
                AuditLog.write(conn, now, "server", AuditLog.MARKET_EXPIRE, null,
                        "listing:" + row.id, row.itemName + " x" + row.quantity);
                DeliveryService.enqueue(conn, Ids.parse(row.sellerUuid), row.itemBytes,
                        row.itemName, row.quantity, DeliveryService.REASON_MARKET_RETURN, now);
                active.remove(row.id);
                count++;
            }
            return Result.success(count);
        }).thenApply(r -> r.ok ? r.value : 0);
    }

    // ---------- 事务内工具 ----------

    private record ListingRow(long id, String sellerUuid, byte[] itemBytes, String itemName,
                              int quantity, long unitPriceCents, long createdAt,
                              String status, long expireAt, Integer buyerSlot, long soldSlot) {}

    private static ListingRow listingRow(Connection conn, long id) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id, seller_uuid, item_bytes, item_name, quantity, unit_price_cents, "
                        + "created_at, status, expire_at FROM market_listings WHERE id=?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new ListingRow(rs.getLong(1), rs.getString(2), rs.getBytes(3),
                        rs.getString(4), rs.getInt(5), rs.getLong(6), rs.getLong(7),
                        rs.getString(8), rs.getLong(9), null, 0);
            }
        }
    }

    private static void markStatus(Connection conn, long id, String status, String buyer,
                                   long soldAt) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE market_listings SET status=?, buyer_uuid=?, sold_at=? WHERE id=?")) {
            ps.setString(1, status);
            if (buyer == null) ps.setNull(2, java.sql.Types.VARCHAR);
            else ps.setString(2, buyer);
            if (soldAt <= 0) ps.setNull(3, java.sql.Types.INTEGER);
            else ps.setLong(3, soldAt);
            ps.setLong(4, id);
            ps.executeUpdate();
        }
    }

    private static ListingView readView(ResultSet rs) throws SQLException {
        return new ListingView(rs.getLong(1), Ids.parse(rs.getString(2)), rs.getString(3),
                rs.getBytes(4), rs.getString(5), rs.getLong(6), rs.getInt(7),
                rs.getLong(8), rs.getLong(9));
    }

    private static long lastId(Connection conn) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT last_insert_rowid()");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : -1;
        }
    }

    private static String nameOf(Connection conn, UUID uuid) throws SQLException {
        return Ledger.nameOf(conn, uuid);
    }

    /** 事务模板：COMMIT 成功后回填公会快照与账号余额缓存。 */
    private <T> CompletableFuture<Result<T>> submitMarketTx(WriteQueue.DbJob<T> job) {
        return queue.submitTx(this::flushPatches, job);
    }

    private void flushPatches() {
        for (GuildSnapshot snap : pendingGuildSnaps) {
            cache.putGuild(snap);
        }
        pendingGuildSnaps.clear();
        for (Map.Entry<UUID, Long> e : balancePatches.entrySet()) {
            AccountView acc = cache.account(e.getKey());
            if (acc != null) {
                cache.putAccount(new AccountView(e.getKey(), acc.name(), e.getValue(),
                        acc.lastSeen()));
            }
        }
        balancePatches.clear();
    }
}
